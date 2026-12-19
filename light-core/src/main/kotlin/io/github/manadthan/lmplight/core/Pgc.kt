package io.github.manadthan.lmplight.core

/** Lecture big-endian dans un tableau d'octets (les aides de plus-stream sont internes à leur module). */
internal fun ByteArray.u8(o: Int) = this[o].toInt() and 0xFF
internal fun ByteArray.be16(o: Int) = (u8(o) shl 8) or u8(o + 1)
internal fun ByteArray.be32(o: Int) = (be16(o).toLong() shl 16) or be16(o + 2).toLong()

const val SECTOR = 2048

/**
 * FEAT-030a — une cellule d'un programme (PGC), secteurs **relatifs au début des VOB de titres** du VTS, comme dans
 * l'IFO (`cell_playback_t` de libdvdread). [lastVobuStart] = début du dernier VOBU de la cellule (son pack NAV donne
 * la fin de présentation de la cellule).
 */
data class CellPlayback(
    val blockMode: Int,
    val blockType: Int,
    val firstSector: Long,
    val lastVobuStart: Long,
    val lastSector: Long,
) {
    /** Cellule d'un bloc d'angles autre que l'angle 1 : à sauter (Light lit l'angle 1). */
    val otherAngle: Boolean get() = blockType == BLOCK_TYPE_ANGLE && blockMode != BLOCK_MODE_FIRST

    companion object {
        const val BLOCK_TYPE_ANGLE = 1
        const val BLOCK_MODE_FIRST = 1
    }
}

/** Une PGC : ses cellules (1..n) et la 1re cellule de chaque programme (1..p). */
class Pgc(val cells: List<CellPlayback>, val programFirstCell: List<Int>) {
    /** Cellules (indices 1-based) du programme [pgn]. */
    fun programCells(pgn: Int): IntRange {
        require(pgn in 1..programFirstCell.size) { "programme $pgn absent (${programFirstCell.size})" }
        val first = programFirstCell[pgn - 1]
        val end = if (pgn < programFirstCell.size) programFirstCell[pgn] - 1 else cells.size
        return first..end
    }
}

/** Entrée de la table des chapitres (PTT) d'un titre du VTS : PGC et programme. */
data class Ptt(val pgcn: Int, val pgn: Int)

/**
 * FEAT-030a — le VTS (VTS_nn_0.IFO) complet pour la lecture : chapitres (PTT) de chaque titre du VTS et PGC (cellules,
 * programmes). Étend `plus-stream/Ifo` (titres et 1er secteur des chapitres) sans le modifier. Offsets : libdvdread.
 */
class VtsIfo(val vtsttVobs: Long, val titles: List<List<Ptt>>, val pgcs: List<Pgc>) {

    /**
     * Cellules lues pour les chapitres [chapters] (1-based, inclus) du titre [vtsTitle] du VTS, dans l'ordre, sans
     * les angles autres que le 1er et sans doublon consécutif.
     */
    fun cellsOf(vtsTitle: Int, chapters: IntRange? = null): List<CellPlayback> =
        cellRefsOf(vtsTitle, chapters).map { (pgcn, cell) -> pgcs[pgcn - 1].cells[cell - 1] }

    /** Comme [cellsOf], en références (PGC, cellule) 1-based. */
    fun cellRefsOf(vtsTitle: Int, chapters: IntRange? = null): List<Pair<Int, Int>> =
        cellsWithChapters(vtsTitle, chapters).map { it.first }

    /** FEAT-030b — chapitre (1-based, numérotation du titre) de chaque cellule de [cellsOf], dans le même ordre. */
    fun cellChaptersOf(vtsTitle: Int, chapters: IntRange? = null): List<Int> =
        cellsWithChapters(vtsTitle, chapters).map { it.second }

    private fun cellsWithChapters(vtsTitle: Int, chapters: IntRange?): List<Pair<Pair<Int, Int>, Int>> {
        val ptts = titles.getOrNull(vtsTitle - 1) ?: throw IllegalArgumentException("titre $vtsTitle absent du VTS")
        val range = chapters ?: 1..ptts.size
        require(range.first >= 1 && range.last <= ptts.size) { "chapitres $range hors de 1..${ptts.size}" }
        val out = ArrayList<Pair<Pair<Int, Int>, Int>>()
        for (c in range) {
            val p = ptts[c - 1]
            val pgc = pgcs.getOrNull(p.pgcn - 1) ?: throw IllegalArgumentException("PGC ${p.pgcn} absente")
            for (cell in pgc.programCells(p.pgn)) {
                val key = p.pgcn to cell
                if (key == out.lastOrNull()?.first || pgc.cells[cell - 1].otherAngle) continue
                out += key to c
            }
        }
        return out
    }

    companion object {
        fun parse(b: ByteArray): VtsIfo {
            require(b.size >= 12 && String(b, 0, 12, Charsets.US_ASCII) == "DVDVIDEO-VTS") { "VTS_nn_0.IFO sans signature" }
            val vobs = b.be32(0xC4)
            val ptt = (b.be32(0xC8) * SECTOR).toInt()
            val pgcit = (b.be32(0xCC) * SECTOR).toInt()
            require(ptt in 1 until b.size && pgcit in 1 until b.size) { "tables PTT/PGC hors du fichier" }
            val nTitles = b.be16(ptt)
            val lastByte = b.be32(ptt + 4).toInt()
            val offsets = (0 until nTitles).map { b.be32(ptt + 8 + it * 4).toInt() }
            val titles = offsets.mapIndexed { i, off ->
                val end = if (i + 1 < nTitles) offsets[i + 1] else lastByte + 1
                (0 until (end - off) / 4).map { c -> Ptt(b.be16(ptt + off + c * 4), b.be16(ptt + off + c * 4 + 2)) }
            }
            val nPgc = b.be16(pgcit)
            val pgcs = (0 until nPgc).map { i ->
                val pgc = pgcit + b.be32(pgcit + 8 + i * 8 + 4).toInt()
                val nPrograms = b.u8(pgc + 2)
                val nCells = b.u8(pgc + 3)
                val progMap = pgc + b.be16(pgc + 0xE6)
                val cellTab = pgc + b.be16(pgc + 0xE8)
                val cells = (0 until nCells).map { c ->
                    val e = cellTab + c * 24
                    CellPlayback(
                        blockMode = b.u8(e) shr 6 and 3,
                        blockType = b.u8(e) shr 4 and 3,
                        firstSector = b.be32(e + 8),
                        lastVobuStart = b.be32(e + 16),
                        lastSector = b.be32(e + 20),
                    )
                }
                Pgc(cells, (0 until nPrograms).map { b.u8(progMap + it) })
            }
            return VtsIfo(vobs, titles, pgcs)
        }
    }
}
