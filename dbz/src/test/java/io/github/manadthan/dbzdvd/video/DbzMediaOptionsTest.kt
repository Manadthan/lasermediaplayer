package io.github.manadthan.dbzdvd.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** Options libVLC transmises par la session DBZ à Laser Media Player (M6). */
class DbzMediaOptionsTest {
    private fun options(preset: VideoFilterPreset, deint: DeinterlaceMode, soft: Boolean) =
        VideoFilterConfig.fromPreset(preset).copy(deinterlace = deint, softwareMpeg2 = soft).toVlcMediaOptions(limitDriveSpeed2x = false)

    @Test
    fun defaultsAreSoftwareMpeg2AndYadif() {
        assertEquals(listOf(":mediacodec-exclude=mpgv", ":deinterlace=1", ":deinterlace-mode=yadif"),
                     options(VideoFilterPreset.DRAGON_BOX_BALANCED, VideoFilterConfig().deinterlace, VideoFilterConfig().softwareMpeg2))
    }

    @Test
    fun modesAndHardwareDecoding() {
        assertEquals(listOf(":deinterlace=1", ":deinterlace-mode=ivtc"), options(VideoFilterPreset.PURIST, DeinterlaceMode.IVTC, false))
        assertEquals(listOf(":deinterlace=0"), options(VideoFilterPreset.PURIST, DeinterlaceMode.OFF, false))
    }

    @Test
    fun neverDriveSpeedLaserMediaPlayerOwnsIt() {
        VideoFilterPreset.entries.forEach { p ->
            DeinterlaceMode.entries.forEach { d ->
                assertFalse(options(p, d, true).any { it.startsWith(":laser-speed") })
            }
        }
    }
}
