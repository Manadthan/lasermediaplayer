package io.github.manadthan.lmpplus.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoFilterConfigTest {

    @Test
    fun generatesExpectedLibVlcOptions() {
        val cfg = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT)
        val options = cfg.toVlcMediaOptions(limitDriveSpeed2x = true)

        assertTrue(":mediacodec-exclude=mpgv" in options)
        assertTrue(":deinterlace=1" in options)
        assertTrue(":deinterlace-mode=yadif" in options)
        assertTrue(":laser-speed=2" in options)
    }

    @Test
    fun dvdMenuModeDisablesOverscanAndAllCrtEffectsForAccurateTouchMapping() {
        val crtCustom = VideoFilterConfig.fromPreset(
            VideoFilterPreset.CUSTOM,
            CustomVideoProfile(crtEnabled = true, overscanX = 0.025f, overscanY = 0.025f),
        )
        assertTrue(crtCustom.overscan > 0f)
        assertTrue(crtCustom.scanlineStrength > 0f)
        assertTrue(crtCustom.crtMaskStrength > 0f)
        assertTrue(crtCustom.crtHalation > 0f)

        val menuSafe = crtCustom.forDvdMenu()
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
    fun anime90sSoftPreservesFilmGrainWithBicubicAr() {
        val soft = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT)
        assertEquals(UpscaleMode.BICUBIC_AR, soft.upscaleMode)
        assertFalse(soft.needsMultiPassUpscale)
        assertEquals(ColorLutMode.DRAGON_BOX_NEUTRAL, soft.colorLut)
        assertEquals(GamutMode.NTSC_SMPTE_C, soft.gamut)
        assertTrue(soft.casStrength in 0.15f..0.30f)
        assertTrue(soft.debandStrength > 0f)
    }

    @Test
    fun anime90sUpscaleUsesAnime4kAutoMultiPass() {
        val up = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_UPSCALE)
        assertEquals(UpscaleMode.ANIME4K_AUTO, up.upscaleMode)
        assertTrue(up.needsMultiPassUpscale)
        assertEquals(ColorLutMode.DRAGON_BOX_NEUTRAL, up.colorLut)
        assertTrue(up.casStrength > VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT).casStrength)
    }

    @Test
    fun gpuTierSelectsCnnForRp6AndFastForTabS3() {
        // Retroid Pocket 6 (Adreno 740) -> vrai CNN x2
        assertTrue(GpuTier.supportsAnime4kCnn("Adreno (TM) 740"))
        assertTrue(GpuTier.supportsAnime4kCnn("Adreno (TM) 750"))
        assertTrue(GpuTier.supportsAnime4kCnn("Immortalis-G720"))
        assertTrue(GpuTier.supportsAnime4kCnn("Mali-G715"))

        // Galaxy Tab S3 (Adreno 530) & anciens GPU -> léger x2
        assertFalse(GpuTier.supportsAnime4kCnn("Adreno (TM) 530"))
        assertFalse(GpuTier.supportsAnime4kCnn("Adreno (TM) 650"))
        assertFalse(GpuTier.supportsAnime4kCnn("Mali-G57"))
        assertFalse(GpuTier.supportsAnime4kCnn(null))
        assertFalse(GpuTier.supportsAnime4kCnn(""))

        // Forçage manuel respecté dans Personnalisé (FEAT-022 : chaînes explicites)
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_FAST, "Adreno (TM) 740"))
        assertEquals(Anime4kChain.CNN, GpuTier.initialChain(UpscaleMode.ANIME4K_CNN, "Adreno (TM) 530"))
        assertEquals(UpscaleMode.ANIME4K_AUTO, UpscaleMode.fromStorageName("ANIME4K"))
    }

    @Test
    fun tvSeriesProfileIsNeutralWithFsrAndYadif2x() {
        val tv = VideoFilterConfig.fromPreset(VideoFilterPreset.TV_SERIES)
        assertEquals(DeinterlaceMode.YADIF_2X, tv.deinterlace)
        assertEquals(UpscaleMode.FSR, tv.upscaleMode)
        assertTrue(tv.needsMultiPassUpscale)
        assertEquals(ColorLutMode.OFF, tv.colorLut)
        assertEquals(GamutMode.PAL_EBU, tv.gamut)
        assertEquals(1f, tv.redGain, 1e-6f)
        assertEquals(1f, tv.greenGain, 1e-6f)
        assertEquals(1f, tv.blueGain, 1e-6f)
        assertTrue(tv.deblockStrength >= 0.4f)
        assertTrue(tv.chromaSharpen >= 0.35f)
    }

    @Test
    fun customProfileAppliesUserSelection() {
        val custom = CustomVideoProfile(
            upscaleMode = UpscaleMode.FSR,
            colorLut = ColorLutMode.CINEMA_WARM,
            gamut = GamutMode.NTSC_SMPTE_C,
            crtEnabled = true,
        )
        val cfg = VideoFilterConfig.fromPreset(VideoFilterPreset.CUSTOM, custom)
        assertEquals(UpscaleMode.FSR, cfg.upscaleMode)
        assertEquals(ColorLutMode.CINEMA_WARM, cfg.colorLut)
        assertEquals(GamutMode.NTSC_SMPTE_C, cfg.gamut)
        assertTrue(cfg.scanlineStrength > 0f)
        assertTrue(cfg.crtMaskStrength > 0f)
        assertTrue(cfg.crtHalation > 0f)
    }

    @Test
    fun legacyPresetNamesMigrateGracefully() {
        assertEquals(VideoFilterPreset.ANIME_90S_SOFT, VideoFilterPreset.fromStorageName("DRAGON_BOX_BALANCED"))
        assertEquals(VideoFilterPreset.ANIME_90S_UPSCALE, VideoFilterPreset.fromStorageName("DRAGON_BOX_ANIME4K"))
        assertEquals(VideoFilterPreset.TV_SERIES, VideoFilterPreset.fromStorageName("DVD_LIVE_ACTION"))
        assertEquals(VideoFilterPreset.TV_SERIES, VideoFilterPreset.fromStorageName("DVD_TV_SITCOM"))
        assertEquals(VideoFilterPreset.CUSTOM, VideoFilterPreset.fromStorageName("CRT_90S"))
        assertEquals(VideoFilterPreset.PURIST, VideoFilterPreset.fromStorageName("PURIST"))
    }

    @Test
    fun allOffTogglesDisableEveryFilterOnEveryPreset() {
        VideoFilterPreset.entries.forEach { preset ->
            val disabled = VideoFilterConfig.fromPreset(
                preset,
                CustomVideoProfile(crtEnabled = true, colorLut = ColorLutMode.CINEMA_WARM, gamut = GamutMode.PAL_EBU),
            ).applyToggles(VideoFilterToggles.ALL_OFF)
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
        val base = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT)
        assertEquals(UpscaleMode.BICUBIC_AR, base.upscaleMode)

        val noAr = base.applyToggles(VideoFilterToggles(antiRinging = false))
        assertEquals(UpscaleMode.BICUBIC, noAr.upscaleMode)
        assertTrue(noAr.casStrength > 0f)
        assertTrue(noAr.debandStrength > 0f)
    }

    @Test
    fun applicableTogglesReflectsActiveFiltersPerPreset() {
        assertEquals(
            VideoFilterToggles.ALL_OFF,
            VideoFilterConfig.fromPreset(VideoFilterPreset.PURIST).applicableToggles(),
        )

        val soft = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT).applicableToggles()
        assertTrue(soft.upscale)
        assertTrue(soft.antiRinging)
        assertTrue(soft.colorLut)
        assertTrue(soft.gamut)
        assertFalse(soft.crt)

        val upscale = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_UPSCALE).applicableToggles()
        assertTrue(upscale.upscale)
        assertFalse(upscale.antiRinging)
        assertTrue(upscale.colorLut)
        assertFalse(upscale.crt)

        val tv = VideoFilterConfig.fromPreset(VideoFilterPreset.TV_SERIES).applicableToggles()
        assertTrue(tv.upscale)
        assertFalse(tv.antiRinging)
        assertFalse(tv.colorLut)
        assertTrue(tv.gamut)
        assertFalse(tv.crt)

        val customDefault = VideoFilterConfig.fromPreset(
            VideoFilterPreset.CUSTOM,
            CustomVideoProfile(),
        ).applicableToggles()
        assertTrue(customDefault.upscale)
        assertTrue(customDefault.antiRinging)
        assertFalse(customDefault.colorLut)
        assertFalse(customDefault.gamut)
        assertFalse(customDefault.crt)

        val customFull = VideoFilterConfig.fromPreset(
            VideoFilterPreset.CUSTOM,
            CustomVideoProfile(
                upscaleMode = UpscaleMode.BILINEAR,
                colorLut = ColorLutMode.CINEMA_WARM,
                gamut = GamutMode.NTSC_SMPTE_C,
                crtEnabled = true,
            ),
        ).applicableToggles()
        assertFalse(customFull.upscale)
        assertFalse(customFull.antiRinging)
        assertTrue(customFull.colorLut)
        assertTrue(customFull.gamut)
        assertTrue(customFull.crt)
    }

    @Test
    fun colorLutGeneratorProducesValid17CubeAndPreservesBlack() {
        ColorLutMode.entries.forEach { mode ->
            val bytes = ColorLutGenerator.generateRgb8(mode)
            assertEquals(ColorLutGenerator.BYTE_COUNT, bytes.size)
            assertEquals(0, bytes[0].toInt() and 0xFF)
            assertEquals(0, bytes[1].toInt() and 0xFF)
            assertEquals(0, bytes[2].toInt() and 0xFF)
        }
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
            for (row in 0..2) {
                val sum = m[row] + m[3 + row] + m[6 + row]
                assertEquals("mode=$mode row=$row white preservation", 1.0f, sum, 0.01f)
            }
        }
    }

    // ---- FEAT-022 A4 : écran partagé avant/après ----

    @Test
    fun compareBaselineReplacesOnlyAnime4kUpscale() {
        val up = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_UPSCALE).copy(compareSplit = true)
        assertTrue(up.showsCompareSplit)
        val left = up.compareBaseline()
        assertEquals(UpscaleMode.BICUBIC_AR, left.upscaleMode)
        assertFalse(left.compareSplit)
        // Tout le reste identique
        assertEquals(up.copy(upscaleMode = UpscaleMode.BICUBIC_AR, compareSplit = false), left)

        for (mode in listOf(UpscaleMode.ANIME4K_AUTO, UpscaleMode.ANIME4K_FAST, UpscaleMode.ANIME4K_CNN, UpscaleMode.ANIME4K_RESTORE_CNN)) {
            assertTrue(mode.isAnime4k)
            assertEquals(UpscaleMode.BICUBIC_AR, up.copy(upscaleMode = mode).compareBaseline().upscaleMode)
        }
    }

    @Test
    fun compareSplitInactiveWithoutAnime4kOrInDvdMenu() {
        val soft = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT).copy(compareSplit = true)
        assertFalse(soft.showsCompareSplit)
        assertEquals(soft.upscaleMode, soft.compareBaseline().upscaleMode)
        val up = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_UPSCALE).copy(compareSplit = true)
        assertFalse(up.forDvdMenu().compareSplit)
        assertFalse(up.forDvdMenu().showsCompareSplit)
        // Interrupteur Upscaling coupé : plus d'Anime4K -> écran partagé sans objet
        assertFalse(up.applyToggles(VideoFilterToggles(upscale = false)).showsCompareSplit)
        // Défaut : désactivé (non mémorisé)
        assertFalse(VideoFilterConfig().compareSplit)
    }

    @Test
    fun restoreModeStorageAndPresets() {
        assertEquals(UpscaleMode.ANIME4K_RESTORE_CNN, UpscaleMode.fromStorageName("ANIME4K_RESTORE_CNN"))
        assertEquals(UpscaleMode.ANIME4K_AUTO, VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_UPSCALE).upscaleMode)
        assertTrue(VideoFilterConfig().copy(upscaleMode = UpscaleMode.ANIME4K_RESTORE_CNN).needsMultiPassUpscale)
        assertFalse(UpscaleMode.FSR.isAnime4k)
    }

    @Test
    fun dbzDefaultPresetIsPurist() {
        // FEAT-025 (demande du PE, 2026-12-13) : Puriste par défaut pour les DVD DBZ, sur tous les appareils
        assertEquals(VideoFilterPreset.PURIST, VideoFilterPreset.defaultFor(isDbz = true))
        assertEquals(VideoFilterPreset.TV_SERIES, VideoFilterPreset.defaultFor(isDbz = false))
        assertTrue(VideoFilterConfig.fromPreset(VideoFilterPreset.defaultFor(isDbz = true)).isPassthrough)
        // Un profil déjà choisi reste lu tel quel (migration des anciens noms inchangée)
        assertEquals(VideoFilterPreset.ANIME_90S_SOFT, VideoFilterPreset.fromStorageName("ANIME_90S_SOFT"))
        assertEquals(null, VideoFilterPreset.fromStorageName(null))
    }

    // ---- FEAT-029 A1 : profil « Anime 90s Léger » (une seule passe) ----

    @Test
    fun lightPresetIsStoredAndReadBackUnderItsNameFeat029() {
        assertEquals("ANIME_90S_LIGHT", VideoFilterPreset.ANIME_90S_LIGHT.name)
        assertEquals(VideoFilterPreset.ANIME_90S_LIGHT, VideoFilterPreset.fromStorageName("ANIME_90S_LIGHT"))
        assertEquals("Anime 90s Léger", VideoFilterPreset.ANIME_90S_LIGHT.displayName)
        assertTrue(VideoFilterPreset.ANIME_90S_LIGHT.isDbzSpecific)
        // Un nom inconnu (ex. un profil d'un APK plus récent lu par un ancien) reste null -> profil par défaut
        assertNull(VideoFilterPreset.fromStorageName("ANIME_90S_PROFIL_INCONNU"))
        // FEAT-025 S8 inchangé : défaut des DVD DBZ = Puriste
        assertEquals(VideoFilterPreset.PURIST, VideoFilterPreset.defaultFor(isDbz = true))
        assertEquals(VideoFilterPreset.TV_SERIES, VideoFilterPreset.defaultFor(isDbz = false))
    }

    @Test
    fun lightPresetValuesAreFixedAndOnePassFeat029() {
        val l = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_LIGHT)
        assertTrue(l.isSinglePass)
        assertFalse(l.isPassthrough)
        assertFalse(l.needsPreprocessPass)
        assertFalse(l.needsMultiPassUpscale)
        // Filtres du Léger
        assertEquals(0.40f, l.casStrength, 1e-6f)
        assertEquals(1.02f, l.gamma, 1e-6f)
        assertEquals(-0.01f, l.blackLift, 1e-6f)
        assertEquals(1.03f, l.saturation, 1e-6f)
        assertEquals(1f, l.redGain, 0f)
        assertEquals(1f, l.greenGain, 0f)
        assertEquals(1f, l.blueGain, 0f)
        assertEquals(GamutMode.NTSC_SMPTE_C, l.gamut)
        assertEquals(0.02f, l.overscanX, 1e-6f)
        assertEquals(0.02f, l.overscanY, 1e-6f)
        // Filtres absents (S5)
        assertEquals(UpscaleMode.BILINEAR, l.upscaleMode)
        assertEquals(0f, l.debandStrength, 0f)
        assertEquals(0f, l.deblockStrength, 0f)
        assertEquals(0f, l.chromaSharpen, 0f)
        assertEquals(ColorLutMode.OFF, l.colorLut)
        assertEquals(0f, l.scanlineStrength, 0f)
        assertEquals(0f, l.crtMaskStrength, 0f)
        assertEquals(0f, l.crtHalation, 0f)
        // DVD DBZ progressifs (FEAT-026) : pas de désentrelacement propre au profil
        assertEquals(DeinterlaceMode.OFF, l.deinterlace)
        // Seul le Léger est en une passe
        VideoFilterPreset.entries.filter { it != VideoFilterPreset.ANIME_90S_LIGHT }
            .forEach { assertFalse(it.name, VideoFilterConfig.fromPreset(it).isSinglePass) }
    }

    @Test
    fun lightPresetTogglesFeat029S4S5() {
        val l = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_LIGHT)
        // Interrupteurs proposés : netteté (CAS), couleur (LUT), gamut, overscan ; les autres grisés
        assertEquals(
            VideoFilterToggles(
                upscale = false, antiRinging = false, cas = true, deband = false, deblock = false,
                chromaSharpen = false, colorLut = true, gamut = true, overscan = true, crt = false,
            ),
            l.applicableToggles(),
        )
        assertEquals(l, l.applyToggles(VideoFilterToggles.ALL_ON))
        // Couleur coupée : point noir, gamma, saturation neutres ; le reste intact
        val noColor = l.applyToggles(VideoFilterToggles.ALL_ON.copy(colorLut = false))
        assertEquals(1f, noColor.gamma, 0f)
        assertEquals(0f, noColor.blackLift, 0f)
        assertEquals(1f, noColor.saturation, 0f)
        assertEquals(GamutMode.NTSC_SMPTE_C, noColor.gamut)
        assertEquals(0.40f, noColor.casStrength, 1e-6f)
        assertFalse(noColor.isPassthrough)
        // Tout coupé : rendu identique à Puriste
        assertTrue(l.applyToggles(VideoFilterToggles.ALL_OFF).isPassthrough)
    }

    @Test
    fun otherPresetsTogglesUnchangedByFeat029S7() {
        // La couleur coupée ne neutralise gamma/saturation que dans le Léger (comportement d'avant FEAT-029 ailleurs)
        val softNoColor = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT)
            .applyToggles(VideoFilterToggles.ALL_ON.copy(colorLut = false))
        assertEquals(1.02f, softNoColor.gamma, 1e-6f)
        assertEquals(1.02f, softNoColor.saturation, 1e-6f)
        assertFalse(VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT)
            .applyToggles(VideoFilterToggles.ALL_OFF).isPassthrough)
        // TV Series : gamma 1,01 sans LUT ni gain -> interrupteur couleur toujours grisé
        assertFalse(VideoFilterConfig.fromPreset(VideoFilterPreset.TV_SERIES).applicableToggles().colorLut)
        assertFalse(VideoFilterConfig.fromPreset(VideoFilterPreset.CUSTOM, CustomVideoProfile()).applicableToggles().colorLut)
    }
}
