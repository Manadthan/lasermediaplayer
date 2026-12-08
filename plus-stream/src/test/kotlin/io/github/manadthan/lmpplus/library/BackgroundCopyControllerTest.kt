package io.github.manadthan.lmpplus.library

import io.github.manadthan.lmpplus.stream.ByteSource
import io.github.manadthan.lmpplus.stream.CloudCopy
import io.github.manadthan.lmpplus.stream.CopyPausedException
import io.github.manadthan.lmpplus.stream.DecryptingSource
import io.github.manadthan.lmpplus.stream.DiscCopier
import io.github.manadthan.lmpplus.stream.DvdIndexer
import io.github.manadthan.lmpplus.stream.FakeS3
import io.github.manadthan.lmpplus.stream.PriorityByteSource
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.manadthan.lmpplus.stream.SyntheticDvd
import io.github.manadthan.lmpplus.stream.TitleKeys
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * FEAT-015 (A3) — machine à états [BackgroundCopyController], pause non destructive sur [CloudCopy] (reprise sans
 * renvoyer les parties terminées), isolation des erreurs côté lecture, dialogue de sortie S3 et auto-reprise dans
 * [DiscCopyFlow].
 */
class BackgroundCopyControllerTest {
    private val s3 = FakeS3(clock = System::currentTimeMillis)
    private val stateDir: File = Files.createTempDirectory("bgcopystate").toFile()
    private val dvd = SyntheticDvd()
    private val part = CloudCopy.MIN_PART_SIZE
    private val bigImage = ByteArray(dvd.image.size * 7).also { dvd.image.copyInto(it) } // ≈ 16,8 Mo → 4 parties

    @After fun close() { s3.close(); stateDir.deleteRecursively() }

    private fun bigSource() = object : ByteSource {
        override val size = bigImage.size.toLong()
        override fun read(position: Long, length: Int) =
            bigImage.copyOfRange(position.toInt(), minOf(size, position + length).toInt())
    }

    @Test fun `A3 - pause a 30 pourcent sur CloudCopy garde les parties et reprend sans les renvoyer`() {
        val raw = bigSource()
        val noKeys = TitleKeys(emptyMap())
        val idx = DvdIndexer.index(DecryptingSource(raw, noKeys))
        val c1 = CloudCopy(S3Client(s3.config("Films")), stateDir, partSize = part)
        val pauseFlag = AtomicBoolean(false)

        var pausedThrown = false
        try {
            c1.run(
                raw, noKeys, idx, c1.plan(idx),
                progress = { sent, _, _ -> if (sent >= part) pauseFlag.set(true) },
                paused = { pauseFlag.get() },
            )
        } catch (_: CopyPausedException) {
            pausedThrown = true
        }
        assertTrue("CopyPausedException attendue", pausedThrown)
        assertTrue("l'envoi multipart n'a pas été abandonné", s3.uploads.isNotEmpty())

        // Reprise : plan Resume avec ≥ 1 partie déjà reçue, sans renvoyer les parties confirmées
        val c2 = CloudCopy(S3Client(s3.config("Films")), stateDir, partSize = part)
        val plan = c2.plan(idx)
        assertTrue("reprise attendue : $plan", plan is CloudCopy.Plan.Resume)
        val alreadySent = (plan as CloudCopy.Plan.Resume).doneBytes
        assertTrue("au moins une partie déjà sur S3", alreadySent >= part)

        val putsBefore = s3.partPuts.get()
        val res = c2.run(raw, noKeys, idx, plan)
        assertTrue(res.resumed)
        val remainingParts = ((bigImage.size - alreadySent) + part - 1) / part
        assertEquals("seules les parties manquantes sont envoyées", remainingParts.toInt(), s3.partPuts.get() - putsBefore)
        assertArrayEquals(bigImage, s3.objects.getValue("Films/TEST_DVD_01.iso").read(0, bigImage.size))
    }

    @Test fun `S3 - dialogue de sortie Mettre en pause et Continuer la copie`() {
        val tasks = ArrayDeque<() -> Unit>()
        val backend = object : BackgroundCopyController.Backend {
            override fun prepare() = object : BackgroundCopyController.Job {
                override fun plan() = CloudCopy.Plan.Fresh("Films/DISC.iso")
                override fun run(
                    plan: CloudCopy.Plan,
                    progress: CloudCopy.Progress,
                    paused: () -> Boolean,
                ): CloudCopy.Result {
                    progress.update(40, 100, 0)
                    if (paused()) throw CopyPausedException(40)
                    throw CopyPausedException(40)
                }
            }
        }
        val ctrl = BackgroundCopyController(backend, background = { tasks.addLast(it) }, post = { it() })
        ctrl.start(automatic = true)
        assertEquals(BackgroundCopyController.State.Preparing, ctrl.ui.state)

        // Sortie demandée pendant que la copie est active → dialogue S3 affiché
        val exited = AtomicInteger()
        assertTrue(ctrl.requestExit { exited.incrementAndGet() })
        assertTrue(ctrl.ui.exitDialog)
        assertEquals(0, exited.get())

        // Retour → ferme le dialogue sans quitter
        ctrl.dismissExitDialog()
        assertFalse(ctrl.ui.exitDialog)
        assertEquals(0, exited.get())

        // Nouvelle demande → « Continuer la copie »
        assertTrue(ctrl.requestExit { exited.incrementAndGet() })
        ctrl.confirmExitContinue()
        assertFalse(ctrl.ui.exitDialog)
        assertTrue(ctrl.handoffToForeground)
        assertEquals(1, exited.get())
    }

    @Test fun `S4 - disque deja present dans le cloud ne relance aucune copie automatique`() {
        val runCalled = AtomicBoolean(false)
        val backend = object : BackgroundCopyController.Backend {
            override fun prepare() = object : BackgroundCopyController.Job {
                override fun plan() = CloudCopy.Plan.AlreadyCopied("Films/TEST_DVD_01.iso")
                override fun run(plan: CloudCopy.Plan, progress: CloudCopy.Progress, paused: () -> Boolean): CloudCopy.Result {
                    runCalled.set(true)
                    throw AssertionError("ne doit pas copier")
                }
            }
        }
        val ctrl = BackgroundCopyController(backend, background = { it() }, post = { it() })
        ctrl.start(automatic = true)
        assertFalse(runCalled.get())
        assertEquals(BackgroundCopyController.State.AlreadyCopied("Films/TEST_DVD_01.iso"), ctrl.ui.state)
        assertFalse("sortie immédiate sans dialogue", ctrl.requestExit {})
    }

    @Test fun `A3 - 3 erreurs copie simulees ne perturbent jamais la lecture haute priorite`() {
        val shared = PriorityByteSource(bigSource(), burstBytes = 64 * 1024, yieldMs = 0L)
        val high = shared.highPriority()
        val errors = listOf(
            SocketException("network down"),
            IOException("write failed"),
            SocketException("timeout"),
        )
        var playbackErrors = 0
        for (err in errors) {
            val backend = object : BackgroundCopyController.Backend {
                override fun prepare() = object : BackgroundCopyController.Job {
                    override fun plan() = CloudCopy.Plan.Fresh("Films/TEST_DVD_01.iso")
                    override fun run(plan: CloudCopy.Plan, progress: CloudCopy.Progress, paused: () -> Boolean): CloudCopy.Result {
                        // lit un morceau basse priorité puis échoue côté réseau
                        shared.lowPriority().read(0, 64 * 1024)
                        throw err
                    }
                }
            }
            val ctrl = BackgroundCopyController(backend, background = { it() }, post = { it() })
            ctrl.start(automatic = true)
            assertTrue("erreur confinée dans State.Failed", ctrl.ui.state is BackgroundCopyController.State.Failed)
            // la lecture haute priorité fonctionne toujours sans erreur
            val got = high.read(0, 4096)
            if (!got.contentEquals(bigImage.copyOfRange(0, 4096))) playbackErrors++
        }
        assertEquals("0 erreur lecture sur 3 passages d'erreur copie", 0, playbackErrors)
        shared.close()
    }

    @Test fun `DiscCopyFlow autoResume reprend directement sans ecran ResumeOffer ni ChooseDestination`() {
        val job = object : DiscCopyFlow.Job {
            override fun plan() = CloudCopy.Plan.Resume("Films/DISC.iso", 400, 1000)
            override fun run(plan: CloudCopy.Plan, progress: CloudCopy.Progress, cancelled: () -> Boolean): CloudCopy.Result {
                progress.update(1000, 1000, 0)
                return CloudCopy.Result(
                    plan.key,
                    DiscCopier.Report(DvdIndexer.index(DecryptingSource(bigSource(), TitleKeys(emptyMap()))), 0, 10, 0, emptyList(), null),
                    resumed = true,
                    parts = 1,
                )
            }
            override fun discard() {}
            override fun close() {}
        }
        val backend = object : DiscCopyFlow.Backend {
            override fun destinations() = listOf(CloudLibrary.SourceKind.S3, CloudLibrary.SourceKind.DRIVE)
            override fun prepare(drive: String, destination: CloudLibrary.SourceKind) = job
        }
        val screens = mutableListOf<DiscCopyFlow.Screen>()
        val flow = DiscCopyFlow(backend, background = { it() }, post = { it() })
        flow.listener = { screens += it }
        flow.start("/dev/usb", "DBZ Vol 18", preferredDestination = CloudLibrary.SourceKind.DRIVE, autoResume = true)

        assertTrue("aucun ChooseDestination", screens.none { it is DiscCopyFlow.Screen.ChooseDestination })
        assertTrue("aucun ResumeOffer", screens.none { it is DiscCopyFlow.Screen.ResumeOffer })
        assertTrue("terminé avec reprise", (flow.screen as? DiscCopyFlow.Screen.Done)?.resumed == true)
    }
}
