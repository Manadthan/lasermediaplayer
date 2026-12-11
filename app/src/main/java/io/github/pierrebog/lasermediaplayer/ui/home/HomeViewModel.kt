package io.github.pierrebog.lasermediaplayer.ui.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import io.github.pierrebog.lasermediaplayer.BuildConfig
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.disc.CompanionFile
import io.github.pierrebog.lasermediaplayer.disc.Companions
import io.github.pierrebog.lasermediaplayer.disc.DataEntry
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.disc.DiscRow
import io.github.pierrebog.lasermediaplayer.disc.EpisodeInfo
import io.github.pierrebog.lasermediaplayer.disc.MediaType
import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.disc.VersionInfo
import io.github.pierrebog.lasermediaplayer.disc.pickVariant
import io.github.pierrebog.lasermediaplayer.disc.withTracksOf
import io.github.pierrebog.lasermediaplayer.drive.Drive
import io.github.pierrebog.lasermediaplayer.drive.DriveStatus
import io.github.pierrebog.lasermediaplayer.resume.ResumePoint
import io.github.pierrebog.lasermediaplayer.resume.TrackChoice
import io.github.pierrebog.lasermediaplayer.settings.LookupSettings
import io.github.pierrebog.lasermediaplayer.settings.PlaybackDefaults
import io.github.pierrebog.lasermediaplayer.settings.defaultTracks
import io.github.pierrebog.lasermediaplayer.update.AppUpdate
import io.github.pierrebog.lasermediaplayer.update.UpdateCheck
import io.github.pierrebog.lasermediaplayer.vlc.BdjRuntime
import io.github.pierrebog.lasermediaplayer.vlc.PlaybackCaches
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlin.time.Duration.Companion.days

/** What the player is asked to do. */
data class PlaybackRequest(
    val disc: DiscInfo,
    val row: DiscRow,
    /** Media options, e.g. ":no-bluray-menu". */
    val options: List<String>,
    /** Where to start, or null for the start (or the menus). */
    val resume: ResumePoint?,
    val tracks: TrackChoice,
    /** The title to start, as the MRL gives it (see LaserMrl.withTitle) -
     * from 1, as dvdread numbers its titles: the version chosen, the episode
     * chosen, or the main title, played without the menus. A Blu-ray's
     * episode, from 0 (see EpisodeInfo.title). Null for the demuxer's own
     * start. */
    val startTitle: Int? = null,
    /** A disc image (ISO) played instead of a drive's disc: see DiscImage
     * (docs/dbz/SOCLE-PATCHES.md). */
    val image: android.net.Uri? = null,
    /** A data disc's files to play, one after the other, from [startIndex]:
     * one file, or a folder's audio files. Empty for any other disc. */
    val files: List<DataEntry> = emptyList(),
    val startIndex: Int = 0,
    /** A data disc's video file's subtitle and audio files, from its
     * folder: offered with its own tracks. */
    val companions: List<CompanionFile> = emptyList(),
) {
    /** Data files that are all audio: played on the audio screen. */
    val audioFiles: Boolean
        get() = files.isNotEmpty() && files.all { it.media == MediaType.AUDIO }
}

/**
 * The folder of a data disc shown on its screen.
 *
 * @param path see [DataEntry.path]; "/" for the root
 * @param entries its entries, folders first; null until they are read, or
 *                if they could not be
 */
data class DataFolder(
    val path: String,
    val entries: List<DataEntry>?,
    val loading: Boolean,
    val failed: Boolean,
)

/** One play button of the disc screen. */
enum class PlayAction { RESUME, PLAY, MENUS, NO_MENUS, AUDIO_PART, VIDEO_PART }

data class HomeState(
    val drives: List<Drive> = emptyList(),
    val selected: Drive? = null,
    val probing: Boolean = false,
    /** For the selected drive's disc, if any. */
    val resume: ResumePoint? = null,
    val tracks: TrackChoice = TrackChoice(null, null),
    /** The version of the film to play, when the disc has several. */
    val version: VersionInfo? = null,
    /** The episode to play without the menus, when the disc is a series'. */
    val episode: EpisodeInfo? = null,
    /** Which lookups are on: without one, no cover or poster is shown. */
    val lookups: LookupSettings = LookupSettings(),
    /** libbluray's BD-J jars are copied: Blu-ray menus can be offered. */
    val blurayMenus: Boolean = false,
    /** A DVD the drive's region forbids, whose keys are not in the cache:
     * its first playback cracks them, and starts slower. */
    val regionKeysCold: Boolean = false,
    /** A Blu-ray's menus written in Java, whose classes are not in the
     * cache converted: their first playback converts them, and starts
     * slower. */
    val menusCold: Boolean = false,
    /** A newer version of the app, when the options let it be looked for. */
    val update: AppUpdate? = null,
    /** The folder shown, for a data disc. */
    val folder: DataFolder? = null,
    /** A data disc's files LMP cannot play are hidden, rather than shown
     * greyed. */
    val hideUnreadable: Boolean = false,
)

/* What is known of a data disc's folders: those read, by path, and the one
 * shown. */
private data class Browse(
    val discKey: String? = null,
    val path: String = "/",
    val listings: Map<String, List<DataEntry>> = emptyMap(),
    val loading: Boolean = false,
    val failed: Boolean = false,
)

/* What the home screen shows besides the drives. */
private data class HomeExtras(
    val defaults: PlaybackDefaults,
    val lookups: LookupSettings,
    val blurayMenus: Boolean,
    val update: AppUpdate?,
)

class HomeViewModel(private val app: LaserApp) : ViewModel() {

    private val caches = PlaybackCaches(app, app.resume)

    private val selectedName = MutableStateFlow<String?>(null)
    /* Bumped when something stored about the disc changes. */
    private val stored = MutableStateFlow(0)
    /* A newer version of the app, if one was found. */
    private val update = MutableStateFlow<AppUpdate?>(null)
    /* The data disc's folders. */
    private val browse = MutableStateFlow(Browse())
    private val hideUnreadable = MutableStateFlow(false)
    private var listing: Job? = null

    init {
        /* Looked for while the option is on: at once, then once a day - a TV
         * box may keep the app open for weeks. Never in a build F-Droid
         * updates. */
        if (BuildConfig.UPDATE_CHECK) viewModelScope.launch {
            app.settings.checkUpdates.collectLatest { on ->
                update.value = null
                while (on) {
                    UpdateCheck.newer()?.let { update.value = it }
                    delay(1.days)
                }
            }
        }
        /* A data disc's folders are forgotten once it is no longer in a
         * drive: another disc may bear the same label, its key. */
        viewModelScope.launch {
            app.drives.drives.collect { drives ->
                val key = browse.value.discKey ?: return@collect
                if (drives.none { drive ->
                        (drive.status as? DriveStatus.Ready)?.disc
                            ?.let { it.kind == DiscKind.DATA && it.key == key } == true }) {
                    listing?.cancel()
                    browse.value = Browse()
                }
            }
        }
    }

    val state: StateFlow<HomeState> = combine(
        app.drives.drives, app.drives.probing, selectedName,
        combine(stored, browse, hideUnreadable) { _, folders, hide -> folders to hide },
        /* A playback's caches recorded: the warnings may go. */
        combine(app.settings.playback, app.settings.lookups, BdjRuntime.ready,
                PlaybackCaches.changes, update) { defaults, lookups, ready, _, newer ->
            HomeExtras(defaults, lookups, ready, newer)
        },
    ) { drives, probing, name, (folders, hide), (defaults, lookups, blurayMenus, newer) ->
        /* The chosen drive while it is there, else the first with a disc. */
        val selected = drives.firstOrNull { it.deviceName == name }
            ?: drives.firstOrNull { it.status is DriveStatus.Ready }
            ?: drives.firstOrNull()
        val disc = (selected?.status as? DriveStatus.Ready)?.disc
        val episode = disc?.let { episodeFor(it) }
        /* A series' episodes are not a film's versions. */
        val version = disc?.takeIf { episode == null }?.let { versionFor(it) }
        HomeState(
            drives = drives,
            selected = selected,
            probing = probing,
            /* With versions, the chosen one's: another's means nothing. A
             * point the disc cannot resume - one from its audio part - is
             * none; so is one in another episode than the one chosen. */
            resume = disc?.let { d ->
                app.resume.resumePoint(d, version?.title)
                    ?.takeIf { resumeRow(d, it) != null && inEpisode(it, episode) }
            },
            /* Those the version carries: another's commentary, or a
             * language the version has no variant in, would play nothing. */
            tracks = disc?.let { tracksFor(it.withTracksOf(version), defaults) }
                ?: TrackChoice(null, null),
            version = version,
            episode = episode,
            lookups = lookups,
            blurayMenus = blurayMenus,
            /* Folder listings, a few milliseconds (PlaybackCaches). */
            regionKeysCold = disc?.takeIf { it.region != null }
                ?.let { caches.cold(it, PlaybackCaches.Cache.DVDCSS) } ?: false,
            menusCold = disc?.takeIf { it.kind == DiscKind.BLURAY && it.bdj && blurayMenus }
                ?.let { caches.cold(it, PlaybackCaches.Cache.DEX) } ?: false,
            update = newer,
            folder = disc?.takeIf { it.kind == DiscKind.DATA && it.key == folders.discKey }?.let {
                DataFolder(folders.path, folders.listings[folders.path], folders.loading, folders.failed)
            },
            hideUnreadable = hide,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, HomeState())

    /**
     * What is remembered for [disc]; for a new disc, the default tracks of
     * the options - shown on the disc screen, and played unless changed
     * there. A disc without a remembered audio track plays its first one, as
     * the disc orders them, not as libVLC would pick by language.
     */
    private fun tracksFor(disc: DiscInfo, defaults: PlaybackDefaults): TrackChoice {
        if (!app.resume.hasTrackChoice(disc) &&
            disc.kind.isFilm)
            return defaultTracks(disc, defaults)
        val choice = app.resume.trackChoice(disc)
        /* Tracks of another version than the one now chosen: its first
         * audio track, and no subtitles. */
        val audio = if (choice.audioId != null && disc.audioTracks.any { it.id == choice.audioId }) choice
                    else choice.copy(audioId = disc.audioTracks.firstOrNull()?.id)
        return if (audio.subtitleId == null || disc.subtitleTracks.any { it.id == audio.subtitleId }) audio
               else audio.copy(subtitleId = null, subtitlesOff = true)
    }

    /** The version chosen for [disc], else the longest - the one whose
     * length and tracks the main title gives. */
    private fun versionFor(disc: DiscInfo): VersionInfo? {
        if (disc.versions.isEmpty()) return null
        val chosen = app.resume.version(disc)
        return disc.versions.firstOrNull { it.title == chosen }
            ?: disc.versions.maxByOrNull { it.lengthMs }
    }

    /** The episode chosen, or last played, on [disc], else its first; null
     * if the disc is not a series'. */
    private fun episodeFor(disc: DiscInfo): EpisodeInfo? {
        val episodes = disc.seriesEpisodes
        if (episodes.isEmpty()) return null
        val chosen = app.resume.episode(disc)
        return episodes.firstOrNull { it.title == chosen } ?: episodes.first()
    }

    /**
     * Whether [point] is in [episode], when there is one: a point saved
     * without the menus is in the title it gives - libVLC's, from 0 as
     * dvdread numbers them from 1 - and one saved with them, or whose title
     * is unknown, in none in particular.
     */
    private fun inEpisode(point: ResumePoint, episode: EpisodeInfo?): Boolean {
        if (episode == null || point.title < 0) return true
        return when {
            ":no-bluray-menu" in point.options -> point.title == episode.title
            point.mode == PlayMode.NO_MENUS -> point.title == episode.title - 1
            else -> true
        }
    }

    fun select(drive: Drive) {
        selectedName.value = drive.deviceName
    }

    fun refresh(explicit: Boolean = false) = app.drives.refresh(explicit)

    /** Back from the player, which saved where it stopped. */
    fun onPlaybackEnded() {
        stored.value++
    }

    fun chooseTracks(disc: DiscInfo, choice: TrackChoice) {
        app.resume.saveTrackChoice(disc, choice)
        stored.value++
    }

    fun chooseVersion(disc: DiscInfo, version: VersionInfo) {
        app.resume.saveVersion(disc, version.title)
        stored.value++
    }

    fun chooseEpisode(disc: DiscInfo, episode: EpisodeInfo) {
        app.resume.saveEpisode(disc, episode.title)
        stored.value++
    }

    /* ---- data discs --------------------------------------------------------- */

    /** The data disc [disc] is shown: its root, unless one of its folders
     * is already - back from the player. */
    fun openDataDisc(disc: DiscInfo) {
        if (browse.value.discKey != disc.key) openFolder(disc, "/")
    }

    /**
     * Shows [disc]'s folder [path], read from the drive the first time,
     * from memory after. A folder that could not be read is read again.
     */
    fun openFolder(disc: DiscInfo, path: String) {
        val current = browse.value
        val listings = if (current.discKey == disc.key) current.listings else emptyMap()
        val known = listings[path]
        listing?.cancel()
        browse.value = Browse(disc.key, path, listings, loading = known == null)
        if (known != null) return
        listing = viewModelScope.launch {
            val entries = app.drives.listFolder(disc, path)
            val now = browse.value
            if (now.discKey != disc.key || now.path != path) return@launch
            browse.value = if (entries == null) now.copy(loading = false, failed = true)
                           else now.copy(loading = false, listings = now.listings + (path to entries))
        }
    }

    fun setHideUnreadable(hide: Boolean) {
        hideUnreadable.value = hide
    }

    /** Plays [file], one of [disc]'s, with the subtitle and audio files of
     * its folder that go with it; no resume point for a data disc, nor
     * anything else remembered. */
    fun playFile(disc: DiscInfo, file: DataEntry): PlaybackRequest? {
        val folder = file.path.substringBeforeLast('/').ifEmpty { "/" }
        val entries = browse.value.takeIf { it.discKey == disc.key }?.listings?.get(folder).orEmpty()
        return dataRequest(disc, listOf(file))?.copy(companions = Companions.of(file, entries))
    }

    /**
     * Plays the audio files of the folder shown, one after the other, on
     * the audio screen; its videos and disc images play one at a time. Null
     * if it has none.
     */
    fun playFolder(disc: DiscInfo, folder: DataFolder): PlaybackRequest? =
        dataRequest(disc, folder.entries.orEmpty().filter { it.media == MediaType.AUDIO })

    /* From the first file: the folder's audio files play as an album. */
    private fun dataRequest(disc: DiscInfo, files: List<DataEntry>): PlaybackRequest? {
        if (files.isEmpty()) return null
        val row = disc.rows.firstOrNull { it.kind == DiscKind.DATA } ?: return null
        return PlaybackRequest(disc, row, emptyList(), null, TrackChoice(null, null),
                               files = files)
    }

    /**
     * The play buttons the disc offers, primary first. With menus: playback
     * without them first - resuming, then from the start - and with them
     * last; the disc screen groups the first ones with the tracks they use.
     * A DVD with both parts likewise: its video part - resuming, then from
     * the start - then its audio part, apart. A CD, and a DVD-Audio alone,
     * play from the start only.
     */
    fun actionsFor(disc: DiscInfo, state: HomeState): List<PlayAction> {
        val resume = state.resume
        val kinds = disc.rows.map { it.kind }.toSet()
        val modes = disc.rows.map { it.mode }.toSet()
        val actions = ArrayList<PlayAction>()
        if (resume != null && resumeRow(disc, resume) != null) actions += PlayAction.RESUME
        when {
            /* Menus need libbluray's BD-J jars; without them, the film only. */
            disc.kind == DiscKind.BLURAY && state.blurayMenus -> {
                actions += PlayAction.NO_MENUS
                actions += PlayAction.MENUS
            }
            disc.kind == DiscKind.BLURAY -> actions += PlayAction.PLAY
            DiscKind.DVD_AUDIO in kinds && DiscKind.DVD_VIDEO in kinds -> {
                actions += PlayAction.VIDEO_PART
                actions += PlayAction.AUDIO_PART
            }
            PlayMode.MENUS in modes -> {
                actions += PlayAction.NO_MENUS
                actions += PlayAction.MENUS
            }
            else -> actions += PlayAction.PLAY
        }
        return actions
    }

    fun request(disc: DiscInfo, action: PlayAction, state: HomeState): PlaybackRequest? {
        val rows = disc.rows
        val (row, options, resume) = when (action) {
            PlayAction.RESUME -> Triple(state.resume?.let { resumeRow(disc, it) },
                                        state.resume?.options.orEmpty(), state.resume)
            PlayAction.PLAY -> if (disc.kind == DiscKind.BLURAY) noMenus(disc)
                               else Triple(rows.first(), emptyList(), null)
            PlayAction.MENUS -> Triple(rows.firstOrNull { it.mode == PlayMode.MENUS }, emptyList(), null)
            PlayAction.NO_MENUS -> noMenus(disc)
            PlayAction.AUDIO_PART -> Triple(rows.firstOrNull { it.kind == DiscKind.DVD_AUDIO }, emptyList(), null)
            PlayAction.VIDEO_PART -> Triple(rows.firstOrNull { it.kind == DiscKind.DVD_VIDEO }, emptyList(), null)
        }
        row ?: return null
        /* Without the menus, the version chosen, else the main title:
         * dvdread starts at the disc's first title - a warning, a trailer,
         * or a decoy. Of a cut localised for several languages, the title in
         * the audio track's language. A resumed point has its own title. A
         * Blu-ray without its menus starts at its main title on its own:
         * the version chosen only, if any. */
        val variant = pickVariant(state.version?.variants ?: disc.variants,
                                  state.tracks.audioId, state.tracks.subtitleId)
        val dvdNoMenus = row.kind == DiscKind.DVD_VIDEO && row.mode == PlayMode.NO_MENUS
        val bdNoMenus = row.kind == DiscKind.BLURAY && ":no-bluray-menu" in options
        /* A series' episode chosen, played alone: remembered as played. */
        val episode = state.episode?.takeIf { resume == null && (dvdNoMenus || bdNoMenus) }
        episode?.let { app.resume.saveEpisode(disc, it.title) }
        val startTitle = episode?.title
            ?: ((variant ?: state.version)?.title ?: disc.mainTitle)?.takeIf { resume == null && dvdNoMenus }
            ?: (variant ?: state.version)?.title?.takeIf { resume == null && bdNoMenus }
        return PlaybackRequest(disc, row, options, resume, state.tracks, startTitle)
    }

    /* A point is resumed the way it was saved: title numbers depend on it.
     * Audio - a CD, a DVD's audio part - is never resumed. */
    private fun resumeRow(disc: DiscInfo, point: ResumePoint): DiscRow? =
        disc.rows.firstOrNull {
            it.mode == point.mode && !it.kind.isAudio
        }

    private fun noMenus(disc: DiscInfo): Triple<DiscRow?, List<String>, ResumePoint?> =
        if (disc.kind == DiscKind.BLURAY)
            Triple(disc.rows.first(), listOf(":no-bluray-menu"), null)
        else
            Triple(disc.rows.firstOrNull { it.mode == PlayMode.NO_MENUS }, emptyList(), null)

    class Factory(private val app: LaserApp) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T = HomeViewModel(app) as T
    }
}
