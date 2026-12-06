package io.github.manadthan.lmpplus.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoClockFilterTest {
    /** TimeChanged toutes les 250 ms, vidéo = horloge + 5000 ms. */
    private fun feed(f: VideoClockFilter, from: Long, to: Long, value: (Long) -> Long): Long {
        var last = 0L
        var now = from
        while (now <= to) { last = f.filter(value(now), now); now += 250 }
        return last
    }

    @Test fun regularValuesPassThrough() {
        val f = VideoClockFilter()
        assertEquals(15_000L, feed(f, 0, 10_000) { it + 5_000 })
        assertEquals(0, f.rejected)
    }

    @Test fun frozenValuesAreIgnored() {
        val f = VideoClockFilter()
        feed(f, 0, 10_000) { it + 5_000 }
        // gel de 1,5 s : libVLC répète 15 000 ; le filtre continue d'avancer avec l'horloge
        val out = feed(f, 10_250, 11_750) { 15_000 }
        assertEquals(16_750L, out)
        assertTrue(f.rejected > 0)
        assertEquals(0, f.jumpsAccepted)
    }

    @Test fun lateDeliveriesUseTheLeastDelayed() {
        val f = VideoClockFilter()
        // valeurs livrées avec 0 à 200 ms de retard : la plus récente (retard 0) fait foi
        val delays = longArrayOf(200, 0, 150, 50, 100, 200, 0, 150, 100)
        var i = 0
        val out = feed(f, 0, 2_000) { now -> now + 5_000 - delays[i++ % delays.size] }
        assertEquals(7_000L, out)
    }

    @Test fun realJumpAcceptedAfterConfirmation() {
        val f = VideoClockFilter()
        feed(f, 0, 5_000) { it + 5_000 }
        // chapitre vu seulement par TimeChanged : +100 s, cohérent
        val first = f.filter(5_250 + 105_000, 5_250)
        assertEquals(10_250L, first)                     // pas encore confirmé
        val out = feed(f, 5_500, 6_250) { it + 105_000 }
        assertEquals(111_250L, out)
        assertEquals(1, f.jumpsAccepted)
    }

    @Test fun resetOnSeek() {
        val f = VideoClockFilter()
        feed(f, 0, 5_000) { it + 5_000 }
        f.reset(nowMs = 5_100, seekTargetMs = 60_000)
        assertEquals(60_150L, f.filter(60_150, 5_250))
    }
}
