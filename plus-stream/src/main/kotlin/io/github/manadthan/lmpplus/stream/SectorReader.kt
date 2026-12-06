package io.github.manadthan.lmpplus.stream

import java.util.TreeMap

/** Taille d'un secteur de DVD. */
const val SECTOR = 2048

/**
 * FEAT-004 — lecture par secteurs d'une [ByteSource] distante, au moindre nombre de requêtes : chaque requête coûte
 * un aller-retour (~1,1 s sur Google Drive, FEAT-003). Les plages demandées ensemble ([prefetch]) sont regroupées
 * quand l'écart entre elles est ≤ [gapSectors] : lire un trou est moins cher qu'une requête de plus. Une lecture
 * hors des plages déjà reçues ([sectors]) coûte une requête.
 */
class SectorReader(private val source: ByteSource, private val gapSectors: Long = 512) {
    /** Morceaux reçus, par secteur de début. */
    private val chunks = TreeMap<Long, ByteArray>()

    val totalSectors: Long = source.size / SECTOR

    /** Reçoit d'un coup les plages [ranges] (secteur de début, nombre de secteurs), regroupées. */
    fun prefetch(ranges: List<SectorRange>) {
        for (r in coalesce(ranges, gapSectors)) {
            if (covered(r.sector, r.count)) continue
            load(r.sector, r.count)
        }
    }

    /** [count] secteurs à partir de [start] (moins en fin de disque). */
    fun sectors(start: Long, count: Long): ByteArray {
        require(start >= 0 && count >= 0)
        val n = minOf(count, totalSectors - start).coerceAtLeast(0)
        if (n == 0L) return ByteArray(0)
        val hit = chunkFor(start, n)
        if (hit != null) {
            val (cs, data) = hit
            val off = ((start - cs) * SECTOR).toInt()
            return data.copyOfRange(off, off + (n * SECTOR).toInt())
        }
        load(start, n)
        return sectors(start, n)
    }

    /** [length] octets à partir du secteur [start]. */
    fun bytes(start: Long, length: Long): ByteArray {
        val count = (length + SECTOR - 1) / SECTOR
        val b = sectors(start, count)
        return if (b.size.toLong() > length) b.copyOf(length.toInt()) else b
    }

    private fun covered(start: Long, count: Long) = chunkFor(start, minOf(count, totalSectors - start)) != null

    private fun chunkFor(start: Long, count: Long): Pair<Long, ByteArray>? {
        val e = chunks.floorEntry(start) ?: return null
        val end = e.key + e.value.size / SECTOR
        return if (start + count <= end) e.key to e.value else null
    }

    private fun load(start: Long, count: Long) {
        val n = minOf(count, totalSectors - start)
        if (n <= 0) return
        require(n * SECTOR <= Int.MAX_VALUE) { "plage trop grande : $n secteurs" }
        val data = source.read(start * SECTOR, (n * SECTOR).toInt())
        if (data.size.toLong() != n * SECTOR) throw java.io.IOException("lecture courte au secteur $start")
        chunks[start] = data
    }

    companion object {
        /** Plages triées et fusionnées si l'écart est ≤ [gap] secteurs. */
        fun coalesce(ranges: List<SectorRange>, gap: Long): List<SectorRange> {
            val out = mutableListOf<SectorRange>()
            for (r in ranges.filter { it.count > 0 }.sortedBy { it.sector }) {
                val last = out.lastOrNull()
                if (last != null && r.sector <= last.sector + last.count + gap) {
                    val end = maxOf(last.sector + last.count, r.sector + r.count)
                    out[out.size - 1] = SectorRange(last.sector, end - last.sector)
                } else out += r
            }
            return out
        }
    }
}
