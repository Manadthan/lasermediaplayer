package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** FEAT-030a S5 — lignes `Lecture bilan` toutes les ~25 s de lecture et total de fin de lecture. */
class PlaybackStatsTest {
    private fun c(n: Long, dropped: Long = 0, bytes: Long = n * 30_000) = LightCounters(n, n - dropped, dropped, 0, bytes)

    @Test fun windowsAndTotal() {
        val w = LightStatsWindow(25_000)
        assertNull(w.sample(0, c(0)))
        assertNull(w.sample(10_000, c(240)))
        val first = w.sample(25_000, c(600, dropped = 1))!!
        assertEquals("Lecture bilan 25.0 s shader=non désentrelacement=aucun décodées=24.00 i/s affichées=23.96 i/s " +
            "perdues=1 (0.17 %) audio_perdus=0 sautées=0 débit=5.76 Mbit/s octets=18000000 images=600/599/1", first.line())
        // pause : la fenêtre en cours (5 s) compte dans le total, pas la durée de la pause
        assertNull(w.sample(30_000, c(720, dropped = 1)))
        w.reset()
        assertNull(w.sample(90_000, c(720, dropped = 1)))
        assertNull(w.sample(100_000, c(960, dropped = 1)))
        val total = w.total()!!
        assertEquals(40_000, total.elapsedMs)
        assertEquals(960, total.c.decoded)
        assertEquals(1, total.c.dropped)
        assertEquals(0.104, total.lostPercent, 0.001)
        assertEquals(true, total.line("Lecture bilan total").startsWith("Lecture bilan total 40.0 s "))
    }

    @Test fun countersGoingBackStartANewBase() {
        val w = LightStatsWindow(1_000)
        w.sample(0, c(100))
        assertNull(w.sample(2_000, c(10)))       // nouveau décodeur : compteurs repartis de zéro
        assertEquals(50, w.sample(4_000, c(60))!!.c.decoded)
    }
}
