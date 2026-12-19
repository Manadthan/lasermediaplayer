package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.PonyCanyonLayout
import io.github.manadthan.lmpplus.stream.ByteSource
import io.github.manadthan.lmpplus.stream.DvdIndexer
import io.github.manadthan.lmpplus.stream.FsEntry
import io.github.manadthan.lmpplus.stream.Ifo
import io.github.manadthan.lmpplus.stream.Iso9660
import io.github.manadthan.lmpplus.stream.SectorRange
import io.github.manadthan.lmpplus.stream.SectorReader
import io.github.manadthan.lmpplus.stream.Udf

/** Une cellule à lire, en secteurs **absolus** de l'ISO (bornes incluses). */
data class Cell(val firstSector: Long, val lastVobuStart: Long, val lastSector: Long) {
    val sectors: Long get() = lastSector - firstSector + 1
}

/** Un épisode du disque : titre DVD et, pour Play All, ses chapitres (1-based, inclus). */
data class EpisodeRef(val episode: Int, val title: Int, val chapters: IntRange? = null) {
    val label: String get() = "Épisode $episode"
}

/** L'image n'est pas lisible par Light (pas de DVD-Video, IFO absent…). */
class DiscException(message: String) : Exception(message)

/**
 * FEAT-030a — un ISO de DVD-Video ouvert pour la lecture : système de fichiers (UDF, sinon ISO 9660), VMG et VTS
 * utiles, étiquettes, et épisodes selon la disposition Pony Canyon (catalogue de plus-sync). Ne lit que la tête du
 * disque ([HEAD_SECTORS] : volume, UDF, en général VIDEO_TS.IFO) et les IFO, chacun en une requête (aucun VOB).
 */
class LightDisc private constructor(
    private val reader: SectorReader,
    val files: Map<String, FsEntry>,
    val isoLabel: String?,
    val udfLabel: String?,
    private val vmg: Ifo.Vmg,
) {
    private val vtsCache = HashMap<Int, VtsIfo>()

    /** L'étiquette montrée et utilisée pour reconnaître le volume (UDF d'abord, comme libdvdread). */
    val label: String get() = udfLabel ?: isoLabel ?: ""

    val titleCount: Int get() = vmg.titles.size

    /** N° de volume Pony Canyon reconnu, ou null (S3 : « Volume non reconnu »). */
    val volume: Int? by lazy { recognize(listOfNotNull(udfLabel, isoLabel), vmg.titles.size) }

    /** Épisodes individuels (titres 3..), vide si le volume n'est pas reconnu. */
    val episodes: List<EpisodeRef> by lazy {
        val v = volume ?: return@lazy emptyList()
        (1..PonyCanyonLayout.episodesInVolume(v)).map {
            EpisodeRef(PonyCanyonLayout.firstEpisode(v) + it - 1, PonyCanyonLayout.FIRST_EPISODE_TITLE + it - 1)
        }
    }

    /** Les mêmes épisodes dans Play All (titre 1, chapitres 5k+1..5k+5). */
    val playAllEpisodes: List<EpisodeRef> by lazy {
        val v = volume ?: return@lazy emptyList()
        val per = PonyCanyonLayout.PLAY_ALL_CHAPTERS_PER_EPISODE
        (0 until PonyCanyonLayout.episodesInVolume(v)).map {
            EpisodeRef(PonyCanyonLayout.firstEpisode(v) + it, PonyCanyonLayout.PLAY_ALL_TITLE, it * per + 1..it * per + per)
        }
    }

    fun vts(titleSet: Int): VtsIfo = vtsCache.getOrPut(titleSet) {
        val e = ifoEntry(titleSet) ?: throw DiscException("${ifoName(titleSet)} absent")
        try { VtsIfo.parse(reader.bytes(e.sector, e.length)) } catch (x: IllegalArgumentException) {
            throw DiscException("${ifoName(titleSet)} : ${x.message}")
        }
    }

    /** Cellules (secteurs absolus) de l'épisode, dans l'ordre de lecture. */
    fun cells(ref: EpisodeRef): List<Cell> {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: throw DiscException("titre ${ref.title} absent ($titleCount titres)")
        val v = vts(t.titleSet)
        val base = files["VTS_%02d_1.VOB".format(t.titleSet)]?.sector
            ?: (ifoEntry(t.titleSet)!!.sector + v.vtsttVobs)
        return v.cellsOf(t.vtsTitle, ref.chapters).map { Cell(base + it.firstSector, base + it.lastVobuStart, base + it.lastSector) }
    }

    /**
     * FEAT-030b — chapitre de l'épisode (1..5 : OP, partie A, partie B, ED, aperçu — `PonyCanyonLayout`) de chaque
     * cellule de [cells] ; au-delà du 5e (cellule de fin du titre), rattaché au 5e.
     */
    fun cellChapters(ref: EpisodeRef): List<Int> {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: throw DiscException("titre ${ref.title} absent")
        val first = ref.chapters?.first ?: 1
        return vts(t.titleSet).cellChaptersOf(t.vtsTitle, ref.chapters).map { (it - first + 1).coerceIn(1, EpisodeChapters.COUNT) }
    }

    /** FEAT-030b — `DVDDiscID` de libdvdread (MD5 des IFO, = Plus) : clé `DVD_VIDEO|<discId>` du point de reprise. */
    val discId: String by lazy { DvdIndexer.discId(reader, files) }

    /** Références (PGC, cellule) 1-based de l'épisode dans son VTS (comparaison avec `tools/dvd_cells.py`). */
    fun cellRefs(ref: EpisodeRef): List<Pair<Int, Int>> {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: throw DiscException("titre ${ref.title} absent")
        return vts(t.titleSet).cellRefsOf(t.vtsTitle, ref.chapters)
    }

    /** Plages de l'ISO que l'ouverture a le droit de lire : tête du disque et IFO (contrôle A1). */
    fun openingRanges(): List<SectorRange> = listOf(SectorRange(0, HEAD_SECTORS)) +
        files.values.filter { it.name.endsWith(".IFO") || it.name.endsWith(".BUP") }
            .map { SectorRange(it.sector, (it.length + SECTOR - 1) / SECTOR) }

    private fun ifoEntry(n: Int): FsEntry? = files[ifoName(n)]?.takeIf { it.length > 0 }

    companion object {
        const val HEAD_SECTORS = 512L
        private val DBZ = Regex("""(?i)(dbz|dragon[\s_]*ball)""")

        private fun ifoName(n: Int) = if (n == 0) "VIDEO_TS.IFO" else "VTS_%02d_0.IFO".format(n)

        /** Volume Pony Canyon d'après l'étiquette (`DBZ_VOL_18`, `DRAGON_BALL_Z_18`) et le nombre de titres. */
        fun recognize(labels: List<String>, titles: Int): Int? {
            for (l in labels) {
                if (!DBZ.containsMatchIn(l)) continue
                val v = PonyCanyonLayout.parseVolumeNumber(l) ?: continue
                if (titles >= PonyCanyonLayout.FIRST_EPISODE_TITLE - 1 + PonyCanyonLayout.episodesInVolume(v)) return v
            }
            return null
        }

        fun open(source: ByteSource): LightDisc {
            // gap 0 : chaque plage demandée est lue telle quelle, sans combler les trous avec des VOB (A1)
            val r = SectorReader(source, gapSectors = 0)
            if (r.totalSectors < 17) throw DiscException("image trop petite (${source.size} octets)")
            r.prefetch(listOf(SectorRange(0, minOf(HEAD_SECTORS, r.totalSectors))))
            val entries = Udf.videoTs(r) ?: Iso9660.videoTs(r) ?: throw DiscException("pas de dossier VIDEO_TS (ni UDF ni ISO 9660)")
            val files = entries.associateBy { it.name }
            val s16 = r.sectors(16, 1)
            val isoLabel = if (s16.u8(0) == 1 && String(s16, 1, 5, Charsets.US_ASCII) == "CD001")
                String(s16, 40, 32, Charsets.US_ASCII).trim().ifEmpty { null } else null
            val udfLabel = runCatching { Udf.volumeId(r) }.getOrNull()?.trim()?.ifEmpty { null }
            val vmgEntry = files["VIDEO_TS.IFO"]?.takeIf { it.length > 0 } ?: throw DiscException("VIDEO_TS.IFO absent")
            val vmg = try { Ifo.vmg(r.bytes(vmgEntry.sector, vmgEntry.length)) } catch (e: IllegalArgumentException) {
                throw DiscException("VIDEO_TS.IFO : ${e.message}")
            }
            return LightDisc(r, files, isoLabel, udfLabel, vmg)
        }
    }
}
