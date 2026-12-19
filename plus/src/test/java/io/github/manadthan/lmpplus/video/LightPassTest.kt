package io.github.manadthan.lmpplus.video

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/** FEAT-029 / FEAT-029b : profil « Anime 90s Léger » (chemin de rendu en deux passes légères, uniforms, shaders). */
class LightPassTest {

    private val light = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_LIGHT)

    /** Les 10 interrupteurs de [VideoFilterToggles] selon les bits de [mask] (1024 combinaisons). */
    private fun toggles(mask: Int) = VideoFilterToggles(
        upscale = mask and 1 != 0,
        antiRinging = mask and 2 != 0,
        cas = mask and 4 != 0,
        deband = mask and 8 != 0,
        deblock = mask and 16 != 0,
        chromaSharpen = mask and 32 != 0,
        colorLut = mask and 64 != 0,
        gamut = mask and 128 != 0,
        overscan = mask and 256 != 0,
        crt = mask and 512 != 0,
    )

    private val noMultiPass: () -> Boolean = { fail("le chemin multi-passes ne doit pas être évalué"); false }

    // ---- A2 : choix du chemin de rendu ----

    @Test
    fun lightIsOnePassForEveryToggleCombinationAndPassthroughWhenAllItsFiltersAreOff() {
        for (mask in 0 until 1024) {
            val t = toggles(mask)
            val cfg = light.applyToggles(t)
            val anyLightFilter = t.cas || t.colorLut || t.gamut || t.overscan
            val expected = if (anyLightFilter) RenderPath.LIGHT else RenderPath.PASSTHROUGH
            assertEquals("interrupteurs $t", expected, RenderPathPlan.choose(cfg, lightProgramOk = true, multiPassOk = noMultiPass))
        }
    }

    @Test
    fun lightAllOffIsPuristPassthrough() {
        val off = light.applyToggles(VideoFilterToggles.ALL_OFF)
        assertTrue(off.isPassthrough)
        assertEquals(RenderPath.PASSTHROUGH, RenderPathPlan.choose(off, lightProgramOk = true, multiPassOk = noMultiPass))
    }

    @Test
    fun dvdMenuStaysOnePass() {
        val menu = light.forDvdMenu()
        assertEquals(0f, menu.overscanX, 0f)
        assertEquals(RenderPath.LIGHT, RenderPathPlan.choose(menu, lightProgramOk = true, multiPassOk = noMultiPass))
        // S6 : le recadrage SMPTE est coupé dans les menus, le chemin reste une passe
        val smpte = light.copy(smpteCrop = true).forDvdMenu()
        assertFalse(smpte.smpteCrop)
        assertEquals(RenderPath.LIGHT, RenderPathPlan.choose(smpte, lightProgramOk = true, multiPassOk = noMultiPass))
    }

    @Test
    fun lightProgramMissingFallsBackToPassthroughS8() {
        assertEquals(RenderPath.PASSTHROUGH, RenderPathPlan.choose(light, lightProgramOk = false, multiPassOk = noMultiPass))
    }

    // ---- FEAT-029b A1 : deux passes légères, FBO à la définition du DVD ----

    @Test
    fun lightNeedsItsDvdResolutionFboAndFallsBackToPassthroughWithoutItS6() {
        var asked = 0
        assertEquals(RenderPath.LIGHT, RenderPathPlan.choose(light, lightProgramOk = true,
            lightFboOk = { asked++; true }, multiPassOk = noMultiPass))
        assertEquals(1, asked)
        assertEquals(RenderPath.PASSTHROUGH, RenderPathPlan.choose(light, lightProgramOk = true,
            lightFboOk = { false }, multiPassOk = noMultiPass))
        // Programme absent : le FBO n'est pas alloué pour rien
        assertEquals(RenderPath.PASSTHROUGH, RenderPathPlan.choose(light, lightProgramOk = false,
            lightFboOk = { fail("FBO alloué sans programme"); true }, multiPassOk = noMultiPass))
    }

    @Test
    fun lightFboIsNeverAskedForOtherProfilesOrWhenEverythingIsOff() {
        val never: () -> Boolean = { fail("FBO du Léger évalué hors Léger"); true }
        assertEquals(RenderPath.PASSTHROUGH, RenderPathPlan.choose(light.applyToggles(VideoFilterToggles.ALL_OFF),
            lightProgramOk = true, lightFboOk = never, multiPassOk = noMultiPass))
        assertEquals(RenderPath.PASSTHROUGH, RenderPathPlan.choose(VideoFilterConfig.fromPreset(VideoFilterPreset.PURIST),
            lightProgramOk = true, lightFboOk = never, multiPassOk = noMultiPass))
        for (p in VideoFilterPreset.entries - VideoFilterPreset.PURIST - VideoFilterPreset.ANIME_90S_LIGHT) {
            assertEquals(p.name, RenderPath.MULTI_PASS, RenderPathPlan.choose(VideoFilterConfig.fromPreset(p),
                lightProgramOk = true, lightFboOk = never) { true })
        }
    }

    @Test
    fun everyLightToggleCombinationWithAFilterUsesTheTwoLightPasses() {
        for (mask in 0 until 1024) {
            val t = toggles(mask)
            val cfg = light.applyToggles(t)
            val anyLightFilter = t.cas || t.colorLut || t.gamut || t.overscan
            assertEquals("interrupteurs $t", if (anyLightFilter) RenderPath.LIGHT else RenderPath.PASSTHROUGH,
                RenderPathPlan.choose(cfg, lightProgramOk = true, lightFboOk = { true }, multiPassOk = noMultiPass))
        }
    }

    @Test
    fun otherPresetsKeepTheirPathS7() {
        val purist = VideoFilterConfig.fromPreset(VideoFilterPreset.PURIST)
        assertEquals(RenderPath.PASSTHROUGH, RenderPathPlan.choose(purist, lightProgramOk = true, multiPassOk = noMultiPass))
        for (p in VideoFilterPreset.entries - VideoFilterPreset.PURIST - VideoFilterPreset.ANIME_90S_LIGHT) {
            val cfg = VideoFilterConfig.fromPreset(p)
            assertFalse(p.name, cfg.isSinglePass)
            assertEquals(p.name, RenderPath.MULTI_PASS, RenderPathPlan.choose(cfg, lightProgramOk = true) { true })
            assertEquals(p.name, RenderPath.MULTI_PASS, RenderPathPlan.choose(cfg, lightProgramOk = false) { true })
            // FBO ou shader de la chaîne indisponible : passthrough, comme avant FEAT-029
            assertEquals(p.name, RenderPath.PASSTHROUGH, RenderPathPlan.choose(cfg, lightProgramOk = true) { false })
        }
        // Anime 90s Soft, tous ses interrupteurs coupés : gamma/saturation du profil restent -> chaîne multi-passes
        val softOff = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT).applyToggles(VideoFilterToggles.ALL_OFF)
        assertFalse(softOff.isPassthrough)
        assertEquals(RenderPath.MULTI_PASS, RenderPathPlan.choose(softOff, lightProgramOk = true) { true })
    }

    // ---- Valeurs des uniforms de light.frag ----

    @Test
    fun uniformsOfTheDefaultLightProfile() {
        val p = LightPassParams.from(light)
        assertEquals(0.40f, p.sharpen, 1e-6f)
        assertTrue(p.useColor)
        assertEquals(1.02f, p.gamma, 1e-6f)
        assertEquals(-0.01f, p.blackLift, 1e-6f)
        assertEquals(1.03f, p.saturation, 1e-6f)
        assertEquals(GamutMode.NTSC_SMPTE_C, p.gamut)
        assertTrue(p.useGamut)
        assertEquals(LightPassParams.DITHER, p.dither, 1e-6f)
        assertEquals(0.02f, p.overscanX, 1e-6f)
        assertEquals(0.02f, p.overscanY, 1e-6f)
    }

    @Test
    fun uniformsFollowTheToggles() {
        val noSharpen = LightPassParams.from(light.applyToggles(VideoFilterToggles.ALL_ON.copy(cas = false)))
        assertEquals(0f, noSharpen.sharpen, 0f)
        assertTrue(noSharpen.useColor)

        val noColor = LightPassParams.from(light.applyToggles(VideoFilterToggles.ALL_ON.copy(colorLut = false, gamut = false)))
        assertFalse(noColor.useColor)
        assertFalse(noColor.useGamut)
        assertEquals("ni couleur ni gamut : pas de dithering", 0f, noColor.dither, 0f)
        assertEquals(0.40f, noColor.sharpen, 1e-6f)

        val gamutOnly = LightPassParams.from(light.applyToggles(VideoFilterToggles.ALL_ON.copy(colorLut = false)))
        assertFalse(gamutOnly.useColor)
        assertTrue(gamutOnly.useGamut)
        assertEquals(LightPassParams.DITHER, gamutOnly.dither, 1e-6f)

        val noOverscan = LightPassParams.from(light.applyToggles(VideoFilterToggles.ALL_ON.copy(overscan = false)))
        assertEquals(0f, noOverscan.overscanX, 0f)
        assertEquals(0f, noOverscan.overscanY, 0f)
    }

    @Test
    fun overscanIsComposedInTextureSpaceLikePreprocess() {
        val identity = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)
        val p = LightPassParams.from(light)
        val m = p.texMatrix(identity)
        // preprocess.frag : uv × (1 − 2o) + o
        assertArrayEquals(floatArrayOf(0.02f, 0.02f), apply(m, 0f, 0f), 1e-6f)
        assertArrayEquals(floatArrayOf(0.98f, 0.98f), apply(m, 1f, 1f), 1e-6f)
        // Avec la matrice de la SurfaceTexture (retournement vertical) et le rognage SMPTE (FEAT-027) : overscan
        // appliqué après eux, dans l'espace de texture, comme preprocess.frag sur vTexCoord
        val flip = floatArrayOf(1f, 0f, 0f, 0f, 0f, -1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 1f, 0f, 1f)
        val base = LightPassParams.multiply(flip, SmpteCrop.cropMatrix(6f / 720f))
        val composed = p.texMatrix(base)
        for ((u, v) in listOf(0f to 0f, 1f to 1f, 0.3f to 0.7f)) {
            val t = apply(base, u, v)
            val expected = floatArrayOf(t[0] * 0.96f + 0.02f, t[1] * 0.96f + 0.02f)
            assertArrayEquals(expected, apply(composed, u, v), 1e-6f)
        }
        // Sans overscan (menus) : matrice de base inchangée
        assertArrayEquals(base, LightPassParams.from(light.forDvdMenu()).texMatrix(base), 0f)
        // Variante sans allocation du thread GL : même résultat
        val out = FloatArray(16)
        p.texMatrixInto(base, out)
        assertArrayEquals(composed, out, 0f)
        assertArrayEquals(GamutMode.NTSC_SMPTE_C.matrix3x3ColumnMajor(), p.gamutMatrix, 0f)
    }

    private fun apply(m: FloatArray, u: Float, v: Float) =
        floatArrayOf(m[0] * u + m[4] * v + m[12], m[1] * u + m[5] * v + m[13])

    // ---- Shaders : passe source au plus 5 lectures de la texture externe (FEAT-029 §5, FEAT-029b A2) ----

    @Test
    fun lightSourceShaderReadsTheExternalTextureAtMostFiveTimes() {
        val f = File("src/main/assets/shaders/light.frag")
        assertTrue("asset absent : ${f.absolutePath}", f.isFile)
        val code = f.readLines().joinToString("\n") { it.substringBefore("//") }
        assertTrue(code.trimStart().startsWith("#version 300 es"))
        assertTrue("texture externe de libVLC", "samplerExternalOES uTexture" in code)
        assertFalse("aucune autre texture (FBO, LUT 3D)", Regex("""\bsampler(2D|3D)\b""").containsMatchIn(code))
        val reads = Regex("""\btexture\s*\(""").findAll(code).count()
        assertTrue("lectures de texture : $reads", reads in 1..5)
        // Uniforms attendus par GlVideoFilterView.drawLight
        for (u in listOf("uTexelStep", "uSharpen", "uUseColor", "uColorGain", "uBlackLift", "uGamma", "uSaturation",
                         "uUseGamut", "uGamutMatrix", "uDitherStrength")) {
            assertTrue(u, Regex("""uniform\s+\w+\s+$u\s*;""").containsMatchIn(code))
        }
    }

    /** FEAT-029b A2 : la passe écran lit le FBO **une seule fois** par pixel (bilinéaire matériel), sans dithering. */
    @Test
    fun lightScreenShaderReadsTheFboOncePerPixel() {
        val f = File("src/main/assets/shaders/light_screen.frag")
        assertTrue("asset absent : ${f.absolutePath}", f.isFile)
        val code = f.readLines().joinToString("\n") { it.substringBefore("//") }
        assertTrue(code.trimStart().startsWith("#version 300 es"))
        assertTrue("FBO de la passe source", Regex("""uniform\s+sampler2D\s+uTexture\s*;""").containsMatchIn(code))
        assertFalse("pas de texture externe", "samplerExternalOES" in code)
        assertFalse("pas d'autre texture", Regex("""\bsampler3D\b""").containsMatchIn(code))
        assertEquals("lectures de texture", 1, Regex("""\b(texture|texelFetch|textureLod|textureGrad)\s*\(""").findAll(code).count())
        assertFalse("sans dithering (Tab S3 APK 259 : 5,4 ms contre 1,5 ms pour Puriste)",
            "uDitherStrength" in code || "hash" in code)
    }
}
