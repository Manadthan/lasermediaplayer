package io.github.manadthan.lmplight.core

import java.util.concurrent.Callable
import java.util.concurrent.Executors

/** FEAT-030a — pack de navigation (NAV) d'un VOBU : `vobu_s_ptm` / `vobu_e_ptm` de sa PCI (horloge 90 kHz). */
object Nav {
    /** Début et fin de présentation du VOBU dont [sector] est le pack NAV, ou null si ce n'en est pas un. */
    fun ptm(sector: ByteArray, at: Int = 0): Pair<Long, Long>? {
        if (sector.size < at + SECTOR) return null
        if (!startCode(sector, at, 0xBA) || sector.u8(at + 4) and 0xC0 != 0x40) return null
        var o = at + 14 + (sector.u8(at + 13) and 7)
        if (!startCode(sector, o, 0xBB)) return null
        o += 6 + sector.be16(o + 4)
        if (!startCode(sector, o, 0xBF) || sector.u8(o + 6) != 0x00) return null   // PCI = sous-flux 0 du flux privé 2
        val pci = o + 7
        return sector.be32(pci + 12) to sector.be32(pci + 16)
    }

    internal fun startCode(b: ByteArray, o: Int, id: Int) =
        o + 3 < b.size && b[o].toInt() == 0 && b[o + 1].toInt() == 0 && b[o + 2].toInt() == 1 && b.u8(o + 3) == id
}

/**
 * Une cellule placée sur l'axe de temps de l'épisode : présentée de [sPtm] à [ePtm] dans son VOB, de [outStart] à
 * [outStart] + ([ePtm] - [sPtm]) dans l'épisode. [offset] recale les PTS du VOB : PTS épisode = PTS VOB + [offset].
 */
data class TimedCell(val cell: Cell, val sPtm: Long, val ePtm: Long, val outStart: Long, val virtualStart: Long) {
    val duration: Long get() = ePtm - sPtm
    val offset: Long get() = outStart - sPtm
}

/**
 * FEAT-030a — l'épisode à lire : ses cellules mises bout à bout. Le flux « virtuel » lu par le lecteur est la suite
 * des secteurs des cellules ; chaque cellule est recalée d'après ses packs NAV (1er VOBU : début, dernier VOBU : fin),
 * soit 2 secteurs par cellule lus à l'ouverture — durées réelles, pas les timecodes de l'IFO (×1001/1000).
 */
class EpisodeTimeline(val cells: List<TimedCell>) {
    /** Durée en 90 kHz. */
    val duration: Long get() = cells.sumOf { it.duration }
    val totalSectors: Long get() = cells.sumOf { it.cell.sectors }
    private val marks = cells.map { SeekMarks(it) }

    /** FEAT-050 — ajoute ce que l'IFO sait de chaque cellule ([LightDisc.seekTables], même ordre que [cells]). */
    fun attach(tables: List<CellSeek>) {
        if (tables.size == cells.size) marks.forEachIndexed { i, m -> m.attach(tables[i]) }
    }

    /** FEAT-050 — pack NAV rencontré au secteur virtuel [v] (lecture en cours) : repère exact, sans rien lire de plus. */
    fun learn(v: Long, sector: ByteArray, at: Int = 0) {
        val i = cellAt(v)
        if (marks.isEmpty() || marks[i].knows(v)) return
        val (s, _) = Nav.ptm(sector, at) ?: return
        marks[i].put(v, s + cells[i].offset, isExact = true)
    }

    private fun cellOf(t: Long) = cells.indexOfLast { it.outStart <= t }.coerceAtLeast(0)

    /** FEAT-050 — vrai s'il faut lire dans la vidéo pour bien viser [time90k]. */
    fun needsReads(time90k: Long): Boolean {
        if (cells.isEmpty()) return false
        val t = time90k.coerceIn(0, duration)
        return marks[cellOf(t)].probe(t) != null
    }

    /**
     * FEAT-050 S4 — se rapproche de [time90k] en lisant au plus [maxReads] packs NAV ([read] : un secteur absolu de l'ISO,
     * null si la lecture échoue). Renvoie le nombre de lectures.
     */
    fun refine(time90k: Long, maxReads: Int = SEEK_READS, read: (Long) -> ByteArray?): Int {
        if (cells.isEmpty()) return 0
        val t = time90k.coerceIn(0, duration)
        val i = cellOf(t)
        var n = 0
        while (n < maxReads) {
            val v = marks[i].probe(t) ?: break
            n++
            val b = read(isoSector(v)) ?: break
            val (s, _) = Nav.ptm(b) ?: break
            if (!marks[i].put(v, s + cells[i].offset, isExact = true)) break
        }
        return n
    }

    /** Instant (90 kHz) de l'octet [byte] du flux virtuel. */
    fun timeOfByte(byte: Long): Long {
        if (cells.isEmpty()) return 0
        val v = (byte / SECTOR).coerceIn(0, (totalSectors - 1).coerceAtLeast(0))
        return marks[cellAt(v)].timeAt(byte.toDouble() / SECTOR)
    }

    /** Index de la cellule qui contient le secteur virtuel [v]. */
    fun cellAt(v: Long): Int {
        var lo = 0
        var hi = cells.size - 1
        while (lo < hi) {
            val mid = (lo + hi + 1) / 2
            if (cells[mid].virtualStart <= v) lo = mid else hi = mid - 1
        }
        return lo
    }

    /** Secteur de l'ISO correspondant au secteur virtuel [v]. */
    fun isoSector(v: Long): Long = cells[cellAt(v)].let { it.cell.firstSector + (v - it.virtualStart) }

    /** Suites contiguës de secteurs de l'ISO à partir du secteur virtuel [v] : (secteur ISO, nombre) jusqu'à la fin. */
    fun runsFrom(v: Long): List<Pair<Long, Long>> {
        val out = ArrayList<Pair<Long, Long>>()
        var i = cellAt(v)
        var start = isoSector(v)
        var count = cells[i].cell.lastSector - start + 1
        while (++i < cells.size) {
            val c = cells[i].cell
            if (c.firstSector == start + count) count += c.sectors
            else { out += start to count; start = c.firstSector; count = c.sectors }
        }
        out += start to count
        return out
    }

    /**
     * Secteur virtuel où reprendre pour atteindre [time90k] et l'instant correspondant : dernier repère connu avant la
     * position (FEAT-050), sinon prorata des secteurs (le démuxeur repart au pack NAV suivant).
     */
    fun seekPoint(time90k: Long): Pair<Long, Long> {
        if (cells.isEmpty()) return 0L to 0L
        val t = time90k.coerceIn(0, duration)
        return marks[cellOf(t)].seek(t).let { it.first to it.second }
    }

    /** FEAT-050 S6 — méthode que [seekPoint] emploie pour [time90k]. */
    fun seekMethod(time90k: Long): SeekMethod {
        if (cells.isEmpty()) return SeekMethod.PRORATA
        val t = time90k.coerceIn(0, duration)
        return marks[cellOf(t)].seek(t).third
    }

    companion object {
        /** FEAT-050 — lectures au plus pour viser un saut. */
        const val SEEK_READS = 3

        /** Lit les packs NAV utiles ([readSector] : un secteur absolu de l'ISO), [parallel] lectures à la fois. */
        fun build(cells: List<Cell>, parallel: Int = 1, readSector: (Long) -> ByteArray): EpisodeTimeline {
            if (cells.isEmpty()) throw DiscException("épisode sans cellule")
            val wanted = cells.flatMap { listOf(it.firstSector, it.lastVobuStart) }.distinct()
            val got: Map<Long, ByteArray> = if (parallel <= 1) wanted.associateWith(readSector) else {
                val pool = Executors.newFixedThreadPool(minOf(parallel, wanted.size))
                try {
                    val futures = wanted.map { s -> s to pool.submit(Callable { readSector(s) }) }
                    futures.associate { (s, f) ->
                        s to try { f.get() } catch (e: java.util.concurrent.ExecutionException) { throw e.cause ?: e }
                    }
                } finally { pool.shutdownNow() }
            }
            var out = 0L
            var virtual = 0L
            val timed = cells.map { c ->
                val (s, _) = Nav.ptm(got.getValue(c.firstSector)) ?: throw DiscException("pas de pack NAV au secteur ${c.firstSector}")
                val (_, e) = Nav.ptm(got.getValue(c.lastVobuStart)) ?: throw DiscException("pas de pack NAV au secteur ${c.lastVobuStart}")
                TimedCell(c, s, e, out, virtual).also { out += it.duration; virtual += c.sectors }
            }
            return EpisodeTimeline(timed)
        }

        /**
         * FEAT-030b A10/A11 — lit l'en-tête de séquence MPEG-2 dans les premiers secteurs de la 1re cellule (déjà lus
         * pour le pack NAV, 0 requête réseau en plus) : permet à `EpisodeExtractor.init()` d'annoncer le format tout de
         * suite sans lire l'octet 0 lors d'une reprise ou d'un changement de piste.
         */
        fun probeSequence(timeline: EpisodeTimeline, headBytes: ByteArray): SequenceInfo? {
            var found: SequenceInfo? = null
            val d = VobDemuxer(timeline, object : VideoSink {
                override fun onSequence(info: SequenceInfo) { if (found == null) found = info }
                override fun onFrame(frame: VideoFrame) {}
            })
            val sectors = headBytes.size / SECTOR
            for (i in 0 until sectors) {
                d.feed(i.toLong(), headBytes, i * SECTOR)
                if (found != null) break
            }
            return found
        }
    }
}
