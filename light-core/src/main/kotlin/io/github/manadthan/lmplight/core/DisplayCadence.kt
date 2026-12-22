package io.github.manadthan.lmplight.core

import java.util.Locale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.round

/** Fenêtre de régularité close : [histogram] = images restées 0-1, 2, 3, 4 rafraîchissements ou plus. */
data class CadenceReport(val line: String, val intervals: Int, val histogram: List<Int>, val irregular: Int, val ratio: Double,
                         /** FEAT-045b S5 — images mal placées / images dont le rafraîchissement visé est connu. */
                         val misplaced: Int = 0, val placed: Int = 0) {
    val irregularPct: Double get() = if (intervals > 0) irregular * 100.0 / intervals else 0.0
}

/**
 * FEAT-044 S8 — régularité d'affichage : nombre de rafraîchissements de l'écran entre deux images dessinées.
 *
 * C'est une **estimation** : la fin du dessin est ramenée au rafraîchissement suivant de la grille de `Choreographer`
 * ([onVsync]) ; l'heure réelle d'affichage n'est pas connue. Un intervalle est irrégulier s'il diffère de ⌊r⌋ et ⌈r⌉, où
 * r = rafraîchissements par image d'après les horodatages vidéo (24 ou 25 i/s à 60 Hz : 2 ou 3 attendus).
 */
class DisplayCadence(nominalHz: Double = 60.0) {
    private var periodNs = 1e9 / nominalHz
    private var phaseNs = Long.MIN_VALUE
    private var speed = 1.0
    private var lastIndex = Long.MIN_VALUE
    private var lastPtsUs = 0L
    private val intervals = ArrayList<Int>(1024)
    private val ptsDeltas = ArrayList<Long>(1024)
    private var lastShownNs = Long.MIN_VALUE
    /** Écart affiché − visé de chaque image, en rafraîchissements. */
    private val shifts = ArrayList<Double>(1024)
    /** Ajout de fin de ligne : origine de la mesure et calage (« mesure=écran calage=oui »). */
    @Volatile var suffix = ""

    /** Fréquence annoncée par l'écran ; affinée ensuite par [onVsync]. */
    @Synchronized fun setRefreshRate(hz: Double) {
        if (hz !in 20.0..250.0) return
        periodNs = 1e9 / hz
        phaseNs = Long.MIN_VALUE
        lastIndex = Long.MIN_VALUE
        lastShownNs = Long.MIN_VALUE
    }

    /** Heure d'un rafraîchissement (`Choreographer`, ~1 fois par seconde) : recale la phase et la période. */
    @Synchronized fun onVsync(timeNs: Long) {
        val prev = phaseNs
        if (prev != Long.MIN_VALUE && timeNs > prev) {
            val count = round((timeNs - prev) / periodNs)
            // Mesure utilisable seulement si le nombre de périodes est certain (moins de 10 s entre deux relevés)
            if (count >= 1 && count * periodNs < 10e9) {
                val measured = (timeNs - prev) / count
                if (abs(measured / periodNs - 1.0) < 0.01) periodNs = measured
            }
        }
        if (lastIndex != Long.MIN_VALUE && prev != Long.MIN_VALUE) {
            // Les numéros de rafraîchissement restent continus quand la phase est recalée
            lastIndex -= round((timeNs - prev) / periodNs).toLong()
        }
        phaseNs = timeNs
    }

    /** Pause, saut, changement de piste ou de vitesse : l'intervalle en cours n'est pas compté. */
    @Synchronized fun discontinuity() { lastIndex = Long.MIN_VALUE; lastShownNs = Long.MIN_VALUE }

    /** Vitesse de lecture ; la fenêtre en cours est abandonnée si elle change. */
    @Synchronized fun setSpeed(factor: Double) {
        if (factor <= 0.0 || factor == speed) return
        speed = factor
        clear()
    }

    /** Nouvelle image dessinée : fin du dessin [drawnNs] (même horloge que [onVsync]) et horodatage vidéo [ptsUs]. */
    @Synchronized fun onFrame(drawnNs: Long, ptsUs: Long) {
        if (phaseNs == Long.MIN_VALUE) return
        val index = ceil((drawnNs - phaseNs) / periodNs).toLong()
        val delta = ptsUs - lastPtsUs
        if (lastIndex != Long.MIN_VALUE && delta in 1..MAX_PTS_DELTA_US) {
            intervals += (index - lastIndex).coerceIn(0, 1000).toInt()
            ptsDeltas += delta
        }
        lastIndex = index
        lastPtsUs = ptsUs
    }

    /**
     * FEAT-045b S5 — image [ptsUs] affichée à [shownNs] (heure donnée par l'écran, ou rafraîchissement estimé) ; [targetNs] :
     * rafraîchissement visé, null s'il n'y en avait pas.
     */
    @Synchronized fun onShown(shownNs: Long, ptsUs: Long, targetNs: Long?) {
        val delta = ptsUs - lastPtsUs
        if (lastShownNs != Long.MIN_VALUE && delta in 1..MAX_PTS_DELTA_US) {
            intervals += round((shownNs - lastShownNs) / periodNs).toLong().coerceIn(0, 1000).toInt()
            ptsDeltas += delta
        }
        if (targetNs != null) shifts += (shownNs - targetNs) / periodNs
        lastShownNs = shownNs
        lastPtsUs = ptsUs
    }

    /** 1er rafraîchissement à partir de [timeNs] (estimation) ; [timeNs] si la grille est inconnue. */
    @Synchronized fun nextVsync(timeNs: Long): Long =
        if (phaseNs == Long.MIN_VALUE) timeNs else (phaseNs + ceil((timeNs - phaseNs) / periodNs) * periodNs).toLong()

    private fun clear() {
        intervals.clear(); ptsDeltas.clear(); shifts.clear()
        lastIndex = Long.MIN_VALUE; lastShownNs = Long.MIN_VALUE
    }

    /** Clôture la fenêtre ; null s'il y a trop peu d'images pour juger. La lecture en cours reste continue. */
    @Synchronized fun take(): CadenceReport? {
        if (intervals.size < MIN_INTERVALS) return null
        // Images manquantes écartées de la cadence : un trou ne doit pas changer r (le 2:3 en horodatages reste < 1,6 × la médiane)
        val median = ptsDeltas.sorted()[ptsDeltas.size / 2]
        val frameNs = ptsDeltas.filter { it <= median * 1.6 }.average() * 1000.0 / speed
        val ratio = frameNs / periodNs
        val nearest = round(ratio)
        val exact = abs(ratio - nearest) < 0.05
        val lo = (if (exact) nearest else floor(ratio)).toInt()
        val hi = (if (exact) nearest else ceil(ratio)).toInt()
        val hist = IntArray(4)
        for (d in intervals) hist[d.coerceIn(1, 4) - 1]++
        val irregular = intervals.count { it != lo && it != hi }
        val n = intervals.size
        val line = String.format(
            Locale.ROOT,
            "Affichage bilan intervalles=%d écran=%.2f Hz vidéo=%.2f i/s r=%.2f 1:%d 2:%d 3:%d 4+:%d irréguliers=%d (%.1f %%)",
            n, 1e9 / periodNs, 1e9 / frameNs, ratio, hist[0], hist[1], hist[2], hist[3], irregular, irregular * 100.0 / n,
        )
        // Un décalage constant (composition de l'écran) n'est pas un défaut : seul l'écart à la médiane compte
        val shift = if (shifts.isEmpty()) 0.0 else shifts.sorted()[shifts.size / 2]
        val placed = shifts.size
        val misplaced = shifts.count { abs(it - shift) > 0.5 }
        val tail = if (placed == 0) "" else String.format(Locale.ROOT, " mal_placées=%d/%d (%.1f %%) décalage=%.1f",
            misplaced, placed, misplaced * 100.0 / placed, shift) + (if (suffix.isEmpty()) "" else " $suffix")
        intervals.clear(); ptsDeltas.clear(); shifts.clear()
        return CadenceReport(line + tail, n, hist.toList(), irregular, ratio, misplaced, placed)
    }

    companion object {
        const val MIN_INTERVALS = 24
        /** Au-delà (1 s), c'est un saut et non une image manquante. */
        private const val MAX_PTS_DELTA_US = 1_000_000L
    }
}
