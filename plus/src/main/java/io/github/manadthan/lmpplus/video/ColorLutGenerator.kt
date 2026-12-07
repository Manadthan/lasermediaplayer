package io.github.manadthan.lmpplus.video

import kotlin.math.roundToInt

/**
 * Générateur procédural de tables 3D LUT (17×17×17, RGB8) pour OpenGL ES 3.0 (GL_TEXTURE_3D).
 *
 * Pur Kotlin (sans dépendance Android) afin d'être testable directement sur JVM.
 * Disposition mémoire conforme à OpenGL glTexImage3D(GL_TEXTURE_3D, ..., GL_RGB, GL_UNSIGNED_BYTE) :
 *   index = ((b * SIZE + g) * SIZE + r) * 3
 */
object ColorLutGenerator {

    const val SIZE = 17
    const val BYTE_COUNT = SIZE * SIZE * SIZE * 3

    fun generateRgb8(mode: ColorLutMode): ByteArray {
        val out = ByteArray(BYTE_COUNT)
        val maxIdx = (SIZE - 1).toFloat()
        var offset = 0
        for (bi in 0 until SIZE) {
            val b = bi / maxIdx
            for (gi in 0 until SIZE) {
                val g = gi / maxIdx
                for (ri in 0 until SIZE) {
                    val r = ri / maxIdx
                    val (or, og, ob) = transform(mode, r, g, b)
                    out[offset++] = toByte(or)
                    out[offset++] = toByte(og)
                    out[offset++] = toByte(ob)
                }
            }
        }
        return out
    }

    internal fun transform(mode: ColorLutMode, r: Float, g: Float, b: Float): Triple<Float, Float, Float> =
        when (mode) {
            ColorLutMode.OFF -> Triple(r, g, b)
            ColorLutMode.DRAGON_BOX_NEUTRAL -> dragonBoxNeutral(r, g, b)
            ColorLutMode.DRAGON_BOX_BROADCAST -> dragonBoxBroadcast(r, g, b)
            ColorLutMode.CINEMA_WARM -> cinemaWarm(r, g, b)
        }

    /**
     * Correction non linéaire de la dérive verte/jaune des masters 16 mm Dragon Box (Pony Canyon) :
     * - Les noirs profonds restent intacts (évite la teinte magenta dans les ombres et traits noirs).
     * - Le canal vert est abaissé surtout dans les tons moyens et hautes lumières (où le télécinéma dérive).
     * - Le bleu est légèrement remonté dans les hautes lumières (ciels, nuages, blancs des yeux).
     * - Légère protection des tons chair (r > g > b).
     */
    private fun dragonBoxNeutral(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        val luma = (0.2126f * r + 0.7152f * g + 0.0722f * b).coerceIn(0f, 1f)
        // Cloche douce : 0 dans le noir pur, pic dans les tons moyens-clairs (0.35..0.85)
        val midHigh = smoothstep(0.06f, 0.45f, luma)
        val highlight = smoothstep(0.40f, 0.95f, luma)

        // Détection douce des tons chair pour éviter un excès de rose
        val skinWeight = ((r - g) * 2.5f).coerceIn(0f, 1f) * ((g - b) * 2.5f).coerceIn(0f, 1f)

        val nr = r * (1f + 0.018f * midHigh - 0.012f * skinWeight)
        val ng = g * (1f - 0.052f * midHigh - 0.010f * highlight)
        val nb = b * (1f + 0.032f * midHigh + 0.024f * highlight)
        return Triple(nr.coerceIn(0f, 1f), ng.coerceIn(0f, 1f), nb.coerceIn(0f, 1f))
    }

    /**
     * Profil Broadcast TV japonais 90s pour Dragon Box :
     * part de la neutralisation Dragon Box et ajoute un léger contraste filmique en S
     * ainsi qu'une vibrance douce sur les couleurs primaires (gi orange/bleu, auras).
     */
    private fun dragonBoxBroadcast(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        val (nr, ng, nb) = dragonBoxNeutral(r, g, b)
        val cr = sCurve(nr, 0.08f)
        val cg = sCurve(ng, 0.08f)
        val cb = sCurve(nb, 0.08f)
        val luma = 0.2126f * cr + 0.7152f * cg + 0.0722f * cb
        val sat = 1.07f
        return Triple(
            (luma + (cr - luma) * sat).coerceIn(0f, 1f),
            (luma + (cg - luma) * sat).coerceIn(0f, 1f),
            (luma + (cb - luma) * sat).coerceIn(0f, 1f),
        )
    }

    /**
     * Profil neutre Cinéma / Live-Action (D65) :
     * aucune correction verte Dragon Box ; micro-courbe de contraste pour la profondeur sur AMOLED
     * tout en préservant strictement les tons chair (Spin City, films, séries TV).
     */
    private fun cinemaWarm(r: Float, g: Float, b: Float): Triple<Float, Float, Float> {
        val cr = sCurve(r, 0.05f)
        val cg = sCurve(g, 0.05f)
        val cb = sCurve(b, 0.05f)
        val high = smoothstep(0.55f, 1.0f, (cr + cg + cb) / 3f)
        return Triple(
            (cr * (1f + 0.008f * high)).coerceIn(0f, 1f),
            cg.coerceIn(0f, 1f),
            (cb * (1f - 0.008f * high)).coerceIn(0f, 1f),
        )
    }

    private fun sCurve(x: Float, amount: Float): Float {
        val clamped = x.coerceIn(0f, 1f)
        val curved = clamped * clamped * (3f - 2f * clamped)
        return clamped + (curved - clamped) * amount
    }

    private fun smoothstep(edge0: Float, edge1: Float, x: Float): Float {
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    private fun toByte(v: Float): Byte =
        (v.coerceIn(0f, 1f) * 255f).roundToInt().coerceIn(0, 255).toByte()
}
