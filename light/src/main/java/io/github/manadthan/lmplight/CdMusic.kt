package io.github.manadthan.lmplight

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.ParserException
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.audio.DefaultAudioTrackBufferSizeProvider
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flac.FlacExtractor
import io.github.manadthan.lmplight.core.CdDisc
import io.github.manadthan.lmplight.core.CdQueue
import io.github.manadthan.lmplight.core.CdResumeStore
import io.github.manadthan.lmplight.core.CdRetry
import io.github.manadthan.lmplight.core.DriveBrowser
import io.github.manadthan.lmpplus.stream.GoogleToken
import java.util.concurrent.ConcurrentHashMap

/**
 * FEAT-061 S3 à S7 — le CD en cours d'écoute : un par processus, indépendant de l'écran affiché ([CdService] le garde en vie
 * écran éteint). Une seule liste de lecture pour tout le CD : la piste suivante est préparée pendant la précédente, sans
 * blanc ajouté. Fil principal seulement.
 */
@UnstableApi
@SuppressLint("StaticFieldLeak")   // contexte de l'application, pas d'une activité
object CdMusic {
    fun interface Listener { fun onCdChanged() }

    /** Musique devant la lecture : une coupure de 30 s ne s'entend pas (FLAC de CD : environ 0,1 Mo/s). */
    private const val BUFFER_MS = 120_000
    private const val BUFFER_BYTES = 24 * 1024 * 1024
    private const val SAVE_MS = 5_000L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<Listener>()
    private var app: Context? = null
    private var store: CdResumeStore? = null
    private var player: ExoPlayer? = null
    private var queue: CdQueue? = null
    /** Dernière erreur de chargement par fichier : dit quelle piste a échoué, la suivante étant préparée d'avance. */
    private val loadErrors = ConcurrentHashMap<String, Throwable>()

    var disc: CdDisc? = null; private set
    /** Pochette de la notification (réduite). */
    var art: Bitmap? = null; private set
    /** S6 — cause de l'arrêt ; [retry] reprend au même endroit. */
    var error: String? = null; private set

    /** Piste en cours (rang dans le CD). */
    val track: Int? get() = player?.let { queue?.trackAt(it.currentMediaItemIndex) }
    val playing: Boolean get() = player?.playWhenReady == true && error == null
    val buffering: Boolean get() = playing && player?.playbackState == Player.STATE_BUFFERING
    val positionMs: Long get() = player?.currentPosition ?: 0
    val durationMs: Long get() = player?.duration?.takeIf { it > 0 } ?: disc?.tracks?.getOrNull(track ?: -1)?.durationMs ?: 0

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }
    private fun changed() = listeners.toList().forEach { it.onCdChanged() }

    fun isCurrent(d: CdDisc) = disc?.id == d.id

    private val saver = object : Runnable {
        override fun run() {
            if (!playing) return
            save()
            main.postDelayed(this, SAVE_MS)
        }
    }

    private fun save() {
        val d = disc ?: return
        val t = track ?: return
        if (player?.playbackState != Player.STATE_ENDED) store?.save(d, t, positionMs)
    }

    /** Lance [d] à la piste [from] (ou la première présente après elle). */
    fun play(context: Context, token: GoogleToken, resume: CdResumeStore, d: CdDisc, from: Int, positionMs: Long = 0) {
        val q = queue
        val current = player
        if (current != null && q != null && disc == d && error == null) {
            val pos = q.startAt(from) ?: return
            current.seekTo(pos, if (q.trackAt(pos) == from) positionMs else 0)
            current.playWhenReady = true
            changed()
            return
        }
        release()
        val nq = CdQueue(d)
        val start = nq.startAt(from) ?: return
        app = context.applicationContext
        store = resume
        if (disc?.id != d.id) art = null
        disc = d
        queue = nq
        val p = ExoPlayer.Builder(app!!, audioOnly(app!!))
            .setLoadControl(DefaultLoadControl.Builder()
                .setBufferDurationsMs(BUFFER_MS, BUFFER_MS, 1_000, 5_000)
                .setTargetBufferBytes(BUFFER_BYTES).build())
            .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(), true)
            .setHandleAudioBecomingNoisy(true)                     // S4 : casque débranché → pause
            .setWakeMode(C.WAKE_MODE_NETWORK)                      // écran éteint : processeur et Wi-Fi gardés pendant la lecture
            .experimentalSetDynamicSchedulingEnabled(false)
            .build()
        player = p
        p.addListener(object : Player.Listener {
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (player !== p) return
                LightLog.i("CD : ${if (playWhenReady) "lecture" else "pause"} (raison $reason)")
                if (playWhenReady) { startService(); main.removeCallbacks(saver); main.post(saver) } else save()
                changed()
            }
            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                if (player !== p) return
                LightLog.i("CD : piste ${(track ?: -1) + 1} sur ${d.tracks.size} (raison $reason)")
                save()
                changed()
            }
            override fun onPlaybackStateChanged(playbackState: Int) {
                if (player !== p) return
                if (playbackState == Player.STATE_ENDED && error == null) main.post { if (player === p) finished() }
                changed()
            }
            override fun onPlayerError(e: PlaybackException) { if (player === p) failed(e) }
        })
        p.setMediaSources((0 until nq.size).map { source(token, d.tracks[nq.trackAt(it)!!].file!!.key) }, start,
            if (nq.trackAt(start) == from) positionMs else 0)
        LightLog.i("CD : ${d.tracks.size} pistes, ${nq.size} présentes, départ piste ${nq.trackAt(start)!! + 1}")
        p.prepare()
        p.playWhenReady = true
    }

    /** Son seul ; tampon de sortie d'au moins 1 s : le décodeur est refait à chaque piste, le son continue pendant ce temps. */
    private fun audioOnly(context: Context) = RenderersFactory { handler, _, audio, _, _ ->
        val sink = DefaultAudioSink.Builder(context)
            .setAudioTrackBufferSizeProvider(DefaultAudioTrackBufferSizeProvider.Builder()
                .setMinPcmBufferDurationUs(1_000_000).setMaxPcmBufferDurationUs(1_500_000).build())
            .build()
        arrayOf<Renderer>(MediaCodecAudioRenderer(context, MediaCodecSelector.DEFAULT, handler, audio, sink))
    }

    private val net = NetCounter()

    private fun source(token: GoogleToken, key: String): MediaSource {
        val url = "https://www.googleapis.com/drive/v3/files/$key?alt=media"
        return ProgressiveMediaSource.Factory(DataSource.Factory { DriveFileDataSource(url, token, net) }, ExtractorsFactory { arrayOf(FlacExtractor()) })
            .setLoadErrorHandlingPolicy(object : DefaultLoadErrorHandlingPolicy() {
                override fun getMinimumLoadableRetryCount(dataType: Int) = CdRetry.ATTEMPTS
                override fun getRetryDelayMsFor(info: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
                    loadErrors[key] = info.exception
                    if (info.exception is ParserException) return C.TIME_UNSET
                    LightLog.w("CD : essai ${info.errorCount}, ${DriveBrowser.message(info.exception)}")
                    return CdRetry.delayMs(info.errorCount, info.exception) ?: C.TIME_UNSET
                }
            })
            .createMediaSource(MediaItem.Builder().setUri(url).setMediaId(key).build())
    }

    /** S6 / S7 — piste perdue ou illisible : retirée, la musique continue ; réseau ou compte : message, position gardée. */
    private fun failed(e: PlaybackException) {
        val p = player ?: return
        val q = queue ?: return
        val now = p.currentMediaItemIndex
        fun causeAt(pos: Int) = q.trackAt(pos)?.let { disc?.tracks?.get(it)?.file?.key }?.let(loadErrors::get)
        fun skips(t: Throwable?) = t != null && (t is ParserException || CdRetry.isLost(t))
        val fromSource = (e as? ExoPlaybackException)?.type == ExoPlaybackException.TYPE_SOURCE
        val bad = when {
            e.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED -> now
            !fromSource -> null                                    // sortie audio, décodeur absent : pas la faute de la piste
            skips(causeAt(now)) -> now
            skips(causeAt(now + 1)) -> now + 1                     // préparée d'avance
            else -> null
        }
        if (bad != null) {
            LightLog.w("CD : piste ${(q.trackAt(bad) ?: -1) + 1} illisible, sautée (${e.errorCodeName})")
            val keep = if (bad == now) 0 else p.currentPosition
            val follow = q.remove(bad)
            val to = if (bad == now) follow else now
            if (to == null) return finished()
            p.removeMediaItem(bad)
            p.seekTo(to, keep)
            p.prepare()
            changed()
            return
        }
        save()
        val cause = (if (fromSource) causeAt(now) ?: causeAt(now + 1) else null) ?: e.cause ?: e
        error = DriveBrowser.message(cause)
        LightLog.e("CD : arrêt, $error (${e.errorCodeName})")
        p.playWhenReady = false
        changed()
    }

    fun retry() {
        val p = player ?: return
        error = null
        loadErrors.clear()
        p.prepare()                                                // position gardée par le lecteur
        p.playWhenReady = true
        changed()
    }

    fun toggle() { if (error != null) retry() else player?.let { it.playWhenReady = !it.playWhenReady } }
    fun resume() { if (error != null) retry() else player?.playWhenReady = true }
    fun pause() { player?.playWhenReady = false }
    fun seek(ms: Long) { player?.seekTo(ms); save(); changed() }

    fun next() {
        val p = player ?: return
        queue?.next(p.currentMediaItemIndex)?.let { p.seekTo(it, 0) }
    }

    fun previous() {
        val p = player ?: return
        queue?.previous(p.currentMediaItemIndex, p.currentPosition)?.let { p.seekTo(it, 0) }
        changed()
    }

    fun setArt(d: CdDisc, b: Bitmap) {
        if (!isCurrent(d) || art != null) return
        val k = 320f / maxOf(b.width, b.height)
        art = if (k >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
        changed()
    }

    private fun finished() {
        LightLog.i("CD : terminé")
        disc?.let { store?.clear(it) }
        close()
    }

    /** S4 — un épisode ou un menu DVD démarre, ou l'utilisateur ferme la notification : position gardée. */
    fun stop() {
        if (player == null) return
        save()
        LightLog.i("CD : arrêt")
        close()
    }

    private fun close() {
        release()
        disc = null; art = null
        changed()
    }

    private fun release() {
        main.removeCallbacks(saver)
        val p = player
        player = null; queue = null; error = null
        loadErrors.clear()
        p?.release()
    }

    private fun startService() {
        val c = app ?: return
        // Android 12+ peut refuser depuis l'arrière-plan : la musique joue quand même tant que le processus vit
        runCatching { c.startForegroundService(CdService.intent(c)) }.onFailure { LightLog.w("CD : service refusé (${it.javaClass.simpleName})") }
    }
}
