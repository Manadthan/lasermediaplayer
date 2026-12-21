package io.github.manadthan.lmplight.core

import java.util.Locale
import kotlin.math.abs

/** FEAT-030e Q5 / FEAT-036 Q1-Q2 — profil d'image de LMP Light : Puriste (défaut), Léger (FEAT-029b), Anime 90s (FEAT-036). */
enum class ImageProfile(val label: String) {
    PURIST("Puriste"),
    LIGHT("Léger"),
    ANIME_90S("Anime 90s");

    /** FEAT-036 Q4 — profil inférieur immédiat lors d'un repli automatique (`Anime 90s → Léger → Puriste`). */
    fun stepDown(): ImageProfile? = when (this) {
        ANIME_90S -> LIGHT
        LIGHT -> PURIST
        PURIST -> null
    }
}

/** FEAT-030e Q1 — proportions d'affichage : SMPTE (défaut, 708 colonnes en 4:3 = Plus) ou brutes (720 colonnes). */
enum class AspectMode(val label: String) {
    SMPTE("SMPTE"),
    RAW("Brutes"),
}

/**
 * FEAT-030e S1 / A1 — proportions exactes des DVD (SMPTE RP 187-1995), identiques à `SmpteCrop` de Plus (FEAT-027) :
 * sur une source de 720 colonnes à pixel non carré (DVD NTSC/PAL 4:3 ou 16:9), les 6 colonnes de chaque côté sont
 * rognées (708 colonnes gardées en pleine largeur 4:3 → 708 × 160/177 = 640 = 720 × 8/9). Logique pure, testée sur JVM.
 */
object LightSmpteCrop {
    const val SIDE_COLUMNS = 6
    private const val DVD_WIDTH = 720

    fun sideFraction(enabled: Boolean, width: Int, height: Int, aspect: Float): Float {
        if (!enabled || width != DVD_WIDTH || height <= 0 || aspect <= 0f) return 0f
        val sar = aspect * height / width
        if (abs(sar - 1f) < 0.02f) return 0f
        return SIDE_COLUMNS.toFloat() / width
    }

    /** Matrice 4×4 colonne-majeur : u' = u × (1 − 2f) + f. */
    fun cropMatrix(sideFraction: Float): FloatArray = floatArrayOf(
        1f - 2f * sideFraction, 0f, 0f, 0f,
        0f, 1f, 0f, 0f,
        0f, 0f, 1f, 0f,
        sideFraction, 0f, 0f, 1f,
    )

    /** Matrice 4×4 colonne-majeur d'overscan : t' = t × (1 − 2o) + o. */
    fun overscanMatrix(ox: Float, oy: Float): FloatArray = floatArrayOf(
        1f - 2f * ox, 0f, 0f, 0f,
        0f, 1f - 2f * oy, 0f, 0f,
        0f, 0f, 1f, 0f,
        ox, oy, 0f, 1f,
    )

    /** Produit a × b de deux matrices 4×4 colonne-majeur. */
    fun multiply(a: FloatArray, b: FloatArray): FloatArray {
        val out = FloatArray(16)
        for (col in 0 until 4) for (row in 0 until 4) {
            var sum = 0f
            for (k in 0 until 4) sum += a[k * 4 + row] * b[col * 4 + k]
            out[col * 4 + row] = sum
        }
        return out
    }

    /** Rectangle d'image centré (left, top, width, height) dans une vue [viewW]×[viewH] au rapport [aspect]. */
    data class Rect(val left: Int, val top: Int, val width: Int, val height: Int)

    fun viewportRect(viewW: Int, viewH: Int, aspect: Float): Rect {
        if (viewW <= 0 || viewH <= 0 || aspect <= 0f) return Rect(0, 0, viewW, viewH)
        return if (viewW > viewH * aspect) {
            val w = Math.round(viewH * aspect).coerceAtMost(viewW)
            Rect((viewW - w) / 2, 0, w, viewH)
        } else {
            val h = Math.round(viewW / aspect).coerceAtMost(viewH)
            Rect(0, (viewH - h) / 2, viewW, h)
        }
    }

    /**
     * Rapport largeur / hauteur d'un cercle de la mire NTSC SMPTE (pixel 160:177) affiché dans [rect] pour une source
     * [sw]×[sh] avec rognage [cropFraction] : 1,000 en SMPTE (708 col.), ≈ 0,983 en brutes (720 col.).
     */
    fun smpteCircleRatio(sw: Int, sh: Int, rect: Rect, cropFraction: Float): Float {
        val cols = sw * (1f - 2f * cropFraction)
        if (cols <= 0f || rect.height <= 0) return 0f
        val pixel = (rect.width / cols) / (rect.height.toFloat() / sh)
        return pixel / (160f / 177f)
    }
}

/** FEAT-030e S2 / S3 / S5 — décision de désentrelacement pour une image décodée. */
enum class DeinterlaceAction(val uniform: Int) {
    NONE(0),
    TOP_FIELD(1),
    BOTTOM_FIELD(2),
}

/** Drapeaux MPEG-2 utiles par image (lus par `Mpeg2EsParser` dans `VideoFrame`). */
data class FrameFlags(
    val progressiveFrame: Boolean,
    val topFieldFirst: Boolean,
    val repeatFirstField: Boolean,
)

/**
 * FEAT-030e A2 — règle de désentrelacement automatique :
 * - `progressive_frame = 1` → [DeinterlaceAction.NONE] (S2 : images progressives intactes, 0 sur 35 473 au Vol. 18) ;
 * - `progressive_frame = 0` → [DeinterlaceAction.TOP_FIELD] si `top_field_first`, sinon [DeinterlaceAction.BOTTOM_FIELD] (S3).
 * Le shader GPU adaptatif au mouvement n'interpole que les zones où un peigne est détecté, ce qui évite tout
 * scintillement sur une séquence à drapeaux mélangés (S5).
 */
object DeinterlaceRule {
    fun decide(flags: FrameFlags?): DeinterlaceAction {
        if (flags == null || flags.progressiveFrame) return DeinterlaceAction.NONE
        return if (flags.topFieldFirst) DeinterlaceAction.TOP_FIELD else DeinterlaceAction.BOTTOM_FIELD
    }
}

/**
 * FEAT-030e — table bornée horodatage (µs, axe FLAC) → [FrameFlags], partagée entre `EpisodeExtractor` (producteur)
 * et le rendu GL (consommateur), sur le modèle de [FrameSkips].
 */
class FrameFlagMap(private val maxEntries: Int = 1024) {
    private val map = LinkedHashMap<Long, FrameFlags>(maxEntries, 0.75f, false)

    @Synchronized fun put(timeUs: Long, flags: FrameFlags) {
        map[timeUs] = flags
        while (map.size > maxEntries) {
            val first = map.keys.iterator().next()
            map.remove(first)
        }
    }

    @Synchronized fun get(timeUs: Long): FrameFlags? = map[timeUs]

    @Synchronized fun clear() = map.clear()

    @Synchronized fun size(): Int = map.size
}

/**
 * FEAT-030e S4 / Q3 — constantes du profil « Léger » (identiques à `VideoFilterConfig.ANIME_90S_LIGHT` / FEAT-029b de Plus).
 */
object LightFilterParams {
    const val SHARPEN = 0.40f
    const val BLACK_LIFT = -0.01f
    const val GAMMA = 1.02f
    const val SATURATION = 1.03f
    const val OVERSCAN_X = 0.02f
    const val OVERSCAN_Y = 0.02f
    const val DITHER = 0.0f
    /** SMPTE-C (NTSC 1987) → Rec.709 / sRGB (D65), colonne-majeur (= `GamutMode.NTSC_SMPTE_C` de Plus). */
    val GAMUT_NTSC_SMPTE_C = floatArrayOf(
        0.9395f, 0.0178f, -0.0016f,
        0.0502f, 0.9658f, -0.0044f,
        0.0103f, 0.0164f, 1.0060f,
    )
}

/**
 * FEAT-036 S1 — constantes du profil « Anime 90s » (passe source 720×480 + reconstruction 2× 1440×960).
 */
object Anime90sFilterParams {
    const val DEBLOCK_STRENGTH = 0.50f
    const val DEBAND_STRENGTH = 0.65f
    const val CHROMA_SHARPEN = 0.75f
    const val BLACK_LIFT = -0.01f
    const val GAMMA = 1.02f
    const val SATURATION = 1.04f
    const val OVERSCAN_X = 0.02f
    const val OVERSCAN_Y = 0.02f
}

/**
 * FEAT-036 S5 / A3 — choix du pipeline de rendu effectif selon la disponibilité des shaders et FBO :
 * - si `ANIME_90S` échoue (shader ou FBO 2× incomplet) → bascule propre vers `LIGHT` ;
 * - si `LIGHT` échoue (shader ou FBO 1× incomplet) → bascule propre vers `PURIST`.
 */
object RenderPipelineChoice {
    fun resolve(
        requested: ImageProfile,
        lightOk: Boolean,
        anime90sOk: Boolean,
        fbo1xOk: Boolean,
        fbo2xOk: Boolean,
    ): ImageProfile = when (requested) {
        ImageProfile.ANIME_90S -> when {
            anime90sOk && fbo1xOk && fbo2xOk -> ImageProfile.ANIME_90S
            lightOk && fbo1xOk -> ImageProfile.LIGHT
            else -> ImageProfile.PURIST
        }
        ImageProfile.LIGHT -> if (lightOk && fbo1xOk) ImageProfile.LIGHT else ImageProfile.PURIST
        ImageProfile.PURIST -> ImageProfile.PURIST
    }
}

/** FEAT-041 S1 / S4 / A2 — état de l'écran partagé avant/après (borné [0,05..0,95], désactivé en Puriste). */
object SplitCompare {
    const val MIN_X = 0.05f
    const val MAX_X = 0.95f

    fun clamp(fraction: Float): Float = fraction.coerceIn(MIN_X, MAX_X)

    fun isAllowed(profile: ImageProfile): Boolean = profile != ImageProfile.PURIST

    fun splitPixelX(rectLeft: Int, rectWidth: Int, fraction: Float): Int =
        rectLeft + (rectWidth * clamp(fraction)).toInt()
}

/** FEAT-041 S3 / A2 — rectangle source en pixels pour aligner les sous-titres bitmap VOBSUB sur le rognage SMPTE. */
data class PixelRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/** FEAT-041 S3 / A2 — calcule la fenêtre source VOBSUB alignée sur [LightSmpteCrop.sideFraction] (ex. 6..714 en 4:3 NTSC). */
fun LightSmpteCrop.vobSubSourceRect(
    smpte: Boolean,
    width: Int,
    height: Int,
    displayAspect: Float = 4f / 3f,
): PixelRect {
    val crop = sideFraction(smpte, width, height, displayAspect)
    val dx = kotlin.math.round(width * crop).toInt().coerceIn(0, width / 4)
    return PixelRect(dx, 0, width - dx, height)
}

/** Résultat d'une fenêtre `Rendu bilan` (25 s) : ligne de journal (S6) et éventuel repli (Q4). */
data class RenderReport(
    val line: String,
    val frames: Int,
    val late: Int,
    val latePct: Double,
    val medianMs: Double,
    val p95Ms: Double,
    val deinterlacedPct: Double,
    val fallbackMessage: String?,
)

/**
 * FEAT-030e S4 / S6 / Q4 & FEAT-036 S4 / A1 — mesure des temps de rendu GL et gouverneur de repli automatique par
 * palier (`Anime 90s → Léger → Puriste`) :
 * - si > 2 % des images dépassent le budget sur une fenêtre de 25 s (au moins [MIN_FRAMES] images), descente d'un cran
 *   avec un message (une fois par palier) ;
 * - ligne `Rendu bilan` au format lu par `./lab.sh rp6-report` (`RENDER_RE` et `GPU_RE`).
 */
class RenderGovernor(
    initialProfile: ImageProfile,
    aspectMode: AspectMode,
    val budgetMs: Double = DEFAULT_BUDGET_MS,
) {
    @Volatile var profile: ImageProfile = initialProfile; private set
    @Volatile var aspectMode: AspectMode = aspectMode; private set
    private val renderMs = ArrayList<Double>(1024)
    private val gpuMs = ArrayList<Double>(1024)
    private var lateCount = 0
    private var deinterlacedCount = 0

    @Synchronized fun record(frameRenderMs: Double, frameGpuMs: Double?, deinterlaced: Boolean) {
        renderMs += frameRenderMs
        if (frameGpuMs != null && frameGpuMs >= 0.0) gpuMs += frameGpuMs
        if (frameRenderMs > budgetMs) lateCount++
        if (deinterlaced) deinterlacedCount++
    }

    /** FEAT-039 S3 / A2 — changement de profil à chaud : bascule immédiate et remise à zéro de la fenêtre de mesure. */
    @Synchronized fun setProfile(newProfile: ImageProfile) {
        if (profile == newProfile) return
        profile = newProfile
        renderMs.clear(); gpuMs.clear(); lateCount = 0; deinterlacedCount = 0
    }

    /** FEAT-039 S3 / A2 — changement de proportions (SMPTE / Brutes) à chaud. */
    @Synchronized fun setAspectMode(newMode: AspectMode) {
        aspectMode = newMode
    }

    /** FEAT-036 S5 / A3 — repli immédiat sur erreur shader ou FBO ; renvoie un message si le profil a changé. */
    @Synchronized fun forceFallback(reason: String, target: ImageProfile): String? {
        if (profile == target || target.ordinal >= profile.ordinal) return null
        val prev = profile
        profile = target
        return String.format(Locale.ROOT, "Profil %s indisponible (%s) : bascule vers %s.", prev.label, reason, target.label)
    }

    /** Clôture la fenêtre (toutes les ~25 s) ; renvoie null si aucune image mesurée. */
    @Synchronized fun take(minFramesForFallback: Int = MIN_FRAMES): RenderReport? {
        val n = renderMs.size
        if (n == 0) return null
        val sorted = renderMs.sorted()
        fun q(l: List<Double>, p: Double) = l[((l.size - 1) * p).toInt()]
        val med = q(sorted, 0.5)
        val p95 = q(sorted, 0.95)
        val late = lateCount
        val latePct = late * 100.0 / n
        val deiPct = deinterlacedCount * 100.0 / n
        val gpuStr = if (gpuMs.isNotEmpty()) {
            val gMed = q(gpuMs.sorted(), 0.5)
            val pass = when (profile) {
                ImageProfile.ANIME_90S -> "source+2x+écran"
                ImageProfile.LIGHT -> "source+écran"
                ImageProfile.PURIST -> "direct"
            }
            String.format(Locale.ROOT, " gpu=%.1f ms (%s %.1f)", gMed, pass, gMed)
        } else ""
        val label = String.format(Locale.ROOT, "%s (%s, désentrelacées=%.1f %%)", profile.label, aspectMode.label, deiPct)
        val line = String.format(
            Locale.ROOT,
            "Rendu bilan %s images=%d retard=%d (%.1f %%) rendu_médian=%.1f ms rendu_p95=%.1f ms budget=%.1f ms%s",
            label, n, late, latePct, med, p95, budgetMs, gpuStr,
        )
        var fallback: String? = null
        val next = profile.stepDown()
        if (next != null && n >= minFramesForFallback && latePct > FALLBACK_LATE_PCT) {
            val prev = profile
            profile = next
            fallback = String.format(
                Locale.ROOT,
                "Profil %s trop lent (%.1f %% de retard) : retour à %s.",
                prev.label, latePct, next.label,
            )
        }
        renderMs.clear(); gpuMs.clear(); lateCount = 0; deinterlacedCount = 0
        return RenderReport(line, n, late, latePct, med, p95, deiPct, fallback)
    }

    companion object {
        /** Budget par image (33,3 ms = 30 i/s / télécinéma ; Q4 : retard > 2 % → repli). */
        const val DEFAULT_BUDGET_MS = 33.3
        /** Seuil bas de diagnostic (A8/A9 : vérifier le retour automatique sur l'appareil). */
        const val DIAGNOSTIC_LOW_BUDGET_MS = 0.5
        const val FALLBACK_LATE_PCT = 2.0
        const val WINDOW_S = 25
        const val MIN_FRAMES = 60
    }
}
