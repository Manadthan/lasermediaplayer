package io.github.pierrebog.lasermediaplayer.ext

import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest

/**
 * Something that follows a playback without driving it: told what libVLC
 * plays, it may play a sound of its own beside it (and turn the disc's down)
 * and add a control to the player. The player itself is unchanged by it.
 *
 * The extensions of a build are those [playbackExtensions] lists (one file
 * per product flavor). All calls are on the main thread.
 */
interface PlaybackExtension {
    /** A playback starts: the session following it, or null when it is none
     * of this extension's business. */
    fun open(request: PlaybackRequest, player: PlayerAccess): PlaybackSession?
}

/** What a session may read of the playback, and the one thing it may set. */
interface PlayerAccess {
    /** The title playing, as libVLC numbers it: with a DVD's menus
     * (dvdnav), the disc's title number, 0 being the menus; without them
     * (dvdread), from 0. */
    val title: Int
    val timeMs: Long
    val isPlaying: Boolean
    /** Where each chapter of the title playing starts, in ms (empty if unknown). */
    val chapterStartsMs: List<Long> get() = emptyList()
    /** libVLC's output volume, 0..100 (100 by default). */
    var volume: Int
    /** Forces libVLC's audio output module (e.g. "audiotrack"), before
     * playback starts; false if refused. Plus: volume 0 ignored by AAudio
     * on some devices (docs/dbz/SOCLE-PATCHES.md). */
    fun setAudioOutput(name: String): Boolean = false
    /** Adds a subtitle file to the playback (libVLC's slave), shown at once
     * if [select]; false if libVLC refused it. */
    fun addSubtitle(file: java.io.File, select: Boolean): Boolean
    /** No subtitle track shown. */
    fun hideSubtitles()
    /** The subtitles' delay, in ms: positive, later. */
    var subtitleDelayMs: Long
    /** Leaves the player, as at the end of playback, the resume point saved
     * (FEAT-006a2: the network did not come back). Main thread. */
    fun exit() {}
    /** libVLC's counters since the media opened, or null if unknown.
     * Plus: frames kept up or lost, shader or not (docs/dbz/SOCLE-PATCHES.md). */
    fun stats(): PlaybackStats? = null
    /** The video track's frame rate as libVLC announces it; 0 until known. */
    val frameRate: Float get() = 0f
    /** The frame rate the display is matched to, instead of the track's; null
     * for the track's. Plus FEAT-026: a DVD's soft telecine is announced at
     * 29.97 and shown at 23.976 (docs/dbz/SOCLE-PATCHES.md). Main thread. */
    fun setDisplayFrameRate(fps: Float?) {}
    /** Pauses or resumes playback, as the play/pause button does. Plus:
     * an ISO from the cloud paused at launch to buffer ahead
     * (docs/dbz/SOCLE-PATCHES.md). Main thread. */
    fun setPaused(paused: Boolean) {}
}

/** libVLC's playback counters (IMedia.Stats), cumulative since the media opened. */
data class PlaybackStats(
    val decodedVideo: Long,
    val displayedPictures: Long,
    val lostPictures: Long,
    val lostAudioBuffers: Long,
)

interface PlaybackSession {
    fun onPlaying() {}
    fun onPaused() {}
    /** libVLC's Buffering event: a DVD reports brief ones at cell changes. */
    fun onBuffering(percent: Float) {}
    fun onTime(timeMs: Long) {}
    /** The title, or whether a disc menu is on screen, may have changed:
     * called again often - a session compares with what it last saw. */
    fun onTitle(title: Int, inMenu: Boolean) {}
    /** Playback jumped to [timeMs] of the title: a seek, a chapter change, a
     * resume point. */
    fun onJump(timeMs: Long) {}
    /** Played to the end, stopped, or failed. */
    fun onEnded() {}
    /** The player closes: release everything. */
    fun close() {}

    /** An MRL provided by the session (e.g. local HTTP server sharing a physical drive, FEAT-015),
     * played in place of the drive's direct MRL; null for the player's default. */
    val mediaMrl: String? get() = null

    /** Called before the player exits on Back/end: return true to intercept and show a confirmation
     * dialog, invoking [onConfirmExit] once the user confirms leaving. */
    fun interceptExit(onConfirmExit: () -> Unit): Boolean = false

    /** Options of the media, read once when it opens (e.g. ":deinterlace=1").
     * A ":mediacodec-exclude=" is joined to the codecs the options leave to
     * the software decoder, not set over them. */
    val mediaOptions: List<String> get() = emptyList()

    /** A video output of the session's own - a picture filter, say - used
     * instead of the player's for the whole playback; null for the player's.
     * Fixed when the session opens. */
    val videoOutput: VideoOutput? get() = null

    /** Shown over the player whatever its controls - which hide after a
     * while - such as a dialog a control opens; or null. */
    val screen: (@Composable () -> Unit)? get() = null

    /** Buttons beside the player's track buttons, or null. */
    val controls: (@Composable (height: Dp, fontSize: TextUnit) -> Unit)? get() = null
}

/**
 * A session's own video output: a view libVLC draws into through a Surface
 * the view hands over (see [VideoOutputHost]). The player screen shows it
 * in place of its video layout.
 */
interface VideoOutput {
    fun createView(context: android.content.Context, host: VideoOutputHost): android.view.View
    fun releaseView(view: android.view.View) {}
    /** A tap at ([windowX], [windowY]) in window coordinates, in libVLC's
     * video window coordinates for a disc menu; null when outside the picture. */
    fun menuPoint(windowX: Float, windowY: Float): Pair<Int, Int>?
    /** Called when the video track's dimensions or aspect ratio become known or change. */
    fun onVideoSize(width: Int, height: Int, aspectRatio: Float) {}
}

/** The player's side of a [VideoOutput]. */
interface VideoOutputHost {
    /** libVLC is to draw into [surface]. */
    fun surfaceReady(surface: android.view.Surface)
    /** [surface] is gone: libVLC stops drawing into it. */
    fun surfaceGone(surface: android.view.Surface)
    /** The surface's buffer is [width]×[height] (the source picture's size): libVLC fills it whole, unscaled,
     * and the output gives the picture its shape. */
    fun surfaceSize(width: Int, height: Int) {}
}
