package io.github.manadthan.lmplight

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Non-régression : [LightLoadControl] délègue explicitement chaque méthode de `LoadControl` (jamais `LoadControl by inner`,
 * qui laisse les méthodes Java `default` appeler leurs surcharges dépréciées et lever `IllegalStateException` dès `ExoPlayer.build()`).
 */
@UnstableApi
class LightLoadControlTest {
    private val timeline = SinglePeriodTimeline(60_000_000L, true, false, false, null, MediaItem.EMPTY)
    private val periodId = MediaSource.MediaPeriodId(timeline.getUidOfPeriod(0))

    private fun params(bufferedMs: Long, rebuffering: Boolean = false) = LoadControl.Parameters(
        PlayerId.UNSET,
        timeline,
        periodId,
        /* playbackPositionUs = */ 0L,
        /* bufferedDurationUs = */ bufferedMs * 1000L,
        /* playbackSpeed = */ 1f,
        /* playWhenReady = */ true,
        /* rebuffering = */ rebuffering,
        /* targetLiveOffsetUs = */ C.TIME_UNSET,
        /* lastRebufferRealtimeMs = */ C.TIME_UNSET,
    )

    @Test fun playerIdMethodsDoNotThrow() {
        var fast = false
        val lc = LightLoadControl { fast }
        assertNotNull(lc.getAllocator(PlayerId.UNSET))
        assertEquals(0L, lc.getBackBufferDurationUs(PlayerId.UNSET))
        assertFalse(lc.retainBackBufferFromKeyframe(PlayerId.UNSET))
        lc.onPrepared(PlayerId.UNSET)
        // Démarrage normal : 800 ms ne suffisent pas (START_AHEAD_MS = 2000 ms), 2000 ms suffisent
        assertFalse(lc.shouldStartPlayback(params(800)))
        assertTrue(lc.shouldStartPlayback(params(2_000)))
        // Saut / changement de piste : 800 ms suffisent si pas en rebuffering
        fast = true
        assertTrue(lc.shouldStartPlayback(params(800, rebuffering = false)))
        assertFalse(lc.shouldStartPlayback(params(800, rebuffering = true)))
        lc.onStopped(PlayerId.UNSET)
        lc.onReleased(PlayerId.UNSET)
    }
}
