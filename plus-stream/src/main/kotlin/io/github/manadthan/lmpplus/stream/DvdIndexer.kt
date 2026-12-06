package io.github.manadthan.lmpplus.stream

import java.security.MessageDigest

/**
 * FEAT-004 — construit le [DvdIndex] d'un ISO de DVD-Video en lisant le moins possible de la source :
 *  1. la tête du disque ([HEAD_SECTORS] secteurs : volume ISO 9660, ancre et répertoires UDF, et en général
 *     VIDEO_TS.IFO) en une requête ;
 *  2. en une passe regroupée : les IFO des jeux de titres et l'échantillon CSS du début de chaque ensemble de VOB ;
 *  3. un échantillon CSS au milieu du plus grand ensemble de VOB de titres (un début de VOB peut être en clair sur
 *     un disque chiffré : on ne conclut « déchiffré » que si le milieu l'est aussi).
 * Les BUP ne sont lus que si un IFO manque ou est illisible. Une erreur de la source (IOException) remonte telle
 * quelle, sans index partiel (S7) ; une image qui n'est pas un DVD-Video lève [NotDvdVideoException] (S6).
 */
object DvdIndexer {
    /** Tête lue d'abord : 1 Mio. */
    const val HEAD_SECTORS = 512L

    /** Secteurs de chaque échantillon CSS. */
    const val CSS_SAMPLE = 32L

    /** Début de VOB de menu préchargé pour afficher le menu (FEAT-005). */
    const val MENU_HEAD = 1024L

    /** Début des VOB de titres préchargé (lecture directe d'un épisode). */
    const val TITLE_HEAD = 256L

    private val VTS_IFO = Regex("""VTS_(\d\d)_0\.IFO""")
    private val VTS_FILE = Regex("""VTS_(\d\d)_(\d)\.(IFO|BUP|VOB)""")

    fun index(source: ByteSource, sourceVersion: String? = null): DvdIndex {
        val r = SectorReader(source)
        if (r.totalSectors < 17) throw NotDvdVideoException("image trop petite (${source.size} octets)")
        r.prefetch(listOf(SectorRange(0, HEAD_SECTORS)))

        val udf = Udf.videoTs(r)
        val entries = udf ?: Iso9660.videoTs(r)
            ?: throw NotDvdVideoException("ni UDF ni ISO 9660 avec un dossier VIDEO_TS")
        val byName = entries.associateBy { it.name }
        val files = entries.map { IndexedFile(it.name, it.sector, it.length, kindOf(it.name), titleSetOf(it.name)) }
            .sortedWith(compareBy({ it.titleSet }, { it.name }))

        // 1. VMG
        val vmgBytes = ifoBytes(r, byName, 0) ?: throw NotDvdVideoException("VIDEO_TS.IFO absent ou illisible")
        val vmg = try { Ifo.vmg(vmgBytes) } catch (e: IllegalArgumentException) {
            throw NotDvdVideoException("VIDEO_TS.IFO : ${e.message}")
        }

        // 2. IFO des VTS + échantillons CSS de début d'ensemble, en une passe
        val vobSets = vobSetStarts(byName, vmg.titleSets)
        val ifoRanges = (1..vmg.titleSets).mapNotNull { n -> byName[ifoName(n)]?.let { SectorRange(it.sector, sectorsOf(it.length)) } }
        r.prefetch(ifoRanges + vobSets.map { SectorRange(it.sector, CSS_SAMPLE) })

        val vts = (1..vmg.titleSets).associateWith { n ->
            val b = ifoBytes(r, byName, n) ?: throw NotDvdVideoException("${ifoName(n)} absent ou illisible")
            try { Ifo.vts(b) } catch (e: IllegalArgumentException) { throw NotDvdVideoException("${ifoName(n)} : ${e.message}") }
        }

        val titles = vmg.titles.map { t ->
            val v = vts[t.titleSet] ?: throw NotDvdVideoException("titre ${t.number} : VTS ${t.titleSet} absent")
            val base = titleVobsStart(byName, t.titleSet, v)
            val rel = v.chapters.getOrNull(t.vtsTitle - 1)
                ?: throw NotDvdVideoException("titre ${t.number} : titre ${t.vtsTitle} absent du VTS ${t.titleSet}")
            IndexedTitle(t.number, t.titleSet, t.vtsTitle, rel.map { base + it })
        }

        // 3. CSS
        val css = cssStatus(r, byName, vobSets, vmg.titleSets)

        val sector16 = r.sectors(16, 1)
        return DvdIndex(
            size = source.size,
            sourceVersion = sourceVersion,
            discId = discId(r, byName),
            volumeId = isoVolumeId(sector16) ?: Udf.volumeId(r) ?: "",
            udfVolumeId = if (udf != null) Udf.volumeId(r) else null,
            dvdcssDir = DvdcssCache.dirName(sector16),
            files = files,
            titles = titles,
            css = css,
            head = head(files),
        )
    }

    /** Début de chaque ensemble de VOB : celui pour lequel libdvdcss cherche une clé. */
    private class VobSet(val name: String, val sector: Long, val titleSet: Int, val title: Boolean)

    private fun vobSetStarts(byName: Map<String, FsEntry>, titleSets: Int): List<VobSet> {
        val out = mutableListOf<VobSet>()
        byName["VIDEO_TS.VOB"]?.takeIf { it.length > 0 }?.let { out += VobSet(it.name, it.sector, 0, false) }
        for (n in 1..titleSets) {
            byName["VTS_%02d_0.VOB".format(n)]?.takeIf { it.length > 0 }?.let { out += VobSet(it.name, it.sector, n, false) }
            byName["VTS_%02d_1.VOB".format(n)]?.takeIf { it.length > 0 }?.let { out += VobSet(it.name, it.sector, n, true) }
        }
        return out
    }

    private fun cssStatus(r: SectorReader, byName: Map<String, FsEntry>, sets: List<VobSet>, titleSets: Int): List<CssBlock> {
        val starts = sets.map { CssBlock(it.sector, Css.status(r.sectors(it.sector, CSS_SAMPLE))) }
        // milieu du plus grand ensemble de VOB de titres
        val largest = (1..titleSets).map { n ->
            n to byName.values.filter { kindOf(it.name) == FileKind.TITLE_VOB && titleSetOf(it.name) == n }
        }.maxByOrNull { (_, vobs) -> vobs.sumOf { it.length } }?.second.orEmpty().sortedBy { it.name }
        val middle = if (largest.isEmpty()) CssStatus.UNKNOWN else {
            val first = largest.first().sector
            val last = largest.last().let { it.sector + sectorsOf(it.length) }
            Css.status(r.sectors(first + (last - first) / 2, CSS_SAMPLE))
        }
        val anyScrambled = middle == CssStatus.SCRAMBLED || starts.any { it.status == CssStatus.SCRAMBLED }
        return starts.map {
            if (it.status == CssStatus.CLEAR && (anyScrambled || middle != CssStatus.CLEAR)) it.copy(status = CssStatus.UNKNOWN) else it
        }
    }

    /** Début absolu des VOB de titres du VTS [n] : VTS_nn_1.VOB, sinon l'IFO + `vtstt_vobs`. */
    private fun titleVobsStart(byName: Map<String, FsEntry>, n: Int, v: Ifo.Vts): Long =
        byName["VTS_%02d_1.VOB".format(n)]?.sector ?: (byName.getValue(ifoName(n)).sector + v.vtsttVobs)

    /**
     * `DVDDiscID` de libdvdread : MD5 du contenu des IFO des jeux 0 à 9 présents (VIDEO_TS.IFO, VTS_01_0.IFO…), dans
     * l'ordre, chaque fichier lu en secteurs entiers ; le BUP remplace un IFO absent ou illisible (correctif du fork).
     */
    fun discId(r: SectorReader, byName: Map<String, FsEntry>): String {
        val md5 = MessageDigest.getInstance("MD5")
        for (n in 0 until 10) {
            val b = ifoBytes(r, byName, n) ?: continue
            md5.update(b)
        }
        return md5.digest().joinToString("") { "%02x".format(it.toInt() and 0xFF) }
    }

    /** L'IFO du jeu [n] (0 = VMG) en secteurs entiers, ou son BUP s'il manque ou n'a pas la bonne signature. */
    private fun ifoBytes(r: SectorReader, byName: Map<String, FsEntry>, n: Int): ByteArray? {
        val ok: (ByteArray) -> Boolean = if (n == 0) Ifo::isVmg else Ifo::isVts
        for (name in listOf(ifoName(n), ifoName(n).removeSuffix("IFO") + "BUP")) {
            val e = byName[name]?.takeIf { it.length > 0 } ?: continue
            val b = r.sectors(e.sector, sectorsOf(e.length))
            if (ok(b)) return b
        }
        return null
    }

    /** Plages à précharger pour ouvrir le menu vite (FEAT-005) : tête du disque, IFO, débuts de VOB. */
    private fun head(files: List<IndexedFile>): List<SectorRange> {
        val ranges = mutableListOf(SectorRange(0, HEAD_SECTORS))
        for (f in files) {
            val n = sectorsOf(f.length)
            when {
                f.kind == FileKind.IFO -> ranges += SectorRange(f.sector, n)
                f.kind == FileKind.MENU_VOB -> ranges += SectorRange(f.sector, minOf(n, MENU_HEAD))
                f.kind == FileKind.TITLE_VOB && f.name.endsWith("_1.VOB") -> ranges += SectorRange(f.sector, minOf(n, TITLE_HEAD))
            }
        }
        return SectorReader.coalesce(ranges.filter { it.count > 0 }, 0)
    }

    private fun isoVolumeId(s16: ByteArray): String? {
        if (s16.u8(0) != 1 || String(s16, 1, 5, Charsets.US_ASCII) != "CD001") return null
        return String(s16, 40, 32, Charsets.US_ASCII).trim().ifEmpty { null }
    }

    private fun ifoName(n: Int) = if (n == 0) "VIDEO_TS.IFO" else "VTS_%02d_0.IFO".format(n)
    private fun sectorsOf(length: Long) = (length + SECTOR - 1) / SECTOR

    fun kindOf(name: String): FileKind = when {
        name == "VIDEO_TS.IFO" || VTS_IFO.matches(name) -> FileKind.IFO
        name == "VIDEO_TS.BUP" || (VTS_FILE.matchEntire(name)?.groupValues?.let { it[3] == "BUP" && it[2] == "0" } == true) -> FileKind.BUP
        name == "VIDEO_TS.VOB" || name.matches(Regex("""VTS_\d\d_0\.VOB""")) -> FileKind.MENU_VOB
        name.matches(Regex("""VTS_\d\d_[1-9]\.VOB""")) -> FileKind.TITLE_VOB
        else -> FileKind.OTHER
    }

    fun titleSetOf(name: String): Int = VTS_FILE.matchEntire(name)?.groupValues?.get(1)?.toInt() ?: 0
}
