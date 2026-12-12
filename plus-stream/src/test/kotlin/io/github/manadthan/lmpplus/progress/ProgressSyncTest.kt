package io.github.manadthan.lmpplus.progress

import io.github.manadthan.lmpplus.progress.ProgressSync.Status
import io.github.manadthan.lmpplus.stream.CloudOpener
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveConfig
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.DvdIndexer
import io.github.manadthan.lmpplus.stream.FakeDrive
import io.github.manadthan.lmpplus.stream.FakeS3
import io.github.manadthan.lmpplus.stream.FileByteSource
import io.github.manadthan.lmpplus.stream.S3Client
import io.github.manadthan.lmpplus.stream.SyntheticDvd
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * FEAT-020a A1 (clé d'un disque), A3 (aller-retour entre deux appareils, union après hors-ligne) et A4 (erreurs) sur
 * le faux S3 et le faux Google Drive.
 */
class ProgressSyncTest {
    private val s3 = FakeS3()
    private val drive = FakeDrive(pageSize = 50)
    private val token = drive.Token()
    private val root: File = Files.createTempDirectory("feat020a").toFile()

    @After fun tearDown() { s3.close(); drive.close(); root.deleteRecursively() }

    private val key = S3ProgressRemote.keyFor("iso")
    private fun s3Client(secret: String? = null) =
        S3Client(if (secret == null) s3.config("iso") else s3.config("iso", secret = secret), clock = { FakeS3.NOW })
    private fun s3Remote(writer: S3Client? = s3Client()) = S3ProgressRemote(s3Client(), writer, key)
    private fun driveClient() = DriveClient(DriveConfig("Films/DVD"), token, drive.api, timeoutMs = 5_000)
    private fun driveRemote(write: Boolean = true) = DriveProgressRemote(driveClient(), if (write) driveClient() else null)

    private fun stored(): ByteArray = s3.objects.getValue(key).let { it.read(0, it.size.toInt()) }

    private val v18 = ProgressKeys.dvd("8a4f0c1e2b3d4c5e6f708192a3b4c5d6")
    private val v42 = ProgressKeys.dvd("0123456789abcdef0123456789abcdef")
    private fun resume(t: Long) = ResumeData(3, t, 1_500_000, "MENUS")

    /** Un appareil : ses préférences (valeurs non datées) et son dernier état synchronisé. */
    private inner class Device(val id: String, val remote: () -> ProgressRemote, val canWrite: Boolean = true) {
        var prefs: Map<String, DiscValues> = emptyMap()
        var baseline = ProgressDoc.EMPTY
        var clock = 0L
        fun sync(): ProgressSync.Outcome {
            clock += 60_000
            val local = ProgressMerge.stamp(baseline, prefs, clock, id, id.uppercase())
            val out = ProgressSync(remote(), canWrite).sync(local)
            out.merged?.let { baseline = it; prefs = ProgressMerge.values(it) }
            return out
        }
    }

    private fun roundTrip(remote: () -> ProgressRemote) {
        val rp6 = Device("rp6", remote).apply { clock = 0 }
        val tab = Device("tab", remote).apply { clock = 30_000 }
        // S1 : RP6 arrête le Vol. 18 à l'ép. 104, 12:34
        rp6.prefs = mapOf(v18 to DiscValues(mapOf("" to resume(754_000)), BookmarkData(104, 3, 754_000), setOf(103)))
        assertEquals(Status.SENT, rp6.sync().status)
        // la tablette (vide, ou réinstallée : S5) reçoit tout
        assertEquals(Status.SENT, tab.sync().status)                 // première synchro : son nom d'appareil s'ajoute
        assertEquals(rp6.prefs, tab.prefs)
        assertEquals(Status.UP_TO_DATE, tab.sync().status)           // plus rien à envoyer

        // S2 : hors-ligne, chacun avance un disque différent, puis synchronise
        rp6.prefs = rp6.prefs + (v18 to rp6.prefs.getValue(v18).copy(watched = setOf(103, 104)))
        tab.prefs = tab.prefs + (v42 to DiscValues(mapOf("" to resume(60_000)), BookmarkData(160, 2, 60_000), setOf(159)))
        tab.sync(); rp6.sync(); tab.sync()
        assertEquals(rp6.prefs, tab.prefs)
        assertEquals(setOf(103, 104), tab.prefs.getValue(v18).watched)
        assertEquals(setOf(159), rp6.prefs.getValue(v42).watched)

        // S3 : même disque des deux côtés → le plus récent gagne
        rp6.prefs = rp6.prefs + (v18 to rp6.prefs.getValue(v18).copy(resume = mapOf("" to resume(800_000))))
        rp6.sync()
        tab.prefs = tab.prefs + (v18 to tab.prefs.getValue(v18).copy(resume = mapOf("" to resume(900_000))))
        tab.clock = rp6.clock + 60_000
        tab.sync(); rp6.sync()
        assertEquals(resume(900_000), rp6.prefs.getValue(v18).resume[""])
    }

    @Test fun `A3 S3 - aller-retour RP6 → cloud → tablette, union après hors-ligne, conflit`() {
        roundTrip { s3Remote() }
        assertTrue(s3.objects.containsKey("iso/.lmpplus/progress.json"))
    }

    @Test fun `A3 Drive - aller-retour dans le dossier de la bibliothèque, un seul fichier remplacé`() {
        val films = drive.folder("Films"); val dvd = drive.folder("DVD", films)
        roundTrip { driveRemote() }
        val files = drive.nodes.values.filter { it.name == DriveProgressRemote.NAME }
        assertEquals(1, files.size)
        assertEquals(dvd, files.single().parent)
    }

    @Test fun `A4 S3 - clé en lecture seule, reçu sans envoyer, cloud intact`() {
        val other = Device("tab", { s3Remote() })
        other.prefs = mapOf(v42 to DiscValues(watched = setOf(159)))
        other.sync()
        val before = stored()
        val ro = Device("rp6", { s3Remote(writer = s3Client(secret = "mauvaise-cle")) })   // 403 à l'écriture
        ro.prefs = mapOf(v18 to DiscValues(watched = setOf(103)))
        val out = ro.sync()
        assertEquals(Status.RECEIVED_ONLY, out.status)
        assertEquals(setOf(v18, v42), ro.prefs.keys)                                       // reçu (et local gardé)
        assertArrayEquals(before, stored())
        assertEquals(Status.RECEIVED_ONLY, Device("pc", { s3Remote(writer = null) }).apply {
            prefs = mapOf(v18 to DiscValues(watched = setOf(1)))
        }.sync().status)
        assertEquals(Status.RECEIVED_ONLY, Device("pc2", { s3Remote() }, canWrite = false).apply {
            prefs = mapOf(v18 to DiscValues(watched = setOf(2)))
        }.sync().status)
    }

    @Test fun `A4 S3 - fichier corrompu ou d'une version future, rien reçu, rien écrit`() {
        for (bad in listOf("{pas du json".toByteArray(), """{"version":2,"discs":{}}""".toByteArray())) {
            s3.put(key, bad)
            val d = Device("rp6", { s3Remote() }).apply { prefs = mapOf(v18 to DiscValues(watched = setOf(103))) }
            val out = d.sync()
            assertEquals(Status.BAD_FILE, out.status)
            assertNull(out.merged)
            assertEquals(setOf(103), d.prefs.getValue(v18).watched)                           // local intact
            assertArrayEquals(bad, stored())           // pas écrasé
        }
    }

    @Test fun `A4 S3 - lecture refusée ou coupure à l'écriture`() {
        val d = Device("rp6", { S3ProgressRemote(s3Client(secret = "x"), s3Client(), key) })
        d.prefs = mapOf(v18 to DiscValues(watched = setOf(103)))
        assertEquals(Status.READ_FAILED, d.sync().status)
        assertEquals(ProgressDoc.EMPTY, d.baseline)
        assertFalse(s3.objects.containsKey(key))

        s3.cutPutSuffix = "progress.json"
        val e = Device("rp6", { s3Remote() }).apply { prefs = mapOf(v18 to DiscValues(watched = setOf(103))) }
        val out = e.sync()
        assertEquals(Status.SEND_FAILED, out.status)
        assertFalse(s3.objects.containsKey(key))
        s3.cutPutSuffix = null
        assertEquals(Status.SENT, e.sync().status)                                           // envoyé à la synchro suivante (S4)
        assertEquals(setOf(103), ProgressMerge.values(ProgressCodec.decode(stored())).getValue(v18).watched)
    }

    @Test fun `A4 Drive - accès retiré, lecture seule, coupure à l'envoi`() {
        drive.folder("Films").let { drive.folder("DVD", it) }
        val d = Device("tab", { driveRemote() }).apply { prefs = mapOf(v18 to DiscValues(watched = setOf(103))) }
        assertEquals(Status.SENT, d.sync().status)

        token.revoked = true; drive.expireTokens()
        val revoked = Device("tab2", { driveRemote() }).apply { prefs = mapOf(v42 to DiscValues(watched = setOf(1))) }
        assertEquals(Status.READ_FAILED, revoked.sync().status)
        assertEquals(mapOf(v42 to DiscValues(watched = setOf(1))), revoked.prefs)
        token.revoked = false

        val ro = Device("pc", { driveRemote(write = false) }).apply { prefs = mapOf(v42 to DiscValues(watched = setOf(1))) }
        assertEquals(Status.RECEIVED_ONLY, ro.sync().status)
        assertEquals(setOf(v18, v42), ro.prefs.keys)
        assertTrue(DriveProgressRemote(driveClient(), null).isWriteDenied(
            DriveException(DriveException.Kind.AUTH, 403, "insufficientPermissions", "HTTP 403")))

        drive.cutUploadSuffix = ".json"
        val cut = Device("pc2", { driveRemote() }).apply { prefs = mapOf(v42 to DiscValues(watched = setOf(2))) }
        assertEquals(Status.SEND_FAILED, cut.sync().status)
        val stored = drive.nodes.values.single { it.name == DriveProgressRemote.NAME }.bytes!!
        assertFalse(ProgressMerge.values(ProgressCodec.decode(stored)).containsKey(v42))
    }

    @Test fun `A1 même clé pour l'ISO en fichier local, servi par le faux S3 et recopié hors-ligne`() {
        val dvd = SyntheticDvd()
        val local = File(root, "T.iso").apply { writeBytes(dvd.image) }
        val fromFile = FileByteSource(local).use { DvdIndexer.index(it) }.discId
        s3.put("iso/T.iso", dvd.image, "\"e1\"")
        val client = s3Client()
        val cloud = CloudOpener(client, File(root, "cache"), 64L * 1024 * 1024, null).open(client.listIsos().first { it.name == "T.iso" })
        val fromCloud = cloud.discId
        cloud.close()
        val offline = File(root, "offline/T.iso").apply { parentFile.mkdirs() }
        local.copyTo(offline)
        val fromOffline = FileByteSource(offline).use { DvdIndexer.index(it) }.discId
        assertNotNull(fromFile)
        assertEquals(ProgressKeys.dvd(fromFile), ProgressKeys.dvd(fromCloud!!))
        assertEquals(ProgressKeys.dvd(fromFile), ProgressKeys.dvd(fromOffline))
        assertTrue(ProgressKeys.isSynced(ProgressKeys.dvd(fromFile)))
    }

    @Test fun `A1 ISO de référence (médias) - clé identique en local et à travers le faux S3`() {
        val file = System.getProperty("plus.stream.iso")?.let(::File)
        assumeTrue("pas d'ISO (-Pplus.stream.iso)", file?.isFile == true)
        val fromFile = FileByteSource(file!!).use { DvdIndexer.index(it) }.discId
        s3.putFile("iso/REF.iso", file, "\"ref\"")
        val client = s3Client()
        val p = CloudOpener(client, File(root, "cache"), 64L * 1024 * 1024, null).open(client.listIsos().first { it.name == "REF.iso" })
        val fromCloud = p.discId
        p.close()
        println("FEAT-020a A1: clé du Vol. 18 = ${ProgressKeys.dvd(fromFile)}")
        assertEquals(ProgressKeys.dvd(fromFile), ProgressKeys.dvd(fromCloud!!))
        assertTrue(ProgressKeys.isSynced(ProgressKeys.dvd(fromFile)))
    }
}

/** FEAT-020b — synchro complète avec deux sources (Drive lu seulement, S3 principal), Q4. */
class ProgressSyncRunTest {
    private val s3 = FakeS3()
    private val drive = FakeDrive(pageSize = 50)
    private val token = drive.Token()
    @After fun tearDown() { s3.close(); drive.close() }

    private val key = S3ProgressRemote.keyFor("iso")
    private fun s3Client() = S3Client(s3.config("iso"), clock = { FakeS3.NOW })
    private fun driveClient() = DriveClient(DriveConfig(""), token, drive.api, timeoutMs = 5_000)
    private val v18 = ProgressKeys.dvd("27c4b8bc89ac810d18442e8742b3ea7f")
    private val v42 = ProgressKeys.dvd("0f584fa2fa6f21f47a575cbcaf486a69")

    @Test fun `deux sources - le Drive (lecture seule) nourrit le S3 (principal)`() {
        // Le Drive contient la progression de la tablette (Vol. 42) ; le S3 est vide.
        val tabDoc = ProgressDoc(discs = mapOf(v42 to DiscProgress(watched = mapOf("159" to WatchMark(true, 5, "tab")))))
        drive.file(DriveProgressRemote.NAME, ProgressCodec.encode(tabDoc))
        val sources = listOf(
            ProgressSyncRun.Source(DriveProgressRemote(driveClient(), null), canWrite = false, label = "Drive"),
            ProgressSyncRun.Source(S3ProgressRemote(s3Client(), s3Client(), key), canWrite = true, label = "S3"),
        )
        val r = ProgressSyncRun.run(ProgressDoc.EMPTY, mapOf(v18 to DiscValues(watched = setOf(103))), sources, 1_000, "rp6", "RP6")
        assertEquals(ProgressSync.Status.SENT, r.status)
        val values = ProgressMerge.values(r.merged!!)
        assertEquals(setOf(v18, v42), values.keys)
        val inS3 = ProgressCodec.decode(s3.objects.getValue(key).let { it.read(0, it.size.toInt()) })
        assertEquals(values, ProgressMerge.values(inS3))
        assertEquals(mapOf("rp6" to "RP6"), inS3.devices)
    }

    @Test fun `rien reçu - la base et la progression locale restent`() {
        s3.force = 500 to "InternalError"
        val r = ProgressSyncRun.run(ProgressDoc.EMPTY, mapOf(v18 to DiscValues(watched = setOf(1))),
            listOf(ProgressSyncRun.Source(S3ProgressRemote(s3Client(), s3Client(), key), true, "S3")), 1, "rp6", "RP6")
        assertEquals(ProgressSync.Status.READ_FAILED, r.status)
        assertNull(r.merged)
    }

    @Test fun `jeton d'écriture Drive jamais accordé - reçu sans envoyer`() {
        assertTrue(DriveProgressRemote(driveClient(), null).isWriteDenied(
            DriveException(DriveException.Kind.AUTH, null, "resolution", "connexion Google à refaire")))
    }
}
