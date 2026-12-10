package io.github.manadthan.lmpplus.stream

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Copie d'un disque vers Google Drive (faux Drive API v3) : envoi reprenable par blocs, reprise après coupure
 * (y compris non alignée sur un secteur), jeton expiré en cours d'envoi, réponse perdue, annulation, déjà copié /
 * recopie sans doublon, erreurs typées et absence de secret dans les URL/messages.
 */
class DriveCopyTest {
    private val drive = FakeDrive(pageSize = 2)
    private val token = drive.Token()
    private val stateDir: File = Files.createTempDirectory("drivecopystate").toFile()
    private val dvd = SyntheticDvd()
    private val chunk = DriveCopy.MIN_CHUNK_SIZE * 2          // 512 Kio : l'image (~2,4 Mo) tient en 5 blocs

    @After fun close() { drive.close(); stateDir.deleteRecursively() }

    private fun client(folder: String = "Films") = DriveClient(DriveConfig(folder), token, drive.api, timeoutMs = 5_000)
    private fun copy(folder: String = "Films") = DriveCopy(client(folder), stateDir, chunkSize = chunk)
    private fun index(src: ByteSource) = DvdIndexer.index(DecryptingSource(src, TitleKeys(emptyMap())))
    private val noKeys = TitleKeys(emptyMap())

    @Test fun `S1 - ISO et index envoyes sur Google Drive, contenu identique, lisibles par la bibliotheque`() {
        val films = drive.folder("Films")
        val idx = index(dvd.source())
        val c = copy()
        val plan = c.plan(idx)
        assertEquals(CloudCopy.Plan.Fresh("TEST_DVD_01.iso"), plan)
        val sent = mutableListOf<Long>()
        val r = c.run(dvd.source(), noKeys, idx, plan, progress = { b, _, _ -> sent += b })
        assertTrue(r.parts >= 4)
        assertFalse(r.resumed)
        val isoNode = drive.nodes.getValue(r.key)
        assertEquals(films, isoNode.parent)
        assertEquals("TEST_DVD_01.iso", isoNode.name)
        assertArrayEquals(dvd.image, isoNode.bytes)
        assertEquals(dvd.image.size.toLong(), sent.last())
        assertTrue(stateDir.listFiles().isNullOrEmpty())

        // la bibliothèque le voit avec son index voisin et l'ouvre par le moteur commun
        val iso = client().listIsos().single()
        assertEquals(r.key, iso.key)
        assertEquals("TEST_DVD_01.iso", iso.name)
        assertEquals(idx, DvdIndex.fromJson(String(client().get(iso.index!!.key, S3Client.MAX_INDEX_BYTES))))
    }

    @Test fun `S3 - coupures a 30 et 70 pourcent et jeton expire, reprise sans renvoyer les blocs recus`() {
        drive.folder("Films")
        val idx = index(dvd.source())
        // 1re coupure au bloc 2, 2e coupure au bloc 4 (après 2 blocs déjà envoyés)
        for (cutAt in listOf(2, 4)) {
            drive.cutChunk = { it == cutAt }
            val c = copy()
            try {
                c.run(dvd.source(), noKeys, idx, c.plan(idx)); fail("coupure non vue")
            } catch (e: IOException) { /* réseau perdu : état gardé */ }
            drive.cutChunk = { false }
            drive.expireTokens()                              // jeton renouvelé à la reprise
            val plan = copy().plan(idx)
            assertTrue("$plan", plan is CloudCopy.Plan.Resume)
            val expectedDone = (cutAt - 1).toLong() * chunk
            assertEquals(expectedDone, (plan as CloudCopy.Plan.Resume).doneBytes)
            if (cutAt == 2) {
                // reset compteur pour la 2e coupure : on compte depuis le début de la session
                drive.chunkPuts.set(1)
                continue
            }
            val before = drive.chunkPuts.get()
            val r = copy().run(dvd.source(), noKeys, idx, plan)
            assertTrue(r.resumed)
            assertTrue("seuls les blocs restants envoyés", drive.chunkPuts.get() - before <= 3)
            assertNull(r.report.sha256)
            assertArrayEquals(dvd.image, drive.nodes.getValue(r.key).bytes)
        }
        assertTrue(token.refreshes.get() >= 2)
        assertTrue(stateDir.listFiles().isNullOrEmpty())
    }

    @Test fun `S3 - reprise non alignee sur un secteur 2048 o`() {
        drive.folder("Films")
        val idx = index(dvd.source())
        drive.cutChunk = { it == 2 }
        try { copy().run(dvd.source(), noKeys, idx, copy().plan(idx)); fail() } catch (_: IOException) {}
        drive.cutChunk = { false }
        // simule un serveur ayant reçu un offset non multiple de 2048
        val sess = drive.sessions.values.single()
        sess.received -= 123
        val plan = copy().plan(idx) as CloudCopy.Plan.Resume
        assertEquals(sess.received.toLong(), plan.doneBytes)
        val r = copy().run(dvd.source(), noKeys, idx, plan)
        assertTrue(r.resumed)
        assertArrayEquals(dvd.image, drive.nodes.getValue(r.key).bytes)
    }

    @Test fun `reponse perdue sur le dernier bloc - fichier complet reconnu, index pose`() {
        drive.folder("Films")
        val idx = index(dvd.source())
        drive.cutFinalResponse = true
        val r = copy().run(dvd.source(), noKeys, idx, copy().plan(idx))
        assertArrayEquals(dvd.image, drive.nodes.getValue(r.key).bytes)
        assertTrue(client().listIsos().single().index != null)
        assertTrue(stateDir.listFiles().isNullOrEmpty())
    }

    @Test fun `ISO envoye mais index non pose - a la relance, index pose et disque deja copie`() {
        drive.folder("Films")
        val idx = index(dvd.source())
        drive.cutUploadSuffix = ".idx"
        try { copy().run(dvd.source(), noKeys, idx, copy().plan(idx)); fail("coupure non vue") } catch (_: IOException) {}
        assertNull(client().listIsos().single().index)
        drive.cutUploadSuffix = null
        assertEquals(CloudCopy.Plan.AlreadyCopied("TEST_DVD_01.iso"), copy().plan(idx))
        assertEquals(idx, DvdIndex.fromJson(String(client().get(client().listIsos().single().index!!.key, S3Client.MAX_INDEX_BYTES))))
        assertTrue(stateDir.listFiles().isNullOrEmpty())
    }

    @Test fun `S5 - annulation - session abandonnee, rien de visible, pas de reprise`() {
        drive.folder("Films")
        val idx = index(dvd.source())
        var n = 0
        try {
            copy().run(dvd.source(), noKeys, idx, copy().plan(idx), cancelled = { ++n > 1 }); fail("non annulé")
        } catch (_: CopyCancelledException) {}
        assertEquals(1, drive.aborted.get())
        assertTrue(drive.sessions.isEmpty())
        assertTrue(client().listIsos().isEmpty())
        assertTrue(copy().plan(idx) is CloudCopy.Plan.Fresh)
    }

    @Test fun `S4 - deja copie, recopie sans doublon, autre disque de meme etiquette a cote`() {
        drive.folder("Films")
        val idx = index(dvd.source())
        val first = copy().run(dvd.source(), noKeys, idx, copy().plan(idx))
        assertEquals(CloudCopy.Plan.AlreadyCopied("TEST_DVD_01.iso"), copy().plan(idx))

        // recopie par-dessus : même identifiant de fichier, pas de doublon dans le dossier
        val recopied = copy().run(dvd.source(), noKeys, idx, CloudCopy.Plan.AlreadyCopied("TEST_DVD_01.iso"))
        assertEquals(first.key, recopied.key)
        assertEquals(1, client().listIsos().size)

        // autre disque avec même étiquette : nom suffixé par discId
        val other = SyntheticDvd(serial = "2026020212000000")
        val otherIdx = index(other.source()).copy(discId = "ffffffff" + "0".repeat(24))
        assertEquals(CloudCopy.Plan.Fresh("TEST_DVD_01_ffffffff.iso"), copy().plan(otherIdx))
    }

    @Test fun `S5 - erreurs typees et A4 aucun jeton dans les URL ou messages`() {
        drive.folder("Films")
        val idx = index(dvd.source())
        val messages = mutableListOf<String>()

        drive.force = 403 to "storageQuotaExceeded"
        try { copy().plan(idx); fail() } catch (e: DriveException) { assertEquals(DriveException.Kind.NO_SPACE, e.kind); messages += e.toString() }

        drive.force = 403 to "userRateLimitExceeded"
        try { copy().plan(idx); fail() } catch (e: DriveException) { assertEquals(DriveException.Kind.QUOTA, e.kind); messages += e.toString() }

        drive.force = null
        token.revoked = true; drive.expireTokens()
        try { copy().plan(idx); fail() } catch (e: DriveException) { assertEquals(DriveException.Kind.AUTH, e.kind); messages += e.toString() }
        token.revoked = false

        try { copy("Absent").plan(idx); fail() } catch (e: DriveException) { assertEquals(DriveException.Kind.NOT_FOUND, e.kind); messages += e.toString() }

        (messages + drive.urls).forEach { m -> assertFalse(m, m.contains("ya29")); assertFalse(m, m.contains("SECRET")) }
    }

    @Test fun `sous-dossier de copie - ISO et index poses dans le sous-dossier Drive`() {
        val films = drive.folder("Films")
        val isoDir = drive.folder("iso", parent = films)
        val idx = index(dvd.source())
        val c = DriveCopy(client("Films"), stateDir, chunkSize = chunk, subfolder = "iso")
        val plan = c.plan(idx)
        assertEquals(CloudCopy.Plan.Fresh("TEST_DVD_01.iso"), plan)
        val r = c.run(dvd.source(), noKeys, idx, plan)
        assertEquals(isoDir, drive.nodes.getValue(r.key).parent)
        assertEquals(isoDir, drive.nodes.values.single { it.name == "TEST_DVD_01.idx" }.parent)
        assertEquals(CloudCopy.Plan.AlreadyCopied("TEST_DVD_01.iso"), c.plan(idx))
        // la bibliothèque (qui parcourt Films récursivement) trouve bien l'ISO dans iso/
        assertEquals(r.key, client("Films").listIsos().single().key)

        // sous-dossier inexistant → DriveException.Kind.NOT_FOUND
        val bad = DriveCopy(client("Films"), stateDir, chunkSize = chunk, subfolder = "inexistant")
        try { bad.plan(idx); fail() } catch (e: DriveException) { assertEquals(DriveException.Kind.NOT_FOUND, e.kind) }
    }
}
