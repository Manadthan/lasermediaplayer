package io.github.manadthan.lmplight.core

import kotlin.math.abs
import kotlin.math.round

/**
 * FEAT-045b S1 — rafraîchissement de l'écran visé par chaque image : le plus proche de son heure sur l'horloge du son.
 *
 * L'heure de chaque image est calculée depuis la position du son, qui tremble de quelques millisecondes ; l'écart entre
 * horodatages et horloge système est donc lissé. Quand la durée d'une image est un nombre entier de rafraîchissements
 * (horodatages 2:3 des DVD NTSC), le rang visé garde une hystérésis : une heure à mi-chemin entre deux rafraîchissements
 * ne fait pas alterner l'un et l'autre. L'écran (59,65 Hz sur la Tab S3) et le DVD (59,94) dérivent d'un rafraîchissement
 * toutes les ~8 s : il est repris sur une image longue (3 → 2), jamais sur une courte (2 → 1), qui ferait un à-coup.
 *
 * Classe pure (temps en ns de `System.nanoTime`), utilisable de plusieurs fils.
 */
class VsyncScheduler(nominalHz: Double = 60.0) {
    private var periodNs = 1e9 / nominalHz
    private var phaseNs = 0L
    private var known = false
    private var speed = 1.0

    private var offsetNs = 0.0
    private var samples = 0
    private var outliers = 0
    private var lastTargetNs = 0L
    private var lastDueNs = 0.0
    private var hasLast = false
    private var lastWhole = 0.0
    /** Horloge du son réapprise en pleine lecture (saut de position) : chacune peut faire un à-coup. */
    var resyncs = 0; private set

    /** L'heure de l'écran est connue : [plan] peut viser un rafraîchissement. */
    val ready: Boolean @Synchronized get() = known
    val period: Double @Synchronized get() = periodNs

    /** Fréquence annoncée par l'écran ; hors plage : heure de l'écran inconnue (S4). */
    @Synchronized fun setRefreshRate(hz: Double) {
        known = false
        if (hz in 20.0..250.0) periodNs = 1e9 / hz
    }

    /** Heure d'un rafraîchissement (`Choreographer`) : recale la phase et affine la période. */
    @Synchronized fun onVsync(timeNs: Long) {
        if (known && timeNs > phaseNs) {
            val count = round((timeNs - phaseNs) / periodNs)
            if (count >= 1 && count * periodNs < 10e9) {
                val measured = (timeNs - phaseNs) / count
                if (abs(measured / periodNs - 1.0) < 0.01) periodNs = measured
            }
        }
        phaseNs = timeNs
        known = true
    }

    /** Pause, saut, changement de piste (S3) : l'horloge est réapprise, sans attente. */
    @Synchronized fun discontinuity() { samples = 0; outliers = 0; hasLast = false; lastWhole = 0.0 }

    @Synchronized fun setSpeed(factor: Double) {
        if (factor <= 0.0 || factor == speed) return
        speed = factor
        discontinuity()
    }

    /**
     * Heure du rafraîchissement visé par l'image [ptsUs], ou null : à afficher tout de suite. [positionUs] : position du
     * son sur le même axe, à l'instant [nowNs].
     */
    @Synchronized fun plan(ptsUs: Long, positionUs: Long, nowNs: Long): Long? {
        if (!known) return null
        val raw = nowNs + (ptsUs - positionUs) * 1000.0 / speed
        if (raw - nowNs !in MIN_AHEAD_NS..MAX_AHEAD_NS) { discontinuity(); return null }
        val sample = raw - ptsUs * 1000.0 / speed
        when {
            samples == 0 -> { offsetNs = sample; samples = 1 }
            abs(sample - offsetNs) > OUTLIER_NS -> if (++outliers >= OUTLIERS) { resyncs++; discontinuity(); offsetNs = sample; samples = 1 }
            else -> { outliers = 0; samples++; offsetNs += (sample - offsetNs) / samples.coerceAtMost(SMOOTHING) }
        }
        val due = ptsUs * 1000.0 / speed + offsetNs
        val x = (due - phaseNs) / periodNs
        var k = round(x)
        if (hasLast) {
            val step = (due - lastDueNs) / periodNs
            val follow = round((lastTargetNs - phaseNs) / periodNs) + round(step)
            if (abs(step - round(step)) < WHOLE_STEP) {
                val whole = round(step)
                // rattrapage permis : raccourcir l'image la plus longue des deux dernières, allonger la plus courte
                val allowed = if (follow > x) whole >= lastWhole else whole <= lastWhole
                if (abs(follow - x) <= HYSTERESIS || (!allowed && abs(follow - x) <= HYSTERESIS_MAX)) k = follow
                lastWhole = whole
            }
        }
        val target = (phaseNs + k * periodNs).toLong()
        lastTargetNs = target; lastDueNs = due; hasLast = true
        return target
    }

    companion object {
        private const val MIN_AHEAD_NS = -100e6
        private const val MAX_AHEAD_NS = 500e6
        private const val OUTLIER_NS = 20e6
        private const val OUTLIERS = 5
        private const val SMOOTHING = 32
        private const val WHOLE_STEP = 0.1
        private const val HYSTERESIS = 0.7
        private const val HYSTERESIS_MAX = 1.0

        /**
         * L'écran affiche une image au 1er rafraîchissement qui suit son heure demandée : elle est demandée 0,8 période avant
         * le visé (même marge que `VideoFrameReleaseHelper` de Media3) pour qu'un léger décalage n'en fasse pas rater un.
         */
        fun presentationNs(targetNs: Long, periodNs: Double): Long = targetNs - (periodNs * 0.8).toLong()

        /** L'image est dessinée au plus 75 ms (réelles) avant son heure : rendu, GPU et composition compris. */
        const val HANDOFF_US = 75_000L
        /** Media3 (`DecoderVideoRenderer`) remet une image dès qu'elle est à moins de 30 ms (de vidéo) de sa position. */
        const val MEDIA3_WINDOW_US = 30_000L

        /** FEAT-099 — image remise plus tôt encore, d'une durée d'image (de vidéo ; 50 ms au plus), pour être connue quand la précédente est dessinée. */
        const val NEXT_IMAGE_US = 51_000L

        /** Avance (µs de vidéo) à ajouter à la position vue par le rendu pour tenir [HANDOFF_US] à la vitesse [speed], image suivante comprise. */
        fun renderLeadUs(speed: Double): Long = (HANDOFF_US * speed).toLong() + NEXT_IMAGE_US - MEDIA3_WINDOW_US
    }
}
