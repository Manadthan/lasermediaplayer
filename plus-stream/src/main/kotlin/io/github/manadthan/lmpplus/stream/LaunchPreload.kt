package io.github.manadthan.lmpplus.stream

import java.util.Locale

/**
 * Préchargement au lancement d'un ISO du cloud (Tab S3, 2026-12-19) : la lecture est mise en pause au début du
 * titre, le temps de charger ~10 s d'ISO ([targetBlocks] blocs de 1 Mio) et de finir le FLAC de l'épisode, puis
 * reprend. Au plus [maxMs] ; au moins [minMs] (le FLAC de l'épisode n'est demandé qu'une fois l'épisode reconnu,
 * ~2 s après le début du titre). Pur : horloge et état fournis, testé sur JVM.
 */
class LaunchPreload(
    val targetBlocks: Int = CachedSource.LAUNCH_AHEAD_BLOCKS,
    val maxMs: Long = 10_000,
    val minMs: Long = 3_000,
) {
    enum class End { READY, TIMEOUT }

    /** Fin du préchargement à [elapsedMs] (null : continuer), d'après les blocs d'avance et le FLAC en cours. */
    fun end(elapsedMs: Long, aheadBlocks: Int, flacPending: Boolean): End? = when {
        elapsedMs >= maxMs -> End.TIMEOUT
        elapsedMs >= minMs && aheadBlocks >= targetBlocks && !flacPending -> End.READY
        else -> null
    }

    /** Ligne du journal Plus en fin de préchargement. */
    fun line(end: End, elapsedMs: Long, aheadBlocks: Int, flacPending: Boolean): String = String.format(Locale.ROOT,
        "préchargement au lancement : %.1f s, ISO %d/%d Mio d'avance, FLAC %s%s",
        elapsedMs / 1000.0, aheadBlocks.coerceAtMost(targetBlocks), targetBlocks,
        if (flacPending) "en cours" else "prêt ou absent",
        if (end == End.TIMEOUT) " (délai de ${maxMs / 1000} s atteint)" else "")
}
