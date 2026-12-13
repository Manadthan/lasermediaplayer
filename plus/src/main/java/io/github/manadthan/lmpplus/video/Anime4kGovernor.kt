package io.github.manadthan.lmpplus.video

/**
 * FEAT-022 : chaînes Anime4K, de la plus coûteuse à la plus légère (ordre des constantes = coût décroissant).
 * - [RESTORE_CNN] : Anime4K v4.0 Restore CNN (M) à la résolution source, puis Anime4K v3.2 CNN ×2 (M)
 * - [RESTORE] : Restore CNN (M) seul, puis Bicubic AR (FEAT-022b : ~90 % de l'effet visible, ~moitié du calcul)
 * - [CNN] : Anime4K v3.2 CNN ×2 (M) seul (effet faible : choix explicite de Personnalisé, jamais un repli)
 * - [LIGHT] : Anime4K léger ×2 (une passe RGBA8, `anime4k_restore.frag`)
 */
enum class Anime4kChain(val logName: String) {
    RESTORE_CNN("Restore+CNN x2"),
    RESTORE("Restore"),
    CNN("CNN x2"),
    LIGHT("léger x2");

    /** Chaîne de repli (null pour [LIGHT]) : Restore+CNN → Restore → léger ; CNN → léger (FEAT-022b). */
    fun lower(): Anime4kChain? = when (this) {
        RESTORE_CNN -> RESTORE
        RESTORE, CNN -> LIGHT
        LIGHT -> null
    }

    /** La plus légère des deux chaînes. */
    fun cappedBy(cap: Anime4kChain): Anime4kChain = if (ordinal >= cap.ordinal) this else cap
}

/**
 * FEAT-022 : surveille la cadence du rendu Anime4K d'une lecture et décide du repli (logique pure, testée sur JVM).
 *
 * Le moteur de rendu appelle [onFrame] pour chaque **nouvelle image vidéo** rendue avec une chaîne Anime4K :
 * - `intervalMs` : temps écoulé depuis la nouvelle image précédente (null pour la première) ; un intervalle
 *   > [pauseMs] (pause, saut, menu) n'est pas compté ;
 * - `renderMs` : durée du rendu de l'image (de `onDrawFrame` à la fin de `glFinish`).
 *
 * Repli : sur chaque fenêtre de [windowFrames] images d'une même chaîne, si la médiane de `renderMs` dépasse
 * [thresholdMs], la chaîne est plafonnée à la chaîne inférieure ([cap]) jusqu'à la fin de la lecture (pas de nouvel
 * essai). Bilan : toutes les [reportEvery] images, nombre d'images, images en retard (intervalle > [lateMs]) et médiane
 * de `renderMs` (critères A6/A8 de FEAT-022).
 */
class Anime4kGovernor(
    val windowFrames: Int = 120,
    val thresholdMs: Double = 30.0,
    val reportEvery: Int = 300,
    val lateMs: Double = 50.0,
    val pauseMs: Double = 1000.0,
) {
    sealed class Event {
        data class Degrade(val from: Anime4kChain, val to: Anime4kChain, val medianRenderMs: Double) : Event()
        data class Report(val chain: Anime4kChain, val frames: Int, val lateFrames: Int, val medianRenderMs: Double) : Event() {
            val latePercent: Double get() = if (frames == 0) 0.0 else 100.0 * lateFrames / frames
        }
    }

    /** Plafond courant : aucune chaîne plus coûteuse n'est utilisée dans cette lecture. */
    var cap: Anime4kChain = Anime4kChain.RESTORE_CNN
        private set

    private var windowChain: Anime4kChain? = null
    private val windowRender = ArrayList<Double>(windowFrames)
    private var reportChain: Anime4kChain? = null
    private val reportRender = ArrayList<Double>(reportEvery)
    private var reportLate = 0

    /** Chaîne effectivement utilisable pour une chaîne demandée. */
    fun effective(requested: Anime4kChain): Anime4kChain = requested.cappedBy(cap)

    /** Repli immédiat (échec de compilation, FBO flottant refusé) : plafonne sous [failed]. */
    fun markFailed(failed: Anime4kChain): Anime4kChain? {
        val lower = failed.lower() ?: return null
        if (lower.ordinal > cap.ordinal) cap = lower
        resetWindows()
        return lower
    }

    /** Une image rendue avec [chain] ; renvoie les événements (repli, bilan) à journaliser. */
    fun onFrame(chain: Anime4kChain, intervalMs: Double?, renderMs: Double): List<Event> {
        val events = ArrayList<Event>(2)
        if (chain != windowChain) { windowChain = chain; windowRender.clear() }
        if (chain != reportChain) { flushReport()?.let(events::add); reportChain = chain }

        val counted = intervalMs == null || intervalMs <= pauseMs
        if (counted) {
            windowRender.add(renderMs)
            reportRender.add(renderMs)
            if (intervalMs != null && intervalMs > lateMs) reportLate++
        }

        if (reportRender.size >= reportEvery) flushReport()?.let(events::add)

        if (windowRender.size >= windowFrames) {
            val m = median(windowRender)
            windowRender.clear()
            val lower = chain.lower()
            if (m > thresholdMs && lower != null) {
                if (lower.ordinal > cap.ordinal) cap = lower
                events.add(Event.Degrade(chain, lower, m))
                windowChain = null
            }
        }
        return events
    }

    private fun flushReport(): Event.Report? {
        val chain = reportChain ?: return null
        if (reportRender.isEmpty()) return null
        val r = Event.Report(chain, reportRender.size, reportLate, median(reportRender))
        reportRender.clear(); reportLate = 0
        return r
    }

    private fun resetWindows() {
        windowChain = null; windowRender.clear()
    }

    companion object {
        fun median(values: List<Double>): Double {
            if (values.isEmpty()) return 0.0
            val s = values.sorted()
            val n = s.size
            return if (n % 2 == 1) s[n / 2] else (s[n / 2 - 1] + s[n / 2]) / 2.0
        }

        /** Ligne de bilan du logcat `LmpPlus/GlFilter` (format stable, lu par les campagnes A6/A8). */
        fun formatReport(r: Event.Report): String =
            "Anime4K bilan chaîne=${r.chain.logName} images=${r.frames} retard=${r.lateFrames} " +
                "(${"%.1f".format(java.util.Locale.ROOT, r.latePercent)} %) rendu_médian=" +
                "${"%.1f".format(java.util.Locale.ROOT, r.medianRenderMs)} ms"

        fun formatDegrade(d: Event.Degrade): String =
            "Anime4K repli ${d.from.logName} -> ${d.to.logName} : rendu médian " +
                "${"%.1f".format(java.util.Locale.ROOT, d.medianRenderMs)} ms > seuil (lecture en cours)"
    }
}
