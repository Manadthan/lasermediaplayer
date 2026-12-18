package io.github.manadthan.lmpplus.video

/**
 * FEAT-029 : chemin de rendu d'une image dans [GlVideoFilterView].
 * - [PASSTHROUGH] : copie directe de la texture de libVLC vers l'écran (Puriste, Léger tout coupé, repli) ;
 * - [LIGHT] : profil « Anime 90s Léger » en **deux passes légères** (FEAT-029b) : `light.frag` à la définition du
 *   DVD dans le FBO de prétraitement (« source »), puis `light_screen.frag` à l'écran, une lecture bilinéaire par
 *   pixel sans dithering (« écran ») ;
 * - [MULTI_PASS] : chaîne prétraitement → (upscaling) → (passe source) → écran des autres profils, inchangée.
 */
enum class RenderPath { PASSTHROUGH, LIGHT, MULTI_PASS }

/** FEAT-029 : choix du chemin de rendu (logique pure, testée sur JVM). */
object RenderPathPlan {
    /**
     * [lightProgramOk] : `light.frag` et `light_screen.frag` compilés ; [lightFboOk] : FBO à la définition du DVD
     * prêt (FEAT-029b, évalué seulement pour le Léger, il l'alloue) ; [multiPassOk] : programmes et FBO de la chaîne
     * multi-passes prêts — évalué seulement pour un profil multi-passes (il alloue le FBO de prétraitement).
     * FEAT-029b S6 : Léger sans ses programmes ou sans son FBO -> passthrough (jamais d'écran noir).
     */
    fun choose(
        cfg: VideoFilterConfig,
        lightProgramOk: Boolean,
        lightFboOk: () -> Boolean = { true },
        multiPassOk: () -> Boolean,
    ): RenderPath = when {
        cfg.isPassthrough -> RenderPath.PASSTHROUGH
        cfg.isSinglePass -> if (lightProgramOk && lightFboOk()) RenderPath.LIGHT else RenderPath.PASSTHROUGH
        multiPassOk() -> RenderPath.MULTI_PASS
        else -> RenderPath.PASSTHROUGH
    }
}

/**
 * FEAT-029 : valeurs des uniforms de `light.frag` (passe source ; [dither] ne sert plus qu'au banc de la passe unique
 * FEAT-029 : le Léger est rendu sans dithering depuis FEAT-029b)
 * pour une configuration (déjà passée par les interrupteurs et, dans
 * un menu DVD, par [VideoFilterConfig.forDvdMenu]).
 */
data class LightPassParams(
    /** Netteté légère de la luminance, 0..1 (0 : coupée, aucune lecture de texture en plus). */
    val sharpen: Float,
    /** Point noir, gain RVB, gamma et saturation appliqués. */
    val useColor: Boolean,
    val redGain: Float,
    val greenGain: Float,
    val blueGain: Float,
    val blackLift: Float,
    val gamma: Float,
    val saturation: Float,
    val gamut: GamutMode,
    /** Dithering calculé (bruit triangulaire, aucune lecture de texture), 0 : coupé. */
    val dither: Float,
    /** Recadrage overscan par côté, appliqué par la matrice de texture ([texMatrix]). */
    val overscanX: Float,
    val overscanY: Float,
) {
    val useGamut: Boolean get() = gamut != GamutMode.OFF

    /** Matrice gamut (colonne-majeur), calculée une fois par configuration (pas d'allocation par image). */
    val gamutMatrix: FloatArray = gamut.matrix3x3ColumnMajor()

    private val overscan = overscanMatrix(overscanX, overscanY)

    /**
     * Matrice de texture (4×4, colonne-majeur) du vertex shader : [base] (matrice de la SurfaceTexture, rognage SMPTE
     * compris) puis l'overscan **dans l'espace de texture**, comme `preprocess.frag` (`uv × (1 − 2o) + o`).
     */
    fun texMatrix(base: FloatArray): FloatArray = FloatArray(16).also { texMatrixInto(base, it) }

    /** Comme [texMatrix], écrite dans [out] (thread GL : aucune allocation par image). */
    fun texMatrixInto(base: FloatArray, out: FloatArray) = multiplyInto(overscan, base, out)

    companion object {
        /** Force du dithering quand la couleur ou le gamut modifient l'image (celle d'enhance.frag avec une LUT). */
        const val DITHER = 0.35f

        fun from(cfg: VideoFilterConfig): LightPassParams {
            val color = cfg.redGain != 1f || cfg.greenGain != 1f || cfg.blueGain != 1f ||
                cfg.gamma != 1f || cfg.blackLift != 0f || cfg.saturation != 1f
            return LightPassParams(
                sharpen = if (cfg.casStrength > 0.001f) cfg.casStrength.coerceAtMost(1f) else 0f,
                useColor = color,
                redGain = cfg.redGain,
                greenGain = cfg.greenGain,
                blueGain = cfg.blueGain,
                blackLift = cfg.blackLift,
                gamma = cfg.gamma,
                saturation = cfg.saturation,
                gamut = cfg.gamut,
                dither = if (color || cfg.gamut != GamutMode.OFF) DITHER else 0f,
                overscanX = cfg.overscanX.coerceIn(0f, 0.25f),
                overscanY = cfg.overscanY.coerceIn(0f, 0.25f),
            )
        }

        /** t' = t × (1 − 2o) + o sur chaque axe (colonne-majeur). */
        fun overscanMatrix(ox: Float, oy: Float): FloatArray = floatArrayOf(
            1f - 2f * ox, 0f, 0f, 0f,
            0f, 1f - 2f * oy, 0f, 0f,
            0f, 0f, 1f, 0f,
            ox, oy, 0f, 1f,
        )

        /** Produit a × b de deux matrices 4×4 colonne-majeur (comme `android.opengl.Matrix.multiplyMM`). */
        fun multiply(a: FloatArray, b: FloatArray): FloatArray = FloatArray(16).also { multiplyInto(a, b, it) }

        /** a × b écrit dans [out] (distinct de a et b). */
        fun multiplyInto(a: FloatArray, b: FloatArray, out: FloatArray) {
            for (col in 0 until 4) for (row in 0 until 4) {
                var sum = 0f
                for (k in 0 until 4) sum += a[k * 4 + row] * b[col * 4 + k]
                out[col * 4 + row] = sum
            }
        }
    }
}
