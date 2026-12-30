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

/**
 * Un épisode ou titre du disque : titre DVD et, pour Play All, ses chapitres (1-based, inclus). [episode] est aussi la clé de
 * la progression ; FEAT-052 : pour Dragon Ball GT, c'est le n° de titre DVD et [gt] est le n° d'épisode (voir [GtBox]).
 */
data class EpisodeRef(val episode: Int, val title: Int, val chapters: IntRange? = null, val generic: Boolean = false, val gt: Int? = null,
    /** Nom du titre d'un DVD quelconque ([DiscTitles]), ou du film (coffret [MovieBox]) ; [detail] : nom de l'épisode (FEAT-107). */
    val name: String? = null, val detail: String? = null,
    /** FEAT-062 : n° d'épisode d'un disque Dragon Box US ([episode] est alors une clé à part, voir [UsBox]). */
    val us: Int? = null,
    /** FEAT-062 : cellules à ne pas lire au début de [chapters] (avant le générique). */
    val skipCells: Int = 0) {
    /** N° d'épisode montré et cherché dans les noms de fichiers. */
    val number: Int get() = gt ?: us ?: episode
    val label: String get() = if (generic) name ?: "Titre $title" else "Épisode $number"
    /** « Épisode 5 — nom de l'épisode », sinon [label]. */
    val fullLabel: String get() = (gt?.let(GtBox::titleOf) ?: detail)?.let { "$label — $it" } ?: label
}

/** FEAT-035 — un titre d'un DVD générique (hors catalogue DBZ), avec sa durée BCD, ses chapitres, son audio et son ratio. */
data class GenericTitle(
    val title: Int,
    val chapters: Int,
    val durationMs: Long,
    val audioTracks: List<DvdAudioTrack>,
    val aspect: Float,
    val isPal: Boolean,
    val name: String? = null,
    val detail: String? = null,
) {
    val ref: EpisodeRef get() = EpisodeRef(episode = title, title = title, chapters = null, generic = true, name = name, detail = detail)
    val durationLabel: String get() = "${durationMs / 60_000} min"
}

/** L'image n'est pas lisible par Light (pas de DVD-Video, IFO absent…). */
class DiscException(message: String) : Exception(message)

/**
 * FEAT-030a / FEAT-035 — un ISO de DVD-Video ouvert pour la lecture : système de fichiers (UDF, sinon ISO 9660), VMG et
 * VTS utiles, étiquettes, épisodes Pony Canyon et titres génériques hors catalogue. Ne lit que la tête du disque
 * ([HEAD_SECTORS]) et les IFO, chacun en une requête (aucun VOB).
 */
class LightDisc private constructor(
    private val reader: SectorReader,
    val files: Map<String, FsEntry>,
    val isoLabel: String?,
    val udfLabel: String?,
    private val vmg: Ifo.Vmg,
    private val rawIfoCache: MutableMap<String, ByteArray>,
    private val cachedDiscId: String? = null,
    private val isoName: String? = null,
) {
    private val vtsCache = HashMap<Int, VtsIfo>()

    /** L'étiquette montrée et utilisée pour reconnaître le volume (UDF d'abord, comme libdvdread). */
    val label: String get() = udfLabel ?: isoLabel ?: ""

    val titleCount: Int get() = vmg.titles.size

    /** N° de volume Pony Canyon reconnu, ou null (DVD générique hors catalogue). */
    val volume: Int? by lazy { recognize(listOfNotNull(udfLabel, isoLabel), vmg.titles.size) }

    /** FEAT-052 — n° de disque Dragon Ball GT d'après l'étiquette, sinon le nom de l'ISO ; null pour un volume DBZ. */
    private val gtNamed: Int? by lazy {
        listOfNotNull(udfLabel, isoLabel).firstNotNullOfOrNull(GtBox::discOf)
            ?: if (volume == null) GtBox.discOf(isoName) else null
    }

    /** FEAT-052 S7 — pourquoi un disque nommé GT est ouvert comme un DVD quelconque ; null si tout va bien (lit les IFO). */
    val gtProblem: String? by lazy {
        gtNamed?.takeIf { it != GtBox.BONUS_DISC }?.let { GtBox.layoutProblem(it, readTitles()) }
    }

    /** FEAT-052 — disque GT reconnu (1 à 11 : épisodes ; 12 : bonus, ouvert en liste de titres), ou null. */
    val gtDisc: Int? by lazy { gtNamed?.takeIf { gtProblem == null } }

    /** FEAT-062 — disque Dragon Box US d'après l'étiquette, sinon le nom de l'ISO. */
    private val usNamed: UsBox.Disc? by lazy {
        if (volume != null || gtNamed != null) null
        else listOfNotNull(udfLabel, isoLabel).firstNotNullOfOrNull(UsBox::find) ?: UsBox.find(isoName)
    }

    private val usTitles: List<UsBox.TitleCells> by lazy {
        if (usNamed == null) emptyList()
        else vmg.titles.mapIndexedNotNull { i, t ->
            runCatching {
                val v = vts(t.titleSet)
                UsBox.TitleCells(i + 1, (1..v.chapterCountOf(t.vtsTitle)).map { v.cellsOf(t.vtsTitle, it..it) })
            }.getOrNull()
        }
    }

    private val usLayout: UsBox.Layout? by lazy { usNamed?.let { UsBox.layout(it, usTitles) } }

    /** FEAT-062 S7 / S8 — pourquoi un disque US est ouvert en liste de titres ; null si tout va bien (lit les IFO). */
    val usProblem: String? get() = usLayout?.problem

    /** FEAT-062 — disque Dragon Box US dont les épisodes sont trouvés, ou null. */
    val usDisc: UsBox.Disc? get() = usNamed?.takeIf { usProblem == null }

    /** FEAT-062 — titres leurres d'un disque US (vide pour tout autre disque, ou si aucun titre n'est complet). */
    val decoys: Set<Int> by lazy {
        if (usTitles.none { it.isComplete }) emptySet() else usTitles.filter { it.isLong && !it.isComplete }.map { it.title }.toSet()
    }

    /** FEAT-062 — épisode US lu au chapitre [chapter] d'un titre complet (menu du DVD) ; null : leurre, logo, fin du disque… */
    fun usEpisodeAt(title: Int, chapter: Int): EpisodeRef? {
        usDisc ?: return null
        val at = usTitles.firstOrNull { it.title == title && it.isComplete }?.chapters?.getOrNull(chapter.coerceAtLeast(1) - 1)?.lastOrNull() ?: return null
        val all = UsBox.reference(usTitles)!!.chapters
        return episodes.firstOrNull { e -> e.chapters!!.any { c -> all[c - 1].any { it.firstSector == at.firstSector } } }
    }

    private val boxNamed: MovieBox.Disc? by lazy {
        if (volume != null || gtNamed != null || usNamed != null) null
        else MovieBox.find(udfLabel) ?: MovieBox.find(isoLabel) ?: MovieBox.find(isoName)
    }

    /** Pourquoi les titres d'un disque du coffret des films gardent « Titre n » ; null si tout va bien (lit les IFO). */
    val filmProblem: String? by lazy { boxNamed?.let { MovieBox.layoutProblem(it, readTitles()) } }

    /** Disque du coffret des films dont les titres sont nommés, ou null. */
    val filmDisc: MovieBox.Disc? by lazy { boxNamed?.takeIf { filmProblem == null } }

    /** Ce que l'accueil retient de ce disque. */
    fun known(): KnownDisc = KnownDisc(volume, label, discId, plain = gtProblem != null || filmProblem != null || usProblem != null)

    /** « Vol. 18 », « Dragon Ball GT, disque 1 », ou null (DVD quelconque). */
    val shelfName: String? get() = volume?.let { "Vol. $it" } ?: gtDisc?.let { "${GtBox.NAME}, disque $it" }
        ?: filmDisc?.let { "${MovieBox.SERIES}, disque ${it.number}" }
        ?: usDisc?.let { "${UsBox.NAME}, coffret ${it.box}, disque ${it.disc}" }

    /** Épisodes individuels (titres 3..), vide si le disque n'est ni un volume DBZ, ni un disque GT à épisodes, ni un disque US. */
    val episodes: List<EpisodeRef> by lazy {
        val v = volume ?: return@lazy gtDisc?.let(GtBox::refs) ?: usLayout?.refs.orEmpty()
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

    /** FEAT-107 — noms relevés sur ce disque, ou null. */
    private val names: DiscTitles.Disc? by lazy { DiscTitles.of(discId) }

    /** FEAT-107 — épisode qui commence au chapitre [chapter] (à partir de 1) du titre [ref], ou null. */
    fun chapterName(ref: EpisodeRef, chapter: Int): String? = if (ref.generic) names?.chapters?.get(ref.title)?.get(chapter)?.full else null

    /** FEAT-035 — tous les titres du DVD (sans filtrage), avec durée BCD, chapitres, pistes audio et ratio ; FEAT-107 : nommés, dans l'ordre des épisodes. */
    fun allTitles(): List<GenericTitle> {
        val films = filmDisc?.films.orEmpty()
        val all = readTitles().map { t -> names?.titles?.get(t.title).let { t.copy(name = it?.label ?: films.getOrNull(t.title - 1), detail = it?.detail) } }
        return names?.sorted(all) { it.title } ?: all
    }

    private fun readTitles(): List<GenericTitle> = vmg.titles.mapIndexedNotNull { idx, t ->
        runCatching {
            val v = vts(t.titleSet)
            GenericTitle(
                title = idx + 1,
                chapters = v.chapterCountOf(t.vtsTitle),
                durationMs = v.durationMsOf(t.vtsTitle),
                audioTracks = v.audioTracks,
                aspect = v.aspect,
                isPal = v.isPal,
            )
        }.getOrNull()
    }

    /** FEAT-035 Q1 — titres principaux (durée ≥ [minDurationMs], défaut 60 s), sans les [decoys] ; si aucun, renvoie tous les titres. */
    fun genericTitles(minDurationMs: Long = MIN_GENERIC_TITLE_MS): List<GenericTitle> {
        val all = allTitles()
        return all.filter { it.durationMs >= minDurationMs && it.title !in decoys }.ifEmpty { all }
    }

    /** FEAT-035 — pistes audio intégrées au VTS du titre [ref]. */
    fun dvdAudioTracks(ref: EpisodeRef): List<DvdAudioTrack> {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: return emptyList()
        return runCatching { vts(t.titleSet).audioTracks }.getOrDefault(emptyList())
    }

    /** FEAT-035 — rapport largeur/hauteur (4:3 ou 16:9) du VTS du titre [ref]. */
    fun aspectOf(ref: EpisodeRef): Float {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: return 4f / 3f
        return runCatching { vts(t.titleSet).aspect }.getOrDefault(4f / 3f)
    }

    /** FEAT-037 — pistes de sous-titres DVD natifs (VOBSUB / SPU) du VTS du titre [ref]. */
    fun dvdSpuTracks(ref: EpisodeRef): List<DvdSpuTrack> {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: return emptyList()
        return runCatching { vts(t.titleSet).spuTracksOf(t.vtsTitle) }.getOrDefault(emptyList())
    }

    /** FEAT-037 — palette CLUT 16 couleurs (YCbCr) du PGC du titre [ref]. */
    fun spuClutOf(ref: EpisodeRef): IntArray {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: return IntArray(16)
        return runCatching { vts(t.titleSet).clutOf(t.vtsTitle) }.getOrDefault(IntArray(16))
    }

    fun vts(titleSet: Int): VtsIfo = vtsCache.getOrPut(titleSet) {
        val name = ifoName(titleSet)
        val raw = rawIfoCache[name] ?: run {
            val e = ifoEntry(titleSet) ?: throw DiscException("$name absent")
            reader.bytes(e.sector, e.length).also { rawIfoCache[name] = it }
        }
        try { VtsIfo.parse(raw) } catch (x: IllegalArgumentException) {
            throw DiscException("$name : ${x.message}")
        }
    }

    private fun vobBase(titleSet: Int, v: VtsIfo): Long =
        files["VTS_%02d_1.VOB".format(titleSet)]?.sector ?: (ifoEntry(titleSet)!!.sector + v.vtsttVobs)

    /** FEAT-050 — de quoi sauter dans chaque cellule de [cells] (même ordre), lu dans l'IFO déjà en mémoire. */
    fun seekTables(ref: EpisodeRef): List<CellSeek> {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: return emptyList()
        val v = vts(t.titleSet)
        return v.seekTables(t.vtsTitle, ref.chapters, vobBase(t.titleSet, v)).drop(ref.skipCells)
    }

    /** Cellules (secteurs absolus) de l'épisode, dans l'ordre de lecture. */
    fun cells(ref: EpisodeRef): List<Cell> {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: throw DiscException("titre ${ref.title} absent ($titleCount titres)")
        val v = vts(t.titleSet)
        val base = vobBase(t.titleSet, v)
        return v.cellsOf(t.vtsTitle, ref.chapters).drop(ref.skipCells).map { Cell(base + it.firstSector, base + it.lastVobuStart, base + it.lastSector) }
    }

    /**
     * FEAT-030b / FEAT-035 — chapitre de chaque cellule de [cells] ; sur un volume DBZ, borné à 1..5 (`PonyCanyonLayout`),
     * sur un DVD générique, tous les chapitres du titre sont gardés.
     */
    fun cellChapters(ref: EpisodeRef): List<Int> {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: throw DiscException("titre ${ref.title} absent")
        val first = ref.chapters?.first ?: 1
        val raw = vts(t.titleSet).cellChaptersOf(t.vtsTitle, ref.chapters).drop(ref.skipCells).map { (it - first + 1).coerceAtLeast(1) }
        return if (ref.generic) raw else raw.map { it.coerceAtMost(EpisodeChapters.COUNT) }
    }

    /** FEAT-030b — `DVDDiscID` de libdvdread (MD5 des IFO, = Plus) : clé `DVD_VIDEO|<discId>` du point de reprise. */
    val discId: String by lazy { cachedDiscId ?: DvdIndexer.discId(reader, files) }

    /** FEAT-040 — exporte un instantané disque sérialisable pour [DiscIndexCache] (inclut tous les IFO déjà lus). */
    fun toCachedDisc(isoKey: String, etag: String, size: Long): CachedDisc {
        val id = discId
        return CachedDisc(isoKey, etag, size, LinkedHashMap(files), isoLabel, udfLabel, id, LinkedHashMap(rawIfoCache))
    }

    /** Références (PGC, cellule) 1-based de l'épisode dans son VTS (comparaison avec `tools/dvd_cells.py`). */
    fun cellRefs(ref: EpisodeRef): List<Pair<Int, Int>> {
        val t = vmg.titles.getOrNull(ref.title - 1) ?: throw DiscException("titre ${ref.title} absent")
        return vts(t.titleSet).cellRefsOf(t.vtsTitle, ref.chapters).drop(ref.skipCells)
    }

    /** Plages de l'ISO que l'ouverture a le droit de lire : tête du disque et IFO (contrôle A1). */
    fun openingRanges(): List<SectorRange> = listOf(SectorRange(0, HEAD_SECTORS)) +
        files.values.filter { it.name.endsWith(".IFO") || it.name.endsWith(".BUP") }
            .map { SectorRange(it.sector, (it.length + SECTOR - 1) / SECTOR) }

    private fun ifoEntry(n: Int): FsEntry? = files[ifoName(n)]?.takeIf { it.length > 0 }

    companion object {
        const val HEAD_SECTORS = 512L
        const val MIN_GENERIC_TITLE_MS = 60_000L
        private val DBZ = Regex("""(?i)(dbz|dragon[\s_]*ball)""")

        private fun ifoName(n: Int) = if (n == 0) "VIDEO_TS.IFO" else "VTS_%02d_0.IFO".format(n)

        /** Volume Pony Canyon d'après l'étiquette (`DBZ_VOL_18`, `DRAGON_BALL_Z_18`) et le nombre de titres. */
        fun recognize(labels: List<String>, titles: Int): Int? {
            for (l in labels) {
                if (!DBZ.containsMatchIn(l) || GtBox.mentions(l) || LightLibrary.isKai(l)) continue
                val v = PonyCanyonLayout.parseVolumeNumber(l) ?: continue
                if (titles >= PonyCanyonLayout.FIRST_EPISODE_TITLE - 1 + PonyCanyonLayout.episodesInVolume(v)) return v
            }
            return null
        }

        fun open(source: ByteSource, isoName: String? = null): LightDisc {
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
            val vmgBytes = r.bytes(vmgEntry.sector, vmgEntry.length)
            val vmg = try { Ifo.vmg(vmgBytes) } catch (e: IllegalArgumentException) {
                throw DiscException("VIDEO_TS.IFO : ${e.message}")
            }
            val rawIfos = HashMap<String, ByteArray>().apply { put("VIDEO_TS.IFO", vmgBytes) }
            return LightDisc(r, files, isoLabel, udfLabel, vmg, rawIfos, isoName = isoName)
        }

        /** FEAT-040 S1 — reconstruit [LightDisc] depuis [DiscIndexCache] en 0 requête réseau. */
        fun fromCache(cached: CachedDisc, source: ByteSource, isoName: String? = null): LightDisc {
            val vmgBytes = cached.ifos["VIDEO_TS.IFO"] ?: throw DiscException("VIDEO_TS.IFO absent du cache")
            val vmg = try { Ifo.vmg(vmgBytes) } catch (e: IllegalArgumentException) {
                throw DiscException("VIDEO_TS.IFO (cache) : ${e.message}")
            }
            val r = SectorReader(source, gapSectors = 0)
            return LightDisc(r, cached.files, cached.isoLabel, cached.udfLabel, vmg, HashMap(cached.ifos), cached.discId, isoName)
        }
    }
}
