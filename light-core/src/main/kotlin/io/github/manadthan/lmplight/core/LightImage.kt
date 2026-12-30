package io.github.manadthan.lmplight.core

import java.util.Locale
import kotlin.math.abs

/** Profil d'image de LMP Light, du plus simple au plus lourd : Puriste (défaut), Léger (FEAT-029b), Film / série (FEAT-106), Anime 90s (FEAT-036), Anime4K (FEAT-102). */
enum class ImageProfile(val label: String) {
    PURIST("Puriste"),
    LIGHT("Léger"),
    FILM("Film / série"),
    ANIME_90S("Anime 90s"),
    ANIME4K("Anime4K");

    /** FEAT-036 Q4 — profil inférieur immédiat lors d'un repli automatique (`Anime 90s → Léger → Puriste`, `Film / série → Léger`). */
    fun stepDown(): ImageProfile? = when (this) {
        ANIME4K -> ANIME_90S
        ANIME_90S, FILM -> LIGHT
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

/** FEAT-030e S2 / S3 / S5, FEAT-093 S3 — décision de désentrelacement pour une image décodée. */
enum class DeinterlaceAction(val uniform: Int) {
    NONE(0),
    TOP_FIELD(1),
    BOTTOM_FIELD(2),
    /** FEAT-093 S3 — luminance entière (2 trames = même dessin, 0 peigne), chrominance par champ haut. */
    WEAVE_TOP(3),
    /** FEAT-093 S3 — luminance entière (2 trames = même dessin, 0 peigne), chrominance par champ bas. */
    WEAVE_BOTTOM(4);

    /** Vrai si la luminance est affichée entière (progressive ou weave même dessin) : pas de passe mouvement ni ELA. */
    val isWeaveLuma: Boolean get() = this == NONE || this == WEAVE_TOP || this == WEAVE_BOTTOM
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
 * FEAT-045 S3 / FEAT-093 S4 : une image entrelacée (TFF ou BFF) peut garder sa seconde trame (`keepBottom`, [FieldChooser]).
 * FEAT-064 S1 : une image marquée entrelacée mais d'un seul instant est affichée entière (`whole`, [WholeFrames]).
 * FEAT-093 S3 : sur un disque réellement entrelacé, une image dont les deux trames portent le même dessin sans peigne
 * (`weave`, [FieldChooser.sameDrawing]) affiche sa luminance entière tout en gardant la chrominance par champ.
 */
object DeinterlaceRule {
    inline fun decide(
        flags: FrameFlags?,
        whole: () -> Boolean = { false },
        weave: () -> Boolean = { false },
        keepBottom: () -> Boolean = { false },
    ): DeinterlaceAction {
        if (flags == null || flags.progressiveFrame) return DeinterlaceAction.NONE
        val alternate = keepBottom()                                         // demandé même pour une image entière : bilan
        if (whole()) return DeinterlaceAction.NONE
        val keepTop = if (flags.topFieldFirst) !alternate else alternate
        if (weave()) return if (keepTop) DeinterlaceAction.WEAVE_TOP else DeinterlaceAction.WEAVE_BOTTOM
        return if (keepTop) DeinterlaceAction.TOP_FIELD else DeinterlaceAction.BOTTOM_FIELD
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
    /** FEAT-044 S4 — EBU Tech 3213 (PAL 625 lignes) → Rec.709 / sRGB (D65), colonne-majeur. */
    val GAMUT_PAL_EBU = floatArrayOf(
        1.0440f, 0.0000f, 0.0000f,
        -0.0440f, 1.0000f, 0.0118f,
        0.0000f, 0.0000f, 0.9882f,
    )

    /** FEAT-044 S4 / Q3 — primaires d'après le nombre de lignes : 576 (ou 288) = PAL, sinon NTSC. */
    fun gamutFor(sourceHeight: Int): FloatArray =
        if (sourceHeight == 576 || sourceHeight == 288) GAMUT_PAL_EBU else GAMUT_NTSC_SMPTE_C
}

/**
 * FEAT-044 S1 / S2 — recadrage (rognage SMPTE + overscan du profil) appliqué une seule fois, dans la passe écran : les
 * passes source et 2× travaillent sur les pixels exacts du DVD (matrice identité), sans rééchantillonnage.
 */
object RenderGeometry {
    val IDENTITY = floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f)

    /**
     * Matrice de texture de la passe écran du profil actif [profile]. L'image d'origine montrée par « Avant / Après » ou
     * « Maintenir : Original » prend cette même matrice (Q1) ; Puriste choisi comme profil n'a pas d'overscan.
     */
    fun screenMatrix(profile: ImageProfile, cropFraction: Float): FloatArray {
        val crop = LightSmpteCrop.cropMatrix(cropFraction)
        return when (profile) {
            ImageProfile.PURIST -> crop
            ImageProfile.LIGHT -> LightSmpteCrop.multiply(
                LightSmpteCrop.overscanMatrix(LightFilterParams.OVERSCAN_X, LightFilterParams.OVERSCAN_Y), crop)
            ImageProfile.FILM -> LightSmpteCrop.multiply(
                LightSmpteCrop.overscanMatrix(FilmFilterParams.OVERSCAN_X, FilmFilterParams.OVERSCAN_Y), crop)
            ImageProfile.ANIME_90S, ImageProfile.ANIME4K -> LightSmpteCrop.multiply(
                LightSmpteCrop.overscanMatrix(Anime90sFilterParams.OVERSCAN_X, Anime90sFilterParams.OVERSCAN_Y), crop)
        }
    }

    /**
     * FEAT-093 S1 — zone utile du FBO 2× réellement échantillonnée par la passe écran (SMPTE + overscan), élargie de
     * [marginPx] pixels de chaque côté pour couvrir le filtrage bilinéaire de la passe écran sans bordure noire.
     * Coordonnées OpenGL (origine en bas à gauche).
     */
    fun upscaleScissorRect(sw: Int, sh: Int, cropFraction: Float, marginPx: Int = 4, profile: ImageProfile = ImageProfile.ANIME_90S): LightSmpteCrop.Rect {
        val w2 = sw * 2
        val h2 = sh * 2
        if (w2 <= 0 || h2 <= 0) return LightSmpteCrop.Rect(0, 0, 0, 0)
        val m = screenMatrix(profile, cropFraction)
        val uMin = m[12]
        val uMax = m[0] + m[12]
        val vMin = m[13]
        val vMax = m[5] + m[13]
        val x0 = (kotlin.math.floor((uMin * w2).toDouble()).toInt() - marginPx).coerceIn(0, w2)
        val x1 = (kotlin.math.ceil((uMax * w2).toDouble()).toInt() + marginPx).coerceIn(x0, w2)
        val y0 = (kotlin.math.floor((vMin * h2).toDouble()).toInt() - marginPx).coerceIn(0, h2)
        val y1 = (kotlin.math.ceil((vMax * h2).toDouble()).toInt() + marginPx).coerceIn(y0, h2)
        return LightSmpteCrop.Rect(x0, y0, x1 - x0, y1 - y0)
    }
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
    /** FEAT-046 — part de l'image d'avant dans une zone fixe : le grain est réduit, pas effacé (Q3). */
    const val GRAIN_STRENGTH = 0.60f
    /** FEAT-064 — la même part pour une image désentrelacée : le grain des DVD PAL y gênait davantage. */
    const val GRAIN_STRENGTH_INTERLACED = 0.70f
    /** FEAT-101 — grain « Fort », image entière : au-delà, un trait en mouvement laisse une traînée de plus de 3/255. */
    const val GRAIN_STRENGTH_STRONG = 0.68f
    /** FEAT-099 S2 — part de l'image suivante là où le dessin vient d'apparaître : deux grains à parts égales. */
    const val GRAIN_AHEAD = 0.50f
    /** FEAT-065 Q2 — accentuation verticale d'un disque mou dans ce seul sens (Dragon Ball Kai) ; 1,7 sur 5 lignes = 1,5 sur les 7 de l'essai. */
    const val VERTICAL_SHARPEN = 1.7f
}

/**
 * FEAT-106 — constantes du profil « Film / série » (prises de vue réelles) : grain réduit dans le temps, netteté à la définition du DVD,
 * agrandissement FSR 1440×960, netteté bornée de `light.frag`. Aucun lissage dans l'image (il efface la peau) et couleurs du disque : seules
 * les primaires NTSC ou PAL sont converties.
 */
object FilmFilterParams {
    /** Part de l'image d'avant dans une zone fixe : compense le grain que la netteté fait ressortir. */
    const val GRAIN_STRENGTH = 0.60f
    /** Netteté : part ajoutée de l'écart entre le point et la moyenne de 9 points à [SHARPEN_RADIUS] pixel. */
    const val SHARPEN = 0.60f
    const val SHARPEN_RADIUS = 1.0f
    /** Dépassement permis au-delà des voisins : plus haut, un halo se voit. */
    const val SHARPEN_OVER = 0.02f
    /** Cran allégé : sans FSR ni netteté finale, l'étirement de l'écran adoucit l'image ; la netteté du DVD compense. */
    const val SHARPEN_ALONE = 1.70f
    /** Netteté de `light.frag` après l'agrandissement. */
    const val FINISH_SHARPEN = 0.40f
    const val OVERSCAN_X = 0.02f
    const val OVERSCAN_Y = 0.02f
}

/**
 * FEAT-036 S5 / A3 — choix du pipeline de rendu effectif selon la disponibilité des shaders et FBO :
 * - si `ANIME_90S` échoue (shader ou FBO 2× incomplet) → bascule propre vers `LIGHT` ;
 * - si `FILM` échoue (shader de netteté ou FBO 1×) → bascule propre vers `LIGHT` ; son agrandissement a son propre cran ([RenderGovernor.fullFilm]) ;
 * - si `LIGHT` échoue (shader ou FBO 1× incomplet) → bascule propre vers `PURIST`.
 */
object RenderPipelineChoice {
    fun resolve(
        requested: ImageProfile,
        lightOk: Boolean,
        anime90sOk: Boolean,
        fbo1xOk: Boolean,
        fbo2xOk: Boolean,
        filmOk: Boolean = true,
    ): ImageProfile = when (requested) {
        // les réseaux d'Anime4K ont leur propre repli ; il part de la même image nettoyée qu'Anime 90s, montré en attendant
        ImageProfile.ANIME4K -> if (anime90sOk && fbo1xOk && fbo2xOk) ImageProfile.ANIME4K else resolve(ImageProfile.ANIME_90S, lightOk, anime90sOk, fbo1xOk, fbo2xOk)
        ImageProfile.ANIME_90S -> when {
            anime90sOk && fbo1xOk && fbo2xOk -> ImageProfile.ANIME_90S
            lightOk && fbo1xOk -> ImageProfile.LIGHT
            else -> ImageProfile.PURIST
        }
        ImageProfile.FILM -> if (filmOk && lightOk && fbo1xOk) ImageProfile.FILM else resolve(ImageProfile.LIGHT, lightOk, anime90sOk, fbo1xOk, fbo2xOk)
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
    val gpuFrames: Int = 0,
    val gpuLatePct: Double = 0.0,
    val received: Int = 0,
    val replaced: Int = 0,
    /** FEAT-045 S6 : le choix de trame est à arrêter. */
    val fieldChoiceOff: Boolean = false,
)

/**
 * FEAT-030e S4 / S6 / Q4, FEAT-036 S4 / A1 & FEAT-044 S5-S7 — mesure du rendu et gouverneur de repli automatique par
 * palier (`Anime4K moyen → allégé → Anime 90s, grain fort → normal → Léger → Puriste` ; `Film / série → allégé → Léger → Puriste`) :
 * - si > 2 % des images dépassent le budget sur une fenêtre de 25 s (au moins [MIN_FRAMES] mesures), en temps de rendu
 *   du fil GL ([record]) **ou** en temps GPU ([recordGpu]), descente d'un cran avec un message (une fois par palier) ;
 * - FEAT-103 : ces temps ne suffisent pas (le GPU ralentit de lui-même quand il a le temps) : il faut aussi que des images manquent à
 *   l'écran (plus de 2 % remplacées, ou plus de 5 % d'intervalles irréguliers). [autoFallback] faux : jamais de repli pour lenteur ;
 * - ligne `Rendu bilan` au format lu par `./lab.sh rp6-report` (`RENDER_RE`, `GPU_RE`, `CPU_RE`).
 *
 * Les temps GPU arrivent plusieurs images plus tard : chacun porte l'[epoch] de son image, et une mesure prise avant
 * un changement de profil est ignorée.
 */
class RenderGovernor(
    initialProfile: ImageProfile,
    aspectMode: AspectMode,
    budgetMs: Double = DEFAULT_BUDGET_MS,
    level: Anime4kLevel = Anime4kLevel.MEDIUM,
    strongGrain: Boolean = false,
) {
    /** Temps permis par image ; suit le format du disque ([setBudget]). */
    @Volatile var budgetMs: Double = budgetMs; private set
    @Volatile var profile: ImageProfile = initialProfile; private set
    @Volatile var aspectMode: AspectMode = aspectMode; private set
    /** FEAT-102 — niveau d'Anime4K ; FEAT-101 — grain « Fort » d'Anime 90s. Baissés avant le profil si l'appareil ne suit pas. */
    @Volatile var level: Anime4kLevel = level; private set
    @Volatile var strongGrain: Boolean = strongGrain; private set
    /** FEAT-106 S4 — `Film / série` avec l'agrandissement FSR ; retiré avant le profil. Choisir de nouveau le filtre le réessaie. */
    @Volatile var fullFilm: Boolean = true; private set
    /** Numéro de la période de mesure : change avec le profil. */
    @Volatile var epoch: Int = 0; private set
    /** S7 — `false` si l'appareil n'a pas `GL_EXT_disjoint_timer_query`. */
    @Volatile var gpuSupported: Boolean = false
    private val renderMs = ArrayList<Double>(1024)
    private val cpuMs = ArrayList<Double>(1024)
    private val gpuFrames = ArrayList<Map<GpuPass, Double>>(1024)
    private var lateCount = 0
    private var deinterlacedCount = 0
    private var received = 0
    private var replaced = 0

    private var redrawn = 0
    @Volatile private var afterRedraw = false
    /** FEAT-103 — images remplacées par la faute du filtre : ni en préparation, ni derrière une image redessinée. */
    private var missed = 0
    /** FEAT-103 S2 — réglage du PE : faux, le filtre choisi reste, même trop lent. Un shader refusé change toujours de filtre. */
    @Volatile var autoFallback: Boolean = true

    /**
     * FEAT-046 — un dessin commence ; vrai : il compte dans le bilan et pour le repli. Une image redessinée (curseur « Avant / Après »,
     * réglage, « Original ») ne compte pas, ni l'image nouvelle qui la suit : elle attend la fin de ce dessin en plus.
     */
    @Synchronized fun startDraw(newPicture: Boolean): Boolean {
        val counts = newPicture && !afterRedraw
        afterRedraw = !newPicture
        if (!newPicture) redrawn++
        return counts
    }

    /** Une image dessinée : durée sur le fil GL, dont temps processeur [threadCpuMs] (null si non mesuré). */
    @Synchronized fun record(frameRenderMs: Double, deinterlaced: Boolean, threadCpuMs: Double? = null) {
        renderMs += frameRenderMs
        if (threadCpuMs != null) cpuMs += threadCpuMs
        if (frameRenderMs > budgetMs) lateCount++
        if (deinterlaced) deinterlacedCount++
    }

    /** FEAT-044 S5 / S6 — temps GPU d'une image dessinée pendant la période [frameEpoch] ; false si elle est périmée. */
    @Synchronized fun recordGpu(frameEpoch: Int, passMs: Map<GpuPass, Double>): Boolean {
        if (frameEpoch != epoch || passMs.isEmpty()) return false
        gpuFrames += passMs
        return true
    }

    /** FEAT-044 S5 — image remise à la vue ; [replacedPrevious] : la précédente n'avait pas encore été dessinée. */
    @Synchronized fun recordReceived(replacedPrevious: Boolean, preparing: Boolean = false) {
        received++
        if (!replacedPrevious) return
        replaced++
        if (!preparing && !afterRedraw) missed++
    }

    private fun clearWindow() {
        renderMs.clear(); cpuMs.clear(); gpuFrames.clear()
        lateCount = 0; deinterlacedCount = 0; received = 0; replaced = 0; missed = 0; redrawn = 0
    }

    private fun switchTo(newProfile: ImageProfile) {
        profile = newProfile
        epoch++
    }

    /** Ce qui est à l'écran, pour le journal et les messages. */
    private fun name() = when (profile) {
        ImageProfile.ANIME4K -> "${profile.label} ${level.label.lowercase()}"
        ImageProfile.ANIME_90S -> profile.label + if (strongGrain) " grain fort" else ""
        ImageProfile.FILM -> profile.label + if (fullFilm) "" else " allégé"
        else -> profile.label
    }

    /** Un cran de moins ; faux s'il n'y en a plus. */
    private fun descend(): Boolean {
        val lower = level.lower()
        if (profile == ImageProfile.ANIME4K && lower != null) { level = lower; epoch++; return true }
        if (profile == ImageProfile.ANIME_90S && strongGrain) { strongGrain = false; epoch++; return true }
        if (profile == ImageProfile.FILM && fullFilm) { fullFilm = false; epoch++; return true }
        switchTo(profile.stepDown() ?: return false)
        return true
    }

    /** FEAT-102 — autre niveau d'Anime4K, FEAT-101 — autre force du grain : fenêtre de mesure remise à zéro. */
    @Synchronized fun setLevel(newLevel: Anime4kLevel) { if (level != newLevel) { level = newLevel; epoch++; clearWindow() } }
    @Synchronized fun setStrongGrain(strong: Boolean) { if (strongGrain != strong) { strongGrain = strong; epoch++; clearWindow() } }

    /** FEAT-102 S5 — ce cran est refusé par l'appareil : le suivant, avec un message. */
    @Synchronized fun refuse(reason: String): String? {
        val before = name()
        if (!descend()) return null
        clearWindow()
        return "Profil $before indisponible ($reason) : bascule vers ${name()}."
    }

    /** FEAT-039 S3 / A2 — changement de profil à chaud : bascule immédiate et remise à zéro de la fenêtre de mesure. */
    @Synchronized fun setProfile(newProfile: ImageProfile) {
        val retryFilm = newProfile == ImageProfile.FILM && !fullFilm
        if (profile == newProfile && !retryFilm) return
        fullFilm = true
        switchTo(newProfile)
        clearWindow()
    }

    /** FEAT-039 S3 / A2 — changement de proportions (SMPTE / Brutes) à chaud. */
    @Synchronized fun setAspectMode(newMode: AspectMode) {
        aspectMode = newMode
    }

    /** FEAT-100 S3 — autre format de disque : mesures reprises à zéro. */
    @Synchronized fun setBudget(ms: Double) {
        if (ms == budgetMs) return
        budgetMs = ms
        epoch++
        clearWindow()
    }

    /** FEAT-036 S5 / A3 — repli immédiat sur erreur shader ou FBO ; renvoie un message si le profil a changé. */
    @Synchronized fun forceFallback(reason: String, target: ImageProfile): String? {
        if (profile == target || target.ordinal >= profile.ordinal) return null
        val prev = profile
        switchTo(target)
        return String.format(Locale.ROOT, "Profil %s indisponible (%s) : bascule vers %s.", prev.label, reason, target.label)
    }

    /** Des images manquent à l'écran ; vrai aussi quand rien ne le dit (images reçues non comptées, seuil de diagnostic). */
    private fun picturesMissing(irregularPct: Double?): Boolean {
        if (received == 0 || budgetMs == DIAGNOSTIC_LOW_BUDGET_MS) return true
        val calm = redrawn * 100.0 <= received * FALLBACK_LATE_PCT      // curseur « Avant / Après » : l'irrégularité vient de lui
        return missed * 100.0 / received > FALLBACK_LATE_PCT || (calm && irregularPct != null && irregularPct > IRREGULAR_PCT)
    }

    /**
     * Clôture la fenêtre (toutes les ~25 s) ; renvoie null si aucune image mesurée. [irregularPct] : part d'intervalles irréguliers de la
     * même période, null si le filtre a changé pendant qu'on la mesurait.
     */
    @Synchronized fun take(minFramesForFallback: Int = MIN_FRAMES, fieldCostMs: Double = 0.0, irregularPct: Double? = null): RenderReport? {
        val n = renderMs.size
        if (n == 0) return null
        fun q(l: List<Double>, p: Double) = l.sorted().let { it[((it.size - 1) * p).toInt()] }
        val med = q(renderMs, 0.5)
        val p95 = q(renderMs, 0.95)
        val late = lateCount
        val latePct = late * 100.0 / n
        val deiPct = deinterlacedCount * 100.0 / n
        val gpuTotals = gpuFrames.map { it.values.sum() }
        val gpuLate = gpuTotals.count { it > budgetMs }
        val gpuLatePct = if (gpuTotals.isEmpty()) 0.0 else gpuLate * 100.0 / gpuTotals.size
        val gpuStr = when {
            !gpuSupported -> " gpu=indisponible"
            gpuTotals.isEmpty() -> " gpu=aucune mesure"
            else -> {
                val passes = GpuPass.entries.mapNotNull { pass ->
                    gpuFrames.mapNotNull { it[pass] }.takeIf { it.isNotEmpty() }
                        ?.let { String.format(Locale.ROOT, "%s %.1f", pass.logName, q(it, 0.5)) }
                }
                String.format(Locale.ROOT, " gpu=%.1f ms (%s)", q(gpuTotals, 0.5), passes.joinToString(" · "))
            }
        }
        val cpuStr = if (cpuMs.isEmpty()) "" else String.format(Locale.ROOT, " cpu_gl=%.1f ms", q(cpuMs, 0.5))
        val gpuLateStr = if (gpuTotals.isEmpty()) "" else
            String.format(Locale.ROOT, " gpu_retard=%d/%d (%.1f %%)", gpuLate, gpuTotals.size, gpuLatePct)
        val label = String.format(Locale.ROOT, "%s (%s, désentrelacées=%.1f %%)", name(), aspectMode.label, deiPct)
        val line = String.format(
            Locale.ROOT,
            "Rendu bilan %s images=%d retard=%d (%.1f %%) rendu_médian=%.1f ms rendu_p95=%.1f ms budget=%.1f ms%s%s%s remplacées=%d/%d%s",
            label, n, late, latePct, med, p95, budgetMs, gpuStr, cpuStr, gpuLateStr, replaced, received,
            if (redrawn == 0) "" else " redessinées=$redrawn",
        )
        var fallback: String? = null
        val renderSlow = n >= minFramesForFallback && latePct > FALLBACK_LATE_PCT
        val gpuSlow = gpuTotals.size >= minFramesForFallback && gpuLatePct > FALLBACK_LATE_PCT
        val slow = (renderSlow || gpuSlow) && autoFallback && picturesMissing(irregularPct)
        // FEAT-045 S6 : un choix de trame trop lent est arrêté d'abord ; le profil n'est jugé qu'à la fenêtre suivante
        val fieldsOff = slow && fieldCostMs > FieldChooser.MAX_COST_MS
        if (fieldsOff) {
            fallback = String.format(Locale.ROOT, "Choix de trame trop lent (%.1f ms par image) : retour à la trame haute.", fieldCostMs)
        } else {
            val prev = name()
            // FEAT-102 S4 : « Complet » est un choix forcé, gardé même trop lent (comme la page web)
            val forced = profile == ImageProfile.ANIME4K && level == Anime4kLevel.FULL
            if (slow && !forced && descend()) {
                fallback = String.format(
                    Locale.ROOT,
                    "Profil %s trop lent (%.1f %% de retard%s) : retour à %s.",
                    prev, if (renderSlow) latePct else gpuLatePct, if (renderSlow) "" else " GPU", name(),
                )
            }
        }
        val report = RenderReport(line, n, late, latePct, med, p95, deiPct, fallback,
            gpuTotals.size, gpuLatePct, received, replaced, fieldsOff)
        clearWindow()
        return report
    }

    companion object {
        /** Budget par image (33,3 ms = 30 i/s / télécinéma ; Q4 : retard > 2 % → repli). */
        const val DEFAULT_BUDGET_MS = 33.3
        /** FEAT-100 S3 — disque PAL : 25 images/s, 40 ms chacune. */
        const val PAL_BUDGET_MS = 40.0
        fun budgetFor(height: Int): Double = if (height == 576 || height == 288) PAL_BUDGET_MS else DEFAULT_BUDGET_MS
        /** Seuil bas de diagnostic (A8/A9 : vérifier le retour automatique sur l'appareil). */
        const val DIAGNOSTIC_LOW_BUDGET_MS = 0.5
        const val FALLBACK_LATE_PCT = 2.0
        /** FEAT-103 — au-delà, l'affichage est irrégulier à l'œil (Tab S3 : 0 à 3 % en lecture fluide, 19 % ou plus en « Complet »). */
        const val IRREGULAR_PCT = 5.0
        const val WINDOW_S = 25
        const val MIN_FRAMES = 60
    }
}
