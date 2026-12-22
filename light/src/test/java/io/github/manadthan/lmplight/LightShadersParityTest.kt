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

    @Test fun lightFragMatchesPlusShader() {
        val light = findFile("light/src/main/assets/shaders/light.frag").readText()
        val plus = findFile("plus/src/main/assets/shaders/light.frag").readText()
            .replace(Regex("""^#extension GL_OES_EGL_image_external_essl3 : require\s*$""", RegexOption.MULTILINE), "")
            .replace("samplerExternalOES", "sampler2D")
        assertEquals("light.frag de Light doit être identique à celui de Plus",
            stripCommentsAndBlank(plus), stripCommentsAndBlank(light))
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
    }

    @Test fun anime90sShadersPresentAndMediump() {
        val src = findFile("light/src/main/assets/shaders/anime90s_source.frag").readText()
        val up = findFile("light/src/main/assets/shaders/anime90s_upscale2x.frag").readText()
        assertTrue("anime90s_source.frag doit utiliser mediump", src.contains("precision mediump float;"))
        assertTrue("anime90s_upscale2x.frag doit utiliser mediump", up.contains("precision mediump float;"))
        for (u in listOf("uTexture", "uSourceSize", "uTexelStep", "uDeblockStrength", "uDebandStrength", "uChromaSharpen", "uGamutMatrix")) {
            assertTrue("uniform $u manquant dans anime90s_source.frag", src.contains(u))
        }
        for (u in listOf("uTexture", "uSourceSize")) {
            assertTrue("uniform $u manquant dans anime90s_upscale2x.frag", up.contains(u))
        }
    }
}
