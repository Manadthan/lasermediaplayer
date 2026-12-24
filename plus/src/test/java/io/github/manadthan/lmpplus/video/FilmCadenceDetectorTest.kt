package io.github.manadthan.lmpplus.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** FEAT-026 A3/A4 : cadence film reconnue d'après les images affichées, compteurs libVLC rafraîchis toutes les 250 ms. */
class FilmCadenceDetectorTest {
    private val ntsc = 30000f / 1001
    private val film = 24000f / 1001

    /** Lecture simulée : événements de temps irréguliers, compteurs en retard de 0 à 250 ms. */
    private class Player(seed: Int = 1, val detector: FilmCadenceDetector = FilmCadenceDetector()) {
        private val random = Random(seed)
        var now = 1_000L
        private var shown = 0.0
        private var lost = 0L
        private var published = VlcCounters(0, 0, 0, 0)
        private var publishAt = 0L

        /** Joue [ms] ; renvoie le délai jusqu'au premier changement de fréquence retenue, ou null. */
        fun play(ms: Long, fps: Double, announced: Float, lostPerSecond: Double = 0.0): Long? {
            val start = now
            val before = detector.displayRate
            var changed: Long? = null
            var nextEvent = now
            var lostShare = 0.0
            while (now < start + ms) {
                now += 10
                shown += fps / 100
                lostShare += lostPerSecond / 100
                if (lostShare >= 1) { lost++; lostShare -= 1 }
                if (now >= publishAt) {
                    published = VlcCounters(shown.toLong() + 3, shown.toLong(), lost, 0)
                    publishAt = now + 250
                }
                if (now < nextEvent) continue
                nextEvent = now + random.nextLong(30, 300)
                if (detector.wantsSample(now)) detector.sample(now, published, announced)
                if (changed == null && detector.displayRate != before) changed = now - start
            }
            return changed
        }
    }

    @Test
    fun filmAnnouncedAsNtscIsRecognisedWithinTenSeconds() {
        for (seed in 1..300) {
            val p = Player(seed)
            val delay = p.play(60_000, 23.976, ntsc)
            assertNotNull("graine $seed", delay)
            assertTrue("graine $seed : $delay ms", delay!! <= 10_000)
            assertEquals(film, p.detector.displayRate!!, 1e-4f)
        }
    }

    @Test
    fun otherCadencesKeepTheAnnouncedRate() {
        for (seed in 1..300) {
            assertNull(Player(seed).play(60_000, 29.97, ntsc))        // vidéo native
            assertNull(Player(seed).play(60_000, 59.94, ntsc))        // Yadif 2×
            assertNull(Player(seed).play(60_000, 25.0, 25f))          // PAL
            assertNull(Player(seed).play(60_000, 23.976, 0f))         // cadence inconnue
            assertNull(Player(seed).play(60_000, 23.976, film))       // déjà annoncée à 24
            assertNull(Player(seed).play(60_000, 23.976, ntsc, lostPerSecond = 6.0)) // 30 i/s dont 6 perdues
        }
    }

    @Test
    fun oneWindowIsNotEnough() {
        val p = Player()
        assertNull(p.play(5_000, 23.976, ntsc))
        p.detector.interrupted()
        assertNull(p.play(5_000, 23.976, ntsc))
    }

    @Test
    fun pauseAndJumpKeepTheRate() {
        val p = Player()
        p.play(12_000, 23.976, ntsc)
        p.detector.interrupted()
        assertEquals(film, p.detector.displayRate!!, 1e-4f)
        assertNull(p.play(60_000, 23.976, ntsc))
        /* Image figée quelques secondes sans événement de pause : ni 24 ni 30, rien ne change. */
        assertNull(p.play(6_000, 0.0, ntsc))
        assertEquals(film, p.detector.displayRate!!, 1e-4f)
    }

    @Test
    fun anotherTitleOrAMenuForgetsTheRateButTheSameTitleDoesNot() {
        val p = Player()
        p.detector.onTitle(3, false)
        p.play(12_000, 23.976, ntsc)
        p.detector.onTitle(3, false)
        assertEquals(film, p.detector.displayRate!!, 1e-4f)
        p.detector.onTitle(4, false)
        assertNull(p.detector.displayRate)
        assertNotNull(p.play(12_000, 23.976, ntsc))
        p.detector.onTitle(4, true)
        assertNull(p.detector.displayRate)
    }

    @Test
    fun videoAtFullRateAfterAFilmGivesTheAnnouncedRateBack() {
        for (seed in 1..100) {
            val p = Player(seed)
            p.play(12_000, 23.976, ntsc)
            assertNull("une seule fenêtre", p.play(3_500, 29.97, ntsc))
            assertNotNull(p.play(20_000, 29.97, ntsc))
            assertNull(p.detector.displayRate)
        }
    }

    @Test
    fun countersStartingAgainDoNotCount() {
        val d = FilmCadenceDetector()
        d.sample(0, VlcCounters(1_000, 1_000, 0, 0), ntsc)
        d.sample(4_000, VlcCounters(1_096, 1_096, 0, 0), ntsc)
        d.sample(4_100, VlcCounters(2, 2, 0, 0), ntsc)
        d.sample(8_100, VlcCounters(98, 98, 0, 0), ntsc)
        assertNull(d.displayRate)
        d.sample(12_100, VlcCounters(194, 194, 0, 0), ntsc)
        assertEquals(film, d.displayRate!!, 1e-4f)
    }

    @Test
    fun logLine() {
        val d = FilmCadenceDetector()
        for (i in 0..2) d.sample(i * 4_000L, VlcCounters(100L + 96 * i, 100L + 96 * i, 0, 0), ntsc)
        assertEquals("Cadence écran : annoncée=29.97 i/s mesurée=24.00 i/s retenue=23.976 i/s", d.line(ntsc))
        d.onTitle(1, true)
        assertEquals("Cadence écran : annoncée=29.97 i/s mesurée=- retenue=29.970 i/s", d.line(ntsc))
    }
}
