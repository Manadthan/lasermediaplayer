package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.library.DiscCopyFlow.Focus
import io.github.manadthan.lmpplus.library.DiscCopyFlow.Kind
import io.github.manadthan.lmpplus.library.DiscCopyFlow.Screen
import io.github.manadthan.lmpplus.stream.CloudCopy
import io.github.manadthan.lmpplus.stream.CopyCancelledException
import io.github.manadthan.lmpplus.stream.CopyPausedException
import io.github.manadthan.lmpplus.stream.DiscCopier
import io.github.manadthan.lmpplus.stream.DiscGoneException
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.DriveReadException
import io.github.manadthan.lmpplus.stream.DvdIndex
import io.github.manadthan.lmpplus.stream.MissingTitleKeyException
import io.github.manadthan.lmpplus.stream.ReadTrouble
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.manadthan.lmpplus.stream.S3Config
import io.github.manadthan.lmpplus.stream.S3Exception
import io.github.manadthan.lmpplus.stream.SectorRange
import io.github.manadthan.lmpplus.stream.TooManyUnreadableException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import java.net.SocketTimeoutException

/** FEAT-007b — logique des écrans de copie d'un disque (S1, S3, S4, S5, Retour), hors Compose. */
class DiscCopyFlowTest {

    private val total = 1000L * 2048

    private inner class Job(var plan: CloudCopy.Plan) : DiscCopyFlow.Job {
        var closed = false
        var discarded = false
        var ran: CloudCopy.Plan? = null
        var error: Throwable? = null
        /** Avancements à rapporter pendant [run] (octets), et l'heure de chacun. */
        var steps = listOf(0L to 0L)
        var cancelledSeen = false
        var pausedSeen = false

        override fun plan() = plan
        override fun discard() { discarded = true; plan = CloudCopy.Plan.Fresh(plan.key) }
        override fun close() { closed = true }
        override fun run(
            plan: CloudCopy.Plan,
            progress: CloudCopy.Progress,
            cancelled: () -> Boolean,
            paused: () -> Boolean,
        ): CloudCopy.Result {
            ran = plan
            for ((t, b) in steps) {
                now = t
                if (cancelled()) { cancelledSeen = true; throw CopyCancelledException(b / 2048) }
                if (paused()) { pausedSeen = true; throw CopyPausedException(b / 2048) }
                progress.update(b, total, 0)
                runPosted()
            }
            error?.let { throw it }
            return CloudCopy.Result(plan.key, report(), resumed = plan is CloudCopy.Plan.Resume, parts = 1)
        }
    }

    private fun report(bad: List<SectorRange> = emptyList()) =
        DiscCopier.Report(DvdIndex(size = total, discId = "0123456789abcdef", volumeId = "DISC", dvdcssDir = "", files = emptyList(), titles = emptyList(), css = emptyList(), head = emptyList()), 0xFD, 1000, 10, bad, null)

    private inner class Fake : DiscCopyFlow.Backend {
        var write = true
        var job = Job(CloudCopy.Plan.Fresh("dvd/DISC.iso"))
        var prepareError: Throwable? = null
        override fun canWrite() = write
        override fun prepare(drive: String): DiscCopyFlow.Job { prepareError?.let { throw it }; return job }
    }

    private var now = 0L
    private val fake = Fake()
    private val pending = ArrayList<() -> Unit>()
    private val posted = ArrayList<() -> Unit>()
    private val flow = DiscCopyFlow(fake, background = { pending += it }, post = { posted += it }, clock = { now })
    private fun runPosted() { while (posted.isNotEmpty()) posted.removeAt(0)() }
    private fun runAll() { while (pending.isNotEmpty() || posted.isNotEmpty()) { runPosted(); if (pending.isNotEmpty()) pending.removeAt(0)() }; runPosted() }

    @Test fun `S1 - preparation, copie avec pourcentage debit et temps restant, fin et focus de la bibliotheque`() {
        fake.job.steps = listOf(0L to 0L, 1_000L to total / 10, 4_000L to total / 2, 4_100L to total * 6 / 10, 8_000L to total)
        val seen = ArrayList<Screen>()
        flow.listener = { seen += it }
        flow.start("/dev/bus/usb/1", "Disque")
        assertEquals(Screen.Preparing("Disque"), flow.screen)
        assertEquals(Focus.CANCEL, (flow.screen as Screen.Preparing).focus)
        runAll()
        val copying = seen.filterIsInstance<Screen.Copying>()
        assertEquals(Focus.PAUSE, copying.first().focus)
        assertNull("pas de débit avant 3 s", copying.first { it.doneBytes == total / 10 }.bytesPerSecond)
        val half = copying.first { it.doneBytes == total / 2 }
        assertEquals(50, half.percent)
        assertEquals(total / 2 * 1000 / 4_000, half.bytesPerSecond)
        assertEquals(4_000L, half.remainingMs)
        assertTrue("mise à jour limitée à 4/s", copying.none { it.doneBytes == total * 6 / 10 })
        val done = flow.screen as Screen.Done
        assertEquals("dvd/DISC.iso", done.key)
        assertEquals(Focus.OK, done.focus)
        assertTrue(fake.job.closed)
        assertEquals("dvd/DISC.iso", flow.acknowledge())
        assertEquals(Screen.Closed, flow.screen)
    }

    @Test fun `S3 - reprise proposee, Reprendre relance avec le plan de reprise`() {
        val plan = CloudCopy.Plan.Resume("dvd/DISC.iso", total * 3 / 10, total)
        fake.job = Job(plan)
        flow.start("d", "Disque"); runAll()
        val offer = flow.screen as Screen.ResumeOffer
        assertEquals(Focus.RESUME, offer.focus)
        assertEquals(30, offer.percent)
        flow.resume(); runAll()
        assertEquals(plan, fake.job.ran)
        assertTrue((flow.screen as Screen.Done).resumed)
    }

    @Test fun `S3 - Recommencer abandonne l'envoi interrompu puis copie a neuf`() {
        fake.job = Job(CloudCopy.Plan.Resume("dvd/DISC.iso", 10, total))
        flow.start("d", "Disque"); runAll()
        flow.restart(); runAll()
        assertTrue(fake.job.discarded)
        assertEquals(CloudCopy.Plan.Fresh("dvd/DISC.iso"), fake.job.ran)
    }

    @Test fun `S4 - deja copie, Ne rien faire (focus) ferme sans copier, Recopier copie par-dessus`() {
        fake.job = Job(CloudCopy.Plan.AlreadyCopied("dvd/DISC.iso"))
        flow.start("d", "Disque"); runAll()
        assertEquals(Focus.DO_NOTHING, (flow.screen as Screen.AlreadyCopied).focus)
        flow.doNothing()
        assertEquals(Screen.Closed, flow.screen)
        assertNull(fake.job.ran)
        assertTrue(fake.job.closed)

        fake.job = Job(CloudCopy.Plan.AlreadyCopied("dvd/DISC.iso"))
        flow.start("d", "Disque"); runAll()
        flow.recopy(); runAll()
        assertEquals(CloudCopy.Plan.AlreadyCopied("dvd/DISC.iso"), fake.job.ran)
        assertTrue(flow.screen is Screen.Done)
    }

    @Test fun `Retour pendant la copie - Annuler avec Non par defaut, Non continue, Oui arrete et ferme`() {
        fake.job.steps = listOf(0L to 0L, 1_000L to total / 4, 2_000L to total / 2)
        flow.start("d", "Disque")
        pending.removeAt(0)(); runPosted()                  // préparation faite, copie lancée (pas encore exécutée)
        assertTrue(flow.screen is Screen.Copying)
        flow.back()
        assertEquals(Focus.NO, (flow.screen as Screen.Copying).focus)
        flow.back()                                          // Retour sur la question = Non
        assertFalse((flow.screen as Screen.Copying).askCancel)
        flow.askCancel()
        flow.answerCancel(true)
        assertTrue((flow.screen as Screen.Copying).cancelling)
        runAll()
        assertTrue(fake.job.cancelledSeen)
        assertEquals(Screen.Closed, flow.screen)
        assertTrue(fake.job.closed)
    }

    @Test fun `Pause pendant la copie - arrete proprement sans annuler et ferme l'ecran`() {
        fake.job.steps = listOf(0L to 0L, 1_000L to total / 4, 2_000L to total / 2)
        flow.start("d", "Disque")
        pending.removeAt(0)(); runPosted()                  // préparation faite, copie lancée
        assertEquals(Focus.PAUSE, (flow.screen as Screen.Copying).focus)
        flow.pause()
        val pausing = flow.screen as Screen.Copying
        assertTrue(pausing.pausing)
        assertFalse(pausing.cancelling)
        flow.back()                                         // Retour ignoré pendant la mise en pause
        assertFalse((flow.screen as Screen.Copying).askCancel)
        runAll()
        assertTrue(fake.job.pausedSeen)
        assertFalse(fake.job.cancelledSeen)
        assertFalse(fake.job.discarded)
        assertEquals(Screen.Closed, flow.screen)
        assertTrue(fake.job.closed)
    }

    @Test fun `S5 - un message par cause`() {
        val cases = listOf(
            S3Exception(S3Exception.Kind.CREDENTIALS, 403, "AccessDenied", "x") to Kind.WRITE_DENIED,
            S3Exception(S3Exception.Kind.CREDENTIALS, 403, S3Client.codeOf("AccessDenied", "Cannot upload files, storage cap exceeded."), "x") to Kind.NO_SPACE,
            S3Exception(S3Exception.Kind.OTHER, 507, null, "x") to Kind.NO_SPACE,
            MissingTitleKeyException("VTS_01_1.VOB") to Kind.CSS_KEY,
            TooManyUnreadableException(listOf(SectorRange(5, 20)), 1000) to Kind.UNREADABLE,
            DiscGoneException(DriveReadException(-3)) to Kind.DISC_GONE,
            S3Exception(S3Exception.Kind.NETWORK, null, null, "x") to Kind.NETWORK,
            SocketTimeoutException() to Kind.NETWORK,
        )
        for ((e, kind) in cases) {
            fake.job = Job(CloudCopy.Plan.Fresh("dvd/DISC.iso")).apply { error = e }
            flow.start("d", "Disque"); runAll()
            val f = flow.screen as Screen.Failed
            assertEquals(e.toString(), kind, f.problem.kind)
            assertEquals(Focus.OK, f.focus)
            assertEquals(kind == Kind.NETWORK || kind == Kind.DISC_GONE, f.problem.resumable)
            assertTrue(fake.job.closed)
            assertNull(flow.acknowledge())
        }
    }

    @Test fun `S5 - sans cle d ecriture message sans toucher au lecteur, disque absent a la preparation`() {
        fake.write = false
        flow.start("d", "Disque")
        assertEquals(Kind.NO_WRITE_KEY, (flow.screen as Screen.Failed).problem.kind)
        assertTrue(pending.isEmpty())
        flow.back()
        fake.write = true
        fake.prepareError = DiscGoneException(DriveReadException(-3))
        flow.start("d", "Disque"); runAll()
        assertEquals(Kind.DISC_GONE, (flow.screen as Screen.Failed).problem.kind)
    }

    @Test fun `Retour pendant la preparation - rien ne s'ouvre ensuite, le disque est relache`() {
        flow.start("d", "Disque")
        flow.back()
        assertEquals(Screen.Closed, flow.screen)
        runAll()
        assertEquals(Screen.Closed, flow.screen)
        assertNull(fake.job.ran)
        assertTrue(fake.job.closed)
    }

    @Test fun `cle d'ecriture - formulaire, enregistrement et test`() {
        val form = SourceForm("https://s3.eu-central-003.backblazeb2.com", "", "bucket-1", "dvd", "ro", "s1")
        assertNull(form.toConfig().forWriting())
        assertEquals(Field.WRITE_SECRET, form.copy(writeKeyId = "rw").invalid())
        assertEquals(Field.WRITE_KEY_ID, form.copy(writeSecret = "s2").invalid())
        val c = form.copy(writeKeyId = "rw", writeSecret = "s2").toConfig()
        val w = c.forWriting()!!
        assertEquals("rw" to "s2", w.keyId to w.secret)
        assertEquals(c.bucket, w.bucket)
        assertEquals(c, SourceForm.of(c).toConfig())
        assertFalse("jamais la clé secrète dans les journaux", c.toString().contains("s2") || c.toString().contains("rw"))
    }

    @Test fun `cle d'ecriture refusee au test - message propre, focus sur son champ, rien enregistre`() {
        val saved = ArrayList<S3Config>()
        val backend = object : CloudLibrary.Backend {
            override fun loadSource(): S3Config? = null
            override fun saveSource(config: S3Config) { saved += config }
            override fun test(config: S3Config) {
                if (config.keyId == "rw") throw S3Exception(S3Exception.Kind.CREDENTIALS, 403, "InvalidAccessKeyId", "x")
            }
            override fun list(config: S3Config) = emptyList<io.github.manadthan.lmpplus.stream.CloudIso>()
            override fun open(config: S3Config, iso: io.github.manadthan.lmpplus.stream.CloudIso,
                              cancel: io.github.manadthan.lmpplus.stream.Cancellation,
                              progress: (io.github.manadthan.lmpplus.stream.CloudOpener.Step) -> Unit) = throw UnsupportedOperationException()
        }
        val lib = CloudLibrary(backend, background = { it() }, post = { it() })
        lib.start()
        val form = SourceForm("https://s3.eu-central-003.backblazeb2.com", "", "bucket-1", "dvd", "ro", "s1", "rw", "s2")
        Field.entries.forEach { lib.edit(it, form.value(it)) }
        lib.submit()
        val s = lib.screen as CloudLibrary.Screen.Setup
        assertEquals(CloudLibrary.Problem.Kind.WRITE_CREDENTIALS, s.problem?.kind)
        assertEquals(Field.WRITE_KEY_ID, s.focusField)
        assertTrue(saved.isEmpty())
    }

    /** FEAT-059 : copie sur un vrai fil (elle attend la réponse), « fil principal » = ce test. */
    private inner class LimitRig {
        val main = LinkedBlockingQueue<() -> Unit>()
        @Volatile var answer: Boolean? = null
        @Volatile var closed = false
        private val job = object : DiscCopyFlow.Job {
            override fun plan() = CloudCopy.Plan.Fresh("dvd/DISC.iso")
            override fun discard() {}
            override fun close() { closed = true }
            override fun run(plan: CloudCopy.Plan, progress: CloudCopy.Progress, cancelled: () -> Boolean, paused: () -> Boolean,
                             onLimit: (ReadTrouble) -> Boolean): CloudCopy.Result {
                val yes = onLimit(ReadTrouble()).also { answer = it }
                if (!yes) throw TooManyUnreadableException(listOf(SectorRange(5, 20)), 1000)
                if (cancelled()) throw CopyCancelledException(1)
                if (paused()) throw CopyPausedException(1)
                return CloudCopy.Result("dvd/DISC.iso", report(listOf(SectorRange(5, 20))), resumed = false, parts = 1)
            }
        }
        val flow = DiscCopyFlow(object : DiscCopyFlow.Backend {
            override fun destinations() = listOf(CloudLibrary.SourceKind.S3)
            override fun prepare(drive: String, destination: CloudLibrary.SourceKind) = job
        }, background = { w -> thread(isDaemon = true) { w() } }, post = { main += it })
        fun until(cond: (Screen) -> Boolean) {
            while (!cond(flow.screen)) (main.poll(10, TimeUnit.SECONDS) ?: error("bloqué sur ${flow.screen}"))()
        }
        init { flow.start("d", "Disque"); until { it is Screen.Copying && it.askContinue } }
    }

    @Test fun `FEAT-059 - plus de 1 pourcent illisible - question avec Continuer au focus, Retour et Pause sans effet`() {
        val rig = LimitRig()
        assertEquals(Focus.CONTINUE, (rig.flow.screen as Screen.Copying).focus)
        rig.flow.back(); rig.flow.pause()
        val s = rig.flow.screen as Screen.Copying
        assertTrue(s.askContinue && !s.askCancel && !s.pausing)
        assertNull("la copie attend", rig.answer)
        rig.flow.answerContinue(true)
        rig.until { it is Screen.Done }
        assertEquals(20L, (rig.flow.screen as Screen.Done).unreadableSectors)
        assertTrue(rig.closed)
    }

    @Test fun `FEAT-059 - Arreter la copie - message disque illisible, disque relache`() {
        val rig = LimitRig()
        rig.flow.answerContinue(false)
        rig.until { it is Screen.Failed }
        assertEquals(Kind.UNREADABLE, (rig.flow.screen as Screen.Failed).problem.kind)
        assertTrue(rig.closed)
    }

    @Test fun `FEAT-062 - reseau perdu affiche puis efface, l'attente ne compte pas dans le debit`() {
        val seen = mutableListOf<Screen.Copying>()
        var net: (Boolean) -> Unit = {}
        val job = object : DiscCopyFlow.Job {
            override fun plan() = CloudCopy.Plan.Fresh("dvd/DISC.iso")
            override fun discard() {}
            override fun close() {}
            override fun onNetworkLost(listener: (Boolean) -> Unit) { net = listener }
            override fun run(plan: CloudCopy.Plan, progress: CloudCopy.Progress, cancelled: () -> Boolean): CloudCopy.Outcome {
                now += 10_000; progress.update(10_000_000, 100_000_000, 0)          // 1 Mo/s
                net(true); now += 600_000; net(false)
                now += 10_000; progress.update(20_000_000, 100_000_000, 0)
                return CloudCopy.Result("dvd/DISC.iso", report(), resumed = false, parts = 1)
            }
        }
        val f = DiscCopyFlow(object : DiscCopyFlow.Backend {
            override fun destinations() = listOf(CloudLibrary.SourceKind.S3)
            override fun prepare(drive: String, destination: CloudLibrary.SourceKind) = job
        }, background = { it() }, post = { it() }, clock = { now })
        f.listener = { (it as? Screen.Copying)?.let(seen::add) }
        f.start("d", "Disque")
        assertEquals(listOf(false, false, true, false, false), seen.map { it.networkLost })
        assertEquals(1_000_000L, seen.last().bytesPerSecond)
        assertTrue(f.screen is Screen.Done)
    }

    @Test fun `Google Drive seul - copie directe vers Drive sans ecran de choix`() {
        val chosen = mutableListOf<CloudLibrary.SourceKind>()
        val multi = object : DiscCopyFlow.Backend {
            override fun destinations() = listOf(CloudLibrary.SourceKind.DRIVE)
            override fun prepare(drive: String, destination: CloudLibrary.SourceKind): DiscCopyFlow.Job {
                chosen += destination
                return Job(CloudCopy.Plan.Fresh("drive_id_1"))
            }
        }
        val f = DiscCopyFlow(multi, background = { pending += it }, post = { posted += it }, clock = { now })
        f.start("d", "Disque"); runAll()
        assertEquals(listOf(CloudLibrary.SourceKind.DRIVE), chosen)
        assertEquals("drive_id_1", (f.screen as Screen.Done).key)
    }

    @Test fun `S3 et Google Drive disponibles - choix de destination, memoire du dernier choix`() {
        val chosen = mutableListOf<CloudLibrary.SourceKind>()
        val multi = object : DiscCopyFlow.Backend {
            override fun destinations() = listOf(CloudLibrary.SourceKind.S3, CloudLibrary.SourceKind.DRIVE)
            override fun prepare(drive: String, destination: CloudLibrary.SourceKind): DiscCopyFlow.Job {
                chosen += destination
                return Job(CloudCopy.Plan.Fresh(if (destination == CloudLibrary.SourceKind.DRIVE) "drive_id_1" else "s3/DISC.iso"))
            }
        }
        val f = DiscCopyFlow(multi, background = { pending += it }, post = { posted += it }, clock = { now })
        f.start("d", "Disque")
        val c1 = f.screen as Screen.ChooseDestination
        assertEquals(Focus.DEST_S3, c1.focus)
        f.chooseDestination(CloudLibrary.SourceKind.DRIVE); runAll()
        assertEquals(listOf(CloudLibrary.SourceKind.DRIVE), chosen)
        assertEquals("drive_id_1", f.acknowledge())

        // 2e copie : le focus revient sur Drive (dernier choix)
        f.start("d", "Disque 2")
        val c2 = f.screen as Screen.ChooseDestination
        assertEquals(Focus.DEST_DRIVE, c2.focus)
        f.back()
        assertEquals(Screen.Closed, f.screen)
    }

    @Test fun `erreurs Google Drive - autorisation ecriture avec relance, quota, espace, dossier`() {
        var authGranted = false
        val multi = object : DiscCopyFlow.Backend {
            override fun destinations() = listOf(CloudLibrary.SourceKind.DRIVE)
            override fun prepare(drive: String, destination: CloudLibrary.SourceKind): DiscCopyFlow.Job {
                if (!authGranted) throw DriveException(DriveException.Kind.AUTH, null, "resolution", "auth")
                return Job(CloudCopy.Plan.Fresh("drive_id_1"))
            }
        }
        val f = DiscCopyFlow(multi, background = { pending += it }, post = { posted += it }, clock = { now })
        f.start("d", "Disque"); runAll()
        val failed = f.screen as Screen.Failed
        assertEquals(Kind.GOOGLE_AUTH, failed.problem.kind)
        assertEquals(Focus.RECONNECT, failed.focus)
        assertTrue(failed.problem.resumable)

        // échec code 10 (client OAuth absent)
        f.googleAuthFailed("10")
        assertEquals("10", (f.screen as Screen.Failed).problem.code)

        // autorisation réussie → relance automatique vers Drive
        authGranted = true
        f.googleAuthorized(); runAll()
        assertTrue(f.screen is Screen.Done)
        f.acknowledge()

        // autres erreurs Drive
        assertEquals(Kind.DRIVE_QUOTA, DiscCopyFlow.problemOf(DriveException(DriveException.Kind.QUOTA, 403, "userRateLimitExceeded", "x")).kind)
        assertTrue(DiscCopyFlow.problemOf(DriveException(DriveException.Kind.QUOTA, 403, "userRateLimitExceeded", "x")).resumable)
        assertEquals(Kind.NO_SPACE, DiscCopyFlow.problemOf(DriveException(DriveException.Kind.NO_SPACE, 403, "storageQuotaExceeded", "x")).kind)
        assertEquals(Kind.FOLDER_NOT_FOUND, DiscCopyFlow.problemOf(DriveException(DriveException.Kind.NOT_FOUND, 404, "notFound", "x")).kind)
    }

    // --- FEAT-060 : CD audio --------------------------------------------------------------------------------------------

    @Test fun `FEAT-060 - CD audio vers Drive sans choix de destination, piste en cours, fin propre aux CD`() {
        val screens = ArrayList<Screen>()
        val job = object : DiscCopyFlow.Job {
            var n = 0
            override fun plan(): CloudCopy.Plan = CloudCopy.Plan.Fresh("X")
            override fun track() = n to 2
            override fun run(plan: CloudCopy.Plan, progress: CloudCopy.Progress, cancelled: () -> Boolean): CloudCopy.Outcome {
                n = 1; progress.update(10, 20, 0)
                n = 2; progress.update(20, 20, 3)
                return object : CloudCopy.Outcome {
                    override val key = "id"
                    override val resumed = false
                    override val unreadableSectors = 3L
                    override val audioCd = true
                    override val dataSkipped = true
                }
            }
            override fun discard() {}
            override fun close() {}
        }
        var asked: String? = null
        val flow = DiscCopyFlow(object : DiscCopyFlow.Backend {
            override fun destinations() = listOf(CloudLibrary.SourceKind.S3, CloudLibrary.SourceKind.DRIVE)
            override fun destinations(drive: String) = listOf(CloudLibrary.SourceKind.DRIVE).also { asked = drive }
            override fun prepare(drive: String, destination: CloudLibrary.SourceKind): DiscCopyFlow.Job =
                job.also { assertEquals(CloudLibrary.SourceKind.DRIVE, destination) }
        }, background = { it() }, post = { it() }, clock = { 0L })
        flow.listener = { screens += it }
        flow.start("usb", "Mon CD")
        assertEquals("usb", asked)
        assertTrue(screens.none { it is Screen.ChooseDestination })
        assertEquals(listOf(null, 1 to 2, 2 to 2), screens.filterIsInstance<Screen.Copying>().map { it.track })
        assertEquals(Screen.Done("Mon CD", "id", 3, false, audioCd = true, dataSkipped = true), flow.screen)
        assertEquals("id", flow.acknowledge())
        assertEquals(Screen.Closed, flow.screen)
    }
}
