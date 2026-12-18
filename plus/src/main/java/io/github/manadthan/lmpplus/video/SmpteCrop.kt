package io.github.manadthan.lmpplus.video

import kotlin.math.abs

/**
 * FEAT-027 : proportions exactes des DVD (SMPTE RP 187-1995). Sur une source de 720 colonnes, seules les 708
 * centrales forment l'image du rapport déclaré (4:3 ou 16:9) avec le pixel SMPTE (160:177 en NTSC 4:3) ; les
 * 6 colonnes de chaque côté sont la marge que masquait un téléviseur. Rogner ces 6 colonnes puis afficher au rapport
 * déclaré donne le bon pixel : 708 × 160/177 = 640 = 720 × 8/9. Logique pure, testée sur JVM.
 */
object SmpteCrop {
    /** Colonnes rognées de chaque côté d'une source de 720. */
    const val SIDE_COLUMNS = 6
    private const val DVD_WIDTH = 720

    /**
     * Part de la largeur à rogner de chaque côté (0 : aucun rognage). [aspect] = rapport d'image affiché
     * (largeur × SAR / hauteur, comme le lecteur). Rognage seulement pour une source de 720 colonnes à pixel non carré
     * (DVD NTSC/PAL, 4:3 ou 16:9) ; jamais pour 704 colonnes (déjà la zone utile), un VCD, un fichier à pixel carré.
     */
    fun sideFraction(enabled: Boolean, width: Int, height: Int, aspect: Float): Float {
        if (!enabled || width != DVD_WIDTH || height <= 0 || aspect <= 0f) return 0f
        val sar = aspect * height / width
        if (abs(sar - 1f) < 0.02f) return 0f
        return SIDE_COLUMNS.toFloat() / width
    }

    /**
     * Matrice 4×4 (ordre colonne-majeur, comme `SurfaceTexture.getTransformMatrix`) qui ne garde que la bande centrale :
     * u' = u × (1 − 2f) + f. À composer à droite de la matrice de la SurfaceTexture : `texMatrix × crop`.
     */
    fun cropMatrix(sideFraction: Float): FloatArray = floatArrayOf(
        1f - 2f * sideFraction, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        sideFraction, 0f, 0f, 1f,
    )

    /**
     * Sans shader GL (FEAT-027 S2) : rognage confié à la sortie vidéo de libVLC, forme « bordures »
     * `gauche+haut+droite+bas` de `vout_ParseCrop` (VLC 4), indépendante de la hauteur (NTSC/PAL). Avec le shader, le
     * rognage est fait par la matrice de texture (null ici). Fixé à l'ouverture : s'applique aussi aux menus (Q2).
     */
    fun vlcMediaOption(enabled: Boolean, glShader: Boolean): String? =
        if (enabled && !glShader) ":crop=$SIDE_COLUMNS+0+$SIDE_COLUMNS+0" else null
}

/**
 * Diagnostic des proportions (retour Tab S3 du 2026-12-18 : « ronds ovales » avec le shader) : ligne `LmpPlus/GlFilter`
 * écrite à chaque changement, avec la source, le rapport reçu de libVLC, la vue, le rectangle d'image et le rognage.
 * `pixel` = rapport largeur/hauteur d'un pixel source à l'écran ; `rond=1.000` : un cercle du DVD (pixel 8:9) reste rond.
 */
object FrameGeometry {
    fun describe(sw: Int, sh: Int, aspect: Float, vw: Int, vh: Int,
                 left: Int, top: Int, width: Int, height: Int, cropFraction: Float): String {
        val cols = sw * (1f - 2f * cropFraction)
        val pixel = if (cols > 0f && height > 0) (width / cols) / (height.toFloat() / sh) else 0f
        val sar = if (sw > 0) aspect * sh / sw else 0f
        val round = if (sar > 0f) pixel / (8f / 9f) else 0f
        fun f(v: Float) = "%.3f".format(java.util.Locale.ROOT, v)
        return "Géométrie source=${sw}x$sh rapport=${f(aspect)} (SAR ${f(sar)}) vue=${vw}x$vh " +
            "image=${width}x$height+$left+$top rognage=${f(cols)} col. pixel=${f(pixel)} rond=${f(round)}"
    }
}
