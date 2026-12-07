package io.github.manadthan.lmpplus.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoFilterConfigTest {

    @Test
    fun generatesExpectedLibVlcOptions() {
        val cfg = VideoFilterConfig.fromPreset(VideoFilterPreset.DRAGON_BOX_BALANCED)
        val options = cfg.toVlcMediaOptions(limitDriveSpeed2x = true)

        assertTrue(":mediacodec-exclude=mpgv" in options)
        assertTrue(":deinterlace=1" in options)
        assertTrue(":deinterlace-mode=yadif" in options)
        assertTrue(":laser-speed=2" in options)
    }

    @Test
    fun dvdMenuModeDisablesOverscanAndAllCrtEffectsForAccurateTouchMapping() {
        val crt = VideoFilterConfig.fromPreset(VideoFilterPreset.CRT_90S)
        assertTrue(crt.overscan > 0f)
        assertTrue(crt.scanlineStrength > 0f)
        assertTrue(crt.crtMaskStrength > 0f)
        assertTrue(crt.crtHalation > 0f)

        val menuSafe = crt.forDvdMenu()
        assertEquals(0f, menuSafe.overscanX, 1e-6f)
        assertEquals(0f, menuSafe.overscanY, 1e-6f)
        assertEquals(0f, menuSafe.overscan, 1e-6f)
        assertEquals(0f, menuSafe.scanlineStrength, 1e-6f)
        assertEquals(0f, menuSafe.crtMaskStrength, 1e-6f)
        assertEquals(0f, menuSafe.crtHalation, 1e-6f)
    }

    @Test
    fun puristPresetIsStrictPassthrough() {
        val purist = VideoFilterConfig.fromPreset(VideoFilterPreset.PURIST)
        assertTrue(purist.isPassthrough)
        assertFalse(purist.needsPreprocessPass)
        assertFalse(purist.needsMultiPassUpscale)
    }

    @Test
    fun genericDvdPresetsAreNeutralAndUseFsr() {
        val live = VideoFilterConfig.fromPreset(VideoFilterPreset.DVD_LIVE_ACTION)
        assertEquals(UpscaleMode.FSR, live.upscaleMode)
        assertTrue(live.needsMultiPassUpscale)
        assertEquals(ColorLutMode.CINEMA_WARM, live.colorLut)
        assertEquals(1f, live.redGain, 1e-6f)
        assertEquals(1f, live.greenGain, 1e-6f)
        assertEquals(1f, live.blueGain, 1e-6f)
        assertTrue(live.deblockStrength > 0f)
        assertTrue(live.chromaSharpen > 0f)

        val sitcom = VideoFilterConfig.fromPreset(VideoFilterPreset.DVD_TV_SITCOM)
        assertEquals(DeinterlaceMode.YADIF_2X, sitcom.deinterlace)
        assertEquals(UpscaleMode.FSR, sitcom.upscaleMode)
        assertEquals(ColorLutMode.OFF, sitcom.colorLut)
        assertTrue(sitcom.deblockStrength > live.deblockStrength)
    }

    @Test
    fun anime4kPresetEnablesMultiPassRestoreAndDragonBoxLut() {
        val anime = VideoFilterConfig.fromPreset(VideoFilterPreset.DRAGON_BOX_ANIME4K)
        assertEquals(UpscaleMode.ANIME4K, anime.upscaleMode)
        assertTrue(anime.needsMultiPassUpscale)
        assertEquals(ColorLutMode.DRAGON_BOX_NEUTRAL, anime.colorLut)
    }

    @Test
    fun allOffTogglesDisableEveryFilterOnEveryPreset() {
        VideoFilterPreset.entries.forEach { preset ->
            val disabled = VideoFilterConfig.fromPreset(preset).applyToggles(VideoFilterToggles.ALL_OFF)
            assertEquals("preset=$preset upscale", UpscaleMode.BILINEAR, disabled.upscaleMode)
            assertEquals("preset=$preset cas", 0f, disabled.casStrength, 1e-6f)
            assertEquals("preset=$preset deband", 0f, disabled.debandStrength, 1e-6f)
            assertEquals("preset=$preset deblock", 0f, disabled.deblockStrength, 1e-6f)
            assertEquals("preset=$preset chroma", 0f, disabled.chromaSharpen, 1e-6f)
            assertEquals("preset=$preset lut", ColorLutMode.OFF, disabled.colorLut)
            assertEquals("preset=$preset gamut", GamutMode.OFF, disabled.gamut)
            assertEquals("preset=$preset overscanX", 0f, disabled.overscanX, 1e-6f)
            assertEquals("preset=$preset overscanY", 0f, disabled.overscanY, 1e-6f)
            assertEquals("preset=$preset scanline", 0f, disabled.scanlineStrength, 1e-6f)
            assertEquals("preset=$preset crtMask", 0f, disabled.crtMaskStrength, 1e-6f)
            assertEquals("preset=$preset crtHalation", 0f, disabled.crtHalation, 1e-6f)
        }
    }

    @Test
    fun antiRingingToggleDowngradesBicubicArToBicubicOnly() {
        val base = VideoFilterConfig.fromPreset(VideoFilterPreset.DRAGON_BOX_BALANCED)
        assertEquals(UpscaleMode.BICUBIC_AR, base.upscaleMode)

        val noAr = base.applyToggles(VideoFilterToggles(antiRinging = false))
        assertEquals(UpscaleMode.BICUBIC, noAr.upscaleMode)
        // Les autres filtres restent actifs
        assertTrue(noAr.casStrength > 0f)
        assertTrue(noAr.debandStrength > 0f)
    }

    @Test
    fun colorLutGeneratorProducesValid17CubeAndPreservesBlack() {
        ColorLutMode.entries.forEach { mode ->
            val bytes = ColorLutGenerator.generateRgb8(mode)
            assertEquals(ColorLutGenerator.BYTE_COUNT, bytes.size)
            // Noir pur (0,0,0) préservé sur tous les profils
            assertEquals(0, bytes[0].toInt() and 0xFF)
            assertEquals(0, bytes[1].toInt() and 0xFF)
            assertEquals(0, bytes[2].toInt() and 0xFF)
        }
        // Dragon Box Neutral abaisse le vert dans les tons moyens
        val (r, g, b) = ColorLutGenerator.transform(ColorLutMode.DRAGON_BOX_NEUTRAL, 0.5f, 0.5f, 0.5f)
        assertTrue("green should be pulled down on gray ($g)", g < 0.5f)
        assertTrue("blue should be lifted slightly on gray ($b)", b > 0.5f)
        assertTrue("red stays near neutral ($r)", r in 0.48f..0.53f)
    }

    @Test
    fun gamutMatricesPreserveWhitePoint() {
        GamutMode.entries.forEach { mode ->
            val m = mode.matrix3x3ColumnMajor()
            assertEquals(9, m.size)
            // Somme de chaque ligne (colonne-majeur : row r = m[r] + m[3+r] + m[6+r]) ≈ 1.0
            for (row in 0..2) {
                val sum = m[row] + m[3 + row] + m[6 + row]
                assertEquals("mode=$mode row=$row white preservation", 1.0f, sum, 0.01f)
            }
        }
    }
}
