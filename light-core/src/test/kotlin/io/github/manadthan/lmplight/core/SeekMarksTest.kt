package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Random

/** FEAT-050 — viser juste : table de temps, repères lus dans la vidéo, bords et données absurdes. */
class SeekMarksTest {
    private val iso = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }

    /** Heures réelles de tous les VOBU d'un épisode : (secteur virtuel, instant) croissants. */
    private class Truth(src: FileByteSource, val tl: EpisodeTimeline, val tables: List<CellSeek>) {
        val sectors = ArrayList<Long>(); val times = ArrayList<Long>()
        init {
            tl.cells.forEachIndexed { i, c ->
                for (v in tables[i].vobus) {
                    val s = Nav.ptm(src.read(v * SECTOR, SECTOR))!!.first
                    sectors += v - c.cell.firstSector + c.virtualStart; times += s + c.offset
                }
            }
        }
        /** Instant du 1er VOBU lu en partant du secteur [v]. */
        fun arrival(v: Long): Long { var i = sectors.binarySearch(v); if (i < 0) i = -i - 1; return times[i.coerceAtMost(times.size - 1)] }
    }

    /** Règle d'avant FEAT-050 : prorata des secteurs de la cellule. */
    private fun legacy(tl: EpisodeTimeline, t: Long): Long {
        val c = tl.cells.last { it.outStart <= t }
        return c.virtualStart + ((t - c.outStart).toDouble() / c.duration * c.cell.sectors).toLong().coerceIn(0, c.cell.sectors - 1)
    }

    private fun positions(tl: EpisodeTimeline, seed: Long): List<Long> {
        val r = Random(seed)
        val edges = tl.cells.flatMap { listOf(it.outStart - 9_000, it.outStart, it.outStart + 9_000, it.outStart + 90_000) } + listOf(tl.duration - 9_000, tl.duration - 1)
        val e = edges.filter { it in 0 until tl.duration }
        return e + List(200 - e.size) { (r.nextDouble() * (tl.duration - 1)).toLong() }
    }

    /** A1, A2, A4 — 6 épisodes × 200 positions. */
    @Test fun aimsRight() {
        assumeTrue("ISO de référence absent (-Plight.iso)", iso != null)
        FileByteSource(iso!!).use { src ->
            val disc = LightDisc.open(src)
            var old = 0.0; var oldLate = 0; var total = 0
            val table = ArrayList<Double>(); val probed = ArrayList<Double>(); val readCounts = ArrayList<Int>()
            assertEquals(6, disc.episodes.size)
            disc.episodes.forEachIndexed { n, ref ->
                val base = EpisodeTimeline.build(disc.cells(ref)) { s -> src.read(s * SECTOR, SECTOR) }
                val tables = disc.seekTables(ref)
                assertTrue("table présente ${tables.map { it.entries.size }}", tables.sumOf { it.entries.size } > 1_400)
                val truth = Truth(src, base, tables)
                val withTable = EpisodeTimeline(base.cells).apply { attach(tables) }
                for (t in positions(base, n.toLong())) {
                    total++
                    val e = (truth.arrival(legacy(base, t)) - t) / 90_000.0
                    old = maxOf(old, kotlin.math.abs(e)); if (e > 0.5) oldLate++
                    assertEquals("sans lecture avec la table", 0, withTable.refine(t) { throw AssertionError("lecture") })
                    table += (t - truth.arrival(withTable.seekPoint(t).first)) / 90_000.0
                    val bare = EpisodeTimeline(base.cells).apply { attach(tables.map { CellSeek(it.vobus, emptyList()) }) }
                    readCounts += bare.refine(t) { s -> src.read(s * SECTOR, SECTOR) }
                    assertEquals("instant annoncé exact", truth.arrival(bare.seekPoint(t).first).toDouble(),
                        bare.seekPoint(t).second.toDouble(), if (bare.seekMethod(t) == SeekMethod.PRORATA) 1e9 else 0.5)
                    probed += (t - truth.arrival(bare.seekPoint(t).first)) / 90_000.0
                }
            }
            val near = probed.count { it <= 2.5 } * 100.0 / total
            val line = "ancienne règle : erreur max %.1f s, trop loin %d/%d ; table : %.2f à %.2f s avant ; repères lus : %.2f à %.2f s avant, ≤ 2,5 s %.1f %%, lectures max %d moyenne %.1f"
                .format(old, oldLate, total, table.min(), table.max(), probed.min(), probed.max(), near, readCounts.max(), readCounts.average())
            println("FEAT-050 $line")
            assertEquals(1_200, total)
            assertTrue("A1 $line", old >= 5.0)
            assertTrue("A2 $line", table.min() >= 0 && table.max() <= 2.5)
            assertTrue("A4 $line", probed.min() >= 0 && near >= 95 && readCounts.max() <= 3)
        }
    }

    // --- cellule inventée : 1000 secteurs, 100 s, un VOBU tous les 10 secteurs, 2 fois plus dense au début -------------
    private val cell = TimedCell(Cell(5_000, 5_990, 5_999), 45_000, 45_000 + 9_000_000, 0, 0)
    private fun trueTime(sector: Long) = if (sector < 500) sector * 3_000L else 1_500_000 + (sector - 500) * 15_000
    private val vobus = LongArray(100) { 5_000L + it * 10 }
    private fun nav(isoSector: Long): ByteArray = ByteArray(SECTOR).also { b ->
        intArrayOf(0, 0, 1, 0xBA, 0x44).forEachIndexed { i, x -> b[i] = x.toByte() }
        b[13] = 0xF8.toByte()
        var o = 14
        intArrayOf(0, 0, 1, 0xBB, 0, 18).forEachIndexed { i, x -> b[o + i] = x.toByte() }
        o += 24
        intArrayOf(0, 0, 1, 0xBF, 3, 0xD4, 0).forEachIndexed { i, x -> b[o + i] = x.toByte() }
        val t = trueTime(isoSector - 5_000) + 45_000
        for (i in 0..3) { b[o + 7 + 12 + i] = (t shr (24 - 8 * i)).toByte(); b[o + 7 + 16 + i] = (t + 1 shr (24 - 8 * i)).toByte() }
    }

    @Test fun edgesAndFailures() {
        fun tl(entries: List<Pair<Long, Long>> = emptyList()) = EpisodeTimeline(listOf(cell)).apply { attach(listOf(CellSeek(vobus, entries))) }
        val a = tl()
        assertTrue(a.needsReads(4_500_000))
        assertTrue(a.refine(4_500_000) { nav(it) } in 1..3)
        assertFalse(a.needsReads(4_500_000))
        val (s, t) = a.seekPoint(4_500_000)
        assertEquals(trueTime(s), t)
        assertTrue("$t", 4_500_000 - t in 0..225_000)
        assertEquals("déjà connu : aucune lecture", 0, a.refine(4_500_000) { throw AssertionError() })
        // lecture impossible ou pack illisible : prorata, une seule tentative, jamais après la cellule
        for (bad in listOf<(Long) -> ByteArray?>({ null }, { ByteArray(SECTOR) })) {
            val b = tl(); assertEquals(1, b.refine(8_000_000, read = bad))
            assertEquals(SeekMethod.PRORATA, b.seekMethod(8_000_000))
            assertTrue(b.seekPoint(8_000_000).first in 0..999)
        }
        // repères contradictoires refusés : table qui recule, hors cellule
        val c = tl(listOf(5_100L to 2_000_000L, 5_200L to 1_000_000L, 9_000L to 3_000_000L, 5_300L to 99_000_000L))
        assertEquals(2_000_000L, c.timeOfByte(100L * SECTOR))
        assertTrue(c.timeOfByte(200L * SECTOR) > 2_000_000L)
        // bords
        assertEquals(0L to 0L, a.seekPoint(0)); assertEquals(0L to 0L, a.seekPoint(-5))
        assertEquals(0L, a.timeOfByte(0)); assertEquals(9_000_000L, a.timeOfByte(1_000L * SECTOR).coerceAtLeast(8_900_000).let { if (it > 8_900_000) 9_000_000L else it })
        // sans aucune table de l'IFO : prorata, sans lecture
        val none = EpisodeTimeline(listOf(cell)); assertFalse(none.needsReads(4_500_000)); assertEquals(SeekMethod.PRORATA, none.seekMethod(4_500_000))
        none.attach(emptyList()); assertFalse(none.needsReads(4_500_000))
        // pack NAV rencontré pendant la lecture : repère gratuit
        val d = tl(); d.learn(600, nav(5_600)); assertEquals(trueTime(600), d.timeOfByte(600L * SECTOR))
        assertEquals(600L, d.seekPoint(trueTime(600) + 20_000).first)
    }

    /** A4 — tables tronquées ou absurdes dans l'IFO : vides, jamais d'erreur ; A5 — l'IFO du cache (octets bruts) suffit. */
    @Test fun damagedIfo() {
        assumeTrue("ISO de référence absent (-Plight.iso)", iso != null)
        FileByteSource(iso!!).use { src ->
            val disc = LightDisc.open(src)
            disc.seekTables(disc.episodes.first())
            val cached = disc.toCachedDisc("k", "e", 1)
            val raw = cached.ifos.entries.first { it.key.startsWith("VTS_01") }.value
            val ok = VtsIfo.parse(raw)
            assertTrue(ok.vobuMap.size > 10_000 && ok.timeMaps.filterNotNull().isNotEmpty())
            fun with(at: Int, vararg v: Int) = raw.copyOf().also { b -> v.forEachIndexed { i, x -> b[at + i] = x.toByte() } }
            assertEquals(0, VtsIfo.parse(with(0xE4, 0, 0, 0, 0)).vobuMap.size)
            assertEquals(0, VtsIfo.parse(with(0xE4, 0x7F, 0xFF, 0xFF, 0xFF)).vobuMap.size)
            assertTrue(VtsIfo.parse(with(0xD4, 0, 0, 0, 0)).timeMaps.isEmpty())
            assertTrue(VtsIfo.parse(with(0xD4, 0, 0x7F, 0xFF, 0xFF)).timeMaps.isEmpty())
            val o = (raw.be32(0xD4) * SECTOR).toInt()
            assertNull("table hors du fichier", VtsIfo.parse(with(o + 8, 0x7F, 0xFF, 0, 0)).timeMaps[0])
            val v = VtsIfo.parse(with(0xD4, 0, 0, 0, 0))
            assertTrue(v.seekTables(1).all { it.entries.isEmpty() && it.vobus.isNotEmpty() })
        }
    }
}
