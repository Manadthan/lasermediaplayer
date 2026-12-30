package io.github.manadthan.lmplight

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * FEAT-030e Q3 / A3 — vérifie que les shaders du profil « Léger » copiés dans `:light` sont identiques à ceux de
 * `:plus` (hormis `samplerExternalOES` -> `sampler2D` pour le FBO RGBA8 de Light), sans toucher au module `:plus`.
 */
class LightShadersParityTest {
    private fun findFile(rel: String): File =
        listOf(File(rel), File("..", rel)).first { it.isFile }

    private fun stripCommentsAndBlank(src: String): String = src.lineSequence()
        .map { it.substringBefore("//").trim() }
        .filter { it.isNotEmpty() }
        .joinToString("\n")

    /** FEAT-030e / FEAT-093 S2 — light.frag optimisé mediump + pow fusionné (sans toucher plus/). */
    @Test fun lightFragHasExpectedUniformsAndMediump() {
        val light = findFile("light/src/main/assets/shaders/light.frag").readText()
        assertTrue("light.frag doit utiliser mediump (FEAT-093 S2)", light.contains("precision mediump float;"))
        assertTrue("coordonnées vTexCoord en highp", light.contains("in highp vec2 vTexCoord;"))
        for (u in listOf("uTexture", "uTexelStep", "uSharpen", "uUseColor", "uColorGain", "uBlackLift", "uGamma", "uSaturation", "uUseGamut", "uGamutMatrix", "uDitherStrength")) {
            assertTrue("uniform $u manquant dans light.frag", light.contains(u))
        }
        assertTrue("pow gamut+gamma fusionné (FEAT-093 S2)", light.contains("uGamma : 1.0) / 2.2"))
    }

    @Test fun lightScreenFragMatchesPlusShaderByteForByte() {
        val light = findFile("light/src/main/assets/shaders/light_screen.frag").readText()
        val plus = findFile("plus/src/main/assets/shaders/light_screen.frag").readText()
        assertEquals("light_screen.frag de Light doit être identique à celui de Plus", plus, light)
    }

    @Test fun yuvAndVertexShadersPresentWithExpectedUniforms() {
        val vert = findFile("light/src/main/assets/shaders/light_vertex.vert").readText()
        val yuv = findFile("light/src/main/assets/shaders/yuv_render.frag").readText()
        assertTrue(vert.contains("uniform mat4 uTexMatrix"))
        for (u in listOf("uTexY", "uTexU", "uTexV", "uColorMatrix", "uSourceSize", "uDeinterlace")) {
            assertTrue("uniform $u manquant dans yuv_render.frag", yuv.contains(u))
        }
        val motion = findFile("light/src/main/assets/shaders/yuv_motion.frag").readText()
        for (u in listOf("uPrevY", "uPrevU", "uPrevV", "uMotion")) assertTrue("uniform $u manquant dans yuv_render.frag", yuv.contains(u))
        for (u in listOf("uTexY", "uPrevY", "uSourceSize")) assertTrue("uniform $u manquant dans yuv_motion.frag", motion.contains(u))
        assertTrue("#version seul sur la 1re ligne : #define HISTORY est inséré après", yuv.startsWith("#version 300 es\n"))
        assertTrue("yuv_render.frag doit utiliser mediump (Adreno 530)", yuv.contains("precision mediump float;"))
        assertTrue("FEAT-094 S2 : alignement chroma MPEG-2 4:2:0 cosited", yuv.contains("vTexCoord.x + 0.5 / uSourceSize.x"))
    }

    /** FEAT-095 — poids de l'ELA en highp : leur plancher (0.00002) n'existe pas en mediump, un GPU peut le lire comme 0 (0/0 sur un aplat). */
    @Test fun elaWeightsAreHighp() {
        val yuv = findFile("light/src/main/assets/shaders/yuv_render.frag").readText()
        // deux reconstructions : celle de l'image suivante, puis celle des autres programmes
        val (next, plain) = yuv.split("float ela(").drop(1).map { it.substringBefore("\n}") }
        for (v in listOf("d0", "c0", "c1", "c2", "w0", "w1", "w2", "num", "den", "y")) assertTrue("$v doit être highp dans ela() NEXT", next.contains("highp float $v ="))
        for (v in listOf("d0", "d1", "d2", "d3", "d4", "w0", "w1", "w2", "w3", "w4", "num", "den")) assertTrue("$v doit être highp dans ela()", plain.contains("highp float $v ="))
        assertTrue(yuv.contains("highp float weightOf(highp float cost)"))
    }

    /** FEAT-099 — l'image suivante : variantes `NEXT` des trois passes, noms lus par LightVideoView et la page web. */
    @Test fun nextImageVariantsDeclareTheirUniforms() {
        fun variant(name: String) = findFile("light/src/main/assets/shaders/$name").readText().also {
            assertTrue("$name : variante NEXT absente", it.startsWith("#version 300 es\n") && it.contains("#ifdef NEXT"))
        }
        val yuv = variant("yuv_render.frag"); val motion = variant("yuv_motion.frag"); val grain = variant("grain_temporal.frag")
        for (u in listOf("uNextY", "uNextU", "uNextV", "uKeptFirst")) assertTrue(u, Regex("uniform [^;]*\\b$u;").containsMatchIn(yuv))
        for (u in listOf("uNextY", "uDeinterlace")) assertTrue(u, Regex("uniform [^;]*\\b$u;").containsMatchIn(motion))
        for (u in listOf("uNextY", "uNextU", "uNextV", "uColorMatrix", "uNextRow", "uChromaShift", "uAhead")) assertTrue(u, Regex("uniform [^;]*\\b$u;").containsMatchIn(grain))
    }

    /** FEAT-046 / FEAT-094 S4 — historique 10 bits en highp et seuils luma/chroma séparés. */
    @Test fun grainShaderReadsItsHistoryInHighp() {
        val grain = findFile("light/src/main/assets/shaders/grain_temporal.frag").readText()
        for (u in listOf("uTexture", "uHistory")) assertTrue(grain.contains("uniform highp sampler2D $u;"))
        for (u in listOf("uTexelStep", "uStrength", "ZONE_STILL_Y", "ZONE_STILL_C")) assertTrue("symbole $u manquant dans grain_temporal.frag", grain.contains(u))
    }

    @Test fun anime90sShadersPresentAndMediump() {
        val src = findFile("light/src/main/assets/shaders/anime90s_source.frag").readText()
        val up = findFile("light/src/main/assets/shaders/anime90s_upscale2x.frag").readText()
        assertTrue("anime90s_source.frag doit utiliser mediump", src.contains("precision mediump float;"))
        assertTrue("anime90s_upscale2x.frag doit utiliser mediump", up.contains("precision mediump float;"))
        for (u in listOf("uTexture", "uSourceSize", "uTexelStep", "uDeblockStrength", "uDebandStrength", "#ifdef WIDE", "#ifdef VERTICAL", "uVertical", "uChromaSharpen", "uGamutMatrix", "uBt709", "dirWeight", "uHasQuant", "uQuant", "uQuantRow")) {
            assertTrue("uniform/symbole $u manquant dans anime90s_source.frag", src.contains(u))
        }
        assertTrue("FEAT-096 S1 : drapeau d'arête dans alpha", src.contains("fragColor = vec4(col, edgeFlag);"))
        assertTrue("FEAT-096 S2 : pow gamut+gamma fusionné", src.contains("uGamma : 1.0) / 2.2"))
        for (u in listOf("uTexture", "uSourceSize")) {
            assertTrue("uniform $u manquant dans anime90s_upscale2x.frag", up.contains(u))
        }
        assertTrue("FEAT-096 S1 : early-out aplat 1 lecture", up.contains("if (mcSample.a < 0.01)"))
        assertTrue("FEAT-096 S1 : pas de clamp UV redondant dans upscale2x", !up.contains("clamp(vTexCoord"))
    }

    /** FEAT-106 — « Film / série » : netteté sans lissage, FSR repris de Plus sans copie, licence jointe, noms lus par LightVideoView. */
    @Test fun filmShadersDeclareTheirUniforms() {
        val film = findFile("light/src/main/assets/shaders/film_sharpen.frag").readText()
        for (u in listOf("uTexture", "uTexelStep", "uAmount", "uRadius", "uOver", "uUseGamut", "uGamutMatrix")) assertTrue(u, Regex("uniform [^;]*\\b$u;").containsMatchIn(film))
        assertTrue("écarts de l'ordre du grain (2/1000) : highp", film.contains("precision highp float;"))
        val fsr = findFile("plus/src/main/assets/shaders/fsr_easu.frag").readText()
        for (u in listOf("uInputTex", "uSourceSize")) assertTrue(u, Regex("uniform [^;]*\\b$u;").containsMatchIn(fsr))
        assertTrue("fsr_easu.frag doit rester copié au build", !File(findFile("light/src/main/assets/shaders/film_sharpen.frag").parentFile, "fsr_easu.frag").exists())
        assertTrue(findFile("light/src/main/assets/licenses/AMD-FSR-LICENSE.txt").readText().contains("Advanced Micro Devices, Inc."))
    }
}
