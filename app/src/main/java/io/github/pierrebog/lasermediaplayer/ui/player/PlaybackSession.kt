package io.github.pierrebog.lasermediaplayer.ui.player

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest

/**
 * The player screen's media session: what plays, shown by the system - its
 * media controls, Android TV, a watch - and the commands it sends - media
 * keys, a Bluetooth headset, the Assistant - passed to [controller]. It lives
 * as long as the player screen: no service, no notification, no playback in
 * the background.
 */
@OptIn(markerClass = [UnstableApi::class])
class PlaybackSession(context: Context, controller: PlayerController, request: PlaybackRequest,
                      audio: Boolean) {

    private val player = SessionPlayer(context, controller, request, audio)
    /* An id of its own: the next player screen's session may be made
     * before this one is released. */
    private val session = MediaSession.Builder(context, player)
        .setId("laser-player-${++sessions}")
        .build()

    /** The player screen's state, for the system to show. */
    fun update(ui: PlayerUi) = player.update(ui)

    fun release() {
        session.release()
        player.release()
    }

    private companion object {
        var sessions = 0
    }
}

/**
 * The player as Media3 sees it, from [PlayerUi]: one item, the track
 * playing - or the film - between the ones "previous" and "next" would play,
 * when there are, so that the system offers them. Media3 cannot follow LMP's
 * own order (shuffle): it is told no more than these neighbours, and its
 * commands go to [controller], which knows where they lead. A film's
 * neighbours are its chapters, as the screen's buttons are.
 */
@OptIn(markerClass = [UnstableApi::class])
private class SessionPlayer(
    private val context: Context,
    private val controller: PlayerController,
    private val request: PlaybackRequest,
    private val audio: Boolean,
) : SimpleBasePlayer(Looper.getMainLooper()) {

    private var ui: PlayerUi = controller.state.value

    fun update(ui: PlayerUi) {
        this.ui = ui
        invalidateState()
    }

    /* What "previous" and "next" have to go to. Previous at a track's or a
     * chapter's very start only: further in, Media3 itself goes back to the
     * start, as the screen's button does. */
    private fun hasPrevious(ui: PlayerUi): Boolean =
        if (audio) controller.hasPrevious(ui) else ui.chapter > 0

    private fun hasNext(ui: PlayerUi): Boolean =
        if (audio) controller.hasNext(ui)
        else ui.chapter >= 0 && ui.chapter + 1 < ui.chapters.size

    private fun positionMs(ui: PlayerUi): Long = if (audio) ui.itemTimeMs else ui.timeMs

    private fun durationMs(ui: PlayerUi): Long = if (audio) ui.itemLengthMs else ui.lengthMs

    override fun getState(): State {
        val ui = ui
        val previous = !ui.inMenu && hasPrevious(ui)
        val next = !ui.inMenu && hasNext(ui)
        val current = if (audio) ui.current.coerceAtLeast(0) else 0
        val items = buildList {
            if (previous) add(neighbour(ui, current, before = true))
            add(item(ui, current))
            if (next) add(neighbour(ui, current, before = false))
        }
        val commands = Player.Commands.Builder()
            .addAll(COMMAND_PLAY_PAUSE, COMMAND_STOP,
                    COMMAND_GET_CURRENT_MEDIA_ITEM, COMMAND_GET_TIMELINE,
                    COMMAND_GET_METADATA)
            .apply {
                /* A disc's menu plays on its own: neither seeking nor
                 * chapters there. */
                if (!ui.inMenu) {
                    addAll(COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_NEXT)
                    if (previous) add(COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    if (next) add(COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    if (durationMs(ui) > 0) add(COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                }
            }
            .build()
        return State.Builder()
            .setAvailableCommands(commands)
            .setPlayWhenReady(ui.playing, PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setPlaybackState(when {
                ui.ended -> STATE_ENDED
                ui.error -> STATE_IDLE
                ui.waiting != null -> STATE_BUFFERING
                else -> STATE_READY
            })
            .setPlaylist(items)
            .setCurrentMediaItemIndex(if (previous) 1 else 0)
            .setContentPositionMs { positionMs(this.ui) }
            .build()
    }

    /* The item playing: a track, a data disc's file, or the film. */
    private fun item(ui: PlayerUi, index: Int): MediaItemData {
        val uid = if (audio) "track-$index" else "film"
        val metadata = if (audio) trackMetadata(ui, index) else filmMetadata()
        val duration = durationMs(ui)
        return MediaItemData.Builder(uid)
            .setMediaItem(MediaItem.Builder().setMediaId(uid).setMediaMetadata(metadata).build())
            .setMediaMetadata(metadata)
            .setDurationUs(if (duration > 0) duration * 1000 else C.TIME_UNSET)
            .setIsSeekable(duration > 0 && !ui.inMenu)
            .build()
    }

    /* The item "previous" or "next" leads to: for audio, the track the order
     * gives - its name shown -, for a film, the chapter beside. Its uid tells
     * the two sides apart, and changes with the item playing. */
    private fun neighbour(ui: PlayerUi, current: Int, before: Boolean): MediaItemData {
        val side = if (before) "previous" else "next"
        val uid = if (audio) "$side-of-track-$current" else "$side-of-chapter-${ui.chapter}"
        val metadata = if (audio) {
            val index = if (before) controller.previousIndex(ui) else controller.nextIndex(ui)
            if (index != null) trackMetadata(ui, index) else MediaMetadata.EMPTY
        } else filmMetadata()
        return MediaItemData.Builder(uid)
            .setMediaItem(MediaItem.Builder().setMediaId(uid).setMediaMetadata(metadata).build())
            .setMediaMetadata(metadata)
            .build()
    }

    /* A track: its title and its artist apart - the list's "title · artist"
     * of a compilation's track would show the artist twice -, else "Track
     * n" and the album's artist; the album's title and cover. A data disc's
     * file: its name, the disc's title. */
    private fun trackMetadata(ui: PlayerUi, index: Int): MediaMetadata {
        val disc = request.disc
        val album = disc.album.takeIf { request.row.kind != DiscKind.DATA }
        val track = album?.tracks?.getOrNull(index)
        val title = track?.title ?: ui.playlist.getOrNull(index)?.title
            ?: context.getString(R.string.track_n, index + 1)
        return MediaMetadata.Builder()
            .setTitle(title)
            .setArtist(track?.artist ?: album?.artist)
            .setAlbumArtist(album?.artist)
            .setAlbumTitle(album?.title ?: disc.displayTitle)
            .setTrackNumber(index + 1)
            .setTotalTrackCount(ui.playlist.size.takeIf { it > 0 })
            .setArtworkUri(artwork)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MUSIC)
            .build()
    }

    /* The film: the disc's title, its poster. */
    private fun filmMetadata(): MediaMetadata =
        MediaMetadata.Builder()
            .setTitle(request.disc.displayTitle)
            .setArtworkUri(artwork)
            .setMediaType(MediaMetadata.MEDIA_TYPE_MOVIE)
            .build()

    /* The album's cover or the film's poster, if the lookup found one - not
     * for a data disc's files. Media3 loads it, in this process. */
    private val artwork: Uri? =
        request.disc.cover?.takeIf { request.row.kind != DiscKind.DATA && it.isFile }
            ?.let(Uri::fromFile)

    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        /* Waking the drive to play on counts as playing. */
        val playing = ui.playing || ui.waiting == Wait.WAKING
        if (playWhenReady != playing) controller.togglePause()
        return Futures.immediateVoidFuture()
    }

    /* "Previous" and "next" to the controller, which knows where they lead -
     * back to the start, if that is where previous goes. A seek within the
     * item, from its start. */
    override fun handleSeek(mediaItemIndex: Int, positionMs: Long, seekCommand: Int): ListenableFuture<*> {
        when (seekCommand) {
            COMMAND_SEEK_TO_NEXT, COMMAND_SEEK_TO_NEXT_MEDIA_ITEM ->
                if (audio) controller.nextItem() else controller.nextChapter()
            COMMAND_SEEK_TO_PREVIOUS, COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM ->
                if (audio) controller.previousItem() else controller.previousChapter()
            else -> if (positionMs != C.TIME_UNSET) {
                val ui = ui
                val start = if (audio) ui.chapters.getOrNull(ui.current)?.takeIf { ui.byChapter }?.startMs ?: 0L
                            else 0L
                controller.seekTo(start + positionMs)
            }
        }
        return Futures.immediateVoidFuture()
    }

    /* A headset's stop: a pause - the player screen stays, left only from
     * LMP itself. */
    override fun handleStop(): ListenableFuture<*> {
        if (ui.playing) controller.togglePause()
        return Futures.immediateVoidFuture()
    }

    override fun handleRelease(): ListenableFuture<*> = Futures.immediateVoidFuture()
}
