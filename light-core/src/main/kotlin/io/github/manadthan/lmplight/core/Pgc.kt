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
    /** Durée annoncée par l'IFO (timecode DVD). */
    val durationMs: Long = 0L,
) {
    /** Cellule d'un bloc d'angles autre que l'angle 1 : à sauter (Light lit l'angle 1). */
    val otherAngle: Boolean get() = blockType == BLOCK_TYPE_ANGLE && blockMode != BLOCK_MODE_FIRST

    companion object {
        const val BLOCK_TYPE_ANGLE = 1
        const val BLOCK_MODE_FIRST = 1
    }
}

/** FEAT-035 — codec audio d'une piste multiplexée dans un VOB DVD. */
enum class DvdAudioCodec(val label: String, val mime: String?) {
    AC3("AC-3", "audio/ac3"),
    MP2("MPEG", "audio/mpeg-L2"),
    LPCM("LPCM", "audio/raw"),
    DTS("DTS", null),
    OTHER("Inconnu", null);

    val supported: Boolean get() = mime != null
}

/** FEAT-035 — une piste audio déclarée dans `VTS_nn_0.IFO` (index 0..7, flux PES/sous-flux, langue ISO-639-1). */
data class DvdAudioTrack(
    val index: Int,
    val streamId: Int,
    val codec: DvdAudioCodec,
    val channels: Int,
    val lang: String,
) {
    val label: String get() = buildString {
        if (lang.isNotEmpty()) append(lang.uppercase()).append(" · ")
        append(codec.label)
        if (channels > 0) append(' ').append(if (channels == 6) "5.1" else "$channels.0")
    }
}

/** FEAT-037 — une piste de sous-titres DVD (VOBSUB / SPU) déclarée dans `VTS_nn_0.IFO` (sous-flux `0x20..0x3F`). */
data class DvdSpuTrack(
    val index: Int,
    val streamId: Int,
    val lang: String,
    val codeExtension: Int = 0,
) {
    val label: String get() = buildString {
        if (lang.isNotEmpty()) append(lang.uppercase()) else append("Piste ${index + 1}")
        append(" (DVD)")
    }
}

/** Une PGC : ses cellules (1..n), la 1re cellule de chaque programme (1..p), sa durée BCD (ms), sa CLUT et ses SPU. */
class Pgc(
    val cells: List<CellPlayback>,
    val programFirstCell: List<Int>,
    val durationMs: Long = 0L,
    val clut: IntArray = IntArray(16),
    val spuStreamIds: IntArray = IntArray(32) { 0x20 + it },
) {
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
 * FEAT-030a / FEAT-035 / FEAT-037 — le VTS (VTS_nn_0.IFO) complet pour la lecture : chapitres (PTT), PGC (cellules,
 * programmes, durée BCD, palette CLUT 16 couleurs), attributs vidéo (4:3 / 16:9, NTSC / PAL), pistes audio et SPU.
 */
class VtsIfo(
    val vtsttVobs: Long,
    val titles: List<List<Ptt>>,
    val pgcs: List<Pgc>,
    val is16x9: Boolean = false,
    val isPal: Boolean = false,
    val audioTracks: List<DvdAudioTrack> = emptyList(),
    val spuTracks: List<DvdSpuTrack> = emptyList(),
    /** FEAT-050 — `VTS_VOBU_ADMAP` : 1er secteur de chaque VOBU (relatif aux VOB de titres, croissant). */
    val vobuMap: LongArray = LongArray(0),
    /** FEAT-050 — `VTS_TMAPTI` : table de temps de chaque PGC (null : absente ou vide). */
    val timeMaps: List<TimeMap?> = emptyList(),
) {
    /** Table de temps d'une PGC : à l'instant (n + 1) × [stepS] (timecode DVD), on est dans le VOBU [sectors]`[n]`. */
    class TimeMap(val stepS: Int, val sectors: LongArray)

    /**
     * FEAT-050 — de quoi sauter dans chaque cellule de [cellsOf] (même ordre). Une table qui recule ou sort de la cellule
     * est ignorée pour cette cellule. Timecode NTSC « 30 i/s » : le temps réel est 1,001 fois plus long.
     */
    fun seekTables(vtsTitle: Int, chapters: IntRange? = null, base: Long = 0): List<CellSeek> = cellRefsOf(vtsTitle, chapters).map { (pgcn, cell) ->
        val pgc = pgcs[pgcn - 1]
        val c = pgc.cells[cell - 1]
        val from = vobuMap.binarySearch(c.firstSector).let { if (it >= 0) it else -it - 1 }
        val to = vobuMap.binarySearch(c.lastSector).let { if (it >= 0) it + 1 else -it - 1 }
        val vobus = LongArray((to - from).coerceAtLeast(0)) { base + vobuMap[from + it] }
        CellSeek(vobus, tableOf(pgc, cell, timeMaps.getOrNull(pgcn - 1)).map { (s, t) -> base + s to t })
    }

    private fun tableOf(pgc: Pgc, cell: Int, map: TimeMap?): List<Pair<Long, Long>> {
        if (map == null || map.stepS <= 0) return emptyList()
        val c = pgc.cells[cell - 1]
        val start = pgc.cells.take(cell - 1).filter { !it.otherAngle }.sumOf { it.durationMs }
        val out = ArrayList<Pair<Long, Long>>()
        for (n in map.sectors.indices) {
            val at = (n + 1L) * map.stepS * 1000 - start
            if (at < 0) continue
            if (at > c.durationMs) break
            val s = map.sectors[n]
            if (s !in c.firstSector..c.lastSector) {
                if (at < EDGE_MS || at > c.durationMs - EDGE_MS) continue       // arrondi au bord de la cellule
                return emptyList()
            }
            if (out.isNotEmpty() && s < out.last().first) return emptyList()
            if (out.isNotEmpty() && s == out.last().first) continue
            out += s to (if (isPal) at * 90 else at * 90 * 1001 / 1000)
        }
        return out
    }

    val aspect: Float get() = if (is16x9) 16f / 9f else 4f / 3f

    /** FEAT-037 — palette CLUT 16 entrées (YCbCr) de la 1re PGC du titre [vtsTitle]. */
    fun clutOf(vtsTitle: Int): IntArray {
        val pgcn = titles.getOrNull(vtsTitle - 1)?.firstOrNull()?.pgcn ?: 1
        return pgcs.getOrNull(pgcn - 1)?.clut ?: IntArray(16)
    }

    /** FEAT-083 S2 — pistes de sous-titres du titre [vtsTitle], avec les sous-flux de sa propre PGC (ils changent d'un titre à l'autre). */
    fun spuTracksOf(vtsTitle: Int): List<DvdSpuTrack> {
        val ids = titles.getOrNull(vtsTitle - 1)?.firstOrNull()?.let { pgcs.getOrNull(it.pgcn - 1) }?.spuStreamIds ?: return spuTracks
        return spuTracks.map { it.copy(streamId = ids.getOrElse(it.index) { _ -> it.streamId }) }
    }

    /** Durée estimée (ms) d'un titre du VTS à partir des durées BCD de ses PGC distinctes. */
    fun durationMsOf(vtsTitle: Int): Long {
        val ptts = titles.getOrNull(vtsTitle - 1) ?: return 0L
        return ptts.map { it.pgcn }.distinct().sumOf { pgcs.getOrNull(it - 1)?.durationMs ?: 0L }
    }

    /** Nombre de chapitres du titre [vtsTitle] du VTS. */
    fun chapterCountOf(vtsTitle: Int): Int = titles.getOrNull(vtsTitle - 1)?.size ?: 0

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
        private const val EDGE_MS = 2_000L

        /** Tables de l'IFO pour les sauts : absentes, tronquées ou absurdes, elles sont vides (jamais d'erreur). */
        private fun vobuMap(b: ByteArray): LongArray = runCatching {
            val o = (b.be32(0xE4) * SECTOR).toInt()
            if (o <= 0 || o + 4 > b.size) return LongArray(0)
            val n = minOf((b.be32(o) + 1 - 4) / 4, (b.size - o - 4L) / 4).toInt().coerceAtLeast(0)
            val a = LongArray(n) { b.be32(o + 4 + it * 4) }
            if ((1 until n).any { a[it] <= a[it - 1] }) LongArray(0) else a
        }.getOrDefault(LongArray(0))

        private fun timeMaps(b: ByteArray): List<TimeMap?> = runCatching {
            val o = (b.be32(0xD4) * SECTOR).toInt()
            if (o <= 0 || o + 8 > b.size) return emptyList()
            (0 until b.be16(o)).map { i ->
                runCatching {
                    val t = o + b.be32(o + 8 + i * 4).toInt()
                    val n = b.be16(t + 2)
                    if (b.u8(t) == 0 || n == 0) null else TimeMap(b.u8(t), LongArray(n) { b.be32(t + 4 + it * 4) and 0x7FFFFFFFL })
                }.getOrNull()
            }
        }.getOrDefault(emptyList())

        private fun bcd(v: Int): Int = ((v ushr 4) and 0xF) * 10 + (v and 0xF)

        /** Durée BCD 4 octets d'une PGC DVD (`hh:mm:ss:ff`, bits 7-6 de `ff` = cadence 1=25 i/s PAL, 3=30 i/s NTSC). */
        internal fun parseBcdDurationMs(b: ByteArray, o: Int): Long {
            if (o + 4 > b.size) return 0L
            val h = bcd(b.u8(o))
            val m = bcd(b.u8(o + 1))
            val s = bcd(b.u8(o + 2))
            val fb = b.u8(o + 3)
            val fps = if ((fb ushr 6) == 1) 25 else 30
            val f = bcd(fb and 0x3F)
            return ((h * 3600L + m * 60L + s) * 1000L) + (f * 1000L / fps)
        }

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
            // FEAT-035 : attributs vidéo (0x200) lus avant les PGC pour choisir le mapping SPU 4:3 vs 16:9
            val isPal = b.size >= 0x202 && ((b.be16(0x200) ushr 12) and 3) == 1
            val is16x9 = b.size >= 0x202 && ((b.be16(0x200) ushr 10) and 3) == 3

            val nPgc = b.be16(pgcit)
            val pgcs = (0 until nPgc).map { i ->
                val pgc = pgcit + b.be32(pgcit + 8 + i * 8 + 4).toInt()
                val nPrograms = b.u8(pgc + 2)
                val nCells = b.u8(pgc + 3)
                val durationMs = parseBcdDurationMs(b, pgc + 4)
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
                        durationMs = parseBcdDurationMs(b, e + 4),
                    )
                }
                // FEAT-037 : table de mapping SPU (pgc + 0x1C, 32 × 4 octets) et palette CLUT (pgc + 0xA4, 16 × 4 octets)
                val spuIds = IntArray(32) { 0x20 + it }
                if (pgc + 0x9C <= b.size) {
                    for (s in 0 until 32) {
                        val v = b.be32(pgc + 0x1C + s * 4)
                        if ((v and 0x80000000L) != 0L) {
                            val id43 = ((v ushr 24) and 0x1FL).toInt()
                            val idWide = ((v ushr 16) and 0x1FL).toInt()
                            val chosen = if (is16x9) idWide else id43         // FEAT-083 S2 : 0 est un vrai numéro (Kai)
                            spuIds[s] = 0x20 + chosen
                        }
                    }
                }
                val clut = IntArray(16)
                if (pgc + 0xE4 <= b.size) {
                    for (c in 0 until 16) clut[c] = b.be32(pgc + 0xA4 + c * 4).toInt()
                }
                Pgc(cells, (0 until nPrograms).map { b.u8(progMap + it) }, durationMs, clut, spuIds)
            }
            // FEAT-035 : table audio (0x202 + 8 × 8 octets à 0x204)
            val audioTracks = ArrayList<DvdAudioTrack>()
            if (b.size >= 0x244) {
                val nAudio = b.be16(0x202).coerceIn(0, 8)
                for (i in 0 until nAudio) {
                    val o = 0x204 + i * 8
                    val b0 = b.u8(o)
                    val b1 = b.u8(o + 1)
                    val codec = when ((b0 ushr 5) and 7) {
                        0 -> DvdAudioCodec.AC3
                        2, 3 -> DvdAudioCodec.MP2
                        4 -> DvdAudioCodec.LPCM
                        6 -> DvdAudioCodec.DTS
                        else -> DvdAudioCodec.OTHER
                    }
                    val channels = (b1 and 7) + 1
                    val lang = if (((b0 ushr 2) and 3) == 1) {
                        val c1 = b.u8(o + 2); val c2 = b.u8(o + 3)
                        if (c1 in 0x41..0x7A && c2 in 0x41..0x7A) "${c1.toChar()}${c2.toChar()}".lowercase() else ""
                    } else ""
                    val streamId = when (codec) {
                        DvdAudioCodec.AC3 -> 0x80 + i
                        DvdAudioCodec.LPCM -> 0xA0 + i
                        DvdAudioCodec.MP2 -> 0xC0 + i
                        DvdAudioCodec.DTS -> 0x88 + i
                        DvdAudioCodec.OTHER -> 0x80 + i
                    }
                    audioTracks += DvdAudioTrack(i, streamId, codec, channels, lang)
                }
            }
            // FEAT-037 : table des sous-titres VOBSUB (0x254 + 32 × 6 octets à 0x256)
            val spuTracks = ArrayList<DvdSpuTrack>()
            if (b.size >= 0x256) {
                val nSub = b.be16(0x254).coerceIn(0, 32)
                val defaultIds = pgcs.firstOrNull()?.spuStreamIds
                for (i in 0 until nSub) {
                    val o = 0x256 + i * 6
                    if (o + 6 > b.size) break
                    val b0 = b.u8(o)
                    val lang = if ((b0 and 3) == 1) {
                        val c1 = b.u8(o + 2); val c2 = b.u8(o + 3)
                        if (c1 in 0x41..0x7A && c2 in 0x41..0x7A) "${c1.toChar()}${c2.toChar()}".lowercase() else ""
                    } else ""
                    val codeExt = b.u8(o + 5)
                    val streamId = defaultIds?.getOrElse(i) { 0x20 + i } ?: (0x20 + i)
                    spuTracks += DvdSpuTrack(i, streamId, lang, codeExt)
                }
            }
            return VtsIfo(vobs, titles, pgcs, is16x9, isPal, audioTracks, spuTracks, vobuMap(b), timeMaps(b))
        }
    }
}
