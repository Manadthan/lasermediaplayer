package io.github.manadthan.lmpplus.stream

import java.io.IOException
import java.util.TreeMap
import java.util.TreeSet

/**
 * FEAT-059 — les secteurs illisibles d'une copie : lesquels, les codes d'erreur du lecteur, le temps passé à les relire.
 * Sert à la question « Continuer malgré tout ? » et au journal exporté (des secteurs lents à échouer font penser à une
 * rayure, des échecs immédiats en série à un problème de lecteur ou d'USB). Rempli par le fil de [DiscCopier] ; à lire
 * de ce fil, ou une fois la copie finie.
 */
class ReadTrouble {
    private val bad = TreeSet<Long>()
    private val codes = TreeMap<String, Int>()
    private var lostNanos = 0L

    /** Secteurs illisibles jusqu'ici. */
    val count: Int get() = bad.size
    val ranges: List<SectorRange> get() = DiscCopier.ranges(bad.toList())

    operator fun contains(sector: Long) = sector in bad
    fun noneIn(start: Long, count: Int) = bad.subSet(start, start + count).isEmpty()

    /** [sector] abandonné : dernière erreur [cause] (null : lecture trop courte), [nanos] passés à l'essayer. */
    internal fun add(sector: Long, cause: IOException?, nanos: Long) {
        bad += sector
        val code = when (cause) {
            null -> "court"
            is DriveReadException -> cause.status.toString()
            else -> cause.javaClass.simpleName
        }
        codes[code] = (codes[code] ?: 0) + 1
        lostNanos += nanos
    }

    /** Une ligne de journal : nombre, codes, temps, premières zones ([MAX_RANGES] au plus). Aucun nom de disque. */
    fun describe(): String {
        val r = ranges
        return "illisibles=$count zones=${r.size} codes=$codes durée=${lostNanos / 1_000_000_000} s " +
            "secteurs=" + r.take(MAX_RANGES).joinToString(",") { "${it.sector}+${it.count}" } + if (r.size > MAX_RANGES) ",…" else ""
    }

    private companion object { const val MAX_RANGES = 20 }
}
