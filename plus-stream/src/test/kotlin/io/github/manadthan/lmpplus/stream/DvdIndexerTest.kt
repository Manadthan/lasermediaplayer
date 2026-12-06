package io.github.manadthan.lmpplus.stream

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.InetSocketAddress
import java.security.MessageDigest

/** FEAT-004 — indexeur sur une image synthétique ([SyntheticDvd]). */
class DvdIndexerTest {
    @get:Rule val tmp = TemporaryFolder()

    private fun md5(vararg parts: ByteArray) = MessageDigest.getInstance("MD5").let { m ->
        parts.forEach(m::update); m.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    @Test fun `S1 indexe titres, chapitres, fichiers et identite`() {
        val dvd = SyntheticDvd()
        val idx = DvdIndexer.index(dvd.source(), sourceVersion = "etag-1")
        assertEquals(listOf(1, 2), idx.titles.map { it.number })
        assertEquals(SyntheticDvd.CHAPTERS, idx.titles.map { it.chapters })
        assertEquals(listOf(1 to 1, 1 to 2), idx.titles.map { it.titleSet to it.vtsTitle })
        assertEquals(md5(dvd.vmgIfo, dvd.vtsIfo), idx.discId)
        assertEquals("TEST_DVD_01", idx.volumeId)
        assertEquals("TEST_DVD_01", idx.udfVolumeId)
        assertEquals("TEST_DVD_01-2026010112000000-0000000000", idx.dvdcssDir)
        assertEquals(dvd.image.size.toLong(), idx.size)
        assertEquals("etag-1", idx.sourceVersion)
        val f = idx.files.associateBy { it.name }
        assertEquals(8, f.size)
        assertEquals(FileKind.IFO, f.getValue("VTS_01_0.IFO").kind)
        assertEquals(FileKind.BUP, f.getValue("VIDEO_TS.BUP").kind)
        assertEquals(FileKind.MENU_VOB, f.getValue("VTS_01_0.VOB").kind)
        assertEquals(FileKind.TITLE_VOB, f.getValue("VTS_01_2.VOB").kind)
        assertEquals(SyntheticDvd.VTS_VOB1, f.getValue("VTS_01_1.VOB").sector)
        assertEquals(SyntheticDvd.VTS_VOB1_N * SECTOR, f.getValue("VTS_01_1.VOB").length)
        assertEquals(1, f.getValue("VTS_01_1.VOB").titleSet)
        assertEquals(0, f.getValue("VIDEO_TS.VOB").titleSet)
    }

    @Test fun `chaque chapitre commence par un paquet NAV`() {
        val dvd = SyntheticDvd()
        for (s in DvdIndexer.index(dvd.source()).titles.flatMap { it.chapters }) {
            val o = (s * SECTOR).toInt()
            assertEquals(0xBB, dvd.image[o + 0x11].toInt() and 0xFF)
        }
    }

    @Test fun `ISO 9660 et UDF donnent le meme VIDEO_TS, repli sans UDF ou sans ISO 9660`() {
        val r = SectorReader(SyntheticDvd().source())
        assertEquals(Udf.videoTs(r)!!.sortedBy { it.name }, Iso9660.videoTs(r)!!.sortedBy { it.name })
        val noUdf = DvdIndexer.index(SyntheticDvd(udf = false).source())
        assertNull(noUdf.udfVolumeId)
        assertEquals(SyntheticDvd.CHAPTERS, noUdf.titles.map { it.chapters })
        val noIso = DvdIndexer.index(SyntheticDvd(iso = false).source())
        assertEquals("TEST_DVD_01", noIso.volumeId)                       // étiquette UDF
        assertEquals(SyntheticDvd.CHAPTERS, noIso.titles.map { it.chapters })
    }

    @Test fun `A4 peu de requetes, peu d'octets`() {
        val dvd = SyntheticDvd()
        val src = dvd.source()
        DvdIndexer.index(src)
        assertTrue("requêtes=${src.requests}", src.requests <= 4)
    }

    @Test fun `BUP si l'IFO du VTS est illisible`() {
        val dvd = SyntheticDvd(brokenVtsIfo = true)
        val idx = DvdIndexer.index(dvd.source())
        assertEquals(SyntheticDvd.CHAPTERS, idx.titles.map { it.chapters })
        assertEquals(md5(dvd.vmgIfo, dvd.vtsIfo), idx.discId)
    }

    @Test fun `CSS - dechiffre, chiffre, chiffre seulement au milieu`() {
        assertEquals(listOf(CssStatus.CLEAR, CssStatus.CLEAR, CssStatus.CLEAR), DvdIndexer.index(SyntheticDvd().source()).css.map { it.status })
        assertEquals(listOf(SyntheticDvd.VMG_VOB, SyntheticDvd.VTS_MENU, SyntheticDvd.VTS_VOB1), DvdIndexer.index(SyntheticDvd().source()).css.map { it.sector })
        val enc = DvdIndexer.index(SyntheticDvd(scrambled = true).source())
        assertTrue(enc.css.all { it.status == CssStatus.SCRAMBLED })
        assertFalse(enc.decrypted)
        // début en clair, milieu brouillé : rien n'est déclaré déchiffré (A6)
        val mid = DvdIndexer.index(SyntheticDvd(scrambledMiddleOnly = true).source())
        assertTrue(mid.css.none { it.status == CssStatus.CLEAR })
        assertTrue(DvdcssCache.write(mid, tmp.newFolder()).isEmpty())
    }

    @Test fun `S6 pas un DVD-Video`() {
        for (dvd in listOf(SyntheticDvd(videoTs = false), SyntheticDvd(udf = false, iso = false))) {
            try { DvdIndexer.index(dvd.source()); fail("pas d'exception") } catch (_: NotDvdVideoException) {}
        }
        val tiny = object : ByteSource { override val size = 4096L; override fun read(position: Long, length: Int) = ByteArray(length) }
        try { DvdIndexer.index(tiny); fail() } catch (_: NotDvdVideoException) {}
    }

    @Test fun `S7 une erreur reseau remonte, sans index partiel`() {
        for (n in 0..1) {                          // l'image synthétique se lit en 2 requêtes
            try { DvdIndexer.index(SyntheticDvd().source(failAfter = n)); fail("pas d'exception après $n requêtes") }
            catch (_: IOException) {}
        }
    }

    @Test fun `JSON aller-retour, version et format refuses`() {
        val idx = DvdIndexer.index(SyntheticDvd().source(), "v1")
        val json = idx.toJson()
        assertEquals(idx, DvdIndex.fromJson(json))
        assertTrue(json.contains("\"format\": \"dbz-dvd-index\""))
        for (bad in listOf(json.replace("\"version\": 1", "\"version\": 2"), json.replace("dbz-dvd-index", "autre"), "{", "{\"format\":\"dbz-dvd-index\",\"version\":1}")) {
            try { DvdIndex.fromJson(bad); fail(bad.take(40)) } catch (_: IndexFormatException) {}
        }
    }

    @Test fun `S4 l'index vaut pour la meme taille et la meme version`() {
        val idx = DvdIndexer.index(SyntheticDvd().source(), "v1")
        assertTrue(idx.matches(idx.size, "v1"))
        assertTrue(idx.matches(idx.size, null))
        assertFalse(idx.matches(idx.size, "v2"))
        assertFalse(idx.matches(idx.size + SECTOR, "v1"))
    }

    @Test fun `cache libdvdcss - nom de dossier et cles`() {
        val s16 = ByteArray(SECTOR)
        "A/B\\C D".toByteArray().copyInto(s16, 40)
        "2026010112000000".toByteArray().copyInto(s16, 813)
        assertEquals("A-B-C-2026010112000000-0000000000", DvdcssCache.dirName(s16))
        s16[42] = 0xC3.toByte()                     // octet ≥ 0x80 : négatif en C, coupe l'étiquette
        s16[813] = 'X'.code.toByte()
        assertEquals("A--5830323630313031-0000000000", DvdcssCache.dirName(s16))
        assertEquals("0000002645", DvdcssCache.keyFile(9797))

        val idx = DvdIndexer.index(SyntheticDvd().source())
        val root = tmp.newFolder()
        val keys = DvdcssCache.write(idx, root)
        assertEquals(listOf("0000000192", "00000001bd", "00000001e5"), keys.map { it.name })
        assertTrue(keys.all { it.parentFile.name == idx.dvdcssDir && it.readText() == "00:00:00:00:00\r\n" })
    }

    @Test fun `regroupement des plages`() {
        val c = SectorReader.coalesce(listOf(SectorRange(100, 10), SectorRange(0, 10), SectorRange(15, 5), SectorRange(700, 1)), 512)
        assertEquals(listOf(SectorRange(0, 110), SectorRange(700, 1)), c)
        assertEquals(listOf(SectorRange(0, 10), SectorRange(15, 5)), SectorReader.coalesce(listOf(SectorRange(15, 5), SectorRange(0, 10)), 0))
    }

    @Test fun `HTTP par plages - 206 accepte, page de refus rejetee`() {
        val img = SyntheticDvd().image
        var refuse = false
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/iso") { ex ->
            val m = Regex("""bytes=(\d+)-(\d+)""").find(ex.requestHeaders.getFirst("Range") ?: "")
            if (refuse || m == null) {
                val html = "<html>Quota exceeded</html>".toByteArray()
                ex.sendResponseHeaders(200, html.size.toLong()); ex.responseBody.use { it.write(html) }
            } else {
                val a = m.groupValues[1].toInt(); val b = minOf(m.groupValues[2].toInt(), img.size - 1)
                ex.responseHeaders.add("Content-Range", "bytes $a-$b/${img.size}")
                ex.sendResponseHeaders(206, (b - a + 1).toLong()); ex.responseBody.use { it.write(img, a, b - a + 1) }
            }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/iso"
            val idx = DvdIndexer.index(HttpByteSource(url))
            assertEquals(SyntheticDvd.CHAPTERS, idx.titles.map { it.chapters })
            refuse = true
            try { DvdIndexer.index(HttpByteSource(url)); fail() } catch (_: IOException) {}
        } finally {
            server.stop(0)
        }
    }

    @Test fun `CSS - un echantillon sans paquet audio-video est inconnu`() {
        assertEquals(CssStatus.UNKNOWN, Css.status(ByteArray(32 * SECTOR)))
    }
}
