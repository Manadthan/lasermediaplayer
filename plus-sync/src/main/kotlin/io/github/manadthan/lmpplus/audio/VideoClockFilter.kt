package io.github.manadthan.lmpplus.audio

import kotlin.math.abs

/**
 * Filtre de la position vidéo transmise au moteur FlacSync (point 2 du laboratoire, « gigue RP6 » ; décision du
 * 2026-12-02). Kotlin pur, appliqué par la couche d'intégration AVANT le moteur : [SyncPolicy] et [FlacSyncCore]
 * (V2.1) ne changent pas.
 *
 * Constat RP6 : la position annoncée par libVLC (TimeChanged, DVD lu par un lecteur USB) se fige parfois plus
 * d'une seconde puis rattrape, l'image restant fluide. Au-delà de 1 s d'écart, SyncPolicy réancre son horloge sur
 * la valeur figée puis sur le rattrapage : la PLL corrige une dérive inexistante (changements de vitesse toutes les
 * 3-5 s, recalages).
 *
 * Principe : la vidéo avance au rythme de l'horloge murale, donc écart = (TimeChanged − horloge) est constant hors
 * seek / pause. Un TimeChanged ne peut arriver qu'en RETARD : parmi les [window] derniers écarts proches de la
 * médiane (±[toleranceMs]), le plus grand est le plus juste. Le moteur reçoit horloge + cet écart. Une valeur hors
 * tolérance (figée, aberrante) est ignorée ; un vrai saut (valeurs COHÉRENTES entre elles, alors qu'une valeur figée
 * recule à chaque événement) est accepté après [confirm] valeurs. [reset] sur seek, pause / reprise, menu.
 * Simulateur : variante « A-max » de `./lab.sh sim-experiments` (documentation/SYNC-GIGUE-RP6.md du labo).
 */
class VideoClockFilter(
    private val window: Int = 9,
    private val toleranceMs: Long = 300L,
    private val confirm: Int = 4,
) {
    private val offsets = ArrayDeque<Long>()
    private val pending = ArrayList<Long>()

    /** Valeurs ignorées (figées ou aberrantes) et sauts acceptés depuis la création : diagnostic. */
    var rejected = 0; private set
    var jumpsAccepted = 0; private set

    /** Oublie l'historique (seek, pause, reprise, menu). [seekTargetMs] : position connue juste après un seek. */
    fun reset(nowMs: Long? = null, seekTargetMs: Long? = null) {
        offsets.clear(); pending.clear()
        if (nowMs != null && seekTargetMs != null) push(seekTargetMs - nowMs)
    }

    /** Position vidéo à transmettre au moteur pour un TimeChanged [vlcTimeMs] reçu à [nowMs]. */
    fun filter(vlcTimeMs: Long, nowMs: Long): Long {
        val off = vlcTimeMs - nowMs
        if (offsets.isEmpty()) { push(off); return vlcTimeMs }
        if (abs(off - center()) <= toleranceMs) { pending.clear(); push(off); return nowMs + estimate() }
        pending += off
        if (pending.size >= confirm) {
            val recent = pending.takeLast(confirm)
            if (recent.max() - recent.min() <= toleranceMs) {
                jumpsAccepted++; offsets.clear(); recent.forEach(::push); pending.clear()
                return nowMs + estimate()
            }
        }
        rejected++
        return nowMs + estimate()
    }

    private fun push(off: Long) { offsets += off; while (offsets.size > window) offsets.removeFirst() }
    private fun center(): Long = offsets.sorted()[offsets.size / 2]
    private fun estimate(): Long {
        val sorted = offsets.sorted()
        val c = sorted[sorted.size / 2]
        return sorted.last { it <= c + toleranceMs }
    }
}
