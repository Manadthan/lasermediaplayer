package io.github.manadthan.lmplight.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.round

/** FEAT-045b S5 — une image suivie jusqu'à l'écran (ns de `System.nanoTime` ; 0 : inconnu). */
data class FrameTrace(val ptsUs: Long, val targetNs: Long, val handedNs: Long, val drawnNs: Long, val shownNs: Long,
                      val steps: FrameSteps? = null)

/**
 * FEAT-055 S5 — où est passé le temps d'une image (ms) : attente avant tout travail, envoi des plans au GPU, dessin (préparation
 * comprise), dont processeur, et remise de l'image précédente à l'écran. [readyNs] : fin de la préparation d'avance (0 : aucune).
 */
data class FrameSteps(val waitMs: Double, val uploadMs: Double, val drawMs: Double, val cpuMs: Double, val swapMs: Double, val readyNs: Long) {
    fun text(targetNs: Long): String = String.format(Locale.ROOT, " attente=%.0f envoi=%.0f dessin_gl=%.0f cpu=%.0f remise_écran=%.0f prête=%s",
        waitMs, uploadMs, drawMs, cpuMs, swapMs, if (readyNs == 0L) "non" else String.format(Locale.ROOT, "%.0f ms avant", (targetNs - readyNs) / 1e6))
}

/**
 * FEAT-045b S5 — à-coups isolés : une ligne par image restée affichée plus ou moins longtemps que prévu, avec sa cause
 * probable. [MAX_LINES] lignes au plus par fenêtre du bilan ; les suivantes sont seulement comptées.
 */
class HitchLog {
    private var previous: FrameTrace? = null
    private var lines = 0
    var count = 0; private set

    fun reset() { previous = null }
    fun window() { lines = 0; count = 0 }

    fun onFrame(f: FrameTrace, periodNs: Double, speed: Double, streamOffsetUs: Long = 0): String? {
        val p = previous
        previous = f
        if (p == null || p.targetNs == 0L || f.targetNs == 0L || f.ptsUs <= p.ptsUs) return null
        val shown = round((f.shownNs - p.shownNs) / periodNs).toInt()
        val planned = round((f.targetNs - p.targetNs) / periodNs).toInt()
        val due = (f.ptsUs - p.ptsUs) * 1000.0 / speed / periodNs
        val planOff = abs(planned - due) > 1.2
        if (shown == planned && !planOff) return null
        count++
        if (++lines > MAX_LINES) return null
        val handed = (f.targetNs - f.handedNs) / 1e6
        val drawn = (f.targetNs - f.drawnNs) / 1e6
        val cause = when {
            planOff -> "horloge du son"
            handed < LATE_HANDOFF_MS -> "image remise tard par le lecteur"
            drawn < LATE_DRAW_MS -> "dessin tardif"
            else -> "écran"
        }
        val s = (f.ptsUs - streamOffsetUs) / 1e6
        return String.format(Locale.ROOT, "Affichage à-coup à %d:%04.1f affiché=%d visé=%d attendu=%.1f remise=%.0f ms avant dessin=%.0f ms avant%s cause=%s",
            (s / 60).toInt(), s % 60, shown, planned, due, handed, drawn, f.steps?.text(f.targetNs).orEmpty(), cause)
    }

    companion object {
        const val MAX_LINES = 8
        private const val LATE_HANDOFF_MS = 45.0
        private const val LATE_DRAW_MS = 20.0
    }
}
