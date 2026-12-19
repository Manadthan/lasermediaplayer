package io.github.manadthan.lmplight

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.extractor.ExtractorsFactory
import io.github.manadthan.lmplight.core.DriveBrowser
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.LightCounters
import io.github.manadthan.lmplight.core.LightStatsWindow
import io.github.manadthan.lmplight.core.VideoDecoderChoice
import io.github.manadthan.lmplight.mpeg2.Mpeg2DecoderException
import io.github.manadthan.lmplight.mpeg2.Mpeg2Stats
import io.github.manadthan.lmplight.mpeg2.Mpeg2VideoRenderer
import androidx.media3.exoplayer.RenderersFactory
import io.github.manadthan.lmpplus.stream.GoogleToken
import java.util.Locale

/**
 * FEAT-030a S1 / S5 — lecture de la vidéo d'un épisode (sans son) : ExoPlayer, source progressive maison
 * ([EpisodeDataSource] + [EpisodeExtractor]), image sur une `SurfaceView`. Journal : 1re image, une ligne
 * `Lecture bilan` toutes les ~25 s de lecture continue (compteurs `DecoderCounters`), total en fin de lecture.
 * FEAT-030a2 : décodeur choisi par [VideoDecoderChoice] — MediaCodec (renderers par défaut, `SurfaceView`) ou
 * décodeur intégré ([Mpeg2VideoRenderer], `VideoDecoderGLSurfaceView`) ; `Lecture bilan` ajoute `décodeur=`, le temps
 * de décodage par image (médiane, p95) et `erreurs_décodage=`.
 */
@UnstableApi
class EpisodePlayer(
    context: Context,
    private val surface: SurfaceView,
    private val label: String,
    private val choice: VideoDecoderChoice,
    private val listener: Listener,
) {
    interface Listener {
        fun onError(message: String)
        fun onEnded()
    }

    private val main = Handler(Looper.getMainLooper())
    private val net = NetCounter()
    private val window = LightStatsWindow(decoder = choice.kind)
    private val mpeg2 = Mpeg2Stats().takeIf { choice is VideoDecoderChoice.Integrated }
    private var startedAt = 0L
    private var firstFrameLogged = false
    private var released = false

    val player: ExoPlayer = (if (mpeg2 != null) ExoPlayer.Builder(context, RenderersFactory { handler, video, _, _, _ ->
            arrayOf(Mpeg2VideoRenderer(handler, video, THREADS, mpeg2))
        }) else ExoPlayer.Builder(context))
        // tampon généreux : flux non optimisé (FEAT-030c), Wi-Fi variable ; démarrage après 2,5 s en mémoire
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(20_000, 60_000, 2_500, 5_000).build())
        .build()

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            if (player.isPlaying) sample()?.let { LightLog.i(it.line()) }
            main.postDelayed(this, 1_000)
        }
    }

    private fun counters(): LightCounters? {
        val c = player.videoDecoderCounters ?: return null
        c.ensureUpdated()
        val skipped = c.skippedOutputBufferCount.toLong()
        val dropped = c.droppedBufferCount.toLong()
        val rendered = c.renderedOutputBufferCount.toLong()
        return LightCounters(rendered + dropped + skipped, rendered, dropped, skipped, net.bytes.get(),
            mpeg2?.errors ?: 0, mpeg2?.times?.snapshot())
    }

    private fun sample() = counters()?.let { window.sample(SystemClock.elapsedRealtime(), it) }

    fun play(timeline: EpisodeTimeline, mediaUrl: String, token: GoogleToken, openMs: Long) {
        startedAt = SystemClock.elapsedRealtime() - openMs
        val dataSource = DataSource.Factory { EpisodeDataSource(timeline, mediaUrl, token, net) }
        val extractors = ExtractorsFactory { arrayOf(EpisodeExtractor(timeline)) }
        val source = ProgressiveMediaSource.Factory(dataSource, extractors)
            .setContinueLoadingCheckIntervalBytes(256 * 1024)
            .createMediaSource(MediaItem.fromUri("lmplight://episode"))
        player.setVideoSurfaceView(surface)
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                if (firstFrameLogged) return
                firstFrameLogged = true
                LightLog.i("Lecture 1re image $label en ${SystemClock.elapsedRealtime() - startedAt} ms (depuis le choix de l'épisode)")
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) sample() else { sample(); window.reset() }
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && !firstFrameLogged)
                    LightLog.i("Lecture prête $label en ${SystemClock.elapsedRealtime() - startedAt} ms")
                if (state == Player.STATE_ENDED) { logTotal(); listener.onEnded() }
            }

            override fun onPlayerError(error: PlaybackException) {
                val msg = message(error)
                LightLog.e("Lecture erreur $label : ${error.errorCodeName} — $msg")
                sample(); window.reset()
                listener.onError(msg)
            }
        })
        player.setMediaSource(source)
        player.playWhenReady = true
        player.prepare()
        LightLog.i(String.format(Locale.ROOT, "Lecture début %s durée=%.1f s cellules=%d secteurs=%d", label,
            timeline.duration / 90_000.0, timeline.cells.size, timeline.totalSectors))
        LightLog.i("Lecture ${choice.log}" + if (mpeg2 != null) " threads=$THREADS" else "")
        main.postDelayed(tick, 1_000)
    }

    fun togglePause() { player.playWhenReady = !player.playWhenReady }

    /** S4 : Réessayer reprend à la position courante (source « seekable »). */
    fun retry() { player.prepare(); player.playWhenReady = true }

    private var totalLogged = false
    private fun logTotal() {
        if (totalLogged) return
        totalLogged = true
        sample()
        window.total()?.let { LightLog.i(it.line("Lecture bilan total") + " position=${player.currentPosition / 1000} s") }
    }

    fun release() {
        if (released) return
        logTotal()
        released = true
        main.removeCallbacks(tick)
        player.release()
    }

    companion object {
        /** Threads de décodage (tranches) du décodeur intégré (FEAT-030a2 Q4). */
        const val THREADS = 2

        /** Cause lisible d'une erreur de lecture (S4) : Drive, réseau, sinon le code Media3. */
        fun message(e: PlaybackException): String {
            var c: Throwable? = e.cause
            while (c != null) {
                if (c is io.github.manadthan.lmpplus.stream.DriveException) return DriveBrowser.message(c)
                if (c is Mpeg2DecoderException) return "Décodeur intégré indisponible (${c.message})."
                if (c is HttpDataSource.HttpDataSourceException && c !is HttpDataSource.InvalidResponseCodeException)
                    return "Réseau indisponible (${c.cause?.javaClass?.simpleName ?: "connexion"})."
                if (c is java.net.UnknownHostException || c is java.net.SocketTimeoutException || c is java.net.ConnectException)
                    return "Réseau indisponible (${c.javaClass.simpleName})."
                c = c.cause
            }
            return "Erreur de lecture (${e.errorCodeName})."
        }
    }
}
