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
 * FEAT-007b — copie d'un disque vers une source S3 (faux S3 qui vérifie signatures et `Content-MD5`) : envoi
 * multipart, reprise après coupure, annulation, disque déjà copié. Image synthétique, aucune donnée réelle.
 */
class CloudCopyTest {
    private val s3 = FakeS3(clock = System::currentTimeMillis)
    private val stateDir: File = Files.createTempDirectory("copystate").toFile()
    private val dvd = SyntheticDvd()
    private val part = CloudCopy.MIN_PART_SIZE                 // 5 Mio : l'image (2,4 Mo) doit tenir en plusieurs parties
    private val bigDvd = BigDvd(dvd.image, copies = 7)          // ≈ 16,8 Mo → 4 parties

    @After fun close() { s3.close(); stateDir.deleteRecursively() }

    /** L'image synthétique suivie de secteurs vides : un « disque » de plusieurs parties. */
    private class BigDvd(head: ByteArray, copies: Int) {
        val image: ByteArray = ByteArray(head.size * copies).also { head.copyInto(it) }
        fun source() = object : ByteSource {
            override val size = image.size.toLong()
            override fun read(position: Long, length: Int) =
                image.copyOfRange(position.toInt(), minOf(size, position + length).toInt())
        }
    }

    private fun copy() = CloudCopy(S3Client(s3.config("Films")), stateDir, partSize = part)
    private fun index(src: ByteSource) = DvdIndexer.index(DecryptingSource(src, TitleKeys(emptyMap())))
    private val noKeys = TitleKeys(emptyMap())

    @Test fun `S1 - ISO et index envoyes, contenu identique, rien en cours ensuite`() {
        val c = copy()
        val idx = index(bigDvd.source())
        val plan = c.plan(idx)
        assertEquals(CloudCopy.Plan.Fresh("Films/TEST_DVD_01.iso"), plan)
        val sent = mutableListOf<Long>()
        val r = c.run(bigDvd.source(), noKeys, idx, plan, progress = { b, _, _ -> sent += b })
        assertEquals(4, r.parts)
        assertFalse(r.resumed)
        assertArrayEquals(bigDvd.image, s3.objects.getValue("Films/TEST_DVD_01.iso").read(0, bigDvd.image.size))
        val idxObj = s3.objects.getValue("Films/TEST_DVD_01.idx")
        assertEquals(idx, DvdIndex.fromJson(String(idxObj.read(0, idxObj.size.toInt()))))
        assertEquals(bigDvd.image.size.toLong(), sent.last())
        assertTrue(s3.uploads.isEmpty())
        assertTrue(stateDir.listFiles().isNullOrEmpty())
        // la bibliothèque le voit, avec son index voisin
        val iso = S3Client(s3.config("Films")).listIsos().single()
        assertEquals("TEST_DVD_01.iso", iso.name)
        assertEquals("Films/TEST_DVD_01.idx", iso.index?.key)
    }

    @Test fun `S3 - coupure a 30 et 70 pourcent, reprise sans renvoyer les parties recues`() {
        val idx = index(bigDvd.source())
        for (cutAt in listOf(2, 3)) {                       // parties 2 (≈ 30 %) puis 3 (≈ 70 %)
            s3.cutPart = { it == cutAt }
            val c = copy()
            try {
                c.run(bigDvd.source(), noKeys, idx, c.plan(idx)); fail("coupure non vue")
            } catch (e: IOException) { /* réseau perdu : état gardé */ }
            s3.cutPart = { false }
            val plan = copy().plan(idx)
            assertTrue("$plan", plan is CloudCopy.Plan.Resume)
            assertEquals((cutAt - 1).toLong() * part, (plan as CloudCopy.Plan.Resume).doneBytes)
            if (cutAt == 2) continue                        // 2e coupure pendant la reprise
            val before = s3.partPuts.get()
            val r = copy().run(bigDvd.source(), noKeys, idx, plan)
            assertTrue(r.resumed)
            assertEquals(2, s3.partPuts.get() - before)     // parties 3 et 4 seulement
            assertNull(r.report.sha256)
        }
        assertArrayEquals(bigDvd.image, s3.objects.getValue("Films/TEST_DVD_01.iso").read(0, bigDvd.image.size))
        assertTrue(s3.uploads.isEmpty())
    }

    @Test fun `reponse a l'assemblage perdue - objet complet reconnu, index pose`() {
        val idx = index(bigDvd.source())
        s3.cutComplete = true
        val c = copy()
        val r = c.run(bigDvd.source(), noKeys, idx, c.plan(idx))
        assertArrayEquals(bigDvd.image, s3.objects.getValue(r.key).read(0, bigDvd.image.size))
        assertTrue(s3.objects.containsKey("Films/TEST_DVD_01.idx"))
        assertTrue(stateDir.listFiles().isNullOrEmpty())
    }

    @Test fun `objet assemble mais index non pose - a la relance, index pose et disque copie`() {
        val idx = index(bigDvd.source())
        s3.cutPutSuffix = ".idx"
        val c = copy()
        try { c.run(bigDvd.source(), noKeys, idx, c.plan(idx)); fail("coupure non vue") } catch (e: IOException) { }
        assertFalse(s3.objects.containsKey("Films/TEST_DVD_01.idx"))
        s3.cutPutSuffix = null
        assertEquals(CloudCopy.Plan.AlreadyCopied("Films/TEST_DVD_01.iso"), copy().plan(idx))
        assertEquals(idx, DvdIndex.fromJson(String(s3.objects.getValue("Films/TEST_DVD_01.idx").let { it.read(0, it.size.toInt()) })))
        assertTrue(stateDir.listFiles().isNullOrEmpty())
    }

    @Test fun `faux S3 - signature verifiee a la date de la requete, pas a l'heure du serveur`() {
        // le client signe 1,5 s « avant » le serveur : la vérification tombe sur une autre seconde (cas de la CI)
        val late = FakeS3(clock = { System.currentTimeMillis() + 1_500 })
        try {
            val c = S3Client(late.config("Films"))
            c.put("Films/a.idx", "x".toByteArray(), "application/json")
            assertEquals(1L, c.head("Films/a.idx")?.size)
        } finally { late.close() }
    }

    @Test fun `S5 - annulation - envoi abandonne, rien de visible, pas de reprise`() {
        val idx = index(bigDvd.source())
        val c = copy()
        var n = 0
        try {
            c.run(bigDvd.source(), noKeys, idx, c.plan(idx), cancelled = { ++n > 8 }); fail("non annulé")   // 8 blocs de 1 Mio : après la 1re partie
        } catch (e: CopyCancelledException) { }
        assertEquals(1, s3.aborted.get())
        assertTrue(s3.uploads.isEmpty())
        assertTrue(S3Client(s3.config("Films")).listIsos().isEmpty())
        assertTrue(copy().plan(idx) is CloudCopy.Plan.Fresh)
    }

    @Test fun `S4 - meme disque deja copie, autre disque de meme etiquette a cote`() {
        val idx = index(bigDvd.source())
        copy().run(bigDvd.source(), noKeys, idx, copy().plan(idx))
        assertEquals(CloudCopy.Plan.AlreadyCopied("Films/TEST_DVD_01.iso"), copy().plan(idx))
        val other = SyntheticDvd(serial = "2026020212000000")
        val otherIdx = index(other.source()).copy(discId = "ffffffff" + "0".repeat(24))
        val plan = copy().plan(otherIdx)
        assertEquals(CloudCopy.Plan.Fresh("Films/TEST_DVD_01_ffffffff.iso"), plan)
    }

    @Test fun `S5 - pas de droit d'ecriture - erreur de cle, rien d'ecrit`() {
        val idx = index(bigDvd.source())
        val c = CloudCopy(S3Client(s3.config("Films", secret = "mauvaise")), stateDir, partSize = part)
        try {
            c.plan(idx); fail("pas d'erreur")
        } catch (e: S3Exception) {
            assertEquals(S3Exception.Kind.CREDENTIALS, e.kind)
        }
        assertTrue(s3.objects.isEmpty())
    }

    @Test fun `Content-MD5 - contenu altere refuse par le serveur`() {
        val client = S3Client(s3.config())
        val id = client.createMultipart("x.iso")
        assertEquals(64, SigV4.hex(SigV4.sha256(ByteArray(1))).length)
        val etag = client.uploadPart("x.iso", id, 1, ByteArray(10) { it.toByte() })
        assertEquals(32, etag.length)
        assertEquals(listOf(S3Client.Part(1, etag, 10)), client.listParts("x.iso", id))
        client.abortMultipart("x.iso", id)
        assertNull(client.listParts("x.iso", id))
    }

    @Test fun `Base64 compatible Android 6`() {
        for (n in 0..7) {
            val b = ByteArray(n) { (it * 37 + 200).toByte() }
            assertEquals(java.util.Base64.getEncoder().encodeToString(b), Base64Compat.encode(b))
        }
    }

    @Test fun `parties contigues et noms surs`() {
        val p = { n: Int -> S3Client.Part(n, "e$n", 5) }
        assertEquals(listOf(p(1), p(2)), CloudCopy.contiguous(listOf(p(2), p(1), p(4))))
        assertEquals(emptyList<S3Client.Part>(), CloudCopy.contiguous(listOf(p(2))))
        assertEquals("DBZ_VOL_18", CloudCopy.safeName("DBZ_VOL_18"))
        assertEquals("Mon_DVD", CloudCopy.safeName(" Mon/DVD "))
        assertEquals("DVD", CloudCopy.safeName("../"))
        assertEquals("a/b.idx", CloudCopy.indexKey("a/b.iso"))
    }

    @Test fun `sous-dossier de copie - ISO et index poses sous le sous-dossier`() {
        val c = CloudCopy(S3Client(s3.config("Films")), stateDir, partSize = part, subfolder = "/iso/")
        val idx = index(dvd.source())
        val plan = c.plan(idx)
        assertEquals(CloudCopy.Plan.Fresh("Films/iso/TEST_DVD_01.iso"), plan)
        c.run(dvd.source(), noKeys, idx, plan)
        assertTrue(s3.objects.containsKey("Films/iso/TEST_DVD_01.iso"))
        assertTrue(s3.objects.containsKey("Films/iso/TEST_DVD_01.idx"))
        assertEquals(CloudCopy.Plan.AlreadyCopied("Films/iso/TEST_DVD_01.iso"), c.plan(idx))
    }

    // --- FEAT-063 : nouvel essai automatique ---------------------------------------------------------------------------

    private fun patient(onWait: (Long) -> Unit): CloudCopy {
        var now = 0L
        return CloudCopy(S3Client(s3.config("Films")), stateDir, partSize = part,
                         retry = NetworkRetry(sleep = { now += it; onWait(now) }, clock = { now }))
    }

    @Test fun `FEAT-063 - coupures d'une partie, de l'assemblage et de l'index, copie finie sans intervention`() {
        val idx = index(bigDvd.source())
        s3.cutPart = { it == 2 }
        s3.cutComplete = true
        s3.cutPutSuffix = ".idx"
        var waits = 0
        val c = patient { t -> waits++; if (t > 20_000) s3.cutPart = { false }; if (t > 40_000) s3.cutPutSuffix = null }
        val r = c.run(bigDvd.source(), noKeys, idx, c.plan(idx))
        assertEquals(4, r.parts)
        assertFalse(r.resumed)
        assertArrayEquals(bigDvd.image, s3.objects.getValue(r.key).read(0, bigDvd.image.size))
        assertTrue(s3.objects.containsKey("Films/TEST_DVD_01.idx"))
        assertTrue(waits > 0 && s3.uploads.isEmpty() && stateDir.listFiles().isNullOrEmpty())
    }

    @Test fun `FEAT-063 - annulation pendant l'attente, envoi abandonne`() {
        val idx = index(bigDvd.source())
        s3.cutPart = { it == 2 }
        var stop = false
        val c = patient { stop = true }
        try { c.run(bigDvd.source(), noKeys, idx, c.plan(idx), cancelled = { stop }); fail("non annulé") } catch (_: CopyCancelledException) { }
        assertTrue(s3.uploads.isEmpty())
        assertTrue(copy().plan(idx) is CloudCopy.Plan.Fresh)
    }

    @Test fun `FEAT-063 - ISO complet, annulation pendant l'attente de l'index, disque copie a la relance`() {
        val idx = index(bigDvd.source())
        s3.cutPutSuffix = ".idx"
        var stop = false
        val c = patient { stop = true }
        try { c.run(bigDvd.source(), noKeys, idx, c.plan(idx), cancelled = { stop }); fail("non arrêtée") } catch (_: CopyPausedException) { }
        s3.cutPutSuffix = null
        assertEquals(CloudCopy.Plan.AlreadyCopied("Films/TEST_DVD_01.iso"), copy().plan(idx))
        assertTrue(s3.objects.containsKey("Films/TEST_DVD_01.idx"))
    }
}
