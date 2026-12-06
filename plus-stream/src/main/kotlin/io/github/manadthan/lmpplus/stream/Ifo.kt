package io.github.manadthan.lmpplus.stream

/**
 * FEAT-004 — lecture des fichiers IFO (format DVD-Video), sans libdvdread. Offsets : ceux de libdvdread
 * (`ifo_types.h`), aussi lus par `tools/dvd_cells.py` du labo.
 */
object Ifo {
    class Title(val number: Int, val titleSet: Int, val vtsTitle: Int)

    /** Le VMG (VIDEO_TS.IFO) : nombre de jeux de titres et table des titres. */
    class Vmg(val titleSets: Int, val titles: List<Title>)

    /** Un VTS (VTS_nn_0.IFO) : début des VOB de titres (relatif à l'IFO) et, par titre du VTS, ses chapitres
     * (secteur de début de la 1re cellule de chaque programme, relatif au début des VOB de titres). */
    class Vts(val vtsttVobs: Long, val chapters: List<List<Long>>)

    fun isVmg(b: ByteArray) = b.size >= 12 && String(b, 0, 12, Charsets.US_ASCII) == "DVDVIDEO-VMG"
    fun isVts(b: ByteArray) = b.size >= 12 && String(b, 0, 12, Charsets.US_ASCII) == "DVDVIDEO-VTS"

    fun vmg(b: ByteArray): Vmg {
        require(isVmg(b)) { "VIDEO_TS.IFO sans signature DVDVIDEO-VMG" }
        val nVts = b.be16(0x3E)
        val tt = (b.be32(0xC4) * SECTOR).toInt()
        require(tt in 1 until b.size) { "table des titres hors du fichier" }
        val n = b.be16(tt)
        val titles = (0 until n).map { i ->
            val e = tt + 8 + i * 12
            Title(number = i + 1, titleSet = b.u8(e + 6), vtsTitle = b.u8(e + 7))
        }
        return Vmg(nVts, titles)
    }

    fun vts(b: ByteArray): Vts {
        require(isVts(b)) { "VTS_nn_0.IFO sans signature DVDVIDEO-VTS" }
        val vobs = b.be32(0xC4)
        val ptt = (b.be32(0xC8) * SECTOR).toInt()
        val pgcit = (b.be32(0xCC) * SECTOR).toInt()
        require(ptt in 1 until b.size && pgcit in 1 until b.size) { "tables PTT/PGC hors du fichier" }
        // PTT_SRPT : nombre de titres, dernier octet, puis l'offset de la liste de chapitres de chaque titre
        val nTitles = b.be16(ptt)
        val lastByte = b.be32(ptt + 4).toInt()
        val offsets = (0 until nTitles).map { b.be32(ptt + 8 + it * 4).toInt() }
        val chapters = offsets.mapIndexed { i, off ->
            val end = if (i + 1 < nTitles) offsets[i + 1] else lastByte + 1
            (0 until (end - off) / 4).map { c ->
                val e = ptt + off + c * 4
                val pgcn = b.be16(e)
                val pgn = b.be16(e + 2)
                firstSector(b, pgcit, pgcn, pgn)
            }
        }
        return Vts(vobs, chapters)
    }

    /** Secteur (relatif aux VOB de titres) de la 1re cellule du programme [pgn] de la PGC [pgcn]. */
    private fun firstSector(b: ByteArray, pgcit: Int, pgcn: Int, pgn: Int): Long {
        val nPgc = b.be16(pgcit)
        require(pgcn in 1..nPgc) { "PGC $pgcn absente ($nPgc)" }
        val pgc = pgcit + b.be32(pgcit + 8 + (pgcn - 1) * 8 + 4).toInt()
        val nPrograms = b.u8(pgc + 2)
        val nCells = b.u8(pgc + 3)
        require(pgn in 1..nPrograms) { "programme $pgn absent ($nPrograms)" }
        val cell = b.u8(pgc + b.be16(pgc + 0xE6) + pgn - 1)
        require(cell in 1..nCells) { "cellule $cell absente ($nCells)" }
        return b.be32(pgc + b.be16(pgc + 0xE8) + (cell - 1) * 24 + 8)
    }
}

/** FEAT-004 — le contenu d'un VOB est-il brouillé (CSS) ? Échantillon de secteurs, sans clé. */
object Css {
    /**
     * Compte les paquets PES audio/vidéo brouillés (bits `PES_scrambling_control`, octet 0x14 d'un paquet DVD
     * dont l'en-tête de pack fait 14 octets, comme le teste libdvdcss) et non brouillés. Les paquets de navigation
     * (0xBB, 0xBF) ne sont jamais brouillés et sont ignorés.
     */
    fun status(sectors: ByteArray): CssStatus {
        var scrambled = 0
        var clear = 0
        for (o in 0 until sectors.size / SECTOR * SECTOR step SECTOR) {
            if (sectors.u8(o) != 0 || sectors.u8(o + 1) != 0 || sectors.u8(o + 2) != 1 || sectors.u8(o + 3) != 0xBA) continue
            if (sectors.u8(o + 0x0E) != 0 || sectors.u8(o + 0x0F) != 0 || sectors.u8(o + 0x10) != 1) continue
            val id = sectors.u8(o + 0x11)
            if (id !in 0xC0..0xEF && id != 0xBD) continue
            if (sectors.u8(o + 0x14) and 0x30 != 0) scrambled++ else clear++
        }
        return when {
            scrambled > 0 -> CssStatus.SCRAMBLED
            clear >= MIN_CLEAR -> CssStatus.CLEAR
            else -> CssStatus.UNKNOWN
        }
    }

    /** Paquets non brouillés minimum pour conclure « déchiffré » (sinon : inconnu, libdvdcss décidera). */
    const val MIN_CLEAR = 8
}
