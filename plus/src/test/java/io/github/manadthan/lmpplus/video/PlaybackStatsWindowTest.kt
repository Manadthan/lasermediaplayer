package io.github.manadthan.lmpplus.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Ligne `Lecture bilan` : cadence tenue par libVLC avec ou sans shader (Tab S3, 2026-12-18). */
class PlaybackStatsWindowTest {

    private fun c(dec: Long, disp: Long, lost: Long = 0, audio: Long = 0) = VlcCounters(dec, disp, lost, audio)

    @Test
    fun windowGivesFrameRatesOverContinuousPlayback() {
        val w = PlaybackStatsWindow(windowMs = 25_000)
        assertTrue(w.wantsSample(0))
        assertNull(w.sample(1_000, c(100, 90)))              // base
        assertFalse(w.wantsSample(20_000))
        assertNull(w.sample(20_000, c(700, 570)))             // trop tôt
        val r = w.sample(26_000, c(100 + 750, 90 + 600, lost = 6, audio = 1))!!
        assertEquals(25_000, r.elapsedMs)
        assertEquals(30.0, r.decodedFps, 1e-9)
        assertEquals(24.0, r.displayedFps, 1e-9)
        assertEquals(6 * 100.0 / 606, r.lostPercent, 1e-9)
        assertEquals("Lecture bilan 25.0 s shader=non désentrelacement=yadif décodées=30.00 i/s affichées=24.00 i/s " +
            "perdues=6 (1.0 %) audio_perdus=1", r.line(shader = false, deinterlace = "yadif"))
    }

    @Test
    fun pauseOrJumpStartsANewWindow() {
        val w = PlaybackStatsWindow(windowMs = 10_000)
        w.sample(0, c(0, 0))
        w.reset()                                            // pause : la lecture de 0 à 12 s n'est pas mesurée
        assertTrue(w.wantsSample(12_000))
        assertNull(w.sample(12_000, c(300, 300)))
        val r = w.sample(22_000, c(540, 540))!!
        assertEquals(240, r.displayed)
        assertEquals(24.0, r.displayedFps, 1e-9)
    }

    @Test
    fun countersGoingBackMeanANewMedia() {
        val w = PlaybackStatsWindow(windowMs = 10_000)
        w.sample(0, c(5_000, 5_000, lost = 40))
        assertNull(w.sample(10_000, c(100, 100)))           // recul : nouvelle base, pas de valeurs négatives
        assertEquals(0L, w.sample(20_000, c(340, 340, lost = 0))!!.lost)
    }

    @Test
    fun totalSumsClosedWindows() {
        val w = PlaybackStatsWindow(windowMs = 10_000)
        assertNull(w.total())
        w.sample(0, c(0, 0))
        w.sample(10_000, c(300, 240, lost = 2))
        w.sample(20_000, c(600, 480, lost = 4))
        val t = w.total()!!
        assertEquals(20_000, t.elapsedMs)
        assertEquals(24.0, t.displayedFps, 1e-9)
        assertEquals(4, t.lost)
        assertNull(PlaybackStatsWindow().sample(0, null))
    }

    @Test
    fun deinterlaceLabelFollowsMediaOptions() {
        assertEquals("yadif2x", PlaybackStatsWindow.deinterlaceLabel(listOf(":deinterlace=1", ":deinterlace-mode=yadif2x")))
        assertEquals("non", PlaybackStatsWindow.deinterlaceLabel(listOf(":deinterlace=0", ":mediacodec-exclude=mpgv")))
        assertEquals("Comme LMP", PlaybackStatsWindow.deinterlaceLabel(emptyList()))
    }
}
