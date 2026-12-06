package io.github.manadthan.lmpplus.stream

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.nio.file.Files

/** FEAT-006a1 A3 (S3-S5, S7) — ouverture d'un ISO du faux S3 : index, cache, serveur local, fermeture. */
class CloudOpenerTest {
    private val s3 = FakeS3()
    private val root: File = Files.createTempDirectory("cloudopener").toFile()
    private val dvd = SyntheticDvd()

    @After fun tearDown() { s3.close(); root.deleteRecursively() }

    private fun client() = S3Client(s3.config("iso"), clock = { FakeS3.NOW })
    private fun opener(dir: File = root, css: File? = null) = CloudOpener(client(), dir, 64L * 1024 * 1024, css)
    private fun iso(name: String = "T.iso") = client().listIsos().first { it.name == name }

    private fun open(o: CloudOpener, iso: CloudIso): Pair<CloudPlayback, List<CloudOpener.Step>> {
        val steps = ArrayList<CloudOpener.Step>()
        return o.open(iso) { steps += it } to steps
    }

    private fun httpRange(url: String, a: Long, n: Int): ByteArray {
        val c = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        c.setRequestProperty("Range", "bytes=$a-${a + n - 1}")
        return c.inputStream.use { it.readBytes() }.also { c.disconnect() }
    }

    @Test fun `1re ouverture - index construit, URL lue par VLC, disque reconnu, 2e - index local`() {
        s3.put("iso/T.iso", dvd.image, "\"e1\"")
        val css = File(root, "dvdcss")
        val (p1, steps1) = open(opener(css = css), iso())
        val expected = DvdIndexer.index(dvd.source(), "e1")
        assertEquals(CloudOpener.IndexOrigin.BUILT, p1.indexOrigin)
        assertEquals(listOf(CloudOpener.Step.INDEXING, CloudOpener.Step.PREPARING), steps1)
        assertEquals(expected.discId, p1.discId)
        assertEquals("TEST_DVD_01", p1.label)
        assertFalse(p1.encrypted)
        assertEquals(listOf(":demux=dvdnav", ":prefetch-buffer-size=256"), p1.options)
        assertTrue(p1.url.startsWith("http://127.0.0.1:"))
        assertArrayEquals(dvd.image.copyOfRange(300 * 2048, 310 * 2048), httpRange(p1.url, 300L * 2048, 10 * 2048))
        assertTrue(File(css, expected.dvdcssDir).listFiles()!!.isNotEmpty())   // clés nulles préremplies (FEAT-004)
        p1.close()

        val (p2, steps2) = open(opener(), iso())
        assertEquals(CloudOpener.IndexOrigin.LOCAL, p2.indexOrigin)
        assertEquals(listOf(CloudOpener.Step.INDEX_LOCAL, CloudOpener.Step.PREPARING), steps2)  // pas d'indexation
        assertEquals(expected.discId, p2.discId)
        p2.close()
    }

    @Test fun `ISO remplacé - taille ou ETag différents - index et cache de l'ancien ignorés`() {
        s3.put("iso/T.iso", dvd.image, "\"e1\"")
        open(opener(), iso()).first.close()
        s3.put("iso/T.iso", dvd.image, "\"e2\"")                              // même taille, autre ETag
        val (p, _) = open(opener(), iso())
        assertEquals(CloudOpener.IndexOrigin.BUILT, p.indexOrigin)
        assertEquals("e2", p.index.sourceVersion)
        p.close()
        val other = SyntheticDvd(volumeLabel = "AUTRE_DVD").image.copyOf(dvd.image.size + 2048)  // autre taille
        s3.put("iso/T.iso", other, "\"e2\"")
        val (p3, _) = open(opener(), iso())
        assertEquals(CloudOpener.IndexOrigin.BUILT, p3.indexOrigin)
        assertEquals("AUTRE_DVD", p3.label)
        p3.close()
        assertEquals(1, File(root, "index").listFiles()!!.count { it.name.endsWith(".json") })
    }

    @Test fun `index posé à côté de l'ISO préféré à l'indexation, ignoré s'il ne correspond pas`() {
        s3.put("iso/T.iso", dvd.image, "\"e1\"")
        s3.put("iso/T.idx", DvdIndexer.index(dvd.source()).toJson().toByteArray())
        val (p, steps) = open(opener(), iso())
        assertEquals(CloudOpener.IndexOrigin.BUCKET, p.indexOrigin)
        assertEquals(listOf(CloudOpener.Step.INDEX_DOWNLOAD, CloudOpener.Step.PREPARING), steps)
        assertEquals("e1", p.index.sourceVersion)                              // l'ETag de l'objet est gardé (S4)
        p.close()
        val fresh = File(root, "autre")
        s3.put("iso/T.idx", DvdIndexer.index(SyntheticDvd(volumeLabel = "X").source()).copy(size = 1).toJson().toByteArray())
        val (p2, _) = open(opener(fresh), iso())
        assertEquals(CloudOpener.IndexOrigin.BUILT, p2.indexOrigin)
        p2.close()
    }

    @Test fun `fermeture - plus aucune requête vers la source ni réponse du serveur`() {
        s3.put("iso/T.iso", dvd.image, "\"e1\"")
        val (p, _) = open(opener(), iso())
        httpRange(p.url, 0, 2048)
        p.close()
        Thread.sleep(300)
        val before = s3.ranges.get()
        Thread.sleep(700)
        assertEquals(before, s3.ranges.get())
        assertTrue(runCatching { httpRange(p.url, 0, 2048) }.isFailure)
    }

    @Test fun `pas un DVD-Video - erreur typée, ISO chiffré - ouvert avec le drapeau`() {
        s3.put("iso/N.iso", ByteArray(4 * 1024 * 1024) { (it % 251).toByte() })
        assertTrue(runCatching { opener().open(iso("N.iso")) }.exceptionOrNull() is NotDvdVideoException)
        s3.put("iso/C.iso", SyntheticDvd(scrambled = true).image)
        val p = opener().open(iso("C.iso"))
        assertTrue(p.encrypted)
        p.close()
    }

    @Test fun `ISO de référence (médias) - ouvert à travers le faux S3, même identité que l'ISO local`() {
        val file = System.getProperty("plus.stream.iso")?.let(::File)
        assumeTrue("pas d'ISO (-Pplus.stream.iso)", file?.isFile == true)
        s3.putFile("iso/REF.iso", file!!, "\"ref\"")
        val local = FileByteSource(file).use { DvdIndexer.index(it) }
        val (p, steps) = open(opener(), iso("REF.iso"))
        assertEquals(listOf(CloudOpener.Step.INDEXING, CloudOpener.Step.PREPARING), steps)
        assertEquals(local.discId, p.discId)
        assertEquals(local.volumeId, p.label)
        val head = local.menuCritical().first()
        val bytes = httpRange(p.url, head.sector * 2048, 4096)
        val expected = FileByteSource(file).use { it.read(head.sector * 2048, 4096) }
        assertArrayEquals(expected, bytes)
        p.close()
        val (p2, _) = open(opener(), iso("REF.iso"))
        assertEquals(CloudOpener.IndexOrigin.LOCAL, p2.indexOrigin)
        p2.close()
    }
}
