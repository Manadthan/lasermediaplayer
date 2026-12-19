package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.audio.SyncPolicy
import io.github.manadthan.lmpplus.catalog.EpisodeMapping
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.catalog.SegmentOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.ceil

/** FEAT-030b — axe vidéo ↔ axe FLAC ([FlacTimeMap]) et images sautées / répétées aux paliers ([FrameScheduler]). */
class FlacTimeMapTest {
    private val vf = ExternalAudioTrack("fr_vf", "VF", "fr", "DBZ_103_FR.flac", offsetMs = -30,
        segmentOffsets = listOf(SegmentOffset(312_650, -140), SegmentOffset(170_150, -37), SegmentOffset(528_450, 104)))

    @Test fun sameAsSyncPolicy() {
        val policy = SyncPolicy()
        val ep = EpisodeMapping(103, 3)
        val map = FlacTimeMap(vf)
        for (t in (0L..700_000L step 777) + listOf(170_149L, 170_150L, 312_649L, 312_650L, 528_450L))
            assertEquals("t=$t", policy.computeTargetFlacMs(t, ep, vf), map.flacMs(t))
        val scaled = vf.copy(rateFactor = 1.001)
        for (t in 0L..700_000L step 997) assertEquals(policy.computeTargetFlacMs(t, ep, scaled), FlacTimeMap(scaled).flacMs(t))
        assertEquals(listOf(170_150L to -7L, 312_650L to -103L, 528_450L to 244L), map.steps)
    }

    @Test fun inverseIsMonotonicAndExactOffSteps() {
        val map = FlacTimeMap(vf)
        var prev = -1L
        for (f in 0L..800_000_000L step 3_331) {
            val v = map.toVideoUs(f)
            assertTrue("flac $f → $v après $prev", v >= prev)
            prev = v
        }
        for (t in listOf(5_000_000L, 200_000_000L, 400_000_000L, 600_000_000L)) assertEquals(t, map.toVideoUs(map.toFlacUs(t)))
        assertEquals(0L, FlacTimeMap(null).toVideoUs(0))
        assertEquals(1234L, FlacTimeMap(null).toFlacUs(1234))
    }

    /** Images régulières de 41 708 µs (23,976 i/s) livrées dans l'ordre I P B B… : décisions dans l'ordre d'affichage. */
    @Test fun schedulerSkipsOnlyAtRecedingSteps() {
        val skips = FrameSkips()
        val map = FlacTimeMap(vf)
        val s = FrameScheduler(map, skips)
        val period = 41_708L
        val shown = ArrayList<Pair<Long, Long>>()
        s.onDecision = { v, ts, show -> if (show) shown += v to ts }
        val n = (700_000_000L / period).toInt()
        var i = 0
        while (i < n) {   // ordre de décodage : P(i+2) avant B(i), B(i+1)
            for (j in listOf(i + 2, i, i + 1)) if (j < n) s.onFrame(j * period, period)
            i += 3
        }
        s.flush()
        shown.zipWithNext().forEach { (a, b) -> assertTrue("horodatages ${a.second} puis ${b.second}", b.second > a.second) }
        // paliers qui reculent (170,15 s : −7 ms ; 312,65 s : −103 ms) : ⌈Δ / 41,708⌉ = 1 + 3 images sautées, plus la
        // 2e image de l'épisode (instants FLAC bornés à 0 par le décalage initial de −30 ms : 0 puis 11,7 ms) ; aucune ailleurs
        val receding = map.steps.filter { it.second < 0 }.sumOf { ceil(-it.second * 1000.0 / period).toInt() }
        assertEquals(4, receding)
        assertEquals(receding + 1, skips.size)
        assertTrue(shown.none { it.first == period })
        // trous (> 1 image) seulement aux paliers (et au début) : palier qui avance de 244 ms → l'image reste affichée
        // 244 ms de plus ; palier qui recule → (n + 1) × image − Δ ; jamais d'image raccourcie
        val stepsUs = listOf(0L) + map.steps.map { it.first * 1000 }
        for ((a, b) in shown.zipWithNext()) {
            val gap = b.second - a.second
            assertTrue("image raccourcie à ${b.first}", gap >= period - 1_000)
            if (gap > period + 1_000) assertTrue("trou de $gap µs à ${b.first} µs hors palier",
                stepsUs.any { b.first - it in 0..(period * 5) })
        }
        assertEquals(period + 244_000, shown.zipWithNext { a, b -> b.second - a.second }.max())
    }
}
