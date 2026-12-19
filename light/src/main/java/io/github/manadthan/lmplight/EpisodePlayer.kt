package io.github.manadthan.lmplight

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.SurfaceView
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flac.FlacExtractor
import io.github.manadthan.lmplight.core.DriveBrowser
import io.github.manadthan.lmplight.core.EpisodeChapters
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.EpisodeTrack
import io.github.manadthan.lmplight.core.FlacTimeMap
import io.github.manadthan.lmplight.core.JumpKind
import io.github.manadthan.lmplight.core.JumpLog
import io.github.manadthan.lmplight.core.LightCounters
import io.github.manadthan.lmplight.core.LightStatsWindow
import io.github.manadthan.lmplight.core.VideoDecoderChoice
import io.github.manadthan.lmplight.mpeg2.Mpeg2DecoderException
import io.github.manadthan.lmplight.mpeg2.Mpeg2Stats
import io.github.manadthan.lmpplus.stream.GoogleToken
import java.io.IOException
import java.util.Locale

/** FEAT-030b S8 — erreur de lecture du FLAC d'une piste (Drive, réseau) : porte le nom du fichier. */
class FlacSourceException(val fileName: String, cause: Throwable) : IOException(cause)

/** FEAT-030b — la source FLAC d'une piste : erreurs de Drive / du réseau portées par [FlacSourceException] (S8). */
@UnstableApi
class FlacDataSource(url: String, token: GoogleToken, net: NetCounter, private val name: String) : DataSource {
    private val inner = DriveFileDataSource(url, token, net)
    override fun open(dataSpec: DataSpec): Long =
        try { inner.open(dataSpec) } catch (e: IOException) { throw FlacSourceException(name, e) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        try { inner.read(buffer, offset, length) } catch (e: IOException) { throw FlacSourceException(name, e) }
    override fun close() = inner.close()
    override fun getUri(): Uri? = inner.uri
    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)
}

/**
 * FEAT-030a S1 / S5 — lecture d'un épisode : ExoPlayer, source progressive maison ([EpisodeDataSource] +
 * [EpisodeExtractor]), image sur une `SurfaceView`. Journal : 1re image, une ligne `Lecture bilan` toutes les ~25 s de
 * lecture continue (compteurs `DecoderCounters`), total en fin de lecture.
 * FEAT-030a2 : décodeur choisi par [VideoDecoderChoice] — MediaCodec ou décodeur intégré ; `Lecture bilan` ajoute
 * `décodeur=`, le temps de décodage par image et `erreurs_décodage=`.
 * FEAT-030b : une seule chaîne de lecture, horloge = son de la piste FLAC (`MergingMediaSource` vidéo + FLAC lu par
 * plages, extracteur FLAC de Media3, décodage MediaCodec `audio/flac`) ; les images sont horodatées sur l'axe du FLAC
 * (catalogue appliqué à l'image, jamais au son : pas de changement de vitesse ni de recalage). Le FLAC est coupé à la fin
 * de la vidéo (S6) ; s'il est plus court, la vidéo continue en silence. Positions exposées sur l'axe de la vidéo.
 * Journal : `Synchro bilan` toutes les ~25 s (écart image / son), une ligne par saut (`Saut … terminé en … ms`).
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
        /** [flacFailed] : l'erreur vient du FLAC de la piste (S8, l'autre piste reste proposée). */
        fun onError(message: String, flacFailed: Boolean)
        fun onEnded()
    }

    private val main = Handler(Looper.getMainLooper())
    private val net = NetCounter()
    private val window = LightStatsWindow(decoder = choice.kind)
    private val mpeg2 = Mpeg2Stats().takeIf { choice is VideoDecoderChoice.Integrated }
    private val probe = SyncProbe()
    private var startedAt = 0L
    private var firstFrameLogged = false
    private var released = false

    private lateinit var timeline: EpisodeTimeline
    private lateinit var isoUrl: String
    private lateinit var token: GoogleToken
    lateinit var chapters: EpisodeChapters; private set
    var track: EpisodeTrack? = null; private set
    private var map = FlacTimeMap(null)

    /** Saut en cours : type, positions (axe vidéo), début ; terminé à la 1re image jouée avec le son. */
    private class Jump(val kind: JumpKind, val fromMs: Long, val toMs: Long, val t0: Long) { var frame = false }
    private var jump: Jump? = null
    private var syncSeconds = 0

    val player: ExoPlayer = ExoPlayer.Builder(context, LightRenderersFactory(context, probe, mpeg2, THREADS))
        // tampon généreux : flux non optimisé (FEAT-030c), Wi-Fi variable ; démarrage après 2,5 s en mémoire
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(20_000, 60_000, 2_500, 5_000).build())
        // piège media3 ≥ 1.11 (Plus, APK 209-222) : ordonnancement dynamique désactivé
        .experimentalSetDynamicSchedulingEnabled(false)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .build()

    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            if (player.isPlaying) {
                sample()?.let { LightLog.i(it.line()) }
                if (++syncSeconds >= SYNC_WINDOW_S) logSync()
            }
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

    private fun logSync(prefix: String = "Synchro bilan") {
        val s = syncSeconds
        syncSeconds = 0
        val w = probe.stats.take() ?: return
        LightLog.i(w.line(s.toDouble(), track?.id ?: "aucune", map.offsetAt(positionMs), prefix))
    }

    /** Position courante sur l'axe de la vidéo (ms). */
    val positionMs: Long get() = map.toVideoMs(player.currentPosition.coerceAtLeast(0))

    val durationMs: Long get() = if (::chapters.isInitialized) chapters.durationMs else 0

    private fun source(t: EpisodeTrack): MediaSource {
        val m = FlacTimeMap(t.track)
        val video = ProgressiveMediaSource.Factory(DataSource.Factory { EpisodeDataSource(timeline, isoUrl, token, net) },
                ExtractorsFactory { arrayOf(EpisodeExtractor(timeline, m, probe.skips)) })
            .setContinueLoadingCheckIntervalBytes(256 * 1024)
            .createMediaSource(MediaItem.fromUri("lmplight://episode"))
        val flacUrl = "https://www.googleapis.com/drive/v3/files/${t.file.key}?alt=media"
        val flac = ProgressiveMediaSource.Factory(DataSource.Factory { FlacDataSource(flacUrl, token, net, t.file.name) },
                ExtractorsFactory { arrayOf(FlacExtractor()) })
            .createMediaSource(MediaItem.fromUri("lmplight://flac/${t.id}"))
        // S6 : le son s'arrête avec la dernière image (FLAC plus long) ; plus court : silence jusqu'à la fin de la vidéo
        val clipped = ClippingMediaSource.Builder(flac)
            .setEndPositionUs(m.toFlacUs(timeline.duration * 100 / 9))
            .setEnableInitialDiscontinuity(false)
            .build()
        return MergingMediaSource(video, clipped)
    }

    fun play(timeline: EpisodeTimeline, chapters: EpisodeChapters, mediaUrl: String, token: GoogleToken, track: EpisodeTrack,
             startMs: Long, openMs: Long) {
        this.timeline = timeline
        this.chapters = chapters
        this.isoUrl = mediaUrl
        this.token = token
        startedAt = SystemClock.elapsedRealtime() - openMs
        player.setVideoSurfaceView(surface)
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                jump?.frame = true
                maybeEndJump()
                if (firstFrameLogged) return
                firstFrameLogged = true
                LightLog.i("Lecture 1re image $label en ${SystemClock.elapsedRealtime() - startedAt} ms (depuis le choix de l'épisode)")
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) sample() else { sample(); window.reset() }
                maybeEndJump()
            }

            override fun onPlaybackStateChanged(state: Int) {
                if (state == Player.STATE_READY && !firstFrameLogged)
                    LightLog.i("Lecture prête $label en ${SystemClock.elapsedRealtime() - startedAt} ms")
                if (state == Player.STATE_READY) maybeEndJump()
                if (state == Player.STATE_ENDED) { logTotal(); listener.onEnded() }
            }

            override fun onPlayerError(error: PlaybackException) {
                val (cause, flac) = message(error)
                val msg = if (flac && !cause.startsWith("FLAC illisible :")) "FLAC illisible : ${track?.file?.name} — $cause" else cause
                LightLog.e("Lecture erreur $label : ${error.errorCodeName} — $msg")
                sample(); window.reset()
                jump = null
                listener.onError(msg, flac)
            }
        })
        LightLog.i(String.format(Locale.ROOT, "Lecture début %s durée=%.1f s cellules=%d secteurs=%d", label,
            timeline.duration / 90_000.0, timeline.cells.size, timeline.totalSectors))
        LightLog.i("Lecture ${choice.log}" + if (mpeg2 != null) " threads=$THREADS" else "")
        start(track, startMs, if (startMs > 0) JumpKind.RESUME else null)
        player.playWhenReady = true
        main.postDelayed(tick, 1_000)
    }

    /** (Re)construit la chaîne pour [t] et la démarre à [videoMs] (axe vidéo). */
    private fun start(t: EpisodeTrack, videoMs: Long, kind: JumpKind?) {
        val from = if (track != null) positionMs else 0L
        track = t
        map = FlacTimeMap(t.track)
        probe.skips.clear(); probe.stats.clear(); syncSeconds = 0
        LightLog.i("Piste ${t.id} « ${t.track.label} » " +
            (if (t.fromCatalog) "catalogue" else "nom de fichier, décalage 0 (hors catalogue)") +
            " décalage=${t.track.offsetMs} ms paliers=${map.steps.size} rate=${t.track.rateFactor}")
        jump = kind?.let { Jump(it, from, videoMs, SystemClock.elapsedRealtime()) }
        player.setMediaSource(source(t), map.flacMs(videoMs))
        player.prepare()
    }

    private fun maybeEndJump() {
        val j = jump ?: return
        if (!j.frame || player.playbackState != Player.STATE_READY || (player.playWhenReady && !player.isPlaying)) return
        jump = null
        LightLog.i(JumpLog.line(j.kind, j.fromMs, j.toMs, SystemClock.elapsedRealtime() - j.t0) + " piste=${track?.id}")
    }

    /** S3 — saut à [videoMs] (axe vidéo) ; « terminé » quand une image et le son sont joués ensemble. */
    fun seekTo(videoMs: Long, kind: JumpKind) {
        val to = videoMs.coerceIn(0, durationMs)
        jump = Jump(kind, positionMs, to, SystemClock.elapsedRealtime())
        probe.stats.clear(); syncSeconds = 0
        player.seekTo(map.flacMs(to))
    }

    /** S2 — changement de piste à la même position (chaîne reconstruite : horodatages des images propres à la piste). */
    fun switchTrack(t: EpisodeTrack) {
        if (t.id == track?.id) return
        val pos = positionMs
        logSync()
        start(t, pos, JumpKind.TRACK)
    }

    fun togglePause() { player.playWhenReady = !player.playWhenReady }

    val isPlaying: Boolean get() = player.playWhenReady

    /** S4 : Réessayer reprend à la position courante (source « seekable »). */
    fun retry() { player.prepare(); player.playWhenReady = true }

    /** S8 : rejouer avec une autre piste après une erreur du FLAC. */
    fun retryWith(t: EpisodeTrack) {
        val pos = positionMs
        start(t, pos, JumpKind.TRACK)
        player.playWhenReady = true
    }

    private var totalLogged = false
    private fun logTotal() {
        if (totalLogged) return
        totalLogged = true
        sample()
        logSync()
        window.total()?.let { LightLog.i(it.line("Lecture bilan total") + " position=${positionMs / 1000} s") }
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
        const val SYNC_WINDOW_S = 25

        /** Cause lisible d'une erreur de lecture (S4, S8) et si elle vient du FLAC : Drive, réseau, FLAC, sinon le code. */
        fun message(e: PlaybackException): Pair<String, Boolean> {
            var c: Throwable? = e.cause
            while (c != null) {
                if (c is FlacSourceException) return "FLAC illisible : ${c.fileName} — ${DriveBrowser.message(c.cause ?: c)}" to true
                if (c is UnrecognizedInputFormatException || c is ParserException || c is java.io.EOFException)
                    return "fichier tronqué, corrompu ou pas un FLAC (${c.javaClass.simpleName})." to true
                if (c is io.github.manadthan.lmpplus.stream.DriveException) return DriveBrowser.message(c) to false
                if (c is Mpeg2DecoderException) return "Décodeur intégré indisponible (${c.message})." to false
                if (c is HttpDataSource.HttpDataSourceException && c !is HttpDataSource.InvalidResponseCodeException)
                    return "Réseau indisponible (${c.cause?.javaClass?.simpleName ?: "connexion"})." to false
                if (c is java.net.UnknownHostException || c is java.net.SocketTimeoutException || c is java.net.ConnectException)
                    return "Réseau indisponible (${c.javaClass.simpleName})." to false
                c = c.cause
            }
            return "Erreur de lecture (${e.errorCodeName})." to false
        }
    }
}
