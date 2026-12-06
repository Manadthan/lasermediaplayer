package io.github.manadthan.lmpplus.stream

/** Un fichier du dossier VIDEO_TS : secteur absolu de début et longueur en octets. */
data class FsEntry(val name: String, val sector: Long, val length: Long)

/** Lecture des entiers little/big-endian dans un tableau d'octets. */
internal fun ByteArray.u8(o: Int) = this[o].toInt() and 0xFF
internal fun ByteArray.le16(o: Int) = u8(o) or (u8(o + 1) shl 8)
internal fun ByteArray.le32(o: Int) = (le16(o).toLong() or (le16(o + 2).toLong() shl 16))
internal fun ByteArray.le64(o: Int) = le32(o) or (le32(o + 4) shl 32)
internal fun ByteArray.be16(o: Int) = (u8(o) shl 8) or u8(o + 1)
internal fun ByteArray.be32(o: Int) = (be16(o).toLong() shl 16) or be16(o + 2).toLong()

/**
 * FEAT-004 — système de fichiers UDF (celui que lit libdvdread) : ancre au secteur 256, séquence de descripteurs de
 * volume (partition, volume logique), descripteur d'ensemble de fichiers, puis répertoires. Renvoie le contenu de
 * `VIDEO_TS`, ou null si l'image n'est pas en UDF (repli [Iso9660]).
 */
object Udf {
    private const val ANCHOR = 256L

    /** Identifiant du volume UDF (descripteur de volume primaire UDF), ou null. */
    fun volumeId(r: SectorReader): String? = volume(r)?.volumeId

    fun videoTs(r: SectorReader): List<FsEntry>? {
        val v = volume(r) ?: return null
        val fsd = r.sectors(v.partitionStart + v.fsdLbn, 1)
        if (fsd.le16(0) != 256) return null
        val rootLbn = fsd.le32(404)
        val root = directory(r, v.partitionStart, rootLbn) ?: return null
        val vts = root.firstOrNull { it.name.equals("VIDEO_TS", ignoreCase = true) && it.directory } ?: return null
        val dir = directory(r, v.partitionStart, vts.icbLbn) ?: return null
        return dir.filter { !it.directory && !it.parent }.mapNotNull { f ->
            val fe = fileEntry(r, v.partitionStart, f.icbLbn) ?: return@mapNotNull null
            val first = fe.extents.firstOrNull() ?: return@mapNotNull FsEntry(f.name.uppercase(), 0, 0)
            FsEntry(f.name.uppercase(), v.partitionStart + first.lbn, fe.length)
        }
    }

    private class Volume(val partitionStart: Long, val fsdLbn: Long, val volumeId: String?)

    private fun volume(r: SectorReader): Volume? {
        if (r.totalSectors <= ANCHOR) return null
        val avdp = r.sectors(ANCHOR, 1)
        if (avdp.le16(0) != 2) return null
        val len = avdp.le32(16)
        val loc = avdp.le32(20)
        var partStart: Long? = null
        var fsd: Long? = null
        var volId: String? = null
        for (i in 0 until minOf(len / SECTOR, 64)) {
            val d = r.sectors(loc + i, 1)
            when (d.le16(0)) {
                1 -> volId = dstring(d, 24, 32)
                5 -> partStart = d.le32(188)
                6 -> fsd = d.le32(252)
                8 -> break
            }
        }
        return if (partStart != null && fsd != null) Volume(partStart, fsd, volId) else null
    }

    private class Extent(val lbn: Long, val length: Long)
    private class FileEntry(val length: Long, val extents: List<Extent>, val embedded: ByteArray?)
    private class Fid(val name: String, val icbLbn: Long, val directory: Boolean, val parent: Boolean)

    private fun fileEntry(r: SectorReader, part: Long, lbn: Long): FileEntry? {
        val fe = r.sectors(part + lbn, 1)
        val (lEa, lAd, adStart) = when (fe.le16(0)) {
            261 -> Triple(fe.le32(168).toInt(), fe.le32(172).toInt(), 176)      // File Entry
            266 -> Triple(fe.le32(208).toInt(), fe.le32(212).toInt(), 216)      // Extended File Entry
            else -> return null
        }
        val length = fe.le64(56)
        val ad = adStart + lEa
        if (ad + lAd > SECTOR) return null
        val extents = mutableListOf<Extent>()
        return when (fe.le16(34) and 7) {                 // ICB tag flags : type de descripteur d'allocation
            0 -> {                                         // short_ad
                var o = ad
                while (o + 8 <= ad + lAd) {
                    val l = fe.le32(o) and 0x3FFFFFFF
                    if (l == 0L) break
                    extents += Extent(fe.le32(o + 4), l); o += 8
                }
                FileEntry(length, extents, null)
            }
            1 -> {                                         // long_ad
                var o = ad
                while (o + 16 <= ad + lAd) {
                    val l = fe.le32(o) and 0x3FFFFFFF
                    if (l == 0L) break
                    extents += Extent(fe.le32(o + 4), l); o += 16
                }
                FileEntry(length, extents, null)
            }
            3 -> FileEntry(length, emptyList(), fe.copyOfRange(ad, ad + lAd))   // données dans l'entrée
            else -> null
        }
    }

    private fun directory(r: SectorReader, part: Long, lbn: Long): List<Fid>? {
        val fe = fileEntry(r, part, lbn) ?: return null
        val data = fe.embedded ?: run {
            val parts = fe.extents.map { r.bytes(part + it.lbn, it.length) }
            parts.fold(ByteArray(0)) { a, b -> a + b }.let { if (it.size > fe.length) it.copyOf(fe.length.toInt()) else it }
        }
        val out = mutableListOf<Fid>()
        var o = 0
        while (o + 38 <= data.size) {
            if (data.le16(o) != 257) break
            val chars = data.u8(o + 18)
            val lFi = data.u8(o + 19)
            val icb = data.le32(o + 24)
            val lIu = data.le16(o + 36)
            val nameAt = o + 38 + lIu
            val name = if (lFi > 0) dchars(data, nameAt, lFi) else ""
            out += Fid(name, icb, directory = chars and 2 != 0, parent = chars and 8 != 0)
            o += (38 + lIu + lFi + 3) and 3.inv()
        }
        return out
    }

    /** Caractères OSTA compressés : 1er octet 8 (Latin-1) ou 16 (UTF-16 BE). */
    private fun dchars(b: ByteArray, at: Int, len: Int): String = when (b.u8(at)) {
        16 -> String(b, at + 1, len - 1, Charsets.UTF_16BE)
        else -> String(b, at + 1, len - 1, Charsets.ISO_8859_1)
    }

    /** dstring de longueur fixe [size] : le dernier octet donne la longueur utilisée. */
    private fun dstring(b: ByteArray, at: Int, size: Int): String? {
        val used = b.u8(at + size - 1)
        if (used <= 1 || used > size - 1) return null
        return dchars(b, at, used).trim()
    }
}

/**
 * FEAT-004 — système de fichiers ISO 9660 (pont présent sur les DVD-Video et dans les images genisoimage) : repli si
 * l'UDF est absent ou illisible, et contrôle croisé dans les tests.
 */
object Iso9660 {
    fun videoTs(r: SectorReader): List<FsEntry>? {
        if (r.totalSectors <= 17) return null
        val pvd = r.sectors(16, 1)
        if (pvd.u8(0) != 1 || String(pvd, 1, 5, Charsets.US_ASCII) != "CD001") return null
        val root = records(r, pvd.le32(158), pvd.le32(166))
        val vts = root.firstOrNull { it.dir && it.name.equals("VIDEO_TS", ignoreCase = true) } ?: return null
        return records(r, vts.sector, vts.length).filter { !it.dir }.map { FsEntry(it.name.uppercase(), it.sector, it.length) }
    }

    private class Rec(val name: String, val sector: Long, val length: Long, val dir: Boolean)

    private fun records(r: SectorReader, sector: Long, length: Long): List<Rec> {
        val data = r.bytes(sector, length)
        val out = mutableListOf<Rec>()
        var o = 0
        while (o < data.size) {
            val len = data.u8(o)
            if (len == 0) { o = (o / SECTOR + 1) * SECTOR; continue }   // fin des enregistrements de ce secteur
            if (o + 33 > data.size) break
            val nameLen = data.u8(o + 32)
            val raw = String(data, o + 33, nameLen, Charsets.ISO_8859_1)
            if (!(nameLen == 1 && (raw[0] == '\u0000' || raw[0] == '\u0001')))
                out += Rec(raw.substringBefore(';'), data.le32(o + 2), data.le32(o + 10), data.u8(o + 25) and 2 != 0)
            o += len
        }
        return out
    }
}
