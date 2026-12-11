package io.github.pierrebog.lasermediaplayer.disc

import java.io.File
import java.util.Locale

/*
 * What classification tells about a disc, and the MRLs laser.c's DirRead()
 * emits for it.
 *
 * Every row MRL ends with the descriptor of the CLASSIFICATION connection,
 * which is closed by the time anyone reads it: playback opens a connection
 * of its own and substitutes its descriptor through [LaserMrl.withFd]. A
 * DVD's row without menus may add "#title", where it starts: see
 * [LaserMrl.withTitle].
 */

enum class DiscKind {
    CD_AUDIO, DVD_VIDEO, DVD_AUDIO, BLURAY, VIDEO_CD,
    /** A data disc: its files, listed folder by folder (see [DataEntry]). */
    DATA;

    /** Played on the audio screen, named by MusicBrainz. */
    val isAudio: Boolean get() = this == CD_AUDIO || this == DVD_AUDIO
    /** A film's disc, named by TMDB, with its disc menus. */
    val isFilm: Boolean get() = this == DVD_VIDEO || this == BLURAY
}

/** What a data disc's file is to LMP, by its extension alone. */
enum class MediaType {
    VIDEO, AUDIO,
    /** A disc image: libVLC plays the disc in it. */
    DISC_IMAGE,
    /** Nothing LMP plays. */
    NONE;

    val playable: Boolean get() = this != NONE

    companion object {
        /* VLC's own lists (vlc_extensions.h), less ".bin", which a data
         * disc holds for other ends, and ".iso", a disc image here; an
         * extension in both lists is audio's: on a disc, an .ogg is music. */
        private val VIDEO_EXTENSIONS = setOf(
            "3g2", "3gp", "3gp2", "3gpp", "amv", "asf", "avi", "bik", "crf", "dav", "divx",
            "drc", "dv", "dvr-ms", "evo", "f4v", "flv", "gvi", "gxf", "m1v", "m2t", "m2ts",
            "m2v", "m4v", "mkv", "mov", "mp2v", "mp4", "mp4v", "mpe", "mpeg", "mpeg1",
            "mpeg2", "mpeg4", "mpg", "mpv2", "mts", "mtv", "mxf", "mxg", "nsv", "nuv", "ogm",
            "ogv", "ogx", "ps", "rec", "rm", "rmvb", "rpl", "thp", "tod", "tp", "ts", "tts",
            "txd", "vob", "vro", "webm", "wm", "wmv", "wtv", "xesc")
        private val AUDIO_EXTENSIONS = setOf(
            "3ga", "669", "a52", "aac", "ac3", "adt", "adts", "aif", "aifc", "aiff", "amb",
            "amr", "aob", "ape", "au", "awb", "caf", "dff", "dsf", "dts", "flac", "it", "kar",
            "m4a", "m4b", "m4p", "m5p", "mid", "mka", "mlp", "mod", "mp1", "mp2", "mp3",
            "mpa", "mpc", "mpga", "mus", "oga", "ogg", "oma", "opus", "qcp", "ra", "rmi",
            "s3m", "sid", "spx", "tak", "thd", "tta", "voc", "vqf", "w64", "wav", "wma", "wv",
            "xa", "xm")

        fun of(name: String): MediaType {
            val extension = name.substringAfterLast('.', "").lowercase(Locale.ROOT)
            return when {
                extension in AUDIO_EXTENSIONS -> AUDIO
                extension in VIDEO_EXTENSIONS -> VIDEO
                extension == "iso" -> DISC_IMAGE
                else -> NONE
            }
        }
    }
}

/**
 * One entry of a data disc's folder, as laser.c's DirReadFolder() listed it.
 *
 * @param path from the disc's root, its components URI-encoded as laser.c
 *             writes them in its MRLs: "/Vid%C3%A9os/plage.mp4". Without the
 *             descriptor, which is the connection's: see [LaserMrl.dataFolder]
 *             and [LaserMrl.dataFile].
 * @param size in bytes; 0 for a folder
 */
data class DataEntry(val name: String, val path: String, val folder: Boolean, val size: Long) {
    val media: MediaType get() = if (folder) MediaType.NONE else MediaType.of(name)
}

/** How a row plays the disc. A DVD-Video offers both menu modes. */
enum class PlayMode { MENUS, NO_MENUS, DIRECT }

/** One way of playing the disc, as DirRead() listed it. */
data class DiscRow(val mrl: String, val kind: DiscKind, val mode: PlayMode)

/**
 * One audio track of the main title, as laser.c read it from the disc.
 *
 * @param id the logical stream number (0-based) on a DVD, the PID on a
 *           Blu-ray, which is also the ES id of the bluray demuxer
 * @param language ISO 639-1 when there is one, else as the disc writes it;
 *                 empty if unknown
 * @param channels a count, or "multi" (Blu-ray, more than two), or empty
 * @param extension the DVD code extension: 2 visually impaired, 3 and 4
 *                  director's comments; 0 elsewhere
 */
data class AudioTrackInfo(
    val id: Int,
    val language: String,
    val codec: String,
    val channels: String,
    val extension: Int,
)

/** One subtitle track; [extension] is the DVD code extension (9 forced...). */
data class SubtitleTrackInfo(val id: Int, val language: String, val extension: Int)

/**
 * One version of the film on a DVD or a Blu-ray - a cut, by seamless
 * branching - as laser.c found it: a title sharing much of the longest
 * one's content.
 *
 * @param title as the row's "#title" numbers it: on a DVD, its number in the
 *              disc's title table, from 1, as dvdread numbers its titles; on
 *              a Blu-ray, the playlist's place among those the bluray
 *              demuxer lists without menus, from 0 - libVLC's title then
 * @param audioIds the audio tracks its program chain carries, by id; null
 *                 when the disc does not say
 * @param subtitleIds likewise, its subtitle tracks
 * @param variants the titles of this same cut localised for several
 *                 languages - its own credits and audio - itself included;
 *                 empty when it has none
 */
data class VersionInfo(
    val title: Int,
    val lengthMs: Long,
    val chapters: Int,
    val audioIds: Set<Int>? = null,
    val subtitleIds: Set<Int>? = null,
    val variants: List<VersionInfo> = emptyList(),
) {
    /** The audio tracks this version carries, its variants' together; null
     * when the disc does not say. */
    val audioCarried: Set<Int>? get() = carried { it.audioIds }
    val subtitlesCarried: Set<Int>? get() = carried { it.subtitleIds }

    private fun carried(ids: (VersionInfo) -> Set<Int>?): Set<Int>? {
        val sets = variants.ifEmpty { listOf(this) }.map(ids)
        if (sets.any { it == null }) return null
        return sets.flatMapTo(HashSet()) { it.orEmpty() }
    }
}

/**
 * Of [versions], the one whose length fits TMDB's running time [runtimeMs]
 * - the theatrical cut, as TMDB times films - or null: no running time, or
 * none fitting, or several, too close to each other to tell.
 */
fun theatricalOf(versions: List<VersionInfo>, runtimeMs: Long): VersionInfo? {
    if (versions.size < 2 || runtimeMs <= 0) return null
    return versions.filter { Tmdb.gap(runtimeMs, it.lengthMs) != null }.singleOrNull()
}

/**
 * Of one cut's localised titles, the one carrying [audioId] - and
 * [subtitleId] too, if one does: the version of the film in that language.
 * Null when nothing tells them apart: no audio track chosen, a disc that
 * does not say what each carries, or every one of them carrying the tracks.
 */
fun pickVariant(variants: List<VersionInfo>, audioId: Int?, subtitleId: Int?): VersionInfo? {
    if (variants.size < 2 || audioId == null) return null
    val withAudio = variants.filter { it.audioIds?.contains(audioId) == true }
    if (withAudio.isEmpty() || variants.any { it.audioIds == null }) return null
    val withBoth = if (subtitleId == null) emptyList()
                   else withAudio.filter { it.subtitleIds?.contains(subtitleId) == true }
    val best = withBoth.ifEmpty { withAudio }
    if (best.size == variants.size) return null
    return best.minByOrNull { it.title }
}

/**
 * [this] disc with only the tracks [version] carries, for the disc screen
 * and the default tracks: a version may lack another's commentary, a
 * localised one has its own audio. Unchanged when the disc does not say,
 * or when no track would be left.
 */
fun DiscInfo.withTracksOf(version: VersionInfo?): DiscInfo {
    version ?: return this
    val audio = version.audioCarried
        ?.let { ids -> audioTracks.filter { it.id in ids } }?.takeIf { it.isNotEmpty() }
        ?: audioTracks
    val subtitles = version.subtitlesCarried
        ?.let { ids -> subtitleTracks.filter { it.id in ids } }?.takeIf { it.isNotEmpty() }
        ?: subtitleTracks
    return if (audio.size == audioTracks.size && subtitles.size == subtitleTracks.size) this
           else copy(audioTracks = audio, subtitleTracks = subtitles)
}

/**
 * One episode of a series on a DVD or a Blu-ray, as laser.c found it: a
 * title of about the others' length playing content of its own.
 *
 * @param title as the row's "#title" numbers it: on a DVD, its number in the
 *              disc's title table, from 1, as dvdread numbers its titles; on
 *              a Blu-ray, the playlist's place among those the bluray demuxer
 *              lists without menus, from 0 - libVLC's title then
 */
data class EpisodeInfo(val title: Int, val lengthMs: Long)

/** An episode as TMDB knows it: its number in its season, and its name -
 * empty if TMDB has none. */
data class EpisodeName(val number: Int, val name: String)

/**
 * A DVD the drive's region forbids, as laser.c found it: the regions, 1 to 8,
 * the disc is coded for and those the drive is set to. It still plays: a
 * region-1 disc did on a region-2 drive, slower to start.
 */
data class RegionMismatch(val disc: List<Int>, val drive: List<Int>) {
    companion object {
        /** From laser.c's "disc,drive" - two hexadecimal masks, bit 0 for
         * region 1, set when the region is PROHIBITED; null if malformed or
         * if either permits no region. */
        fun parse(value: String?): RegionMismatch? {
            val f = value?.split(',')?.takeIf { it.size == 2 } ?: return null
            val disc = permitted(f[0]) ?: return null
            val drive = permitted(f[1]) ?: return null
            return RegionMismatch(disc, drive)
        }

        private fun permitted(mask: String): List<Int>? {
            val m = mask.trim().toIntOrNull(16)?.takeIf { it in 0..0xFF } ?: return null
            return (0 until 8).filter { m and (1 shl it) == 0 }.map { it + 1 }
                .takeIf { it.isNotEmpty() }
        }
    }
}

/** The disc in one drive. */
data class DiscInfo(
    val deviceName: String,
    val title: String,
    val rows: List<DiscRow>,
    val audioTracks: List<AudioTrackInfo>,
    val subtitleTracks: List<SubtitleTrackInfo>,
    /** An audio CD's track lengths, from its table of contents. */
    val cdTracks: List<Long> = emptyList(),
    /** An audio CD's table of contents as MusicBrainz takes it, from the
     * cdda module: see [MusicBrainz.TOC_META]. Null if it gave none. */
    val cdToc: String? = null,
    /** A DVD-Audio's track lengths, those of its Audio zone's first title,
     * from laser.c. */
    val dvdaTracks: List<Long> = emptyList(),
    /** What the disc lookup found: album, artist, cover, track names. */
    val album: AlbumInfo? = null,
    /** The DVD's libdvdread disc ID, the Blu-ray's AACS one, or a Video CD's
     * table of contents MD5, from laser.c. */
    val discId: String? = null,
    /** The main title's length, from laser.c; 0 if unknown. */
    val mainLengthMs: Long = 0,
    /** A DVD's main title, from laser.c - the "#title" of its row without
     * menus: its number in the disc's title table, from 1, as dvdread
     * numbers its titles; null if unknown. Where playback without the menus
     * starts, rather than the disc's first title - a warning, a trailer, or
     * on some discs a decoy. */
    val mainTitle: Int? = null,
    /** A Blu-ray's AACS protection, from laser.c; null if unknown. */
    val aacs: Boolean? = null,
    /** A Blu-ray whose menus are written in Java (BD-J), from laser.c: their
     * classes are converted the first time they play, which takes a while. */
    val bdj: Boolean = false,
    /** A DVD with decoys, from laser.c: titles a structural protection adds,
     * as long as the film, that only the disc's menus avoid for sure. */
    val decoys: Boolean = false,
    /** A DVD the drive's region forbids, from laser.c; null when they agree
     * or nothing could tell. Of this drive: never remembered with the disc. */
    val region: RegionMismatch? = null,
    /** A DVD's or a Blu-ray's versions of the film, the shortest first:
     * none, or two or more of different lengths, the user's choice. On a
     * DVD, the main title's length is the longest's. */
    val versions: List<VersionInfo> = emptyList(),
    /** Without [versions], the titles of the film's one cut localised for
     * several languages, played by the audio track chosen: none, or two or
     * more. */
    val variants: List<VersionInfo> = emptyList(),
    /** What may be a series' episodes, from laser.c, by number: none, or two
     * or more. A film with a long documentary looks the same: see
     * [seriesEpisodes]. */
    val episodes: List<EpisodeInfo> = emptyList(),
    /** The film on a video disc, from TMDB. */
    val film: FilmInfo? = null,
    /** The lookup of its name and picture is over, found or not - or there
     * is none for it (Video CD): what is shown is what there will be. */
    val lookupDone: Boolean = false,
    /** The user's own picture for the disc, from the flavor (FEAT-002); before any lookup's. */
    val localCover: File? = null,
) {
    /** The album's or the film's name when the lookup found one, else the
     * disc's title, a volume label written as a title. */
    val displayTitle: String
        get() = album?.title?.takeIf { it.isNotBlank() } ?: film?.title
            ?: if (kind == DiscKind.DATA) title else FilmLookup.displayTitle(title)

    /** The title's "Disc 2", shown after the title, found or not. A data
     * disc's label is shown as it is written. */
    val discPart: String?
        get() = if (kind == DiscKind.DATA) null else FilmLookup.discPartOf(title)

    /** The episodes to choose from: [episodes] when the disc is a series -
     * TMDB found one, or its title names a season ("FRIENDS_S1_D2") - else
     * none. */
    val seriesEpisodes: List<EpisodeInfo>
        get() = if (episodes.size >= 2 &&
                    (film?.series == true || FilmLookup.showOf(title) != null)) episodes
                else emptyList()

    /** [episode]'s number and name, if TMDB knows them. */
    fun episodeName(episode: EpisodeInfo): EpisodeName? = film?.episodes?.get(episode.title)

    /** The user's own picture, else the album's cover or the film's poster. */
    val cover: File?
        get() = localCover ?: album?.cover ?: film?.poster

    val year: String?
        get() = album?.year ?: film?.year

    /** Of [versions], the theatrical cut: the one TMDB's running time -
     * the film's first release's - fits, if it fits one only. */
    val theatrical: VersionInfo?
        get() = theatricalOf(versions, film?.runtimeMs ?: 0)

    /** The kind shown on the disc screen. A universal DVD - an Audio zone and
     * a Video zone - is a DVD-Audio with a video part. */
    val kind: DiscKind
        get() = if (rows.any { it.kind == DiscKind.DVD_AUDIO }) DiscKind.DVD_AUDIO
                else rows.first().kind

    /**
     * Key for what is remembered about the disc - resume position, chosen
     * tracks. A DVD, a Blu-ray or a Video CD is known by the disc ID laser.c
     * reads, an audio CD by its table of contents; failing that, by its
     * title - the volume label or the Blu-ray's own - which two discs may
     * share.
     */
    val key: String
        get() = when {
            discId != null -> "$kind|$discId"
            cdTracks.isNotEmpty() -> "$kind|${tocId(cdTracks)}"
            else -> "$kind|$title"
        }
}

object LaserMrl {
    private const val ACCESS = "laser"

    /** [mrl] with its trailing descriptor replaced by [fd], or null if it
     * does not end in one. Its "#title", if any, is kept. A data disc's MRL
     * has its descriptor after "://", before the path. */
    fun withFd(mrl: String, fd: Int): String? {
        dataPathOf(mrl)?.let { path ->
            return if (mrl.startsWith("$ACCESS-dir://")) dataFolder(fd, path) else dataFile(fd, path)
        }
        val (base, anchor) = split(mrl)
        val prefix = base.dropLastWhile { it.isDigit() }
        if (prefix.length == base.length) return null
        return "$prefix$fd$anchor"
    }

    /** [mrl] starting at [title], or at the demuxer's own start if null:
     * the "#title" VLC reads at the end of any MRL, numbered as the demuxer
     * numbers its titles - from 1 with dvdread. Replaces the one [mrl] may
     * already end with. */
    fun withTitle(mrl: String, title: Int?): String {
        val base = split(mrl).first
        return if (title != null) "$base#$title" else base
    }

    /** The title [mrl] starts at (see [withTitle]), or null. */
    fun titleOf(mrl: String): Int? = split(mrl).second.removePrefix("#").toIntOrNull()

    /** [mrl] before its "#", and from it - empty if there is none. */
    private fun split(mrl: String): Pair<String, String> {
        val i = mrl.indexOf('#')
        return if (i < 0) mrl to "" else mrl.substring(0, i) to mrl.substring(i)
    }

    /** The classification MRL laser.c's OpenDir() answers to. */
    fun classification(fd: Int): String = "$ACCESS-dir://$fd"

    /** A data disc's folder [path] (see [DataEntry.path]), as laser.c's
     * OpenDir() lists it: "laser-dir://<fd>/" for the root. */
    fun dataFolder(fd: Int, path: String): String =
        "$ACCESS-dir://$fd" + path.ifEmpty { "/" }

    /** A data disc's file [path], as laser.c plays it. */
    fun dataFile(fd: Int, path: String): String = "$ACCESS://$fd$path"

    /**
     * The path of a data disc's folder or file MRL - "laser-dir://12/" or
     * "laser://12/Vid%C3%A9os/a.mp4" - from the "/" after the descriptor,
     * still encoded: "/", "/Vid%C3%A9os/a.mp4". Null for any other MRL, a
     * classification's "laser-dir://12" included.
     */
    fun dataPathOf(mrl: String): String? {
        val rest = when {
            mrl.startsWith("$ACCESS-dir://") -> mrl.removePrefix("$ACCESS-dir://")
            mrl.startsWith("$ACCESS://") -> mrl.removePrefix("$ACCESS://")
            else -> return null
        }
        val slash = rest.indexOf('/')
        if (slash <= 0 || !rest.substring(0, slash).all { it.isDigit() }) return null
        return rest.substring(slash)
    }

    fun rowOf(mrl: String): DiscRow? {
        /* A data disc: its root folder. */
        if (mrl.startsWith("$ACCESS-dir://") && dataPathOf(mrl) == "/")
            return DiscRow(mrl, DiscKind.DATA, PlayMode.DIRECT)
        val (kind, mode) = when {
            mrl.startsWith("cdda://$ACCESS/") -> DiscKind.CD_AUDIO to PlayMode.DIRECT
            mrl.startsWith("$ACCESS/dvd://") -> DiscKind.DVD_VIDEO to PlayMode.MENUS
            mrl.startsWith("$ACCESS/dvdsimple://") -> DiscKind.DVD_VIDEO to PlayMode.NO_MENUS
            mrl.startsWith("$ACCESS/dvda://") -> DiscKind.DVD_AUDIO to PlayMode.DIRECT
            mrl.startsWith("$ACCESS/bluray://") -> DiscKind.BLURAY to PlayMode.MENUS
            mrl.startsWith("vcd://$ACCESS/") -> DiscKind.VIDEO_CD to PlayMode.DIRECT
            mrl.startsWith("svcd://$ACCESS/") -> DiscKind.VIDEO_CD to PlayMode.DIRECT
            else -> return null
        }
        if (split(mrl).first.lastOrNull()?.isDigit() != true) return null
        return DiscRow(mrl, kind, mode)
    }
}

/**
 * Parses the extra metadata laser.c sets on video rows:
 *   laser-audio-tracks  id,lang,codec,channels,ext   one track per line
 *   laser-spu-tracks    id,lang,ext
 * A malformed line is skipped rather than rejecting the list, and so is a
 * track that says nothing about itself - a subtitle track without a
 * language, an audio track without a language or a codec: discs declare
 * such entries without any stream behind them, and VLC does not offer them.
 */
object TrackLists {
    const val AUDIO_META = "laser-audio-tracks"
    const val SPU_META = "laser-spu-tracks"
    /* title,length,chapters,audio,spu, one version per line, the shortest
     * first; audio and spu are hexadecimal masks of the track ids, bit 0 for
     * the id [parseVersions] is given as its base */
    const val VERSIONS_META = "laser-versions"
    /* title,length, one episode per line, by number */
    const val EPISODES_META = "laser-episodes"
    /* Versions closer in length than this, in percent of the longest, and
     * carrying different audio tracks are one version for the user: one
     * cut, localised. With the same tracks, two cuts: Terminator 2's Special
     * Edition and Extended Special Edition are 2:42 apart, 1.7%. */
    private const val VERSION_SAME_PERCENT = 3
    /* Titles closer in length than this and carrying the same tracks are
     * one: copies of a playlist differing in what the disc's menus do with
     * them, or in nothing the player sees. */
    private const val VERSION_COPY_MS = 1000L

    /* A Blu-ray's masks: bit 0 for these PIDs, the first of the primary
     * audio streams and of the presentation graphics. A DVD's are of its
     * streams' logical numbers, from 0. */
    const val BLURAY_AUDIO_BASE = 0x1100
    const val BLURAY_SPU_BASE = 0x1200

    /** The versions to choose from: two or more of different lengths, else
     * none. Titles of about one length - within VERSION_SAME_PERCENT of each
     * other - and different audio tracks are one cut localised for several
     * languages: one version, the lowest-numbered title, holding them as its
     * variants. Of about one length and the same tracks, they are different
     * cuts, unless as long as each other: copies, the lowest-numbered kept.
     * Where the disc does not say what a title carries, length alone tells.
     * Their masks' bit 0 is track id [audioBase], [spuBase]. */
    fun parseVersions(value: String?, audioBase: Int = 0, spuBase: Int = 0): List<VersionInfo> {
        val cuts = parseCuts(value, audioBase, spuBase)
        return if (cuts.size >= 2) cuts else emptyList()
    }

    /** With one cut only, its localised titles: two or more, else none. */
    fun parseVariants(value: String?, audioBase: Int = 0, spuBase: Int = 0): List<VersionInfo> =
        parseCuts(value, audioBase, spuBase).singleOrNull()?.variants.orEmpty()

    private fun parseCuts(value: String?, audioBase: Int, spuBase: Int): List<VersionInfo> {
        val titles = value.orEmpty().lineSequence().mapNotNull { line ->
            val f = line.split(',')
            if (f.size < 3) return@mapNotNull null
            /* From 1 on a DVD, from 0 on a Blu-ray. */
            val title = f[0].toIntOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
            val length = f[1].toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            VersionInfo(title, length, f[2].toIntOrNull() ?: 0,
                        audioIds = maskIds(f.getOrNull(3), audioBase),
                        subtitleIds = maskIds(f.getOrNull(4), spuBase))
        }.sortedBy { it.lengthMs }.toList()
        if (titles.size < 2) return emptyList()
        /* By length, the shortest first: a title within the percentage of
         * its group's shortest is one of its variants, if its audio tracks
         * are none of theirs. */
        val groups = ArrayList<MutableList<VersionInfo>>()
        for (t in titles) {
            val group = groups.lastOrNull()
            if (group != null &&
                (t.lengthMs - group.first().lengthMs) * 100 <= t.lengthMs * VERSION_SAME_PERCENT) {
                val known = t.audioIds != null && group.all { it.audioIds != null }
                when {
                    !known -> group += t
                    group.any { it.isCopyOf(t) } -> {}
                    group.none { it.audioIds == t.audioIds } -> group += t
                    else -> groups += mutableListOf(t)
                }
            } else
                groups += mutableListOf(t)
        }
        return groups.map { group ->
            val first = group.minBy { it.title }
            if (group.size < 2) first
            else first.copy(lengthMs = group.maxOf { it.lengthMs }, variants = group.sortedBy { it.title })
        }
    }

    /* Whether [other] is a copy of this title: as long, the same tracks.
     * Titles come by length, so this one is never the longer. */
    private fun VersionInfo.isCopyOf(other: VersionInfo): Boolean =
        other.lengthMs - lengthMs <= VERSION_COPY_MS &&
        audioIds == other.audioIds && subtitleIds == other.subtitleIds

    /** The episodes laser.c found: two or more, else none. A malformed line
     * is skipped. */
    fun parseEpisodes(value: String?): List<EpisodeInfo> {
        val episodes = value.orEmpty().lineSequence().mapNotNull { line ->
            val f = line.split(',')
            if (f.size < 2) return@mapNotNull null
            val title = f[0].toIntOrNull()?.takeIf { it >= 0 } ?: return@mapNotNull null
            val length = f[1].toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
            EpisodeInfo(title, length)
        }.toList()
        return if (episodes.size >= 2) episodes else emptyList()
    }

    /* A hexadecimal mask of track ids, bit 0 for id [base]; null when
     * absent or none: the disc does not say. */
    private fun maskIds(value: String?, base: Int): Set<Int>? {
        val mask = value?.trim()?.takeIf { it.isNotEmpty() }?.toLongOrNull(16) ?: return null
        if (mask == 0L) return null
        return (0 until 32).filter { mask and (1L shl it) != 0L }.mapTo(HashSet()) { base + it }
    }

    fun parseAudio(value: String?): List<AudioTrackInfo> =
        value.orEmpty().lineSequence().mapNotNull { line ->
            val f = line.split(',')
            if (f.size < 5) return@mapNotNull null
            val id = f[0].toIntOrNull() ?: return@mapNotNull null
            if (f[1].isEmpty() && f[2].isEmpty()) return@mapNotNull null
            AudioTrackInfo(id, f[1], f[2], f[3], f[4].toIntOrNull() ?: 0)
        }.toList()

    fun parseSubtitles(value: String?): List<SubtitleTrackInfo> =
        value.orEmpty().lineSequence().mapNotNull { line ->
            val f = line.split(',')
            if (f.size < 3) return@mapNotNull null
            val id = f[0].toIntOrNull() ?: return@mapNotNull null
            if (f[1].isEmpty()) return@mapNotNull null
            SubtitleTrackInfo(id, f[1], f[2].toIntOrNull() ?: 0)
        }.toList()
}
