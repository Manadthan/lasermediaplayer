package io.github.pierrebog.lasermediaplayer.ui.player

import android.os.Handler
import android.os.Looper
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.core.net.toUri
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.disc.DiscImage
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.disc.LaserMrl
import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.drive.DriveConnections
import io.github.pierrebog.lasermediaplayer.drive.UsbDrives
import io.github.pierrebog.lasermediaplayer.ext.PlaybackSession
import io.github.pierrebog.lasermediaplayer.ext.PlayerAccess
import io.github.pierrebog.lasermediaplayer.ext.VideoOutput
import io.github.pierrebog.lasermediaplayer.ext.VideoOutputHost
import io.github.pierrebog.lasermediaplayer.ext.playbackExtensions
import io.github.pierrebog.lasermediaplayer.resume.AudioChannel
import io.github.pierrebog.lasermediaplayer.resume.ResumePoint
import io.github.pierrebog.lasermediaplayer.resume.TrackChoice
import io.github.pierrebog.lasermediaplayer.settings.interfaceLocale
import io.github.pierrebog.lasermediaplayer.settings.sameLanguage
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import io.github.pierrebog.lasermediaplayer.vlc.PlaybackCaches
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.util.VLCVideoLayout
import kotlin.math.roundToInt

/** A chapter of the title playing. [name] is null on a DVD, which has none. */
data class ChapterMark(val startMs: Long, val durationMs: Long, val name: String?)

/** A track of the audio screen. [title] is null until the disc's names are
 * looked up; [durationMs] is 0 when unknown. */
data class PlaylistItem(val title: String?, val durationMs: Long)

/** What a playback is waiting for before its first picture, as far as can be
 * told. */
enum class Wait {
    /** Nothing known to be slow. */
    LOADING,
    /** A Blu-ray's menus written in Java, whose classes are converted for the
     * first time. */
    MENUS,
    /** A DVD the drive's region forbids, whose keys are cracked for the first
     * time. */
    KEYS,
    /** The drive is finding sectors it cannot read - as some copy
     * protections put on a disc on purpose - each costing it retries. */
    UNREADABLE,
}

data class PlayerUi(
    val playing: Boolean = false,
    val timeMs: Long = 0,
    val lengthMs: Long = 0,
    /** A DVD or Blu-ray menu is showing: the arrows go to the disc, and
     * there is no time to show nor seek in. */
    val inMenu: Boolean = false,
    val ended: Boolean = false,
    val error: Boolean = false,
    /** The error is a protected Blu-ray failing to open: its keys are most
     * likely missing from the key file. */
    val aacsError: Boolean = false,
    /** The current title's chapters, and the one playing (-1: none). */
    val chapters: List<ChapterMark> = emptyList(),
    val chapter: Int = -1,
    /** The audio screen's tracks, and the one playing (-1: not yet known). */
    val playlist: List<PlaylistItem> = emptyList(),
    val current: Int = -1,
    /** The playlist is the title's chapters (DVD-Audio), not media (CD). */
    val byChapter: Boolean = false,
    /** The tracks chosen, on the disc screen or during playback. */
    val tracks: TrackChoice = TrackChoice(null, null),
    /** The tracks playing, as the disc lists them: what the controls show.
     * The choice until libVLC says otherwise - its default, or a track the
     * choice could not find. */
    val selected: TrackChoice = TrackChoice(null, null),
    /** The picture's shape, width over height, its pixels' aspect included;
     * 0 until the video is known. */
    val videoAspect: Float = 0f,
    /** The picture fills the screen, cropped, rather than fitting in it:
     * chosen for the disc, and remembered. */
    val fill: Boolean = false,
    /** Playback has taken a while and shows no picture yet: what it waits
     * for. Null otherwise, and from the first picture on. */
    val waiting: Wait? = null,
) {
    /** Position in the playlist's current track: a CD track is a media of
     * its own, a DVD-Audio track a chapter of the title. */
    val itemTimeMs: Long
        get() = chapters.getOrNull(current)?.takeIf { byChapter }
            ?.let { (timeMs - it.startMs).coerceAtLeast(0) } ?: timeMs
    val itemLengthMs: Long
        get() = playlist.getOrNull(current)?.durationMs?.takeIf { it > 0 } ?: lengthMs
}

/**
 * One playback, from taking the drive to letting it go.
 *
 * Every libVLC call is in this class, checked against libvlcjni's VLC 4
 * MediaPlayer.java. libvlcjni delivers its events on the main thread, where
 * this object is used.
 *
 * The drive is let go only once libVLC reports Stopped: the native modules
 * release the liblaser token in their Close(), which has run by then. Its
 * tray is locked meanwhile; its eject button stops playback, then opens it
 * ([closeAndEject]).
 */
class PlayerController(private val app: LaserApp, private val request: PlaybackRequest) {

    /** The arrow pad over a disc menu, from the options. */
    val menuArrows: Boolean get() = app.settings.playback.value.menuArrows

    /** The time of day with the controls, from the options. */
    val clock: Boolean get() = app.settings.playback.value.clock

    private val player = MediaPlayer(app.engine.libVlc)
    private val main = Handler(Looper.getMainLooper())
    private val deviceName = request.disc.deviceName
    /* What is being played: a universal disc's video part is a DVD-Video. */
    private val kind = request.row.kind

    /** DVD-Audio played through its audio zone: one track per chapter. */
    private val playlistByChapter = kind == DiscKind.DVD_AUDIO

    /* A CD's or a DVD-Audio's track list is known from classification:
     * shown before the disc has listed its tracks. */
    private val _state = MutableStateFlow(PlayerUi(byChapter = playlistByChapter,
                                                   tracks = request.tracks,
                                                   selected = request.tracks,
                                                   playlist = namedPlaylist(
                                                       if (playlistByChapter) request.disc.dvdaTracks
                                                       else request.disc.cdTracks),
                                                   fill = app.resume.fillScreen(request.disc)))
    val state: StateFlow<PlayerUi> = _state.asStateFlow()

    /** A VCD: its chapters are its tracks. */
    val isVcd = kind == DiscKind.VIDEO_CD

    /** The disc's menu can be called up: a DVD or a Blu-ray played with its
     * menus. */
    val hasDiscMenu = kind.isFilm &&
        request.row.mode == PlayMode.MENUS && ":no-bluray-menu" !in request.options

    private var started = false
    private var mediaSet = false
    private var closing = false
    /* The eject button was pressed: the tray opens once libVLC has stopped. */
    private var ejectWhenStopped = false
    private var finished = false
    /* startPlayback() was called: endPlayback() is owed, and only then - the
     * drive counts its playbacks. */
    private var driveTaken = false
    private var resumeApplied = false
    /* A DVD's resume time, waiting for its title to play - see applyResume(). */
    private var pendingResumeMs: Long? = null
    private var pendingResumeTitle = -1
    private var layout: VLCVideoLayout? = null
    /* The picture is cropped to the layout: the choice, where it applies. */
    private var cropped = false
    /* The title each chosen track was last selected in: a DVD title (or
     * the film after the menus) brings new ES, so the choice is applied
     * again in each title. */
    private var audioTitle: Int? = null
    private var subtitleTitle: Int? = null
    /* A DVD or a Blu-ray played with its menus: the menus decide the
     * tracks, and the choice is not applied - but in [choiceTitle]. */
    private val menusPlay = hasDiscMenu
    /* With the menus, the one title the choice applies to: the title a DVD
     * resumes, which skips the menus, or the one a track was picked in
     * during playback. Until a menu comes up after it has been reached: the
     * first-play menu shown before a resumed title changes nothing. */
    private var choiceTitle: Int? = null
    private var choiceReached = false

    /* An audio CD opens as a directory: the cdda access lists one subitem
     * per track and ends at once. The tracks are then played one by one. */
    private var subItems: List<IMedia>? = null
    /* A track is being changed: the old one's end is not the end of a track. */
    private var switching = false
    /* Playback started once: a later error is not the disc failing to open. */
    private var playedOnce = false

    /* A DVD without its menus: dvdread plays the title asked for - the
     * version chosen, an episode, the main title, the title resumed - then
     * goes on to the next ones: extras, trailers, a protection's decoys.
     * Playback stops when it leaves that title, once reached. A Blu-ray's
     * episode, without the menus: see selectEpisode(). Numbered as libVLC
     * numbers them, from 0; -1 when unknown, and dvdread goes on. */
    private val titleToPlay = when (kind) {
        DiscKind.DVD_VIDEO ->
            if (request.row.mode != PlayMode.NO_MENUS) -1
            else request.resume?.title?.takeIf { it >= 0 } ?: request.startTitle?.let { it - 1 } ?: -1
        DiscKind.BLURAY ->
            if (":no-bluray-menu" !in request.options ||
                request.disc.seriesEpisodes.none { it.title == request.startTitle }) -1
            else request.resume?.title?.takeIf { it >= 0 } ?: request.startTitle ?: -1
        else -> -1
    }
    private var titleReached = false
    private val MEDIACODEC_EXCLUDE = ":mediacodec-exclude="
    /* A disc image's file, open while it plays. */
    private var imageFd: android.os.ParcelFileDescriptor? = null

    /* ---- extensions (docs/dbz/SOCLE-PATCHES.md) ----------------------- */

    /* The sessions of the build's playback extensions following this
     * playback; none in Laser Media Player itself. */
    private val sessions = mutableListOf<PlaybackSession>()

    /** The extensions' buttons, beside the track buttons. */
    private val _extensionControls = mutableStateListOf<@Composable (Dp, TextUnit) -> Unit>()
    val extensionControls: List<@Composable (Dp, TextUnit) -> Unit> get() = _extensionControls

    private val playerAccess = object : PlayerAccess {
        override val title get() = player.title
        override val timeMs get() = player.time
        override val isPlaying get() = player.isPlaying
        override val chapterStartsMs get() = player.getChapters(-1)?.map { it.timeOffset }.orEmpty()
        override var volume
            get() = player.volume
            set(value) { player.volume = value }
        override fun addSubtitle(file: java.io.File, select: Boolean) =
            player.addSlave(IMedia.Slave.Type.Subtitle, android.net.Uri.fromFile(file), select)
        override fun hideSubtitles() = player.unselectTrackType(IMedia.Track.Type.Text)
        override var subtitleDelayMs
            get() = player.spuDelay / 1000
            set(value) { player.spuDelay = value * 1000 }
        /* Plus FEAT-006a2: point saved, then left as at the end (docs/dbz/SOCLE-PATCHES.md). */
        override fun exit() { saveResumePoint(); _state.update { it.copy(playing = false, ended = true) } }
    }

    /* An extension failing does not stop the playback. */
    private inline fun sessions(call: (PlaybackSession) -> Unit) {
        for (session in sessions) {
            try { call(session) } catch (e: Exception) { Log.e(LASER_TAG, "playback extension", e) }
        }
    }

    /* The sessions open with the controller, before the screen shows: it
     * then knows their video output and buttons. */
    init {
        for (extension in playbackExtensions(app)) {
            try { extension.open(request, playerAccess)?.let { sessions += it } }
            catch (e: Exception) { Log.e(LASER_TAG, "playback extension", e) }
        }
        _extensionControls += sessions.mapNotNull { it.controls }
    }

    /** The extensions' screens, shown over the player whatever its controls. */
    val extensionScreens: List<@Composable () -> Unit> = sessions.mapNotNull { it.screen }

    /** An extension's video output, used instead of the video layout; null
     * for the player's own. */
    val extensionVideo: VideoOutput? = sessions.firstNotNullOfOrNull { runCatching { it.videoOutput }.getOrNull() }

    /* The extension's output surface libVLC draws into, while it exists. */
    private var outputSurface: android.view.Surface? = null

    val videoOutputHost = object : VideoOutputHost {
        override fun surfaceReady(surface: android.view.Surface) {
            if (finished) return
            val vout = player.vlcVout
            if (vout.areViewsAttached()) vout.detachViews()
            vout.setVideoSurface(surface, null)
            vout.attachViews()
            outputSurface = surface
            start(null)
        }
        override fun surfaceGone(surface: android.view.Surface) {
            if (finished || outputSurface !== surface) return
            player.vlcVout.detachViews()
            outputSurface = null
        }
    }

    /** Gives sessions a chance to intercept exit (e.g. background copy in progress, FEAT-015). */
    fun interceptExit(onConfirmExit: () -> Unit): Boolean =
        sessions.any { s -> runCatching { s.interceptExit(onConfirmExit) }.getOrDefault(false) }

    /**
     * Opens the drive and starts playback, into [layout] for a video, or
     * without any for the audio screen.
     */
    fun start(layout: VLCVideoLayout?) {
        if (started) return
        started = true

        /* An extension-provided MRL (e.g. local server sharing the drive, FEAT-015). */
        val extensionMrl = sessions.firstNotNullOfOrNull { s -> runCatching { s.mediaMrl }.getOrNull() }
        /* A disc image: its file, no drive (DiscImage). */
        val mrl = extensionMrl ?: if (request.image != null) {
            DiscImage.streamMrl(request.image)
                ?: DiscImage.open(app, request.image)?.let { imageFd = it; DiscImage.mrl(request.row, it) }
        } else {
        val device = UsbDrives.byName(app, deviceName)
        val connection = device?.let { DriveConnections.open(app, it) }
        /* From the title asked for, else the demuxer's own start: the
         * row's "#title" is for a player that does not choose. */
        connection?.let { LaserMrl.withFd(request.row.mrl, it.fileDescriptor) }
            ?.let { LaserMrl.withTitle(it, request.startTitle) }
        }
        if (mrl == null) {
            Log.w(LASER_TAG, "cannot open $deviceName for playback")
            _state.update { it.copy(error = true) }
            return
        }
        if (request.image == null) {
            app.drives.startPlayback(deviceName)
            driveTaken = true
        }
        if (hasDiscMenu && kind == DiscKind.BLURAY) main.postDelayed(menuWatch, MENU_WATCH_MS)
        prepareWait()

        /* The extensions' options are the media's (docs/dbz/SOCLE-PATCHES.md). */
        val extensionOptions = sessions.flatMap { s -> runCatching { s.mediaOptions }.getOrDefault(emptyList()) }
        val extensionSoftwareCodecs = extensionOptions.filter { it.startsWith(MEDIACODEC_EXCLUDE) }
            .flatMap { it.removePrefix(MEDIACODEC_EXCLUDE).split(',') }.filter { it.isNotBlank() }

        val media = Media(app.engine.libVlc, mrl.toUri())
        request.options.forEach { media.addOption(it) }
        /* The disc menus, and the audio by default, in LMP's language - the
         * one chosen in its options, which may not be the system's that
         * VlcEngine gave libVLC at start: the player's language, as on a DVD
         * player, not the disc's choice of tracks, which the menus make.
         *
         * Not the audio of a Blu-ray played with its menus: libVLC's track
         * selection switches to a track of the preferred language as soon as
         * it appears, over the one bluray.c selects for the disc - the film's
         * audio picked in the menus was dropped for LMP's language. Empty
         * rather than absent, which would inherit VlcEngine's --audio-language.
         * The disc then hears of no preferred audio language - libbluray's
         * default, English - and its own menus choose. */
        interfaceLocale().language.takeIf { it.isNotEmpty() }?.let { lang ->
            media.addOption(":menu-language=$lang")
            media.addOption(if (hasDiscMenu && kind == DiscKind.BLURAY) ":audio-language="
                            else ":audio-language=$lang")
        }
        /* Hardware decoding, per video codec, from the options: MediaCodec
         * first - not forced, the software decoder after it - and the codecs
         * switched off left to the software decoder by VLC's
         * mediacodec-exclude, stream by stream. A Blu-ray's H.264 film is
         * then decoded by the device while its MPEG-2 menus are not, which
         * an old device's MPEG-2 decoder may get wrong. */
        if (kind == DiscKind.VIDEO_CD || kind.isFilm) {
            media.setHWDecoderEnabled(true, false)
            (app.settings.playback.value.softwareCodecs + extensionSoftwareCodecs).distinct().takeIf { it.isNotEmpty() }?.let {
                media.addOption(":mediacodec-exclude=" + it.joinToString(","))
            }
        }
        speedOption?.let { media.addOption(it) }
        /* The extensions' options; their software codecs joined above to the
         * options' own, one mediacodec-exclude overriding the other. */
        extensionOptions.filterNot { it.startsWith(MEDIACODEC_EXCLUDE) }.forEach { media.addOption(it) }
        /* A CD's names are the disc's already (AlbumLookup): its CD-Text,
         * which some drives take seconds to say a disc has none of, is not
         * read again. */
        if (kind == DiscKind.CD_AUDIO) media.addOption(":no-cdda-cdtext")
        player.media = media
        media.release()
        mediaSet = true

        if (layout != null) attach(layout)
        /* No media title drawn over the first seconds of the picture. */
        player.setVideoTitleDisplay(MediaPlayer.Position.Disable, 0)
        player.setEventListener(::onEvent)
        player.play()
        Log.d(LASER_TAG, "playing $mrl ${request.options}")
    }

    /**
     * Moves the picture to [layout]: the video screen's layout changes with
     * the orientation, and the new view comes before the old one goes.
     */
    fun attach(layout: VLCVideoLayout) {
        if (this.layout === layout || finished) return
        /* Out of sight: attached on return, by toForeground(). */
        if (inBackground) {
            this.layout = layout
            return
        }
        if (this.layout != null) player.detachViews()
        player.attachViews(layout, null, true, false)
        this.layout = layout
        /* The scale belongs to the views: set again on each. */
        applyScale()
    }

    /** Fills the screen with the picture, cropped, or fits it whole; saved
     * for the disc. */
    fun chooseFill(fill: Boolean) {
        app.resume.saveFillScreen(request.disc, fill)
        _state.update { it.copy(fill = fill) }
    }

    /**
     * Crops the picture to the layout, or fits it whole. The screen decides,
     * from the choice: there only when the picture's shape is not the
     * screen's, and not in portrait, whose band fits the picture.
     */
    fun setCropped(cropped: Boolean) {
        if (this.cropped == cropped) return
        this.cropped = cropped
        applyScale()
    }

    private fun applyScale() {
        if (layout == null || finished) return
        player.videoScale = if (cropped) MediaPlayer.ScaleType.SURFACE_FIT_SCREEN
                            else MediaPlayer.ScaleType.SURFACE_BEST_FIT
    }

    fun detach(layout: VLCVideoLayout) {
        if (this.layout !== layout || finished) return
        if (!inBackground) player.detachViews()
        this.layout = null
    }

    /** Out of sight, between toBackground() and toForeground(). */
    private var inBackground = false

    /** The video track playing when the app left the screen. */
    private var videoTrackBefore: String? = null

    /**
     * The app left the screen - Home: its window's surface goes, and
     * libVLC's video output would go on drawing on the dead one, the
     * picture black on return while the sound plays on. So the picture
     * stops - the video track unselected, the views detached - and the
     * sound plays on.
     */
    fun toBackground() {
        if (finished || inBackground) return
        inBackground = true
        videoTrackBefore = player.getSelectedTrack(IMedia.Track.Type.Video)?.id
        player.unselectTrackType(IMedia.Track.Type.Video)
        if (layout != null) player.detachViews()
    }

    /**
     * Back on the screen: the views attached again, and the video track
     * selected again, which starts a video output on the new surface. Any
     * track the disc selected meanwhile is unselected first, the video
     * output it started having had no surface; the track playing then, if
     * it still exists - a Blu-ray's change from one clip to the next makes
     * new ones - else the first.
     */
    fun toForeground() {
        if (finished || !inBackground) return
        inBackground = false
        layout?.let {
            player.attachViews(it, null, true, false)
            applyScale()
        }
        val tracks = player.getTracks(IMedia.Track.Type.Video)
        val track = tracks?.firstOrNull { it.id == videoTrackBefore } ?: tracks?.firstOrNull()
        player.unselectTrackType(IMedia.Track.Type.Video)
        track?.let { player.selectTrack(it.id) }
        videoTrackBefore = null
    }

    fun togglePause() {
        if (finished) return
        if (player.isPlaying) player.pause() else player.play()
    }

    /**
     * Moves playback by [deltaMs] from the time shown - TimeChanged's, from
     * what has been played. Not from getTime(), the demuxer's position: on a
     * Blu-ray, ahead of the picture by all that is buffered, which every
     * step would add to its own.
     */
    fun seekBy(deltaMs: Long) {
        if (finished) return
        val shown = _state.value.timeMs.takeIf { it > 0 } ?: player.time
        seekTo(shown + deltaMs)
    }

    fun seekTo(timeMs: Long) {
        if (finished || _state.value.inMenu) return
        val length = player.length
        val target = if (length > 0) timeMs.coerceIn(0, length - 1) else timeMs.coerceAtLeast(0)
        player.time = target
        _state.update { it.copy(timeMs = target) }
        sessions { it.onJump(target) }
    }

    /** Sends a remote key to the disc's menu. */
    fun navigate(action: NavAction) {
        if (finished) return
        player.navigate(
            when (action) {
                NavAction.UP -> MediaPlayer.Navigate.Up
                NavAction.DOWN -> MediaPlayer.Navigate.Down
                NavAction.LEFT -> MediaPlayer.Navigate.Left
                NavAction.RIGHT -> MediaPlayer.Navigate.Right
                NavAction.ACTIVATE -> MediaPlayer.Navigate.Activate
            }
        )
    }

    /**
     * A tap on a disc menu, at ([x], [y]) in the window: a mouse click for
     * libVLC, on the video view. VLC turns the view's coordinates into the
     * picture's, and the dvdnav and bluray demuxers its move and press into
     * a button's selection and activation. Sent once the tap is complete:
     * VLC activates on the press. Taps beside the picture are dropped.
     */
    fun tapMenu(x: Float, y: Float) {
        if (finished || !_state.value.inMenu) return
        /* An extension's output: its own mapping to libVLC's window. */
        extensionVideo?.let { output ->
            if (outputSurface == null) return
            val (px, py) = output.menuPoint(x, y) ?: return
            player.vlcVout.sendMouseEvent(MotionEvent.ACTION_DOWN, 0, px, py)
            player.vlcVout.sendMouseEvent(MotionEvent.ACTION_UP, 0, px, py)
            return
        }
        val view = videoView() ?: return
        val at = IntArray(2)
        view.getLocationInWindow(at)
        val vx = (x - at[0]).roundToInt()
        val vy = (y - at[1]).roundToInt()
        if (vx !in 0 until view.width || vy !in 0 until view.height) return
        val vout = player.vlcVout
        vout.sendMouseEvent(MotionEvent.ACTION_DOWN, 0, vx, vy)
        vout.sendMouseEvent(MotionEvent.ACTION_UP, 0, vx, vy)
    }

    /** The view libVLC draws the video in, VLC's window: inside the layout,
     * placed and sized by libvlcjni. */
    private fun videoView(): View? {
        val root = layout ?: return null
        fun find(v: View): View? {
            if ((v is SurfaceView || v is TextureView) && v.id != View.NO_ID) {
                val name = runCatching { v.resources.getResourceEntryName(v.id) }.getOrNull()
                if (name == "surface_video" || name == "texture_video") return v
            }
            if (v is ViewGroup)
                for (i in 0 until v.childCount) find(v.getChildAt(i))?.let { return it }
            return null
        }
        return find(root) ?: root
    }

    /** Back to the disc's menu: the title marked as one. */
    fun openDiscMenu() {
        if (finished || !hasDiscMenu) return
        val menu = player.titles?.indexOfFirst { it.isMenu } ?: -1
        if (menu >= 0) player.title = menu
    }

    /** The picture's shape, from the video track playing: a DVD's menus
     * and its film may differ. */
    private fun refreshAspect() {
        val track = player.getSelectedTrack(IMedia.Track.Type.Video) as? IMedia.VideoTrack ?: return
        if (track.width <= 0 || track.height <= 0) return
        Log.d(LASER_TAG, "video ${track.width}x${track.height} sar ${track.sarNum}:${track.sarDen}")
        val sar = if (track.sarNum > 0 && track.sarDen > 0) track.sarNum.toFloat() / track.sarDen else 1f
        val aspect = track.width * sar / track.height
        extensionVideo?.onVideoSize(track.width, track.height, aspect)
        if (aspect != _state.value.videoAspect) _state.update { it.copy(videoAspect = aspect) }
    }

    /* ---- chapters (video screen) ---------------------------------------- */

    /**
     * Back to the start of the chapter, or to the previous one when at its
     * very start. Never asks libVLC for a chapter before the first or after
     * the last: the vcd access crashes on it.
     */
    fun previousChapter() {
        if (finished) return
        val ui = _state.value
        val chapter = ui.chapters.getOrNull(ui.chapter) ?: return
        if (ui.chapter == 0 || ui.timeMs - chapter.startMs > RESTART_THRESHOLD_MS)
            seekTo(chapter.startMs)
        else {
            player.chapter = ui.chapter - 1
            ui.chapters.getOrNull(ui.chapter - 1)?.let { prev -> sessions { it.onJump(prev.startMs) } }
        }
    }

    fun nextChapter() {
        if (finished) return
        val ui = _state.value
        if (ui.chapter >= 0 && ui.chapter + 1 < ui.chapters.size) {
            player.chapter = ui.chapter + 1
            sessions { it.onJump(ui.chapters[ui.chapter + 1].startMs) }
        }
    }

    /* ---- playlist (audio screen) ---------------------------------------- */

    fun playItem(index: Int) {
        if (finished) return
        val ui = _state.value
        if (index !in ui.playlist.indices) return
        if (playlistByChapter) {
            player.chapter = index
            _state.update { it.copy(current = index) }
        } else {
            playSubItem(index)
        }
    }

    /** Back to the start of the track, or to the previous one when at its
     * very start. */
    fun previousItem() {
        val ui = _state.value
        when {
            ui.itemTimeMs > RESTART_THRESHOLD_MS || ui.current <= 0 ->
                seekTo(ui.chapters.getOrNull(ui.current)?.takeIf { ui.byChapter }?.startMs ?: 0L)
            else -> playItem(ui.current - 1)
        }
    }

    fun nextItem() {
        val ui = _state.value
        if (ui.current + 1 in ui.playlist.indices) playItem(ui.current + 1)
    }

    /* ---- tracks chosen during playback ------------------------------------ */

    /** Applies and saves a new choice of tracks. */
    fun chooseTracks(choice: TrackChoice) {
        if (finished) return
        val previous = _state.value.tracks
        val shown = _state.value.selected
        _state.update { it.copy(tracks = choice) }
        app.resume.saveTrackChoice(request.disc, choice)
        if (choice.audioId != previous.audioId) audioTitle = null
        if (choice.subtitleId != previous.subtitleId || choice.subtitlesOff != previous.subtitlesOff)
            subtitleTitle = null
        /* With the menus, a pick applies to the title playing. */
        if (menusPlay) {
            choiceTitle = player.title
            choiceReached = true
        }
        applyTracks()
        applyChannel()
        /* Shown at once: libVLC applies the change later, and reports it. */
        _state.update {
            it.copy(selected = TrackChoice(choice.audioId ?: shown.audioId, choice.subtitleId,
                                           choice.channel, choice.subtitlesOff))
        }
    }

    /* ---- lifetime ---------------------------------------------------------- */

    /**
     * Saves where playback is and stops it; the drive is let go once
     * libVLC has stopped. Idempotent.
     *
     * The stop runs on a thread of its own: libvlcjni's stop() waits for
     * libVLC to have stopped, and libVLC waits for the read in progress - as
     * long as a drive spinning up takes, tens of seconds. The player is
     * released once it returns, never while it waits.
     *
     * [onStopped] is called once libVLC has stopped, or after
     * STOP_WAIT_MS at the latest: the screen is left then, and not before -
     * leaving it destroys the video's surface, which the video output may
     * still be drawing into (a debug build of libVLC aborts on the GL error).
     * The first call's is the one kept.
     */
    fun close(onStopped: () -> Unit = {}) {
        if (closing) return
        closing = true
        sessions { it.close() }
        sessions.clear()
        _extensionControls.clear()
        endWait()
        stoppedCallback = onStopped
        if (!mediaSet) {
            finish()
            notifyStopped()
            return
        }
        saveResumePoint()
        /* The tracks that played are the disc's tracks next time, and what
         * the disc screen shows. */
        if (started && !_state.value.inMenu && kind.isFilm)
            app.resume.saveTrackChoice(request.disc, _state.value.selected)
        /* Should libVLC take long - a drive stuck mid-read - the screen is
         * left anyway. */
        main.postDelayed(::notifyStopped, STOP_WAIT_MS)
        Thread({
            player.stop()
            main.post {
                finish()
                notifyStopped()
            }
        }, "PlayerStop").start()
    }

    private var stoppedCallback: (() -> Unit)? = null

    private fun notifyStopped() {
        val callback = stoppedCallback ?: return
        stoppedCallback = null
        callback()
    }

    /** The drive's eject button: stops as [close] does, then opens the tray. */
    fun closeAndEject(onStopped: () -> Unit = {}) {
        ejectWhenStopped = true
        close(onStopped)
    }

    private fun onEvent(event: MediaPlayer.Event) {
        when (event.type) {
            MediaPlayer.Event.Playing -> {
                switching = false
                playedOnce = true
                _state.update { it.copy(playing = true) }
                selectEpisode()
                applyResume()
                noteVersion()
                refreshMenuState()
                refreshChapters()
                applyChannel()
                refreshSelected()
                sessions { it.onPlaying() }
            }
            MediaPlayer.Event.Paused -> {
                _state.update { it.copy(playing = false) }
                sessions { it.onPaused() }
            }
            MediaPlayer.Event.Buffering -> sessions { it.onBuffering(event.buffering) }
            MediaPlayer.Event.TimeChanged -> {
                if (leftTitle()) return
                refreshChaptersOfTitle()
                onTime(event.timeChanged)
                sessions { it.onTime(event.timeChanged) }
                applyPendingResume()
                /* The video track's size may be known only once its first
                 * pictures are decoded - after the events above. */
                if (_state.value.videoAspect == 0f) refreshAspect()
            }
            MediaPlayer.Event.LengthChanged -> {
                Log.d(LASER_TAG, "length ${event.lengthChanged} ms")
                _state.update { it.copy(lengthMs = event.lengthChanged) }
                /* A new title (DVD) has new chapters. */
                refreshChapters()
                noteVersion()
                player.title.let { t -> sessions { it.onTitle(t, player.titles?.getOrNull(t)?.isMenu == true) } }
            }
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESSelected -> {
                if (leftTitle()) return
                /* A DVD title change shows as new ES: the menu may have gone,
                 * and the chapters are the new title's. */
                refreshChaptersOfTitle()
                refreshMenuState()
                applyTracks()
                applyChannel()
                refreshSelected()
                refreshAspect()
            }
            /* The video output is up: the picture's size is known, and the
             * wait is over. */
            MediaPlayer.Event.Vout -> {
                refreshAspect()
                if (event.voutCount > 0) endWait(firstPicture = true)
            }
            MediaPlayer.Event.EndReached -> {
                /* Changing tracks stops the previous one, and libvlcjni reports
                 * stopping (close()) as EndReached: not an end, and the resume
                 * point close() saved must stay. */
                if (switching || closing) return
                if (playNextSubItem()) return
                /* Played to the end: nothing to resume - in the version
                 * played either. */
                request.disc.let { app.resume.savePoint(it, ResumePoint(-1, 0, 0)) }
                playedVersion?.let { app.resume.savePoint(request.disc, ResumePoint(-1, 0, 0), it) }
                endWait()
                _state.update { it.copy(playing = false, ended = true) }
                sessions { it.onEnded() }
            }
            MediaPlayer.Event.EncounteredError -> {
                endWait()
                /* A protected Blu-ray failing before it plays: libaacs
                 * found no keys for it - libaacs itself was checked before
                 * the playback, the key file too. */
                val aacs = !playedOnce && kind == DiscKind.BLURAY && request.disc.aacs != false
                _state.update { it.copy(playing = false, error = true, aacsError = aacs) }
                sessions { it.onEnded() }
            }
            MediaPlayer.Event.Stopped -> {
                _state.update { it.copy(playing = false) }
                sessions { it.onEnded() }
            }
        }
    }

    /**
     * Whether playback has left [titleToPlay], once reached: then it is
     * played to its end, as EndReached would say - the screen leaves, and
     * stops libVLC before the next title has played more than a moment.
     */
    private fun leftTitle(): Boolean {
        if (titleToPlay < 0 || finished || closing) return false
        if (_state.value.ended) return true
        val title = player.title
        if (title == titleToPlay) {
            titleReached = true
            return false
        }
        if (!titleReached || title < 0) return false
        Log.d(LASER_TAG, "title $titleToPlay played, not going on to title $title")
        player.pause()
        request.disc.let { app.resume.savePoint(it, ResumePoint(-1, 0, 0)) }
        playedVersion?.let { app.resume.savePoint(request.disc, ResumePoint(-1, 0, 0), it) }
        _state.update { it.copy(playing = false, ended = true) }
        return true
    }

    /* The Blu-ray episode was selected. */
    private var episodeSelected = false

    /**
     * A Blu-ray's episode, without the menus: selected once playback has
     * started. The MRL's "#title" cannot - VLC applies one from title 1 on,
     * and the first episode may be title 0 - and the bluray demuxer starts
     * with the disc's main title. A resumed episode is selected by
     * applyResume().
     */
    private fun selectEpisode() {
        if (episodeSelected || kind != DiscKind.BLURAY || titleToPlay < 0) return
        episodeSelected = true
        if (request.resume?.title == titleToPlay) return
        if (player.title != titleToPlay) player.title = titleToPlay
    }

    private fun finish() {
        if (finished) return
        finished = true
        main.removeCallbacksAndMessages(null)
        player.setEventListener(null)
        player.detachViews()
        layout = null
        player.release()
        imageFd?.close()
        imageFd = null
        subItems?.forEach { it.release() }
        subItems = null
        /* libVLC has stopped: all it wrote is there. */
        val before = cacheBefore
        if (before != null && pictured) {
            val disc = request.disc
            Thread({ caches.record(disc, before) }, "PlaybackCaches").start()
        }
        if (driveTaken) app.drives.endPlayback(deviceName, eject = ejectWhenStopped)
    }

    /* ---- the drive's speed ---------------------------------------------- */

    /**
     * The speed asked of the drive, when the options limit it: laser.c and
     * cdrom.c ask the drive for it as playback opens it, and give the drive
     * its own speed back when it closes. A CD at 4x, a DVD or a Blu-ray at
     * 2x: more than playing them takes, with room for a seek and for the
     * drive's retries. Classifying a disc reads at the drive's own speed.
     */
    private val speedOption: String? =
        if (!app.settings.playback.value.limitSpeed) null
        else ":laser-speed=" + when (kind) {
            DiscKind.CD_AUDIO, DiscKind.VIDEO_CD -> CD_SPEED
            DiscKind.DVD_VIDEO, DiscKind.DVD_AUDIO, DiscKind.BLURAY -> FILM_SPEED
        }

    /* ---- the wait for the first picture ---------------------------------- */

    /*
     * Once playback has gone [WAIT_DELAY_MS] without a picture, the screen
     * says what it waits for (PlayerUi.waiting), until the first picture.
     * What is slow after it - a DVD's keys cracked as its menu leads into the
     * film - is not said.
     *
     * Whether this playback has a cache to fill, the caches tell
     * (PlaybackCaches): it fills them on a disc's first playback. Whether the
     * drive is finding sectors it cannot read, the count of such blocks the
     * drive's polls take does (DriveRepository.unreadable): rising, it is.
     */
    private val caches = PlaybackCaches(app, app.resume)
    /* The cache this playback may fill, as it was before; null if none. */
    private var cacheBefore: PlaybackCaches.Snapshot? = null
    /* What the caches say will be slow. */
    private var expectedWait = Wait.LOADING
    /* The disc's blocks found not to read when playback started - by its
     * classification, or an earlier playback; null until a poll says. */
    private var unreadableAtStart: Int? = null
    private var unreadableSeen = false
    private var waitOver = false
    /* The first picture came: what this playback added to the cache is
     * then what the disc needs, not what was begun and given up. */
    private var pictured = false

    /** Before libVLC starts: the cache as it is, and what it says. */
    private fun prepareWait() {
        if (kind.isAudio) return
        /* Every DVD's keys are recorded, for a drive whose region forbids
         * it later. */
        val cache = when (kind) {
            DiscKind.BLURAY -> PlaybackCaches.Cache.DEX.takeIf { hasDiscMenu }
            DiscKind.DVD_VIDEO -> PlaybackCaches.Cache.DVDCSS
            else -> null
        }
        if (cache != null) {
            cacheBefore = caches.snapshot(cache)
            val cold = caches.cold(request.disc, cache)
            expectedWait = when {
                !cold -> Wait.LOADING
                cache == PlaybackCaches.Cache.DEX && request.disc.bdj -> Wait.MENUS
                cache == PlaybackCaches.Cache.DVDCSS && request.disc.region != null -> Wait.KEYS
                else -> Wait.LOADING
            }
        }
        unreadableAtStart = app.drives.unreadable.value[deviceName]
        main.postDelayed(waitWatch, WAIT_DELAY_MS)
    }

    /* Shows the wait, then looks again every WAIT_WATCH_MS whether the drive
     * has found more blocks it cannot read: from then on, that is the
     * wait. */
    private val waitWatch = object : Runnable {
        override fun run() {
            if (waitOver) return
            val count = app.drives.unreadable.value[deviceName]
            val start = unreadableAtStart
            if (start == null) unreadableAtStart = count
            else if (count != null && count > start) unreadableSeen = true
            val wait = if (unreadableSeen) Wait.UNREADABLE else expectedWait
            if (_state.value.waiting != wait) _state.update { it.copy(waiting = wait) }
            main.postDelayed(this, WAIT_WATCH_MS)
        }
    }

    /** The first picture came, or playback ended without one. */
    private fun endWait(firstPicture: Boolean = false) {
        if (waitOver) return
        waitOver = true
        pictured = firstPicture
        main.removeCallbacks(waitWatch)
        if (_state.value.waiting != null) _state.update { it.copy(waiting = null) }
    }

    /* ---- chapters ---------------------------------------------------------- */

    /* The title the chapters are of; -1 before any. */
    private var chaptersTitle = -1

    /**
     * The chapters again if the title changed since they were read: a title
     * change brings no LengthChanged when the new title is as long as the
     * old one - dvdread opening on the first title, then going to the main
     * title, as long as the decoys before it on a protected disc.
     */
    private fun refreshChaptersOfTitle() {
        if (chaptersTitle >= 0 && player.title != chaptersTitle) refreshChapters()
    }

    private fun refreshChapters() {
        chaptersTitle = player.title
        val chapters = player.getChapters(-1)
            ?.map { ChapterMark(it.timeOffset, it.duration, it.name?.takeIf(String::isNotBlank)) }
            .orEmpty()
        _state.update { ui ->
            /* The names are those of the first title's tracks, which the
             * lookup knows - one per chapter unless the title has track
             * points, which are chapters too. */
            val playlist = when {
                !playlistByChapter || chapters.isEmpty() -> ui.playlist
                player.title <= 0 && chapters.size == request.disc.dvdaTracks.size ->
                    namedPlaylist(chapters.map { it.durationMs })
                else -> chapters.map { PlaylistItem(null, it.durationMs) }
            }
            ui.copy(chapters = chapters, chapter = chapterAt(chapters, ui.timeMs),
                    playlist = playlist,
                    current = if (playlistByChapter) chapterAt(chapters, ui.timeMs) else ui.current)
        }
    }

    private fun onTime(timeMs: Long) {
        _state.update { ui ->
            val chapter = chapterAt(ui.chapters, timeMs)
            ui.copy(timeMs = timeMs, chapter = chapter,
                    current = if (playlistByChapter) chapter else ui.current)
        }
    }

    private fun chapterAt(chapters: List<ChapterMark>, timeMs: Long): Int =
        chapters.indexOfLast { it.startMs <= timeMs }

    /* ---- subitems (audio CD tracks) -------------------------------------- */

    /**
     * On EndReached: the CD's directory has listed its tracks, which start
     * playing; or a track ended, and the next one starts. False when there is
     * nothing more to play.
     */
    private fun playNextSubItem(): Boolean {
        val items = subItems
        if (items == null) {
            val media = player.media ?: return false
            val list = media.subItems()
            val found = (0 until list.count).mapNotNull { list.getMediaAt(it) }
            list.release()
            media.release()
            if (found.isEmpty()) return false
            /* Each track opens the drive again, with its own options. */
            speedOption?.let { option -> found.forEach { it.addOption(option) } }
            subItems = found
            _state.update { ui ->
                ui.copy(playlist = namedPlaylist(found.map { it.duration.coerceAtLeast(0) }))
            }
            /* On a CD, a resume point's title is the track index. */
            playSubItem(request.resume?.title?.takeIf { it in found.indices } ?: 0)
            return true
        }
        val next = _state.value.current + 1
        if (next !in items.indices) return false
        playSubItem(next)
        return true
    }

    /** The CD's or the DVD-Audio's tracks, named from the disc lookup. A
     * track whose artist is not the album's (a compilation) shows it after
     * the title. */
    private fun namedPlaylist(lengthsMs: List<Long>): List<PlaylistItem> {
        val names = request.disc.album?.tracks
        return lengthsMs.mapIndexed { i, length ->
            val track = names?.getOrNull(i)
            val title = track?.title?.let { t -> track.artist?.let { "$t · $it" } ?: t }
            PlaylistItem(title, length)
        }
    }

    /** Plays the CD's track [index]. The media is changed from a posted
     * message, never from within an event. */
    private fun playSubItem(index: Int) {
        val media = subItems?.getOrNull(index) ?: return
        switching = true
        _state.update { it.copy(current = index, timeMs = 0, lengthMs = 0) }
        main.post {
            if (closing || finished) return@post
            player.media = media
            player.play()
        }
    }

    /* ---- resume ---------------------------------------------------------- */

    private fun applyResume() {
        if (resumeApplied) return
        val point = request.resume
        if (point == null) {
            /* The version chosen started from the MRL: see start(). */
            resumeApplied = true
            return
        }
        if (kind == DiscKind.CD_AUDIO) {
            /* Not before the track itself is playing; playNextSubItem()
             * started from the saved one. */
            if (subItems == null) return
            resumeApplied = true
            player.time = point.timeMs
            return
        }
        resumeApplied = true
        if (point.title >= 0) {
            player.title = point.title
        } else if (kind == DiscKind.BLURAY && point.lengthMs > 0) {
            /* A point saved during a Blu-ray's menus: the film's playlist,
             * found by its length - see saveResumePoint(). */
            titleOfLength(point.lengthMs)?.takeIf { it != player.title }?.let { player.title = it }
        }
        /* A DVD resumed with its menus: the menus are skipped, and the
         * choice applies to that title. */
        if (menusPlay && point.title >= 0) {
            choiceTitle = point.title
            choiceReached = false
        }
        Log.d(LASER_TAG, "resume: title ${point.title} at ${point.timeMs} ms")
        /* With the menus, a DVD plays through libdvdnav, where a title change
         * only moves its virtual machine: a time seek before the title's
         * first block is read fails, and playback with it. The time is set
         * once the title plays. */
        if (menusPlay && kind == DiscKind.DVD_VIDEO && point.title >= 0 &&
            point.title != player.title) {
            pendingResumeMs = point.timeMs
            pendingResumeTitle = point.title
        } else {
            player.time = point.timeMs
            sessions { it.onJump(point.timeMs) }
        }
    }

    private fun applyPendingResume() {
        val timeMs = pendingResumeMs ?: return
        if (player.title != pendingResumeTitle) return
        pendingResumeMs = null
        player.time = timeMs
        sessions { it.onJump(timeMs) }
    }

    private fun saveResumePoint() {
        if (_state.value.ended || _state.value.inMenu) return
        /* Audio - a CD, a DVD's audio part - is not resumed; nor does the
         * audio part replace the point of the DVD's video part. */
        if (kind.isAudio) return
        /* The time last shown, which libVLC's TimeChanged gives from what has
         * been played. getTime() is the demuxer's position instead, ahead of
         * it by all that is buffered: on a Blu-ray, some ten seconds. */
        val time = _state.value.timeMs.takeIf { it > 0 } ?: player.time
        if (time <= 0) return
        /* A Blu-ray's menus number the disc's titles, and a BD-J disc plays
         * its film inside its menu's title: going back to that title shows
         * the menu again, which then decides what plays. So the point is the
         * playlist playing, resumed without the menus, where each playlist is
         * a title of its own: found again by its length, as no number is
         * shared between the two ways of playing. */
        val bdMenus = menusPlay && kind == DiscKind.BLURAY
        val title = when (kind) {
            DiscKind.BLURAY -> if (bdMenus) -1 else player.title
            DiscKind.DVD_VIDEO -> player.title
            else -> -1
        }
        val options = if (bdMenus) request.options + ":no-bluray-menu" else request.options
        /* A version's point is its own, and the version the one shown next. */
        val version = versionOf(title)
        app.resume.savePoint(request.disc, ResumePoint(title, time, player.length,
                                                       request.row.mode, options),
                             version)
        if (version != null) app.resume.saveVersion(request.disc, version)
    }

    /**
     * The libVLC title lasting [lengthMs], give or take a second; null if
     * none. Several may: a disc may reach the same film through two titles,
     * one of them without its chapters. Then the one playing - the disc's
     * main title - else the one with the most chapters, else the closest.
     */
    private fun titleOfLength(lengthMs: Long): Int? {
        val playing = player.title
        return player.titles.orEmpty().withIndex()
            .map { (i, t) -> i to kotlin.math.abs(t.duration - lengthMs) }
            .filter { it.second <= LENGTH_TOLERANCE_MS }
            .minWithOrNull(compareBy<Pair<Int, Long>>(
                { if (it.first == playing) 0 else 1 },
                { -(player.getChapters(it.first)?.size ?: 0) },
                { it.second }))?.first
    }

    /**
     * The version of the film a libVLC [title] plays, by its number in the
     * disc's title table; null if it plays none. dvdnav puts its menu first
     * and numbers the titles from 1, dvdread from 0.
     */
    private fun versionOf(title: Int): Int? {
        if (kind != DiscKind.DVD_VIDEO || title < 0 || request.disc.versions.isEmpty())
            return null
        val number = if (request.row.mode == PlayMode.MENUS) title else title + 1
        /* A localised title is its version's */
        return request.disc.versions.firstOrNull { v ->
            v.title == number || v.variants.any { it.title == number }
        }?.title
    }

    /* The last version played: dvdread goes on to the next titles after it,
     * and the end it reaches is that version's end too. */
    private var playedVersion: Int? = null

    private fun noteVersion() {
        versionOf(player.title)?.let { playedVersion = it }
    }

    /* ---- menus ----------------------------------------------------------- */

    private fun refreshMenuState() {
        val titles = player.titles
        val current = player.title
        val inMenu = titles?.getOrNull(current)?.isMenu == true
        val wasInMenu = _state.value.inMenu
        _state.update { it.copy(inMenu = inMenu) }
        if (menusPlay && choiceTitle != null) {
            if (current == choiceTitle && !inMenu) choiceReached = true
            /* A menu after it: from then on, the menus decide. */
            else if (inMenu && choiceReached) choiceTitle = null
        }
        /* A Blu-ray menu closing over its film: the tracks shown are the
         * ones the film plays now. */
        if (wasInMenu && !inMenu && kind == DiscKind.BLURAY) refreshSelected()
        sessions { it.onTitle(current, inMenu) }
    }

    /*
     * A Blu-ray with its menus: VLC's bluray module (patched) marks the
     * title playing as a menu while a menu is on screen - a BD-J disc shows
     * its menus in ordinary titles, and pop-up menus over the film. No
     * libVLC event says so (libvlcjni has none for a new title list): the
     * title is looked at twice a second.
     */
    private val menuWatch = object : Runnable {
        override fun run() {
            refreshMenuState()
            main.postDelayed(this, MENU_WATCH_MS)
        }
    }

    /* ---- tracks ---------------------------------------------------------- */

    /**
     * VCD: one channel on both speakers. Set again whenever the audio
     * starts, since the audio output may reset its stereo mode for a new
     * stream.
     */
    private fun applyChannel() {
        if (kind != DiscKind.VIDEO_CD) return
        val mode = when (_state.value.tracks.channel) {
            AudioChannel.STEREO -> MediaPlayer.StereoMode.Stereo
            AudioChannel.LEFT -> MediaPlayer.StereoMode.Left
            AudioChannel.RIGHT -> MediaPlayer.StereoMode.Right
        }
        val current = player.stereoMode
        /* Stereo: only undo a channel set before, leave the default alone. */
        if (mode == MediaPlayer.StereoMode.Stereo &&
            current != MediaPlayer.StereoMode.Left && current != MediaPlayer.StereoMode.Right)
            return
        if (current != mode) player.stereoMode = mode
    }

    /**
     * Selects the tracks chosen, in every title played without the menus;
     * with them, only in [choiceTitle].
     * Retried on each new ES until the track is there: a DVD demuxer creates
     * a subtitle ES only when its first packet arrives.
     *
     * On a Blu-ray the choice is a PID, which the bluray demuxer uses as the
     * ES id: the libVLC track id ends with it. On a DVD it is the logical
     * stream number, which the demuxers do not expose: the track is found by
     * language, the n-th track of that language on the disc being the n-th
     * of that language in libVLC's list.
     */
    private fun applyTracks() {
        if (_state.value.inMenu) return
        val title = player.title
        if (menusPlay && title != choiceTitle) return
        val choice = _state.value.tracks
        val disc = request.disc

        val audioId = choice.audioId
        if (audioId != null && audioTitle != title &&
            selectTrack(IMedia.Track.Type.Audio, audioId, disc.audioTracks.map { it.id to it.language },
                        title, "audio"))
            audioTitle = title

        val subtitleId = choice.subtitleId
        /* "None": off, whatever libVLC or the disc turned on. */
        if (subtitleId == null && choice.subtitlesOff && subtitleTitle != title) {
            player.unselectTrackType(IMedia.Track.Type.Text)
            subtitleTitle = title
        }
        if (subtitleId != null && subtitleTitle != title &&
            selectTrack(IMedia.Track.Type.Text, subtitleId, disc.subtitleTracks.map { it.id to it.language },
                        title, "subtitles"))
            subtitleTitle = title
    }

    /**
     * Plays the disc's track [id] of [type], one of [discTracks] (id,
     * language), in [title]: the n-th track of its language, as the disc
     * lists them. True once done - or if the disc has no such track; false
     * if libVLC does not list it, yet.
     */
    private fun selectTrack(type: Int, id: Int, discTracks: List<Pair<Int, String>>,
                            title: Int, what: String): Boolean {
        val language = discTracks.firstOrNull { it.first == id }?.second ?: return true
        val ordinal = discTracks.takeWhile { it.first != id }.count { sameLanguage(it.second, language) }
        val tracks = player.getTracks(type)
        val track = tracks?.let { matchTrack(it, id, language, ordinal) }
        if (track == null) {
            Log.d(LASER_TAG, "title $title: $what $language not among " +
                  tracks?.joinToString { "${it.id}(${it.language})" })
            return false
        }
        Log.d(LASER_TAG, "title $title: $what $language -> ${track.id}")
        player.selectTrack(track.id)
        return true
    }

    /** What libVLC plays, as the disc's track ids, for the controls. */
    private fun refreshSelected() {
        /* The disc's lists are the film's: a DVD-Video or a Blu-ray. */
        if (!kind.isFilm) return
        if (_state.value.inMenu || finished) return
        val disc = request.disc
        if (disc.audioTracks.isEmpty() && disc.subtitleTracks.isEmpty()) return
        val audio = player.getSelectedTrack(IMedia.Track.Type.Audio)?.let { track ->
            discTrackOf(track, IMedia.Track.Type.Audio, disc.audioTracks.map { it.id to it.language })
        }
        val subtitle = player.getSelectedTrack(IMedia.Track.Type.Text)?.let { track ->
            discTrackOf(track, IMedia.Track.Type.Text, disc.subtitleTracks.map { it.id to it.language })
        }
        _state.update {
            it.copy(selected = TrackChoice(audio, subtitle, it.tracks.channel, subtitlesOff = subtitle == null))
        }
    }

    /**
     * The disc's track id for a libVLC track - the reverse of [matchTrack]:
     * on a Blu-ray the PID ends the ES id; on a DVD, the n-th track of a
     * language is the disc's n-th of that language. Null if none matches.
     */
    private fun discTrackOf(track: IMedia.Track, type: Int, discTracks: List<Pair<Int, String>>): Int? {
        if (kind == DiscKind.BLURAY)
            return discTracks.firstOrNull { track.id.endsWith("/${it.first}") }?.first
        val language = track.language.orEmpty()
        if (language.isEmpty()) return null
        val ordinal = player.getTracks(type)
            ?.filter { sameLanguage(it.language.orEmpty(), language) }
            ?.indexOfFirst { it.id == track.id }
            ?.takeIf { it >= 0 } ?: return null
        return discTracks.filter { sameLanguage(it.second, language) }.getOrNull(ordinal)?.first
    }

    private fun matchTrack(tracks: Array<IMedia.Track>, id: Int, language: String,
                           ordinal: Int): IMedia.Track? =
        if (kind == DiscKind.BLURAY)
            tracks.firstOrNull { it.id.endsWith("/$id") }
        else
            tracks.filter { sameLanguage(it.language.orEmpty(), language) }
                .let { it.getOrNull(ordinal) ?: it.firstOrNull() }

    private companion object {
        const val MENU_WATCH_MS = 500L
        const val STOP_WAIT_MS = 3_000L
        const val LENGTH_TOLERANCE_MS = 1_000L
        const val WAIT_DELAY_MS = 1_000L
        const val WAIT_WATCH_MS = 500L
        /* Times the medium's nominal speed - see speedOption. */
        const val CD_SPEED = 4
        const val FILM_SPEED = 2
    }
}

/** Previous: past this, back to the start of the track or chapter. */
const val RESTART_THRESHOLD_MS = 3_000L

enum class NavAction { UP, DOWN, LEFT, RIGHT, ACTIVATE }
