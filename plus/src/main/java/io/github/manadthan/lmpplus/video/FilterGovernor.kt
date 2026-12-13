package io.github.manadthan.lmpplus.video

import java.util.Locale

/**
 * FEAT-025b S4/S5 : dernier recours quand le rendu ne suit toujours pas la source **sans Anime4K** (pas de chaîne, ou
 * chaîne repliée sur [Anime4kChain.NONE]) : un filtre coûteux coupé par fenêtre, dans l'ordre mesuré du plus cher au
 * moins cher sur la Tab S3 (APK 238) : netteté CAS → gamut → LUT 3D. Deblock, deband, chroma, overscan et CRT ne sont
 * jamais touchés. Logique pure, testée sur JVM.
 *
 * Même règle de fenêtre que [Anime4kGovernor] (FEAT-025) : après [warmupFrames] images, une fenêtre de [windowFrames]
 * images comptées est trop lente si le rendu médian dépasse [budgetRatio] × budget ou si plus de [maxLatePercent] %
 * des images sont en retard. Rien n'est mémorisé : [reset] (changement de profil ou d'interrupteur par l'utilisateur,
 * nouvelle lecture) rétablit tous les filtres du profil (S5).
 */
class FilterGovernor(
    val windowFrames: Int = 30,
    val budgetRatio: Double = 0.70,
    val maxLatePercent: Double = 5.0,
    val warmupFrames: Int = 15,
) {
    /** Filtres coupables, dans l'ordre du repli. */
    enum class Filter(val logName: String) {
        CAS("CAS"),
        GAMUT("gamut"),
        LUT("LUT 3D");

        fun isActive(cfg: VideoFilterConfig): Boolean = when (this) {
            CAS -> cfg.casStrength > 0.001f
            GAMUT -> cfg.gamut != GamutMode.OFF
            LUT -> cfg.colorLut != ColorLutMode.OFF
        }

        fun cut(cfg: VideoFilterConfig): VideoFilterConfig = when (this) {
            CAS -> cfg.copy(casStrength = 0f)
            GAMUT -> cfg.copy(gamut = GamutMode.OFF)
            LUT -> cfg.copy(colorLut = ColorLutMode.OFF)
        }
    }

    data class Cut(val filter: Filter, val medianRenderMs: Double, val budgetMs: Double, val latePercent: Double)

    /** Filtres coupés dans cette lecture, dans l'ordre. */
    val cut: List<Filter> get() = cutList.toList()

    private val cutList = ArrayList<Filter>(3)
    private var warmupLeft = warmupFrames
    private val windowRender = ArrayList<Double>(windowFrames)
    private var windowLate = 0
    private var windowBudget = 0.0

    /** S5 : tous les filtres du profil reviennent, le repli repart de zéro. */
    fun reset() {
        cutList.clear()
        restartWindow()
    }

    /** Configuration effectivement rendue : celle de l'utilisateur moins les filtres coupés. */
    fun apply(cfg: VideoFilterConfig): VideoFilterConfig = cutList.fold(cfg) { c, f -> f.cut(c) }

    /**
     * Une image rendue avec [rendered] (configuration déjà passée par [apply]) ; [eligible] = faux tant qu'une chaîne
     * Anime4K autre que « aucune » tourne (FEAT-025 se replie d'abord). Renvoie le filtre coupé, le cas échéant.
     */
    fun onFrame(rendered: VideoFilterConfig, eligible: Boolean, sample: FrameSample): Cut? {
        if (!eligible) { restartWindow(); return null }
        if (!sample.counted) return null
        if (warmupLeft > 0) { warmupLeft--; return null }
        windowRender.add(sample.renderMs)
        windowLate += sample.late
        windowBudget = sample.budgetMs
        if (windowRender.size < windowFrames) return null
        val m = Anime4kGovernor.median(windowRender)
        val latePct = 100.0 * windowLate / windowRender.size
        val budget = windowBudget
        windowRender.clear(); windowLate = 0
        if (m <= budgetRatio * budget && latePct <= maxLatePercent) return null
        val next = Filter.entries.firstOrNull { it !in cutList && it.isActive(rendered) } ?: return null
        cutList.add(next)
        warmupLeft = warmupFrames
        return Cut(next, m, budget, latePct)
    }

    private fun restartWindow() {
        windowRender.clear(); windowLate = 0; warmupLeft = warmupFrames
    }

    companion object {
        private fun f1(v: Double) = "%.1f".format(Locale.ROOT, v)

        /** Ligne `LmpPlus/GlFilter` + dbz.log (format stable). */
        fun format(c: Cut): String =
            "Filtres repli : ${c.filter.logName} coupé · budget ${f1(c.budgetMs)} ms, retard ${f1(c.latePercent)} % " +
                "(rendu médian ${f1(c.medianRenderMs)} ms, lecture en cours)"
    }
}

/**
 * FEAT-025b S1/S7 : chemin de rendu d'une image. [TWO_PASS] : netteté CAS et couleur à la définition de l'entrée
 * (source, ou ×2 après Anime4K), puis une passe écran (mise à l'échelle, dithering, CRT). [SINGLE] : passe unique
 * d'avant FEAT-025b — gardée pour FSR (son RCAS suit l'EASU à la définition de l'écran), l'écran partagé avant/après
 * (FEAT-022 : les deux moitiés restent comparables) et si le FBO de la passe source ne peut pas être créé (S7).
 */
enum class PipelinePath { SINGLE, TWO_PASS }

object PipelinePlan {
    fun choose(cfg: VideoFilterConfig, compareSplitShown: Boolean, colorFboOk: Boolean): PipelinePath = when {
        cfg.upscaleMode == UpscaleMode.FSR -> PipelinePath.SINGLE
        compareSplitShown -> PipelinePath.SINGLE
        !colorFboOk -> PipelinePath.SINGLE
        else -> PipelinePath.TWO_PASS
    }
}
