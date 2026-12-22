package io.github.manadthan.lmplight.core

import java.util.TreeMap

/**
 * FEAT-050 — ce que l'IFO dit d'une cellule pour y sauter : [vobus], débuts de ses VOBU (secteurs absolus, croissants) ;
 * [entries], table de temps (secteur absolu du VOBU, instant dans la cellule en 90 kHz), vide si le disque n'en a pas.
 */
class CellSeek(val vobus: LongArray, val entries: List<Pair<Long, Long>>)

/** Comment l'endroit d'un saut a été trouvé (journal S6). */
enum class SeekMethod(val log: String) { TABLE("table"), MARK("repère"), PRORATA("prorata") }

/**
 * FEAT-050 — repères « secteur → instant » d'une cellule : son début, la table de temps du DVD (le VOBU **contient**
 * l'instant : il commence au plus tard à cet instant) et les packs NAV lus (instant exact). Un repère qui contredit ses
 * voisins est refusé. Entre deux repères : prorata des secteurs.
 */
internal class SeekMarks(private val cell: TimedCell) {
    private val bySector = TreeMap<Long, Long>()             // secteur virtuel → instant (90 kHz, axe de l'épisode)
    private val byTime = TreeMap<Long, Long>()
    private val exact = HashSet<Long>()
    private var vobus = LongArray(0)                         // secteurs virtuels
    private val endSector = cell.virtualStart + cell.cell.sectors
    private val endTime = cell.outStart + cell.duration

    init { bySector[cell.virtualStart] = cell.outStart; byTime[cell.outStart] = cell.virtualStart; exact += cell.virtualStart }

    class Mark(val sector: Long, val time: Long)

    @Synchronized fun attach(s: CellSeek) {
        val shift = cell.virtualStart - cell.cell.firstSector
        vobus = LongArray(s.vobus.size) { s.vobus[it] + shift }
        for ((sector, at) in s.entries) put(sector + shift, cell.outStart + at, isExact = false)
    }

    @Synchronized fun knows(sector: Long) = sector in exact

    @Synchronized fun put(sector: Long, time: Long, isExact: Boolean): Boolean {
        if (sector !in cell.virtualStart until endSector || time !in cell.outStart..endTime) return false
        val old = bySector[sector]
        if (old != null && (!isExact || sector in exact)) return false
        if (bySector.lowerEntry(sector)?.let { it.value >= time } == true || bySector.higherEntry(sector)?.let { it.value <= time } == true) return false
        if (old != null) byTime.remove(old)
        bySector[sector] = time; byTime[time] = sector
        if (isExact) exact += sector
        return true
    }

    private fun before(t: Long): Mark = (byTime.floorEntry(t - LEAD) ?: byTime.firstEntry()).let { Mark(it.value, it.key) }
    private fun after(m: Mark): Mark = bySector.higherEntry(m.sector)?.let { Mark(it.key, it.value) } ?: Mark(endSector, endTime)

    /** VOBU à lire pour se rapprocher de [t], ou null : déjà assez près, ou aucun VOBU entre les deux repères. */
    @Synchronized fun probe(t: Long): Long? {
        val a = before(t)
        if (t - a.time <= CLOSE || vobus.isEmpty()) return null
        val b = after(a)
        val lo = firstAfter(a.sector)
        val hi = firstAfter(b.sector - 1) - 1
        if (lo > hi) return null
        return vobus[(firstAfter(between(a, b, t - AIM)) - 1).coerceIn(lo, hi)]
    }

    /** Index du 1er VOBU strictement après [sector]. */
    private fun firstAfter(sector: Long): Int { val i = vobus.binarySearch(sector); return if (i >= 0) i + 1 else -i - 1 }

    private fun between(a: Mark, b: Mark, t: Long): Long =
        if (b.time <= a.time) a.sector
        else a.sector + ((t - a.time).coerceIn(0, b.time - a.time).toDouble() / (b.time - a.time) * (b.sector - a.sector)).toLong()

    /** Où reprendre pour atteindre [t] : le dernier repère d'avant ; trop loin (lectures impossibles), le prorata. */
    @Synchronized fun seek(t: Long): Triple<Long, Long, SeekMethod> {
        val a = before(t)
        val b = after(a)
        val adjacent = vobus.isNotEmpty() && firstAfter(a.sector) > firstAfter(b.sector - 1) - 1
        if (t - a.time <= CLOSE || adjacent) return Triple(a.sector, a.time, if (a.sector in exact) SeekMethod.MARK else SeekMethod.TABLE)
        var s = between(a, b, t - AIM)
        if (vobus.isNotEmpty()) s = maxOf(a.sector, vobus[(firstAfter(s) - 1).coerceAtLeast(0)])
        s = s.coerceIn(cell.virtualStart, endSector - 1)
        return Triple(s, timeAt(s.toDouble()), SeekMethod.PRORATA)
    }

    /** Instant (90 kHz) d'un secteur (fraction comprise). */
    @Synchronized fun timeAt(sector: Double): Long {
        val s = sector.coerceIn(cell.virtualStart.toDouble(), endSector.toDouble())
        val e = bySector.floorEntry(s.toLong().coerceAtLeast(cell.virtualStart)) ?: return cell.outStart
        val b = after(Mark(e.key, e.value))
        return if (b.sector <= e.key) e.value else e.value + ((s - e.key) / (b.sector - e.key) * (b.time - e.value)).toLong()
    }

    companion object {
        /** Repère assez près de la position demandée. */
        const val CLOSE = 90L * 2_400
        /** Marge avant la position : la 1re image d'un VOBU peut suivre de 2 images le début annoncé. */
        const val LEAD = 90L * 200
        /** Une lecture vise un peu avant la position, pour tomber du bon côté. */
        const val AIM = 90L * 1_200
    }
}
