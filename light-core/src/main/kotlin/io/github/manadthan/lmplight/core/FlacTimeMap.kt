package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import java.util.concurrent.ConcurrentHashMap
import java.util.TreeMap
import kotlin.math.roundToLong

/**
 * FEAT-030b — correspondance entre la position d'une image dans l'épisode (axe de la vidéo, de 0 à la fin de l'aperçu)
 * et l'instant du FLAC de la piste (axe de l'horloge de lecture) : `round(t × rate_factor) + effectiveOffsetMs(t)`,
 * borné à 0 — la formule de `SyncPolicy.computeTargetFlacMs` de Plus, catalogue appliqué (`offset_ms`,
 * `segment_offsets`, `rate_factor`), sans dépendre du moteur FlacSync (FEAT-030 §5). [track] null : identité.
 *
 * FEAT-056 — [silences] (films seulement) : l'image qui n'a pas de VF n'est plus sautée, la VF se tait. L'horloge de
 * lecture devient le temps du FLAC **plus les silences placés avant** : un au début si l'image commence plus de
 * [SILENCE_MIN_MS] avant le FLAC (S3), un à chaque palier qui recule de plus de [SILENCE_MIN_MS] (S3 bis). Sans
 * silence, tout est identique à FEAT-030b. « Axe FLAC » ci-dessous = cette horloge.
 */
class FlacTimeMap(val track: ExternalAudioTrack?, silences: Boolean = false) {
    val rate: Double = track?.rateFactor ?: 1.0

    /** Paliers triés : (début sur l'axe vidéo en ms, décalage en ms) ; le 1er commence à 0 (`offset_ms`). */
    val segments: List<Pair<Long, Long>> = run {
        if (track == null) return@run listOf(0L to 0L)
        val out = ArrayList<Pair<Long, Long>>()
        out += 0L to track.effectiveOffsetMs(0)
        track.segmentOffsets.map { it.fromVideoMs }.filter { it > 0 }.distinct().sorted()
            .forEach { from -> out += from to track.effectiveOffsetMs(from) }
        out
    }

    /** Un silence : instant du FLAC où il est placé, début sur l'horloge de lecture, durée (µs). */
    data class Silence(val flacUs: Long, val clockUs: Long, val lengthUs: Long) { val endUs: Long get() = clockUs + lengthUs }

    val silences: List<Silence>
    /** Silence cumulé (ms) à partir de chaque palier de [segments]. */
    private val added: LongArray

    init {
        val list = ArrayList<Silence>()
        added = LongArray(segments.size)
        var sum = 0L
        if (silences && track != null) segments.forEachIndexed { i, (from, off) ->
            val gap = if (i == 0) -off else segments[i - 1].second - off
            if (gap > SILENCE_MIN_MS) {
                val flac = if (i == 0) 0L else (from * 1000 * rate).roundToLong() + segments[i - 1].second * 1000
                list += Silence(flac, flac + sum * 1000, gap * 1000)
                sum += gap
            }
            added[i] = sum
        }
        this.silences = list
    }

    /** Décalage à ajouter à la position vidéo : catalogue, plus les silences déjà passés. */
    private fun shiftMs(videoMs: Long): Long {
        val i = segments.indexOfLast { it.first <= videoMs }.coerceAtLeast(0)
        return segments[i].second + added[i]
    }

    /** FEAT-056 — instant du fichier FLAC (µs) à l'instant [clockUs] de l'horloge ; dans un silence : là où il reprend. */
    fun fileUs(clockUs: Long): Long {
        var sum = 0L
        for (s in silences) {
            if (clockUs < s.clockUs) break
            if (clockUs < s.endUs) return s.flacUs
            sum += s.lengthUs
        }
        return clockUs - sum
    }

    /** Instant FLAC (ms) de l'image à [videoMs] — = `SyncPolicy.computeTargetFlacMs` (titre commençant à 0). */
    fun flacMs(videoMs: Long): Long {
        val t = videoMs.coerceAtLeast(0)
        val off = shiftMs(t)
        return ((t * rate).roundToLong() + off).coerceAtLeast(0)
    }

    /** Même chose en µs (horodatage des images présentées au lecteur), décalage du palier de la ms [videoUs] / 1000. */
    fun toFlacUs(videoUs: Long): Long {
        val t = videoUs.coerceAtLeast(0)
        val off = shiftMs(t / 1000)
        return ((t * rate).roundToLong() + off * 1000).coerceAtLeast(0)
    }

    /**
     * Inverse (affichage de la position, curseur, reprise) : fonction croissante par morceaux. Dans le trou d'un palier
     * qui avance : début du palier ; dans le recouvrement d'un palier qui recule : le palier le plus récent.
     */
    fun toVideoUs(flacUs: Long): Long {
        for (i in segments.indices.reversed()) {
            val from = segments[i].first
            val off = segments[i].second + added[i]
            val startFlac = (from * 1000 * rate).roundToLong() + off * 1000
            if (flacUs >= startFlac || i == 0) {
                val t = ((flacUs - off * 1000) / rate).roundToLong()
                val end = segments.getOrNull(i + 1)?.first?.times(1000)
                return (if (end != null) minOf(t, end) else t).coerceAtLeast(if (i == 0) 0 else from * 1000)
            }
        }
        return flacUs.coerceAtLeast(0)
    }

    fun toVideoMs(flacMs: Long): Long = toVideoUs(flacMs * 1000) / 1000

    /** Changements de palier : (début vidéo ms, Δ décalage ms) ; Δ < 0 = palier qui recule (images sautées). */
    val steps: List<Pair<Long, Long>> get() = segments.zipWithNext { a, b -> b.first to (b.second - a.second) }.filter { it.second != 0L }

    /** Décalage (ms) du palier courant à [videoMs] (journal `Synchro bilan`). */
    fun offsetAt(videoMs: Long): Long = track?.effectiveOffsetMs(videoMs.coerceAtLeast(0)) ?: 0L

    companion object {
        /** Écart (ms) au-delà duquel un film a un silence au lieu d'un saut d'image (réponse du PE à Q3). */
        const val SILENCE_MIN_MS = 300L
    }
}

/**
 * FEAT-030b — horodatages (µs, axe FLAC) des images décodées mais **non présentées** : les images qu'un palier qui
 * recule rendrait antérieures à la précédente. Partagé entre l'extracteur (qui décide) et le renderer vidéo (qui saute
 * l'image au lieu de l'afficher) ; les images restent décodées (une image P sert de référence aux suivantes).
 */
class FrameSkips {
    private val set: MutableSet<Long> = ConcurrentHashMap.newKeySet()
    fun add(timeUs: Long) { set += timeUs }
    operator fun contains(timeUs: Long) = timeUs in set
    val size: Int get() = set.size
    fun clear() = set.clear()
}

/**
 * FEAT-030b — horodate les images d'un épisode sur l'axe du FLAC ([FlacTimeMap]) et décide, dans l'ordre d'affichage,
 * celles à ne pas présenter : une image est présentée si son horodatage suit celui de la dernière image présentée
 * d'au moins la durée de celle-ci (× `rate_factor`, − 1 ms de tolérance). Effet : palier qui recule de Δ → ⌈Δ / durée⌉ images
 * sautées ; palier qui avance → l'image précédente reste affichée Δ de plus ; ailleurs, aucune image sautée.
 * Les images arrivent dans l'ordre de décodage : la décision est prise quand plus aucune image antérieure ne peut
 * arriver (fenêtre de [HORIZON_US] sur l'axe vidéo), bien avant le rendu (tampon du lecteur de plusieurs secondes).
 */
class FrameScheduler(private val map: FlacTimeMap, private val skips: FrameSkips) {
    private class Pending(val flacUs: Long, val durationUs: Long)
    private val pending = TreeMap<Long, Pending>()        // position vidéo (µs) → image
    private val recent = HashSet<Long>()                  // horodatages émis récemment (unicité)
    private val recentOrder = ArrayDeque<Long>()
    private var lastShown = Long.MIN_VALUE
    private var lastShownDuration = 0L
    private var maxVideoUs = Long.MIN_VALUE

    /** Listener de test : décision (position vidéo µs, horodatage µs, présentée). */
    var onDecision: ((Long, Long, Boolean) -> Unit)? = null

    /** Image à la position [videoUs] (µs) d'une durée [durationUs] : horodatage FLAC (µs) à donner au lecteur. */
    fun onFrame(videoUs: Long, durationUs: Long): Long {
        var ts = map.toFlacUs(videoUs)
        while (ts in recent) ts--                         // horodatages uniques (images sautées comprises)
        recent += ts; recentOrder.addLast(ts)
        if (recentOrder.size > 256) recent -= recentOrder.removeFirst()
        pending[videoUs] = Pending(ts, durationUs)
        if (videoUs > maxVideoUs) maxVideoUs = videoUs
        decide(maxVideoUs - HORIZON_US)
        return ts
    }

    /** Fin du flux : décide les images restantes. */
    fun flush() = decide(Long.MAX_VALUE)

    /** Saut : la 1re image après le saut est présentée. */
    fun reset() {
        pending.clear(); recent.clear(); recentOrder.clear()
        lastShown = Long.MIN_VALUE; lastShownDuration = 0; maxVideoUs = Long.MIN_VALUE
    }

    private fun decide(upTo: Long) {
        while (pending.isNotEmpty() && pending.firstKey() < upTo) {
            val (v, f) = pending.pollFirstEntry().let { it.key to it.value }
            val show = lastShown == Long.MIN_VALUE || f.flacUs >= lastShown + (lastShownDuration * map.rate).toLong() - TOLERANCE_US
            if (show) { lastShown = f.flacUs; lastShownDuration = f.durationUs } else skips.add(f.flacUs)
            onDecision?.invoke(v, f.flacUs, show)
        }
    }

    companion object {
        const val HORIZON_US = 300_000L
        const val TOLERANCE_US = 1_000L
    }
}
