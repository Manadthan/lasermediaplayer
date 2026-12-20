package io.github.manadthan.lmplight.core

import java.util.Locale
import kotlin.math.abs

/**
 * FEAT-030b S9 — écart image / son mesuré au rendu de chaque image : horodatage de l'image − position de l'horloge
 * audio (rendu du FLAC) à l'instant d'affichage prévu (µs ; > 0 : image en avance sur le son). Appelé depuis le fil
 * du renderer vidéo, lu par le fil principal toutes les ~25 s (`Synchro bilan`).
 */
class SyncStats {
    private var values = LongArray(2048)
    private var n = 0

    @Synchronized fun record(errorUs: Long) {
        if (n == values.size) values = values.copyOf(n * 2)
        values[n++] = errorUs
    }

    /** Fenêtre écoulée depuis le dernier appel (puis remise à zéro), null sans image mesurée. */
    @Synchronized fun take(): SyncWindow? {
        if (n == 0) return null
        val w = SyncWindow.of(values.copyOf(n))
        n = 0
        return w
    }

    @Synchronized fun clear() { n = 0 }
}

/** Bilan d'une fenêtre : écart absolu (médiane, p95, max, ms), écart signé médian, nombre d'images mesurées. */
data class SyncWindow(val medianMs: Double, val p95Ms: Double, val maxMs: Double, val signedMedianMs: Double, val frames: Int) {
    fun line(seconds: Double, track: String, offsetMs: Long, prefix: String = "Synchro bilan"): String = String.format(Locale.ROOT,
        "%s %.1f s écart_med=%.1f ms écart_p95=%.1f ms écart_max=%.1f ms signé_med=%.1f ms images=%d piste=%s palier=%d ms",
        prefix, seconds, medianMs, p95Ms, maxMs, signedMedianMs, frames, track, offsetMs)

    companion object {
        fun of(errorsUs: LongArray): SyncWindow {
            val abs = errorsUs.map { abs(it) }.sorted()
            val signed = errorsUs.sorted()
            fun q(l: List<Long>, p: Double) = l[((l.size - 1) * p).toInt()] / 1000.0
            return SyncWindow(q(abs, 0.5), q(abs, 0.95), abs.last() / 1000.0, q(signed, 0.5), errorsUs.size)
        }
    }
}

/** FEAT-030b S9 — ligne de journal d'un saut (type, positions vidéo, durée jusqu'à « terminé », détail optionnel). */
object JumpLog {
    fun line(kind: JumpKind, fromMs: Long, toMs: Long, durationMs: Long, detail: String? = null): String =
        "Saut ${kind.log} ${Jumps.clock(fromMs)} → ${Jumps.clock(toMs)} terminé en $durationMs ms" +
            (detail?.takeIf { it.isNotEmpty() }?.let { " ($it)" } ?: "")
}
