package io.github.manadthan.lmpplus.stream

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * FEAT-004 — test « médias » sur un vrai ISO, sauté sans lui : `-Pplus.stream.iso=<ISO>` et, pour A1/A2,
 * `-Pplus.stream.expected=<JSON>` (fichier attendu du labo, produit par isoinfo + libdvdread + libdvdcss, pas par ce
 * module). Les invariants (IFO, BUP, VOB, NAV, coût) valent pour tout ISO.
 */
class DvdIndexMediaTest {
    private val iso = System.getProperty("plus.stream.iso")?.let(::File)
    private val expected = System.getProperty("plus.stream.expected")?.let(::File)

    @Test fun `ISO reel - attendu du labo et invariants`() {
        assumeTrue("pas d'ISO (-Pplus.stream.iso)", iso?.isFile == true)
        val src = CountingByteSource(FileByteSource(iso!!))
        val idx = src.use { DvdIndexer.index(it) }

        // A4 : coût de l'indexation (le même nombre de requêtes qu'en HTTP)
        assertTrue("requêtes=${src.requests}", src.requests <= 8)
        assertTrue("octets=${src.bytes}", src.bytes <= 4L * 1024 * 1024)

        FileByteSource(iso).use { raw ->
            val r = SectorReader(raw)
            // UDF et ISO 9660 concordent (quand les deux existent)
            val udf = Udf.videoTs(r)?.sortedBy { it.name }
            val i9660 = Iso9660.videoTs(r)?.sortedBy { it.name }
            if (udf != null && i9660 != null) assertEquals(udf, i9660)
            val byName = idx.files.associateBy { it.name }
            for (f in idx.files.filter { it.kind == FileKind.IFO }) {
                val b = r.bytes(f.sector, f.length)
                assertTrue(f.name, Ifo.isVmg(b) || Ifo.isVts(b))
                byName[f.name.removeSuffix("IFO") + "BUP"]?.let { bup -> assertArrayEquals(f.name, b, r.bytes(bup.sector, bup.length)) }
                if (f.titleSet > 0) {
                    val vob1 = byName["VTS_%02d_1.VOB".format(f.titleSet)] ?: continue
                    assertEquals(f.name, vob1.sector, f.sector + Ifo.vts(b).vtsttVobs)
                }
            }
            // chaque chapitre commence par un paquet de navigation (pack + en-tête système 0xBB)
            for (s in idx.titles.flatMap { it.chapters }.toSet()) {
                val b = r.sectors(s, 1)
                assertEquals("chapitre au secteur $s", listOf(0, 0, 1, 0xBA, 0xBB), listOf(0, 1, 2, 3, 0x11).map { b.u8(it) })
            }
        }

        val exp = expected?.takeIf { it.isFile }?.let { Json.parseToJsonElement(it.readText()).jsonObject } ?: return
        assertEquals(exp.long("size"), idx.size)
        assertEquals(exp.str("discId"), idx.discId)                                   // A2 : = DVDDiscID
        assertEquals(exp.str("volumeId"), idx.volumeId)
        val files = exp["files"]!!.jsonArray.map { it.jsonObject }
            .map { Triple(it.str("name"), it.long("sector"), it.long("length")) }
        assertEquals(files, idx.files.map { Triple(it.name, it.sector, it.length) }.sortedBy { it.first })
        val titles = exp["titles"]!!.jsonArray.map { it.jsonObject }.map { t ->
            listOf(t.long("number"), t.long("titleSet"), t.long("vtsTitle")) to t["chapters"]!!.jsonArray.map { it.jsonPrimitive.long }
        }
        assertEquals(titles, idx.titles.map { listOf(it.number.toLong(), it.titleSet.toLong(), it.vtsTitle.toLong()) to it.chapters })
        exp["dvdcssDir"]?.let { assertEquals(it.jsonPrimitive.content, idx.dvdcssDir) }
        exp["dvdcssKeys"]?.let { keys ->
            assertEquals(keys.jsonArray.map { it.jsonPrimitive.content }, idx.css.filter { it.status == CssStatus.CLEAR }.map { DvdcssCache.keyFile(it.sector) })
        }
    }

    private fun JsonObject.str(k: String) = getValue(k).jsonPrimitive.content
    private fun JsonObject.long(k: String) = getValue(k).jsonPrimitive.long
}
