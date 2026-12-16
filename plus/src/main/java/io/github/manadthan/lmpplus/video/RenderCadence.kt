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
 * - [counted] : faux pour la première image et après une pause, un menu ou un saut (intervalle > pause) ;
 * - FEAT-028 : [cpuMs] temps processeur du thread GL pendant `onDrawFrame` (NaN si inconnu), [cpuSubmitMs] la part
 *   avant `glFinish` ; [arrivalIntervals] / [arrivalSpanMs] intervalles d'arrivée de la source depuis le rendu
 *   précédent (pauses exclues), pour la cadence réelle de la source.
 */
data class FrameSample(
    val renderMs: Double,
    val budgetMs: Double,
    val late: Int,
    val counted: Boolean = true,
    val cpuMs: Double = Double.NaN,
    val cpuSubmitMs: Double = Double.NaN,
    val arrivalIntervals: Int = 0,
    val arrivalSpanMs: Double = 0.0,
)

/**
 * FEAT-025 : cadence de la source et retard du rendu, à partir des instants d'**arrivée** des images (rappel
 * `onFrameAvailable` de la SurfaceTexture, appelé par libVLC au moment où il présente l'image, quel que soit le
 * retard du GPU) et des instants de fin de rendu. Logique pure (horloge en ms fournie), testée sur JVM.
 *
 * Budget (FEAT-025b S3) : l'intervalle **moyen** des arrivées récentes, arrondi au multiple inférieur de la trame
 * d'écran (au moins une trame) — la plus courte durée d'affichage d'une image : 24 i/s sur 60 Hz → 2 trames = 33,3 ms
 * (images de 2 ou 3 trames du télécinéma logiciel), 60 i/s → 16,7 ms, 24 i/s sur 120 Hz → 5 trames = 41,7 ms.
 * La moyenne résiste à la gigue des arrivées (décodage logiciel de la Tab S3 : 10e centile mesuré à 20-29 ms pour
 * une source à 24 i/s, APK 238). [defaultBudgetMs] tant qu'il y a moins de 8 intervalles.
 */
class SourceCadence(
    private val pauseMs: Double = 1000.0,
    /** Une trame d'écran : marge avant de compter une image comme montrée en retard, et pas d'arrondi du budget. */
    refreshMs: Double = 1000.0 / 60.0,
    private val defaultBudgetMs: Double = 1000.0 * 1001.0 / 30000.0,
    private val historySize: Int = 120,
) {
    private val lock = Any()
    @Volatile private var refreshMs: Double = refreshMs
    private var arrivalsSinceRender = 0
    private var intervalsSinceRender = 0
    private var spanSinceRender = 0.0
    private var lastArrivalMs = Double.NaN
    private val arrivalDeltas = ArrayDeque<Double>()

    private var prevRenderedArrivalMs = Double.NaN
    private var prevRenderEndMs = Double.NaN

    /** Une image de la source est arrivée (thread quelconque). */
    fun onArrival(nowMs: Double) = synchronized(lock) {
        if (!lastArrivalMs.isNaN()) {
            val d = nowMs - lastArrivalMs
            if (d > 0.0 && d <= pauseMs) { intervalsSinceRender++; spanSinceRender += d }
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
        return budgetFor(arrivalDeltas.average(), refreshMs)
    }

    /** Période d'écran courante (la fréquence peut changer pendant la lecture : RP6 sur secteur à 120 Hz). */
    fun setRefreshMs(ms: Double) {
        if (ms in 2.0..100.0) refreshMs = ms
    }

    companion object {
        /** FEAT-025b S3 : intervalle moyen arrondi au multiple inférieur de la trame (tolérance 5 %), ≥ 1 trame. */
        fun budgetFor(meanIntervalMs: Double, refreshMs: Double): Double {
            val frames = kotlin.math.floor(meanIntervalMs / refreshMs + 0.05).coerceAtLeast(1.0)
            return frames * refreshMs
        }
    }

    /**
     * La dernière image arrivée vient d'être rendue (thread GL) : [startMs] = début de `onDrawFrame`,
     * [endMs] = fin de `glFinish` ; FEAT-028 : [cpuMs] / [cpuSubmitMs] temps processeur du thread GL (total / avant
     * `glFinish`).
     */
    fun onRendered(
        startMs: Double,
        endMs: Double,
        cpuMs: Double = Double.NaN,
        cpuSubmitMs: Double = Double.NaN,
    ): FrameSample = synchronized(lock) {
        val arrival = lastArrivalMs
        val skipped = (arrivalsSinceRender - 1).coerceAtLeast(0)
        arrivalsSinceRender = 0
        val intervals = intervalsSinceRender
        val span = spanSinceRender
        intervalsSinceRender = 0
        spanSinceRender = 0.0
        val budget = budgetLocked()
        val renderMs = endMs - startMs
        val base = if (prevRenderedArrivalMs.isNaN() || arrival.isNaN() || arrival - prevRenderedArrivalMs > pauseMs ||
            endMs - prevRenderEndMs > pauseMs
        ) {
            FrameSample(renderMs, budget, 0, counted = false)
        } else {
            val shownLate = (endMs - prevRenderEndMs) - (arrival - prevRenderedArrivalMs) > refreshMs
            FrameSample(renderMs, budget, skipped + if (shownLate) 1 else 0)
        }
        val sample = base.copy(cpuMs = cpuMs, cpuSubmitMs = cpuSubmitMs, arrivalIntervals = intervals, arrivalSpanMs = span)
        prevRenderedArrivalMs = arrival
        prevRenderEndMs = endMs
        sample
    }

    /** Saut, changement de titre, nouvelle surface : on repart sans historique d'intervalle. */
    fun reset() = synchronized(lock) {
        arrivalsSinceRender = 0
        intervalsSinceRender = 0
        spanSinceRender = 0.0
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
        /** FEAT-028 : null = extension absente ; sinon médianes par passe et du total (vides : aucune mesure prête). */
        val gpu: GpuSummary? = null,
        val medianCpuMs: Double = Double.NaN,
        val medianCpuSubmitMs: Double = Double.NaN,
        val sourceFps: Double = Double.NaN,
    ) {
        val latePercent: Double get() = if (frames == 0) 0.0 else 100.0 * late / frames
    }

    private var label: String? = null
    private val render = ArrayList<Double>(every)
    private var late = 0
    private var budget = 0.0
    private val cpu = ArrayList<Double>(every)
    private val cpuSubmit = ArrayList<Double>(every)
    private var intervals = 0
    private var spanMs = 0.0
    private val gpuTotal = ArrayList<Double>(every)
    private val gpuPass = HashMap<GpuPass, ArrayList<Double>>()

    /** FEAT-028 S5 : faux si le GPU n'offre pas les requêtes de temps (`gpu=indisponible`). */
    @Volatile var gpuSupported: Boolean = false

    data class GpuSummary(val totalMs: Double, val passMs: Map<GpuPass, Double>)

    /** FEAT-028 : temps GPU d'une image, arrivé une à plusieurs images plus tard ; ignoré si elle est d'un autre bilan. */
    fun onGpu(frame: GpuFrame) {
        if (frame.tag != label) return
        gpuTotal.add(frame.totalMs)
        for ((p, ms) in frame.passMs) gpuPass.getOrPut(p) { ArrayList() }.add(ms)
    }

    /** Une image rendue ; renvoie le bilan clos (changement de [label] ou [every] images atteintes), sinon null. */
    fun onFrame(label: String, sample: FrameSample): List<Summary> {
        val out = ArrayList<Summary>(2)
        if (label != this.label) { flush()?.let(out::add); this.label = label }
        intervals += sample.arrivalIntervals
        spanMs += sample.arrivalSpanMs
        if (sample.counted) {
            render.add(sample.renderMs)
            late += sample.late
            budget = sample.budgetMs
            if (!sample.cpuMs.isNaN()) cpu.add(sample.cpuMs)
            if (!sample.cpuSubmitMs.isNaN()) cpuSubmit.add(sample.cpuSubmitMs)
        }
        if (render.size >= every) flush()?.let(out::add)
        return out
    }

    /** Bilan partiel en cours (fin de lecture), puis remise à zéro. */
    fun flush(): Summary? {
        val l = label ?: return null
        if (render.isEmpty()) return null
        val gpu = if (!gpuSupported) null else GpuSummary(
            if (gpuTotal.isEmpty()) Double.NaN else Anime4kGovernor.median(gpuTotal),
            GpuPass.entries.mapNotNull { p -> gpuPass[p]?.takeIf { it.isNotEmpty() }?.let { p to Anime4kGovernor.median(it) } }.toMap(),
        )
        val s = Summary(
            l, render.size, late, Anime4kGovernor.median(render), percentile(render, 0.95), budget,
            gpu = gpu,
            medianCpuMs = if (cpu.isEmpty()) Double.NaN else Anime4kGovernor.median(cpu),
            medianCpuSubmitMs = if (cpuSubmit.isEmpty()) Double.NaN else Anime4kGovernor.median(cpuSubmit),
            sourceFps = if (intervals == 0 || spanMs <= 0.0) Double.NaN else intervals * 1000.0 / spanMs,
        )
        render.clear(); late = 0
        cpu.clear(); cpuSubmit.clear(); intervals = 0; spanMs = 0.0
        gpuTotal.clear(); gpuPass.clear()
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
                // FEAT-029 : en Léger, l'interrupteur couleur ne porte pas de LUT 3D
                if (t.colorLut) add(if (cfg.isSinglePass && cfg.colorLut == ColorLutMode.OFF) "couleur" else "lut")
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
                "rendu_p95=${"%.1f".format(Locale.ROOT, s.p95RenderMs)} ms budget=${"%.1f".format(Locale.ROOT, s.budgetMs)} ms" +
                formatDiagnostics(s)

        private fun f1(v: Double) = "%.1f".format(Locale.ROOT, v)

        /**
         * FEAT-028 : champs ajoutés **à la fin** de la ligne (le début reste lisible par les anciens `rp6-report`) :
         * `gpu=<total> ms (pré … · source … · écran …)` ou `gpu=indisponible` / `gpu=aucune mesure`,
         * `cpu_gl=<total> ms (soumission <avant glFinish>)`, `source=<i/s> i/s`.
         */
        fun formatDiagnostics(s: Summary): String {
            val gpu = when {
                s.gpu == null -> "gpu=indisponible"
                s.gpu.totalMs.isNaN() -> "gpu=aucune mesure"
                else -> "gpu=${f1(s.gpu.totalMs)} ms (" +
                    s.gpu.passMs.entries.joinToString(" · ") { "${it.key.logName} ${f1(it.value)}" } + ")"
            }
            val cpu = if (s.medianCpuMs.isNaN()) "cpu_gl=?" else "cpu_gl=${f1(s.medianCpuMs)} ms" +
                (if (s.medianCpuSubmitMs.isNaN()) "" else " (soumission ${f1(s.medianCpuSubmitMs)})")
            val src = if (s.sourceFps.isNaN()) "source=?" else "source=${f1(s.sourceFps)} i/s"
            return " $gpu $cpu $src"
        }
    }
}
