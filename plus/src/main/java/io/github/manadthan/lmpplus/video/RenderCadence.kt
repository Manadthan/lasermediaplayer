package io.github.manadthan.lmpplus.video

import java.util.Locale

/**
 * FEAT-025 : une nouvelle image rendue par le shader, vue par rapport à la cadence de la **source** (libVLC).
 *
 * - [renderMs] : durée du rendu (de `onDrawFrame` à la fin de `glFinish`) ;
 * - [budgetMs] : plus court intervalle normal entre deux images de la source (33,4 ms pour un DVD DBZ en télécinéma
 *   logiciel : images de 2 ou 3 trames) — mesuré sur les arrivées, pas sur le rendu ;
 * - [late] : nombre d'images en retard pour cette image : images arrivées mais jamais rendues (remplacées avant le
 *   rendu), plus 1 si cette image a été montrée plus d'une trame d'écran après l'intervalle prévu ;
 * - [counted] : faux pour la première image et après une pause, un menu ou un saut (intervalle > pause).
 */
data class FrameSample(val renderMs: Double, val budgetMs: Double, val late: Int, val counted: Boolean = true)

/**
 * FEAT-025 : cadence de la source et retard du rendu, à partir des instants d'**arrivée** des images (rappel
 * `onFrameAvailable` de la SurfaceTexture, appelé par libVLC au moment où il présente l'image, quel que soit le
 * retard du GPU) et des instants de fin de rendu. Logique pure (horloge en ms fournie), testée sur JVM.
 *
 * Le budget est le 10e centile des intervalles d'arrivée récents (les images courtes du télécinéma logiciel : 33,4 ms
 * sur un DVD DBZ ; 16,7 ms en Yadif 2×), [defaultBudgetMs] tant qu'il y a moins de 8 intervalles.
 */
class SourceCadence(
    private val pauseMs: Double = 1000.0,
    /** Une trame d'écran (60 Hz) : marge avant de compter une image comme montrée en retard. */
    private val refreshMs: Double = 1000.0 / 60.0,
    private val defaultBudgetMs: Double = 1000.0 * 1001.0 / 30000.0,
    private val historySize: Int = 120,
) {
    private val lock = Any()
    private var arrivalsSinceRender = 0
    private var lastArrivalMs = Double.NaN
    private val arrivalDeltas = ArrayDeque<Double>()

    private var prevRenderedArrivalMs = Double.NaN
    private var prevRenderEndMs = Double.NaN

    /** Une image de la source est arrivée (thread quelconque). */
    fun onArrival(nowMs: Double) = synchronized(lock) {
        if (!lastArrivalMs.isNaN()) {
            val d = nowMs - lastArrivalMs
            if (d in 1.0..pauseMs) {
                arrivalDeltas.addLast(d)
                if (arrivalDeltas.size > historySize) arrivalDeltas.removeFirst()
            }
        }
        lastArrivalMs = nowMs
        arrivalsSinceRender++
    }

    /** Budget courant (ms) : plus court intervalle normal de la source. */
    fun budgetMs(): Double = synchronized(lock) { budgetLocked() }

    private fun budgetLocked(): Double {
        if (arrivalDeltas.size < 8) return defaultBudgetMs
        val s = arrivalDeltas.sorted()
        return s[(s.size - 1) / 10]
    }

    /**
     * La dernière image arrivée vient d'être rendue (thread GL) : [startMs] = début de `onDrawFrame`,
     * [endMs] = fin de `glFinish`.
     */
    fun onRendered(startMs: Double, endMs: Double): FrameSample = synchronized(lock) {
        val arrival = lastArrivalMs
        val skipped = (arrivalsSinceRender - 1).coerceAtLeast(0)
        arrivalsSinceRender = 0
        val budget = budgetLocked()
        val renderMs = endMs - startMs
        val sample = if (prevRenderedArrivalMs.isNaN() || arrival.isNaN() || arrival - prevRenderedArrivalMs > pauseMs ||
            endMs - prevRenderEndMs > pauseMs
        ) {
            FrameSample(renderMs, budget, 0, counted = false)
        } else {
            val shownLate = (endMs - prevRenderEndMs) - (arrival - prevRenderedArrivalMs) > refreshMs
            FrameSample(renderMs, budget, skipped + if (shownLate) 1 else 0)
        }
        prevRenderedArrivalMs = arrival
        prevRenderEndMs = endMs
        sample
    }

    /** Saut, changement de titre, nouvelle surface : on repart sans historique d'intervalle. */
    fun reset() = synchronized(lock) {
        arrivalsSinceRender = 0
        lastArrivalMs = Double.NaN
        prevRenderedArrivalMs = Double.NaN
        prevRenderEndMs = Double.NaN
    }
}

/**
 * FEAT-025 S7 : bilan de rendu pour **tout** profil (avec ou sans Anime4K), toutes les [every] images comptées :
 * images, retard, rendu médian et p95, budget. Clos à chaque changement de [label] (profil, upscaling, filtres).
 */
class RenderReport(private val every: Int = 300) {
    data class Summary(
        val label: String,
        val frames: Int,
        val late: Int,
        val medianRenderMs: Double,
        val p95RenderMs: Double,
        val budgetMs: Double,
    ) {
        val latePercent: Double get() = if (frames == 0) 0.0 else 100.0 * late / frames
    }

    private var label: String? = null
    private val render = ArrayList<Double>(every)
    private var late = 0
    private var budget = 0.0

    /** Une image rendue ; renvoie le bilan clos (changement de [label] ou [every] images atteintes), sinon null. */
    fun onFrame(label: String, sample: FrameSample): List<Summary> {
        val out = ArrayList<Summary>(2)
        if (label != this.label) { flush()?.let(out::add); this.label = label }
        if (sample.counted) {
            render.add(sample.renderMs)
            late += sample.late
            budget = sample.budgetMs
        }
        if (render.size >= every) flush()?.let(out::add)
        return out
    }

    /** Bilan partiel en cours (fin de lecture), puis remise à zéro. */
    fun flush(): Summary? {
        val l = label ?: return null
        if (render.isEmpty()) return null
        val s = Summary(l, render.size, late, Anime4kGovernor.median(render), percentile(render, 0.95), budget)
        render.clear(); late = 0
        return s
    }

    companion object {
        fun percentile(values: List<Double>, q: Double): Double {
            if (values.isEmpty()) return 0.0
            val s = values.sorted()
            return s[((s.size - 1) * q).toInt().coerceIn(0, s.size - 1)]
        }

        /** Libellé du bilan : profil, upscaling effectif (chaîne Anime4K active le cas échéant) et filtres actifs. */
        fun label(cfg: VideoFilterConfig, chain: Anime4kChain?): String {
            val t = cfg.applicableToggles()
            val filters = buildList {
                if (t.cas) add("cas")
                if (t.deband) add("deband")
                if (t.deblock) add("deblock")
                if (t.chromaSharpen) add("chroma")
                if (t.colorLut) add("lut")
                if (t.gamut) add("gamut")
                if (t.overscan) add("overscan")
                if (t.crt) add("crt")
            }.ifEmpty { listOf("aucun") }.joinToString(",")
            val up = if (cfg.upscaleMode.isAnime4k) "${cfg.upscaleMode.name}[${chain?.logName ?: Anime4kChain.NONE.logName}]"
            else cfg.upscaleMode.name
            return "profil=${cfg.preset.name} upscale=$up filtres=$filters"
        }

        /** Ligne `LmpPlus/GlFilter` + dbz.log (format stable, lu par `rp6-report`). */
        fun format(s: Summary): String =
            "Rendu bilan ${s.label} images=${s.frames} retard=${s.late} " +
                "(${"%.1f".format(Locale.ROOT, s.latePercent)} %) rendu_médian=${"%.1f".format(Locale.ROOT, s.medianRenderMs)} ms " +
                "rendu_p95=${"%.1f".format(Locale.ROOT, s.p95RenderMs)} ms budget=${"%.1f".format(Locale.ROOT, s.budgetMs)} ms"
    }
}
