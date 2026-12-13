package io.github.manadthan.lmpplus.video

import java.util.Locale

/**
 * FEAT-022 : chaînes Anime4K, de la plus coûteuse à la plus légère (ordre des constantes = coût décroissant).
 * - [RESTORE_CNN] : Anime4K v4.0 Restore CNN (M) à la résolution source, puis Anime4K v3.2 CNN ×2 (M)
 * - [RESTORE] : Restore CNN (M) seul, puis Bicubic AR (FEAT-022b : ~90 % de l'effet visible, ~moitié du calcul)
 * - [CNN] : Anime4K v3.2 CNN ×2 (M) seul (effet faible : choix explicite de Personnalisé, jamais un repli)
 * - [LIGHT] : Anime4K léger ×2 (une passe RGBA8, `anime4k_restore.frag`)
 * - [NONE] : FEAT-025, dernier cran : pas d'Anime4K, agrandissement Bicubic AR de la passe finale
 */
enum class Anime4kChain(val logName: String) {
    RESTORE_CNN("Restore+CNN x2"),
    RESTORE("Restore"),
    CNN("CNN x2"),
    LIGHT("léger x2"),
    NONE("aucune (Bicubic AR)");

    /** Chaîne de repli (null pour [NONE]) : Restore+CNN → Restore → léger → aucune ; CNN → léger (FEAT-022b, FEAT-025). */
    fun lower(): Anime4kChain? = when (this) {
        RESTORE_CNN -> RESTORE
        RESTORE, CNN -> LIGHT
        LIGHT -> NONE
        NONE -> null
    }

    /** La plus légère des deux chaînes. */
    fun cappedBy(cap: Anime4kChain): Anime4kChain = if (ordinal >= cap.ordinal) this else cap

    companion object {
        fun fromStorageName(name: String?): Anime4kChain? = entries.firstOrNull { it.name == name }
    }
}

/**
 * FEAT-022 / FEAT-025 : surveille la cadence du rendu Anime4K d'une lecture et décide du repli (logique pure, testée
 * sur JVM).
 *
 * Le moteur de rendu appelle [onFrame] pour chaque **nouvelle image vidéo** rendue avec une chaîne Anime4K, avec la
 * mesure [FrameSample] de [SourceCadence] (temps de rendu, budget de la source, images en retard).
 *
 * Repli (FEAT-025) : après [warmupFrames] images d'échauffement de la chaîne (compilation, premiers FBO), sur chaque
 * fenêtre de [windowFrames] images comptées d'une même chaîne, la chaîne est **trop lente** si le rendu médian dépasse
 * [budgetRatio] × budget, ou si plus de [maxLatePercent] % des images sont en retard ; elle est alors plafonnée à la
 * chaîne inférieure ([cap]) jusqu'à la fin de la lecture (pas de nouvel essai), un cran par fenêtre, jusqu'à
 * [Anime4kChain.NONE]. Bilan : toutes les [reportEvery] images (critères A6/A8 de FEAT-022).
 *
 * Plafond de départ : [start] (FEAT-025 S2 : chaîne mémorisée de l'appareil). [cadenceCap] = plafond atteint par la
 * cadence pendant cette lecture (à mémoriser) ; un échec de compilation ([markFailed]) n'y entre pas (S6).
 */
class Anime4kGovernor(
    val windowFrames: Int = 30,
    val budgetRatio: Double = 0.70,
    val maxLatePercent: Double = 5.0,
    val warmupFrames: Int = 15,
    val reportEvery: Int = 300,
) {
    sealed class Event {
        data class Degrade(
            val from: Anime4kChain,
            val to: Anime4kChain,
            val medianRenderMs: Double,
            val budgetMs: Double = 0.0,
            val latePercent: Double = 0.0,
        ) : Event()
        data class Report(val chain: Anime4kChain, val frames: Int, val lateFrames: Int, val medianRenderMs: Double) : Event() {
            val latePercent: Double get() = if (frames == 0) 0.0 else 100.0 * lateFrames / frames
        }
    }

    /** Plafond courant : aucune chaîne plus coûteuse n'est utilisée dans cette lecture. */
    var cap: Anime4kChain = Anime4kChain.RESTORE_CNN
        private set

    /** Plafond dû à la cadence dans cette lecture (null : aucun repli de cadence). */
    var cadenceCap: Anime4kChain? = null
        private set

    private var windowChain: Anime4kChain? = null
    private var warmupLeft = warmupFrames
    private val windowRender = ArrayList<Double>(windowFrames)
    private var windowLate = 0
    private var windowBudget = 0.0
    private var reportChain: Anime4kChain? = null
    private val reportRender = ArrayList<Double>(reportEvery)
    private var reportLate = 0

    /** Début de lecture ou nouveau mode : plafond de départ (chaîne mémorisée, ou la chaîne demandée). */
    fun start(startCap: Anime4kChain) {
        cap = startCap
        cadenceCap = null
        resetWindows()
    }

    /** Chaîne effectivement utilisable pour une chaîne demandée. */
    fun effective(requested: Anime4kChain): Anime4kChain = requested.cappedBy(cap)

    /** Repli immédiat (échec de compilation, FBO flottant refusé) : plafonne sous [failed]. Jamais mémorisé (S6). */
    fun markFailed(failed: Anime4kChain): Anime4kChain? {
        val lower = failed.lower() ?: return null
        if (lower.ordinal > cap.ordinal) cap = lower
        resetWindows()
        return lower
    }

    /** Une image rendue avec [chain] ; renvoie les événements (repli, bilan) à journaliser. */
    fun onFrame(chain: Anime4kChain, sample: FrameSample): List<Event> {
        val events = ArrayList<Event>(2)
        if (chain != windowChain) { windowChain = chain; clearWindow(); warmupLeft = warmupFrames }
        if (chain != reportChain) { flushReport()?.let(events::add); reportChain = chain }

        if (sample.counted) {
            reportRender.add(sample.renderMs)
            reportLate += sample.late
            if (warmupLeft > 0) {
                warmupLeft--
            } else {
                windowRender.add(sample.renderMs)
                windowLate += sample.late
                windowBudget = sample.budgetMs
            }
        }

        if (reportRender.size >= reportEvery) flushReport()?.let(events::add)

        if (windowRender.size >= windowFrames) {
            val m = median(windowRender)
            val latePct = 100.0 * windowLate / windowRender.size
            val budget = windowBudget
            clearWindow()
            val lower = chain.lower()
            if (lower != null && (m > budgetRatio * budget || latePct > maxLatePercent)) {
                if (lower.ordinal > cap.ordinal) cap = lower
                val c = cadenceCap
                if (c == null || lower.ordinal > c.ordinal) cadenceCap = lower
                events.add(Event.Degrade(chain, lower, m, budget, latePct))
                windowChain = null
            }
        }
        return events
    }

    /** Bilan partiel en cours (fin de lecture). */
    fun flushReport(): Event.Report? {
        val chain = reportChain ?: return null
        if (reportRender.isEmpty()) return null
        val r = Event.Report(chain, reportRender.size, reportLate, median(reportRender))
        reportRender.clear(); reportLate = 0
        return r
    }

    private fun clearWindow() { windowRender.clear(); windowLate = 0 }

    private fun resetWindows() {
        windowChain = null; clearWindow(); warmupLeft = warmupFrames
    }

    companion object {
        fun median(values: List<Double>): Double {
            if (values.isEmpty()) return 0.0
            val s = values.sorted()
            val n = s.size
            return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
        }

        private fun f1(v: Double) = "%.1f".format(Locale.ROOT, v)

        /** Ligne de bilan du logcat `LmpPlus/GlFilter` (format stable, lu par les campagnes A6/A8). */
        fun formatReport(r: Event.Report): String =
            "Anime4K bilan chaîne=${r.chain.logName} images=${r.frames} retard=${r.lateFrames} " +
                "(${f1(r.latePercent)} %) rendu_médian=${f1(r.medianRenderMs)} ms"

        /** Début inchangé depuis FEAT-022 ; FEAT-025 ajoute le budget et le retard de la fenêtre. */
        fun formatDegrade(d: Event.Degrade): String =
            "Anime4K repli ${d.from.logName} -> ${d.to.logName} : rendu médian " +
                "${f1(d.medianRenderMs)} ms > seuil (lecture en cours)" +
                if (d.budgetMs > 0.0) " · budget ${f1(d.budgetMs)} ms, retard ${f1(d.latePercent)} %" else ""
    }
}

/**
 * FEAT-025 S2/S3 : quelle chaîne au départ d'une lecture. Mode Auto : la chaîne du GPU, plafonnée par la chaîne
 * mémorisée de l'appareil ; mode explicite (Personnalisé) : la chaîne demandée, nouvel essai malgré la mémoire.
 */
object Anime4kStartPolicy {
    fun startCap(mode: UpscaleMode, initial: Anime4kChain, remembered: Anime4kChain?): Anime4kChain =
        if (mode == UpscaleMode.ANIME4K_AUTO && remembered != null) initial.cappedBy(remembered) else initial

    /** Clé de mémoire : GPU + mode d'upscaling. */
    fun key(glRenderer: String?, mode: UpscaleMode): String =
        "a4k_cap_" + (glRenderer ?: "inconnu").replace(Regex("[^A-Za-z0-9]+"), "_").trim('_') + "_" + mode.name
}
