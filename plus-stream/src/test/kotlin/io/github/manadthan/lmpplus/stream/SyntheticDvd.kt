package io.github.manadthan.lmpplus.stream

import java.io.IOException

/**
 * Image DVD-Video minuscule construite en mémoire pour les tests : ISO 9660 + UDF (FE, short_ad), un VMG à 2 titres,
 * un VTS (titre 1 : 3 chapitres, titre 2 : 2 chapitres), VOB faits de paquets MPEG-PS (NAV au début de chaque
 * cellule). Aucune donnée réelle.
 */
class SyntheticDvd(
    val scrambled: Boolean = false,
    /** Brouillé seulement au milieu des VOB de titres (début en clair, comme certains disques chiffrés). */
    val scrambledMiddleOnly: Boolean = false,
    val udf: Boolean = true,
    val iso: Boolean = true,
    /** VTS_01_0.IFO illisible : libdvdread et l'indexeur prennent le BUP. */
    val brokenVtsIfo: Boolean = false,
    val videoTs: Boolean = true,
    val volumeLabel: String = "TEST_DVD_01",
    /** Octets 813-828 du secteur 16 (date de création ISO 9660). */
    val serial: String = "2026010112000000",
) {
    companion object {
        const val PART = 300L          // début de la partition UDF
        const val TOTAL = 1200L

        const val VMG_IFO = 400L; const val VMG_IFO_N = 2L
        const val VMG_VOB = 402L; const val VMG_VOB_N = 40L
        const val VTS_IFO = 442L; const val VTS_IFO_N = 3L
        const val VTS_MENU = 445L; const val VTS_MENU_N = 40L
        const val VTS_VOB1 = 485L; const val VTS_VOB1_N = 300L
        const val VTS_VOB2 = 785L; const val VTS_VOB2_N = 200L
        const val VTS_BUP = 1000L
        const val VMG_BUP = 1010L

        /** Secteurs de début de cellule, relatifs à VTS_01_1.VOB. */
        val PGC1_CELLS = listOf(0L, 60L, 120L)
        val PGC2_CELLS = listOf(400L, 10L)

        /** Chapitres absolus attendus : titre 1 = PGC 1, titre 2 = PGC 2. */
        val CHAPTERS = listOf(PGC1_CELLS.map { VTS_VOB1 + it }, PGC2_CELLS.map { VTS_VOB1 + it })
    }

    class F(val name: String, val sector: Long, val sectors: Long)

    val files = listOf(
        F("VIDEO_TS.IFO", VMG_IFO, VMG_IFO_N), F("VIDEO_TS.VOB", VMG_VOB, VMG_VOB_N), F("VIDEO_TS.BUP", VMG_BUP, VMG_IFO_N),
        F("VTS_01_0.IFO", VTS_IFO, VTS_IFO_N), F("VTS_01_0.VOB", VTS_MENU, VTS_MENU_N), F("VTS_01_0.BUP", VTS_BUP, VTS_IFO_N),
        F("VTS_01_1.VOB", VTS_VOB1, VTS_VOB1_N), F("VTS_01_2.VOB", VTS_VOB2, VTS_VOB2_N),
    )

    val vmgIfo: ByteArray = vmg()
    val vtsIfo: ByteArray = vts()

    val image: ByteArray = ByteArray((TOTAL * SECTOR).toInt()).also { build(it) }

    private fun at(img: ByteArray, sector: Long) = (sector * SECTOR).toInt()

    private fun build(img: ByteArray) {
        // secteur 16 : volume ISO 9660 (étiquette et date lues aussi par libdvdcss, même sans ISO 9660)
        val s16 = at(img, 16)
        if (iso) { img[s16] = 1; "CD001".ascii().copyInto(img, s16 + 1); img[s16 + 6] = 1 }
        volumeLabel.padEnd(32).ascii().copyInto(img, s16 + 40)
        serial.ascii().copyInto(img, s16 + 813)
        if (iso) isoDirs(img)
        if (udf) udf(img)
        if (!videoTs) return
        vmgIfo.copyInto(img, at(img, VMG_IFO)); vmgIfo.copyInto(img, at(img, VMG_BUP))
        if (!brokenVtsIfo) vtsIfo.copyInto(img, at(img, VTS_IFO))
        vtsIfo.copyInto(img, at(img, VTS_BUP))
        vob(img, VMG_VOB, VMG_VOB_N, scrambled)
        vob(img, VTS_MENU, VTS_MENU_N, scrambled)
        vob(img, VTS_VOB1, VTS_VOB1_N + VTS_VOB2_N, scrambled)
        if (scrambledMiddleOnly) vob(img, VTS_VOB1 + 100, VTS_VOB1_N + VTS_VOB2_N - 100, true)
        for (c in PGC1_CELLS + PGC2_CELLS) nav(img, VTS_VOB1 + c)
    }

    /** Paquets audio/vidéo ; un paquet NAV (0xBB) tous les 16 secteurs. */
    private fun vob(img: ByteArray, start: Long, n: Long, scrambled: Boolean) {
        for (s in start until start + n) {
            if ((s - start) % 16 == 0L) { nav(img, s); continue }
            val o = at(img, s)
            pack(img, o)
            img[o + 0x0E] = 0; img[o + 0x0F] = 0; img[o + 0x10] = 1
            img[o + 0x11] = if (s % 3 == 0L) 0xC0.toByte() else 0xE0.toByte()
            img[o + 0x14] = (0x80 or if (scrambled) 0x10 else 0).toByte()
        }
    }

    private fun nav(img: ByteArray, s: Long) {
        val o = at(img, s)
        pack(img, o)
        img[o + 0x0E] = 0; img[o + 0x0F] = 0; img[o + 0x10] = 1; img[o + 0x11] = 0xBB.toByte()
        img[o + 0x14] = 0
    }

    private fun pack(img: ByteArray, o: Int) { img[o] = 0; img[o + 1] = 0; img[o + 2] = 1; img[o + 3] = 0xBA.toByte() }

    // --- IFO ---------------------------------------------------------------------------------------------------
    private fun vmg(): ByteArray {
        val b = ByteArray((VMG_IFO_N * SECTOR).toInt())
        "DVDVIDEO-VMG".ascii().copyInto(b)
        b.putBe16(0x3E, 1)
        b.putBe32(0xC4, 1)                         // TT_SRPT au secteur 1 de l'IFO
        val tt = SECTOR
        b.putBe16(tt, 2)
        for (i in 0 until 2) { b[tt + 8 + i * 12 + 6] = 1; b[tt + 8 + i * 12 + 7] = (i + 1).toByte() }
        return b
    }

    private fun vts(): ByteArray {
        val b = ByteArray((VTS_IFO_N * SECTOR).toInt())
        "DVDVIDEO-VTS".ascii().copyInto(b)
        b.putBe32(0xC0, VTS_MENU - VTS_IFO)
        b.putBe32(0xC4, VTS_VOB1 - VTS_IFO)
        b.putBe32(0xC8, 1)                         // PTT_SRPT
        b.putBe32(0xCC, 2)                         // PGCIT
        val ptt = SECTOR
        b.putBe16(ptt, 2)
        b.putBe32(ptt + 4, 16 + 5 * 4 - 1)
        b.putBe32(ptt + 8, 16); b.putBe32(ptt + 12, 16 + 3 * 4)
        listOf(1 to 1, 1 to 2, 1 to 3, 2 to 1, 2 to 2).forEachIndexed { i, (pgcn, pgn) ->
            b.putBe16(ptt + 16 + i * 4, pgcn); b.putBe16(ptt + 18 + i * 4, pgn)
        }
        val pgcit = 2 * SECTOR
        b.putBe16(pgcit, 2)
        for ((i, cells) in listOf(PGC1_CELLS, PGC2_CELLS).withIndex()) {
            val off = 0x100 + i * 0x200
            b.putBe32(pgcit + 8 + i * 8 + 4, off.toLong())
            val pgc = pgcit + off
            b[pgc + 2] = cells.size.toByte(); b[pgc + 3] = cells.size.toByte()
            b.putBe16(pgc + 0xE6, 0xEC); b.putBe16(pgc + 0xE8, 0xF0)
            cells.forEachIndexed { c, first ->
                b[pgc + 0xEC + c] = (c + 1).toByte()
                b.putBe32(pgc + 0xF0 + c * 24 + 8, first)
            }
        }
        return b
    }

    // --- ISO 9660 ----------------------------------------------------------------------------------------------
    private fun isoDirs(img: ByteArray) {
        val root = 18L; val dir = 19L
        isoRecord(img, at(img, 16) + 156, "\u0000", root, SECTOR.toLong(), true)
        var o = at(img, root)
        o += isoRecord(img, o, "\u0000", root, SECTOR.toLong(), true)
        o += isoRecord(img, o, "\u0001", root, SECTOR.toLong(), true)
        isoRecord(img, o, "VIDEO_TS", dir, SECTOR.toLong(), true)
        o = at(img, dir)
        o += isoRecord(img, o, "\u0000", dir, SECTOR.toLong(), true)
        o += isoRecord(img, o, "\u0001", root, SECTOR.toLong(), true)
        if (videoTs) for (f in files) o += isoRecord(img, o, f.name + ";1", f.sector, f.sectors * SECTOR, false)
    }

    private fun isoRecord(img: ByteArray, o: Int, name: String, sector: Long, size: Long, dir: Boolean): Int {
        val len = (33 + name.length + 1) and 1.inv()
        img[o] = len.toByte()
        img.putLe32(o + 2, sector); img.putLe32(o + 10, size)
        img[o + 25] = if (dir) 2 else 0
        img[o + 32] = name.length.toByte()
        name.toByteArray(Charsets.ISO_8859_1).copyInto(img, o + 33)
        return len
    }

    // --- UDF ---------------------------------------------------------------------------------------------------
    private fun udf(img: ByteArray) {
        val avdp = at(img, 256)
        img.putLe16(avdp, 2); img.putLe32(avdp + 16, 4L * SECTOR); img.putLe32(avdp + 20, 32)
        val pvd = at(img, 32)
        img.putLe16(pvd, 1)
        val id = byteArrayOf(8) + volumeLabel.ascii()
        id.copyInto(img, pvd + 24); img[pvd + 24 + 31] = id.size.toByte()
        img.putLe16(at(img, 33), 5); img.putLe32(at(img, 33) + 188, PART)
        img.putLe16(at(img, 34), 6); img.putLe32(at(img, 34) + 252, 0)
        img.putLe16(at(img, 35), 8)
        // FSD (lbn 0) -> FE racine (1) -> données (2) ; FE VIDEO_TS (3) -> données (4) ; FE des fichiers (5..)
        img.putLe16(at(img, PART), 256); img.putLe32(at(img, PART) + 404, 1)
        val root = fids(listOf(Triple("", 1L, 0x0A), Triple("VIDEO_TS", 3L, 0x02)))
        fe(img, 1, root.size.toLong(), listOf(2L to root.size.toLong())); root.copyInto(img, at(img, PART + 2))
        val entries = mutableListOf(Triple("", 1L, 0x0A))
        if (videoTs) files.forEachIndexed { i, f -> entries += Triple(f.name, 5L + i, 0) }
        val dir = fids(entries)
        fe(img, 3, dir.size.toLong(), listOf(4L to dir.size.toLong())); dir.copyInto(img, at(img, PART + 4))
        if (videoTs) files.forEachIndexed { i, f -> fe(img, 5L + i, f.sectors * SECTOR, listOf(f.sector - PART to f.sectors * SECTOR)) }
    }

    private fun fe(img: ByteArray, lbn: Long, length: Long, extents: List<Pair<Long, Long>>) {
        val o = at(img, PART + lbn)
        img.putLe16(o, 261)
        img.putLe16(o + 34, 0)                     // short_ad
        img.putLe32(o + 56, length); img.putLe32(o + 60, 0)
        img.putLe32(o + 168, 0); img.putLe32(o + 172, extents.size * 8L)
        extents.forEachIndexed { i, (l, len) -> img.putLe32(o + 176 + i * 8, len); img.putLe32(o + 180 + i * 8, l) }
    }

    /** FID : (nom, lbn de l'ICB, caractéristiques : 2 = dossier, 8 = parent). */
    private fun fids(list: List<Triple<String, Long, Int>>): ByteArray {
        var out = ByteArray(0)
        for ((name, icb, chars) in list) {
            val n = if (name.isEmpty()) ByteArray(0) else byteArrayOf(8) + name.ascii()
            val len = (38 + n.size + 3) and 3.inv()
            val b = ByteArray(len)
            b.putLe16(0, 257); b[18] = chars.toByte(); b[19] = n.size.toByte(); b.putLe32(24, icb)
            n.copyInto(b, 38)
            out += b
        }
        return out
    }

    /** Source sur l'image, qui compte les requêtes ; [failAfter] : lève une IOException après n requêtes. */
    fun source(failAfter: Int = Int.MAX_VALUE) = Source(failAfter)

    inner class Source(private val failAfter: Int) : ByteSource {
        var requests = 0
        override val size = image.size.toLong()
        override fun read(position: Long, length: Int): ByteArray {
            if (++requests > failAfter) throw IOException("réseau coupé")
            val end = minOf(size, position + length).toInt()
            return image.copyOfRange(position.toInt(), end)
        }
    }
}

private fun String.ascii() = toByteArray(Charsets.US_ASCII)
private fun ByteArray.putLe16(o: Int, v: Int) { this[o] = v.toByte(); this[o + 1] = (v shr 8).toByte() }
private fun ByteArray.putLe32(o: Int, v: Long) { for (i in 0 until 4) this[o + i] = (v shr (8 * i)).toByte() }
private fun ByteArray.putBe16(o: Int, v: Int) { this[o] = (v shr 8).toByte(); this[o + 1] = v.toByte() }
private fun ByteArray.putBe32(o: Int, v: Long) { for (i in 0 until 4) this[o + i] = (v shr (8 * (3 - i))).toByte() }
