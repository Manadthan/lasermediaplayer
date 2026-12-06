package io.github.manadthan.lmpplus.audio.port

/*
 * Ports de FlacSyncCore : le sous-ensemble exact d'ExoPlayer / Handler / SystemClock / Log qu'utilisait
 * FlacSyncEngine (dbz-dvd-player v4.0.2), sous les mêmes noms, pour que la logique reste textuellement
 * identique. Implémentations : Android (module :plus, ExoFlacPlayer & co) et simulateur du laboratoire.
 */

/** Constantes d'état de lecture : mêmes valeurs que androidx.media3.common.Player (les journaux écrivent ces nombres). */
object Player {
    const val STATE_IDLE = 1
    const val STATE_BUFFERING = 2
    const val STATE_READY = 3
    const val STATE_ENDED = 4
}

/** Même valeur que androidx.media3.common.C.TIME_UNSET. */
object C {
    const val TIME_UNSET = Long.MIN_VALUE + 1
}

data class PlaybackParameters(val speed: Float, val pitch: Float)

data class MediaItem(val uri: String) {
    companion object {
        fun fromUri(uri: String) = MediaItem(uri)
    }
}

/** Lecteur FLAC (ExoPlayer en production). */
interface FlacPlayer {
    val playbackState: Int
    val isPlaying: Boolean
    val currentPosition: Long
    /** Position bufferisée, ou [C.TIME_UNSET]. */
    val bufferedPosition: Long
    var playWhenReady: Boolean
    var playbackParameters: PlaybackParameters
    fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long)
    fun prepare()
    fun play()
    fun pause()
    fun stop()
    fun seekTo(positionMs: Long)
    fun release()
    fun addListener(listener: Listener)

    /** Erreur de lecture : message, nom du code d'erreur (PlaybackException.errorCodeName), cause. */
    class Error(val message: String?, val errorCodeName: String, val cause: Throwable?)

    /** Player.Listener + AnalyticsListener.onAudioUnderrun, réduits aux données utilisées. */
    interface Listener {
        fun onPlaybackStateChanged(playbackState: Int) {}
        fun onPositionDiscontinuity(oldPositionMs: Long, newPositionMs: Long, reason: Int) {}
        fun onPlayerError(error: Error) {}
        fun onAudioUnderrun(bufferSizeMs: Long, elapsedSinceLastFeedMs: Long) {}
    }
}

/** Boucle de messages (android.os.Handler du thread principal en production). */
interface SyncHandler {
    fun postDelayed(r: Runnable, delayMillis: Long): Boolean
    fun removeCallbacks(r: Runnable)
}

/** Horloge monotone (android.os.SystemClock en production). */
fun interface SyncClock {
    fun elapsedRealtime(): Long
}

/** Journal (android.util.Log + fichier sync.log en production). */
interface SyncLog {
    fun d(tag: String, msg: String)
    fun i(tag: String, msg: String)
    fun e(tag: String, msg: String, tr: Throwable?)
    /** Une ligne "<elapsedRealtime> <message>" du journal de synchro (sync.log). */
    fun syncLog(line: String)
}
