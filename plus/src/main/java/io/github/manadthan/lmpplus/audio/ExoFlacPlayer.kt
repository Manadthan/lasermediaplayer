package io.github.manadthan.lmpplus.audio

import android.net.Uri
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import io.github.manadthan.lmpplus.audio.port.FlacPlayer
import io.github.manadthan.lmpplus.audio.port.MediaItem
import io.github.manadthan.lmpplus.audio.port.PlaybackParameters
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.PlaybackParameters as ExoPlaybackParameters

/** [FlacPlayer] sur Media3 ExoPlayer : simple transcription, aucune logique. */
internal class ExoFlacPlayer(private val exo: ExoPlayer) : FlacPlayer {
    override val playbackState get() = exo.playbackState
    override val isPlaying get() = exo.isPlaying
    override val currentPosition get() = exo.currentPosition
    override val bufferedPosition get() = exo.bufferedPosition
    override var playWhenReady
        get() = exo.playWhenReady
        set(value) { exo.playWhenReady = value }
    override var playbackParameters: PlaybackParameters
        get() = exo.playbackParameters.let { PlaybackParameters(it.speed, it.pitch) }
        set(value) { exo.playbackParameters = ExoPlaybackParameters(value.speed, value.pitch) }

    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) =
        exo.setMediaItem(ExoMediaItem.fromUri(Uri.parse(mediaItem.uri)), startPositionMs)
    override fun prepare() = exo.prepare()
    override fun play() = exo.play()
    override fun pause() = exo.pause()
    override fun stop() = exo.stop()
    override fun seekTo(positionMs: Long) = exo.seekTo(positionMs)
    override fun release() = exo.release()

    override fun addListener(listener: FlacPlayer.Listener) {
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) = listener.onPlaybackStateChanged(playbackState)
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) = listener.onPositionDiscontinuity(oldPosition.positionMs, newPosition.positionMs, reason)
            override fun onPlayerError(error: PlaybackException) =
                listener.onPlayerError(FlacPlayer.Error(error.message, error.errorCodeName, error))
        })
        exo.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioUnderrun(
                eventTime: AnalyticsListener.EventTime,
                bufferSize: Int,
                bufferSizeMs: Long,
                elapsedSinceLastFeedMs: Long,
            ) = listener.onAudioUnderrun(bufferSizeMs, elapsedSinceLastFeedMs)
        })
    }
}
