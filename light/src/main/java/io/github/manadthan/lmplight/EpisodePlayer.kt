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
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.ClippingMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.flac.FlacExtractor
import io.github.manadthan.lmplight.core.DriveBrowser
import io.github.manadthan.lmplight.core.EpisodeChapters
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.EpisodeTrack
import io.github.manadthan.lmplight.core.FlacClock
import io.github.manadthan.lmplight.core.FlacDiskCache
import io.github.manadthan.lmplight.core.FlacTimeMap
import io.github.manadthan.lmplight.core.BufferGate
import io.github.manadthan.lmplight.core.DriveRangeFetcher
import io.github.manadthan.lmplight.core.EpisodeRangeFetcher
import io.github.manadthan.lmplight.core.FileRangeFetcher
import io.github.manadthan.lmplight.core.FluxEngine
import io.github.manadthan.lmplight.core.FluxException
import io.github.manadthan.lmplight.core.FluxPolicy
import io.github.manadthan.lmplight.core.FluxRunner
import io.github.manadthan.lmplight.core.FluxStream
import io.github.manadthan.lmplight.core.RamStorage
import io.github.manadthan.lmplight.core.RangeFetcher
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmplight.core.SeekMethod
import io.github.manadthan.lmplight.core.SequenceInfo
import io.github.manadthan.lmplight.core.JumpKind
import io.github.manadthan.lmplight.core.JumpLog
import io.github.manadthan.lmplight.core.LightCounters
import io.github.manadthan.lmplight.core.LightStatsWindow
import io.github.manadthan.lmplight.core.VideoDecoderChoice
import io.github.manadthan.lmplight.mpeg2.Mpeg2DecoderException
import io.github.manadthan.lmplight.mpeg2.Mpeg2Stats
import io.github.manadthan.lmpplus.stream.GoogleToken
import java.io.File
import java.io.IOException
import java.util.Locale

/** FEAT-030b S8 — erreur de lecture du FLAC d'une piste (Drive, réseau) : porte le nom du fichier. */
class FlacSourceException(val fileName: String, cause: Throwable) : IOException(cause)

/**
 * FEAT-030b — la source FLAC d'une piste : erreurs de lecture portées par [FlacSourceException] (S8). FEAT-030c : les
 * octets viennent du flux 1 de [FluxRunner] ; les erreurs réseau / Drive ([FluxException]) passent telles quelles
 * (messages S5 / S6, « Réessayer »).
 */
@UnstableApi
class FlacDataSource(
    runner: FluxRunner,
    private val name: String,
    onOpen: ((Int) -> Unit)? = null,
    onRead: ((Int) -> Unit)? = null,
) : DataSource {
    private val inner = FluxDataSource(runner, 1, onOpen, onRead)
    override fun open(dataSpec: DataSpec): Long =
        try { inner.open(dataSpec) } catch (e: FluxException) { throw e } catch (e: IOException) { throw FlacSourceException(name, e) }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        try { inner.read(buffer, offset, length) } catch (e: FluxException) { throw e } catch (e: IOException) { throw FlacSourceException(name, e) }
    override fun close() = inner.close()
    override fun getUri(): Uri? = inner.uri
    override fun addTransferListener(transferListener: TransferListener) = inner.addTransferListener(transferListener)
}

/**
 * FEAT-030b A10/A11 — laisse Media3 repartir dès [FluxPolicy.SEEK_START_MS] (800 ms) après un saut ou un changement
 * de piste, tout en gardant [FluxPolicy.START_AHEAD_MS] (2 s) au démarrage à 0:00 et [FluxPolicy.RESUME_MS] (10 s)
 * après une mise en mémoire (FEAT-030c Q1/Q2).
 */
@UnstableApi
internal class LightLoadControl(
    private val fastStart: () -> Boolean,
) : LoadControl {
    private val inner: DefaultLoadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(
            FluxPolicy.PLAYER_MIN_BUFFER_MS, FluxPolicy.PLAYER_MAX_BUFFER_MS,
            FluxPolicy.START_AHEAD_MS.toInt(), FluxPolicy.RESUME_MS.toInt(),
        )
        .setTargetBufferBytes(FluxPolicy.PLAYER_BUFFER_BYTES)
        .setPrioritizeTimeOverSizeThresholds(false)
        .build()

    override fun onPrepared(playerId: PlayerId) = inner.onPrepared(playerId)
    override fun onTracksSelected(parameters: LoadControl.Parameters, trackGroups: TrackGroupArray, trackSelections: Array<ExoTrackSelection?>) =
        inner.onTracksSelected(parameters, trackGroups, trackSelections)
    override fun onStopped(playerId: PlayerId) = inner.onStopped(playerId)
    override fun onReleased(playerId: PlayerId) = inner.onReleased(playerId)
    override fun getAllocator(playerId: PlayerId): Allocator = inner.getAllocator(playerId)
    override fun getBackBufferDurationUs(playerId: PlayerId): Long = inner.getBackBufferDurationUs(playerId)
    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean = inner.retainBackBufferFromKeyframe(playerId)
    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean = inner.shouldContinueLoading(parameters)
    override fun shouldContinuePreloading(playerId: PlayerId, timeline: Timeline, mediaPeriodId: MediaSource.MediaPeriodId, bufferedDurationUs: Long): Boolean =
        inner.shouldContinuePreloading(playerId, timeline, mediaPeriodId, bufferedDurationUs)

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        if (!parameters.rebuffering && fastStart() && parameters.bufferedDurationUs >= FluxPolicy.SEEK_START_MS * 1000L) {
            return true
        }
        return inner.shouldStartPlayback(parameters)
    }
}

/**
 * FEAT-030a S1 / S5 — lecture d'un épisode : ExoPlayer, source progressive maison ([FluxDataSource] +
 * [EpisodeExtractor]), image sur une `SurfaceView`. Journal : 1re image, une ligne `Lecture bilan` toutes les ~25 s de
 * lecture continue (compteurs `DecoderCounters`), total en fin de lecture.
 * FEAT-030a2 : décodeur choisi par [VideoDecoderChoice] — MediaCodec ou décodeur intégré ; `Lecture bilan` ajoute
 * `décodeur=`, le temps de décodage par image et `erreurs_décodage=`.
 * FEAT-030b : une seule chaîne de lecture, horloge = son de la piste FLAC (`MergingMediaSource` vidéo + FLAC lu par
 * plages, extracteur FLAC de Media3, décodage MediaCodec `audio/flac`) ; les images sont horodatées sur l'axe du FLAC
 * (catalogue appliqué à l'image, jamais au son : pas de changement de vitesse ni de recalage). Le FLAC est coupé à la fin
 * de la vidéo (S6) ; s'il est plus court, la vidéo continue en silence. Positions exposées sur l'axe de la vidéo.
 * Journal : `Synchro bilan` toutes les ~25 s (écart image / son), une ligne par saut (`Saut … terminé en … ms`).
 * FEAT-030c : flux optimisé — [FluxRunner] (blocs, plages exactes, anticipation dans la borne mémoire Q3, cache disque
 * des FLAC Q4, nouveaux essais Q6 / S5) ; tampon de Media3 réglé par [FluxPolicy] ; porte de mise en mémoire
 * [BufferGate] (Q1 / S3 : le lecteur entier s'arrête sous 2 s d'avance, repart à 10 s, « Mise en mémoire… n % ») ;
 * journal `Réseau démarrage` (1re image, octets lus avant) et `Réseau bilan` toutes les ~25 s (S7).
 */
@UnstableApi
class EpisodePlayer(
    private val context: Context,
    private val surface: SurfaceView,
    private val label: String,
    private val choice: VideoDecoderChoice,
    private val listener: Listener,
    /** FEAT-056 : film avec une VF FLAC (silences, son du DVD proposé à côté). */
    private val film: Boolean = false,
) {
    interface Listener {
        /**
         * [flacFailed] : l'erreur vient du FLAC de la piste (S8, l'autre piste reste proposée) ;
         * [reconnect] : accès Google révoqué (FEAT-030c S6, bouton « Se reconnecter »).
         */
        fun onError(message: String, flacFailed: Boolean, reconnect: Boolean)
        fun onEnded()
        /** FEAT-030c S3 / S5 — « Mise en mémoire… [percent] % » ; null : masquer. */
        fun onBuffering(percent: Int?)
        /** FEAT-068 S11 — l'appareil ne sait lire aucune piste de son ; [formats] : ceux du DVD. */
        fun onNoSound(formats: String) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val net = NetCounter()
    private val window = LightStatsWindow(decoder = choice.kind)
    private val mpeg2 = Mpeg2Stats().takeIf { choice is VideoDecoderChoice.Integrated }
    private val probe = SyncProbe()
    private var startedAt = 0L
    @Volatile private var firstFrameLogged = false
    private var released = false

    private lateinit var timeline: EpisodeTimeline
    private lateinit var isoUrl: String
    private lateinit var token: GoogleToken
    lateinit var chapters: EpisodeChapters; private set
    var track: EpisodeTrack? = null; private set
    var dvdAudioTracks: List<io.github.manadthan.lmplight.core.DvdAudioTrack> = emptyList(); private set
    var dvdAudioIndex: Int = 0; private set
    private var map = FlacTimeMap(null)
    /** FEAT-056 : piste du DVD à sélectionner dès que les pistes de la nouvelle chaîne sont connues. */
    private var pendingDvd = false
    @Volatile private var videoSequence: SequenceInfo? = null

    /** Saut en cours : type, positions (axe vidéo), début et étapes (réseau vidéo, GOP, FLAC, prêt, 1re image). */
    private class Jump(val kind: JumpKind, val fromMs: Long, val toMs: Long, val t0: Long) {
        var frame = false
        @Volatile var videoNetMs = -1L
        @Volatile var gopMs = -1L
        @Volatile var flacMs = -1L
        @Volatile var readyMs = -1L
        @Volatile var frameMs = -1L

        /** FEAT-050 S6 — 1re image affichée (µs, axe de lecture), façon dont l'endroit a été trouvé, lectures faites pour ça. */
        @Volatile var shownUs = -1L
        var method: SeekMethod? = null
        var reads = 0
        fun markShown(us: Long) { if (shownUs < 0) shownUs = us }
        /** Image d'avant le saut, encore dessinée après lui : plus proche du départ que de l'arrivée demandée. */
        fun isStale(videoMs: Long): Boolean = kotlin.math.abs(videoMs - fromMs) < kotlin.math.abs(videoMs - toMs)
        fun arrival(map: FlacTimeMap): String {
            val m = method ?: return ""
            val at = if (shownUs >= 0) map.toVideoMs(shownUs / 1000) else null
            return " arrivée=" + (at?.let { String.format(Locale.ROOT, "%.2fs écart=%+.2fs", it / 1000.0, (it - toMs) / 1000.0) } ?: "?") +
                " méthode=${m.log} lectures=$reads"
        }

        fun markVideoNet(now: Long) { if (videoNetMs < 0) videoNetMs = now - t0 }
        fun markGop(now: Long) { if (gopMs < 0) gopMs = now - t0 }
        fun markFlac(now: Long) { if (flacMs < 0) flacMs = now - t0 }
        fun markReady(now: Long) { if (readyMs < 0) readyMs = now - t0 }
        fun markFrame(now: Long) { if (frameMs < 0) frameMs = now - t0 }

        fun detail(): String = buildList {
            if (videoNetMs >= 0) add("vidéo_net=${videoNetMs}ms")
            if (gopMs >= 0) add("gop=${gopMs}ms")
            if (flacMs >= 0) add("flac=${flacMs}ms")
            if (readyMs >= 0) add("prêt=${readyMs}ms")
            if (frameMs >= 0) add("image=${frameMs}ms")
        }.joinToString(" ")
    }
    @Volatile private var jump: Jump? = null
    private var syncSeconds = 0

    /** FEAT-030c — flux de la piste en cours ; porte de mise en mémoire ; compteurs du `Réseau bilan`. */
    private var runner: FluxRunner? = null
    private val gate = BufferGate()
    private var userPlay = true
    private var netSeconds = 0
    private class NetMark(val bytes: Long, val requests: Int, val retries: Int, val stalls: Int, val stalledMs: Long)
    private var netMark = NetMark(0, 0, 0, 0, 0)
    private var netTotalSeconds = 0
    private var buffering: Int? = null
    private val loaded = Loaded()
    private val flacCache by lazy { FlacDiskCache(java.io.File(context.cacheDir, "flac")) }

    private val renderersFactory = LightRenderersFactory(context, probe, mpeg2, THREADS).also { it.silenceEdges.film = film }

    val player: ExoPlayer = ExoPlayer.Builder(context, renderersFactory)
        // FEAT-030c : Media3 garde 10-15 s (≤ 16 Mo, dans la borne Q3) ; la source à blocs anticipe au-delà ;
        // prêt dès 2 s (Q2), saut/piste dès 800 ms (FEAT-030b A10/A11), reprise après mise en mémoire à 10 s (Q1) ;
        // FEAT-048 : au démarrage et après un saut, l'image et le son ne partent qu'à 6 s d'avance ([BufferGate])
        .setLoadControl(LightLoadControl { jump != null })
        // piège media3 ≥ 1.11 (Plus, APK 209-222) : ordonnancement dynamique désactivé
        .experimentalSetDynamicSchedulingEnabled(false)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        // FEAT-043 S1 : pause automatique au débranchement casque filaire ou Bluetooth
        .setHandleAudioBecomingNoisy(true)
        .build()

    private var ticks = 0
    private val tick = object : Runnable {
        override fun run() {
            if (released) return
            gateTick()
            if (++ticks % (1000 / GATE_MS).toInt() == 0 && player.isPlaying) {
                sample()?.let { LightLog.i(it.line()) }
                if (++syncSeconds >= SYNC_WINDOW_S) logSync()
                if (++netSeconds >= FluxPolicy.NET_WINDOW_S) logNet()
            }
            main.postDelayed(this, GATE_MS)
        }
    }

    /** FEAT-048 — attente du départ (démarrage, saut) : origine du temps, 1re image affichée. */
    private class Depart(val t0: Long) { var imageMs = -1L }
    private var depart: Depart? = null
    /** Erreur montrée : la porte est au repos jusqu'à « Réessayer » ou un nouveau démarrage (message affiché une fois). */
    private var failed = false

    /** Pendant l'attente du départ, la porte est lue plus souvent : pas de retard quand les données sont déjà là. */
    private val departTick = object : Runnable {
        override fun run() {
            if (released || failed || !gate.starting) return
            gateTick()
            if (gate.starting) main.postDelayed(this, DEPART_TICK_MS)
        }
    }

    /** Retient le départ jusqu'à l'avance requise ; [t0] : origine du temps noté au journal. */
    private fun hold(t0: Long) {
        failed = false
        gate.restart(hold = true)
        depart = Depart(t0)
        player.playWhenReady = false
        main.removeCallbacks(departTick)
        main.postDelayed(departTick, DEPART_TICK_MS)
    }

    private fun logDepart(r: FluxRunner, ahead: Long) {
        val d = depart ?: return
        depart = null
        LightLog.i(String.format(Locale.ROOT, "Réseau départ en %d ms image=%s avance=%s requise=%.1f s débit=%s besoin=%.1f Mbit/s",
            SystemClock.elapsedRealtime() - d.t0, if (d.imageMs >= 0) "${d.imageMs} ms" else "?", aheadText(ahead),
            FluxPolicy.DEPART_MS / 1000.0, mbps(r), r.locked { it.needMbps() }))
    }

    /** FEAT-030c — positions au flux, avance, porte de mise en mémoire (toutes les 250 ms). */
    private fun gateTick() {
        val r = runner ?: return
        if (failed || pendingMs != null) return      // FEAT-050 : le lecteur est encore à l'ancienne position
        if (!userPlay) depart = null                 // pause pendant l'attente : temps de départ sans signification
        // tampon de Media3 de chaque flux : dernier échantillon chargé − position (axe du FLAC)
        val posUs = player.currentPosition.coerceAtLeast(0) * 1000
        if (track != null) r.buffered(loaded.bufferedMs(0, posUs), loaded.bufferedMs(1, posUs))
        else r.buffered(loaded.bufferedMs(0, posUs))
        val (ahead, complete) = r.locked { e ->
            if (e.streams.size > 1) minOf(e.aheadMs(0), e.aheadMs(1)) to (e.complete(0) && e.complete(1))
            else e.aheadMs(0) to e.complete(0)
        }
        val now = SystemClock.elapsedRealtime()
        val wasBuffering = gate.buffering
        val wasStarting = gate.starting
        val go = if (wasStarting) userPlay && gate.update(ahead, complete, now, ready = player.playbackState == Player.STATE_READY)
            else !userPlay || !firstFrameLogged || jump != null || gate.update(ahead, complete, now)
        if (wasStarting && !gate.starting) logDepart(r, ahead)
        if (wasBuffering && !gate.buffering)
            LightLog.i(String.format(Locale.ROOT, "Réseau reprise après mise en mémoire de %d ms avance=%.1f s position=%d s",
                gate.stalledMs - stalledBefore, ahead / 1000.0, positionMs / 1000))
        if (!wasBuffering && gate.buffering) {
            stalledBefore = gate.stalledMs
            LightLog.w(String.format(Locale.ROOT, "Réseau mise en mémoire avance=%.1f s débit=%s position=%d s", ahead / 1000.0, mbps(r), positionMs / 1000))
        }
        // S5 / S6 : pendant une mise en mémoire, une erreur définitive (ou 30 s sans réseau) est montrée tout de suite
        if (!gate.open || player.playbackState == Player.STATE_BUFFERING) r.failure()?.let { failNow(it); return }
        player.playWhenReady = userPlay && go
        // S3 : « Mise en mémoire… n % » (porte, ou Media3 lui-même à court de données)
        val show = if (!userPlay || !firstFrameLogged) null
            // départ retenu : message une fois l'image d'arrivée affichée (FEAT-048 S1)
            else if (gate.starting && jump?.frame != false) gate.percent(ahead)
            else if (gate.buffering) gate.percent(ahead)
            else if (player.playbackState == Player.STATE_BUFFERING && jump == null) gate.percent(if (ahead == Long.MAX_VALUE) 0 else ahead)
            else null
        if (show != buffering) { buffering = show; listener.onBuffering(show) }
    }
    private var stalledBefore = 0L

    /** FEAT-030c S5 / S6 — erreur du flux montrée sans attendre Media3 : lecteur arrêté, « Réessayer » reprend à la position. */
    private fun failNow(e: FluxException) {
        LightLog.e("Lecture erreur $label : ${e.kind} ${e.message} position=${positionMs / 1000} s")
        failed = true
        player.stop()
        sample(); window.reset()
        jump = null
        if (buffering != null) { buffering = null; listener.onBuffering(null) }
        listener.onError(e.userMessage, false, e.kind == FluxException.Kind.AUTH)
    }

    private fun mbps(r: FluxRunner) = r.mbps()?.let { String.format(Locale.ROOT, "%.1f Mbit/s", it) } ?: "?"

    private fun aheadText(ms: Long) = if (ms == Long.MAX_VALUE) "fin" else String.format(Locale.ROOT, "%.1f s", ms / 1000.0)

    /** S7 — `Réseau bilan` : débit mesuré, avance vidéo et FLAC, octets reçus, requêtes, nouveaux essais, mises en mémoire. */
    private fun logNet(prefix: String = "Réseau bilan") {
        val s = netSeconds
        netSeconds = 0
        val r = runner ?: return
        val line = r.locked { e ->
            val m = NetMark(net.bytes.get(), e.requests, e.retries, gate.stalls, gate.stalledMs + gate.current(SystemClock.elapsedRealtime()))
            val d = netMark
            netMark = m
            netTotalSeconds += s
            val flacAhead = if (e.streams.size > 1) aheadText(e.aheadMs(1)) else "dvd"
            String.format(Locale.ROOT, "%s %d s débit=%s avance_vidéo=%s avance_flac=%s reçus=%.1f Mo requêtes=%d nouveaux_essais=%d " +
                "mises_en_mémoire=%d (%d ms) mémoire=%d Mo cache_flac=%d Mo", prefix, s, mbps(r), aheadText(e.aheadMs(0)), flacAhead,
                (m.bytes - d.bytes) / 1e6, m.requests - d.requests, m.retries - d.retries, m.stalls - d.stalls, m.stalledMs - d.stalledMs,
                e.memoryBytes shr 20, flacCache.usedBytes() shr 20)
        }
        LightLog.i(line)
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
        LightLog.i(w.line(s.toDouble(), track?.id ?: dvdAudioTracks.getOrNull(dvdAudioIndex)?.label ?: "dvd", map.offsetAt(positionMs), prefix))
    }

    /** Position courante sur l'axe de la vidéo (ms). */
    val positionMs: Long get() = pendingMs ?: map.toVideoMs(player.currentPosition.coerceAtLeast(0))

    val durationMs: Long get() = if (::chapters.isInitialized) chapters.durationMs else 0

    private var localIsoFile: File? = null
    private var localMediaDir: File? = null
    private val localCloseables = ArrayList<AutoCloseable>()

    private fun flacStreamOf(t: EpisodeTrack): Pair<FluxStream, RangeFetcher> {
        val localFile = localMediaDir?.let { File(it, t.file.name.substringAfterLast('/')) }?.takeIf { it.isFile }
        if (localFile != null) {
            LightLog.i("Réseau FLAC ${t.id} lu hors-ligne (fichier local, aucune requête)")
            val fetcher = FileRangeFetcher(localFile).also { localCloseables += it }
            val flac = FluxStream("flac", localFile.length(), RamStorage(), FlacClock(localFile.length(), timeline.duration / 90))
            return flac to fetcher
        }
        val flacUrl = "https://www.googleapis.com/drive/v3/files/${t.file.key}?alt=media"
        val flacStore = flacCache.open(t.file.key, t.file.size)
        if (flacStore.wasComplete) LightLog.i("Réseau FLAC ${t.id} lu depuis le cache disque (aucune requête)")
        val flac = FluxStream("flac", t.file.size, flacStore, FlacClock(t.file.size, timeline.duration / 90))
        return flac to DriveRangeFetcher(flacUrl, token)
    }

    /** FEAT-030c / FEAT-034 / FEAT-035 — flux de la piste [t] (vidéo locale ou Drive + FLAC) ou flux VOB seul si [t] == null (audio du DVD). */
    private fun flux(t: EpisodeTrack?, initialVideoByte: Long? = null): FluxRunner {
        runner?.let { old -> logNet(); old.close() }
        val video = FluxStream("vidéo", timeline.totalSectors * SECTOR, RamStorage(), FluxStream.videoClock(timeline))
        val isoFetcher: RangeFetcher = localIsoFile?.let {
            LightLog.i("Lecture vidéo hors-ligne (FileRangeFetcher, aucune requête Drive)")
            FileRangeFetcher(it).also { f -> localCloseables += f }
        } ?: DriveRangeFetcher(isoUrl, token)
        val videoFetcher = EpisodeRangeFetcher(timeline, isoFetcher)
        val streams: List<FluxStream>
        val fetchers: List<RangeFetcher>
        if (t != null) {
            val (flac, flacFetcher) = flacStreamOf(t)
            streams = listOf(video, flac)
            fetchers = listOf(videoFetcher, flacFetcher)
        } else {
            streams = listOf(video)
            fetchers = listOf(videoFetcher)
        }
        val engine = FluxEngine(streams)
        if (initialVideoByte != null && initialVideoByte > 0) engine.reader(0, initialVideoByte.coerceIn(0, video.size))
        val r = FluxRunner(engine, fetchers, onBytes = { net.bytes.addAndGet(it) })
        runner = r
        netMark = NetMark(net.bytes.get(), 0, 0, gate.stalls, gate.stalledMs)
        return r
    }

    /** FEAT-037 — collecteur VOBSUB/SPU natif du DVD (alimenté par les secteurs VOB déjà lus, 0 octet réseau en plus). */
    var vobSubCollector: io.github.manadthan.lmplight.core.VobSubCollector? = null; private set

    private fun source(t: EpisodeTrack?, r: FluxRunner): MediaSource {
        val m = t?.timeMap() ?: FlacTimeMap(null)
        val dvdAudio = if (t == null) dvdAudioTracks else emptyList()
        val video = ProgressiveMediaSource.Factory(
                DataSource.Factory { FluxDataSource(r, 0, onRead = { jump?.markVideoNet(SystemClock.elapsedRealtime()) }) },
                ExtractorsFactory {
                    arrayOf(EpisodeExtractor(timeline, m, probe.skips, loaded, probe.flags,
                        initialSequence = videoSequence,
                        onSequenceSeen = { if (videoSequence == null) videoSequence = it },
                        onKeyFrame = { jump?.markGop(SystemClock.elapsedRealtime()) },
                        dvdAudioTracks = dvdAudio,
                        spuSink = vobSubCollector))
                })
            .setContinueLoadingCheckIntervalBytes(256 * 1024)
            .createMediaSource(MediaItem.fromUri("lmplight://episode"))
        if (t == null) return video
        val flac = ProgressiveMediaSource.Factory(
                DataSource.Factory { FlacDataSource(r, t.file.name) },
                ExtractorsFactory { arrayOf(LoadedExtractor(if (m.silences.isEmpty()) FlacExtractor() else SilenceExtractor(FlacExtractor(), m), loaded, 1) { jump?.markFlac(SystemClock.elapsedRealtime()) }) })
            .createMediaSource(MediaItem.fromUri("lmplight://flac/${t.id}"))
        // S6 : le son s'arrête avec la dernière image (FLAC plus long) ; plus court : silence jusqu'à la fin de la vidéo
        val clipped = ClippingMediaSource.Builder(flac)
            .setEndPositionUs(m.toFlacUs(timeline.duration * 100 / 9))
            .setEnableInitialDiscontinuity(false)
            .build()
        return MergingMediaSource(video, clipped)
    }

    fun play(timeline: EpisodeTimeline, chapters: EpisodeChapters, mediaUrl: String, token: GoogleToken, track: EpisodeTrack?,
             startMs: Long, openMs: Long, initialSequence: SequenceInfo? = null,
             dvdAudioTracks: List<io.github.manadthan.lmplight.core.DvdAudioTrack> = emptyList(),
             localIsoFile: File? = null, localMediaDir: File? = null,
             spuClut: IntArray = IntArray(16), hasDvdSpu: Boolean = false, dvdAudioIndex: Int? = null) {
        this.timeline = timeline
        this.chapters = chapters
        this.isoUrl = mediaUrl
        this.token = token
        this.videoSequence = initialSequence
        this.dvdAudioTracks = dvdAudioTracks.filter { it.codec.supported }
        this.dvdAudioIndex = dvdAudioIndex ?: 0
        // FEAT-104 : une piste choisie est toujours imposée, la première aussi (Android 13 : Media3 peut écarter une piste 5.1) ; null : au choix de Media3
        pendingDvd = track == null && dvdAudioIndex != null
        this.localIsoFile = localIsoFile
        this.localMediaDir = localMediaDir
        this.vobSubCollector = if (hasDvdSpu) io.github.manadthan.lmplight.core.VobSubCollector(spuClut) else null
        startedAt = SystemClock.elapsedRealtime() - openMs
        // FEAT-030e : LightVideoView (GLES 3.0, SMPTE + désentrelacement auto + Léger) branchée comme VideoDecoderOutputBufferRenderer
        val lv = surface as? LightVideoView
        val mr = renderersFactory.mpeg2Renderer
        if (lv != null && mr != null) {
            lv.flags = probe.flags
            lv.fields = probe.fields
            mr.view = lv
            lv.onFrameRendered = { shownUs ->
                val j = jump
                if (j?.isStale(map.toVideoMs(shownUs / 1000)) != true) {
                    if (pendingMs == null) j?.markShown(shownUs)
                    if (!firstFrameLogged || j != null) main.post { if (jump === j) onVideoFrameRendered() }
                }
            }
            probe.onStreamOffset = { lv.streamOffsetUs = it }
            player.createMessage(mr).setType(Renderer.MSG_SET_VIDEO_OUTPUT).setPayload(lv).send()
        } else {
            player.setVideoSurfaceView(surface)
        }
        player.addAnalyticsListener(object : AnalyticsListener {
            override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) =
                LightLog.i("Son décodeur=$decoderName")
        })
        player.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: androidx.media3.common.Tracks) {
                if (pendingDvd && this@EpisodePlayer.track == null && selectDvdAudio(this@EpisodePlayer.dvdAudioIndex)) pendingDvd = false
                if (!noSoundTold && tracks.containsType(C.TRACK_TYPE_AUDIO) && !tracks.isTypeSupported(C.TRACK_TYPE_AUDIO)) {
                    noSoundTold = true
                    val formats = this@EpisodePlayer.dvdAudioTracks.map { it.codec.label }.distinct().joinToString(", ").ifEmpty { "FLAC" }
                    LightLog.e("Aucune piste de son lisible sur cet appareil ($formats)")
                    listener.onNoSound(formats)
                }
            }

            override fun onRenderedFirstFrame() = onVideoFrameRendered()

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) sample() else { sample(); window.reset() }
                (surface as? LightVideoView)?.markDiscontinuity()
                maybeEndJump()
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                if (!playWhenReady && (reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_BECOMING_NOISY ||
                        reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)) {
                    userPlay = false
                    LightLog.i("Pause automatique (casque/focus audio, reason=$reason)")
                }
            }

            override fun onPlaybackStateChanged(state: Int) {
                val now = SystemClock.elapsedRealtime()
                if (state == Player.STATE_READY && !firstFrameLogged)
                    LightLog.i("Lecture prête $label en ${now - startedAt} ms")
                if (state == Player.STATE_READY && pendingMs == null) { jump?.markReady(now); maybeEndJump() }
                if (state == Player.STATE_ENDED) { logTotal(); listener.onEnded() }
            }

            override fun onPlayerError(error: PlaybackException) {
                val (cause, flac) = message(error)
                val msg = if (flac && !cause.startsWith("FLAC illisible :")) "FLAC illisible : ${track?.file?.name} — $cause" else cause
                val flux = fluxError(error)
                LightLog.e("Lecture erreur $label : ${error.errorCodeName} — " + if (flux != null) "${flux.kind} ${flux.message}" else msg)
                sample(); window.reset()
                failed = true
                jump = null
                if (buffering != null) { buffering = null; listener.onBuffering(null) }
                listener.onError(msg, flac, flux?.kind == FluxException.Kind.AUTH)
            }
        })
        LightLog.i(String.format(Locale.ROOT, "Lecture début %s durée=%.1f s cellules=%d secteurs=%d", label,
            timeline.duration / 90_000.0, timeline.cells.size, timeline.totalSectors))
        LightLog.i("Lecture ${choice.log}" + if (mpeg2 != null) " threads=$THREADS compensation_rendu=${io.github.manadthan.lmplight.mpeg2.Mpeg2VideoRenderer.RELEASE_COMPENSATION_US / 1000} ms" else "")
        start(track, startMs, if (startMs > 0) JumpKind.RESUME else null, reuseRunner = false)
        main.postDelayed(tick, 1_000)
    }

    private var noSoundTold = false

    /**
     * FEAT-035 — sélectionne une piste audio intégrée au DVD sans relire le réseau (TrackSelectionOverride). FEAT-104 : une piste que
     * l'appareil ne sait pas lire n'est jamais imposée à Media3 (lecture arrêtée sinon) ; sans autre piste, `onNoSound` prévient.
     */
    fun selectDvdAudio(index: Int): Boolean {
        val wanted = dvdAudioTracks.getOrNull(index) ?: return false
        val before = dvdAudioIndex
        dvdAudioIndex = index
        val targetId = "dvd-${wanted.streamId}"
        for (group in player.currentTracks.groups) {
            if (group.type != C.TRACK_TYPE_AUDIO) continue
            for (i in 0 until group.length) {
                if (group.getTrackFormat(i).id == targetId) {
                    if (!group.isTrackSupported(i)) {
                        dvdAudioIndex = before
                        LightLog.w("Piste audio DVD illisible sur cet appareil : ${wanted.label}")
                        return true
                    }
                    player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                        .clearOverridesOfType(C.TRACK_TYPE_AUDIO)
                        .addOverride(androidx.media3.common.TrackSelectionOverride(group.mediaTrackGroup, i))
                        .build()
                    LightLog.i("Piste audio DVD choisie : ${wanted.label}")
                    return true
                }
            }
        }
        return false
    }

    /** FEAT-056 S2 / S8 — son du DVD [index], à la même position ; depuis la VF, la chaîne est refaite sans le FLAC. */
    fun switchToDvd(index: Int) {
        if (dvdAudioTracks.getOrNull(index) == null) return
        if (track == null && !failed) { selectDvdAudio(index); return }
        val pos = positionMs
        logSync()
        dvdAudioIndex = index
        pendingDvd = true
        if (failed) userPlay = true                      // en pause : la pause est gardée
        start(null, pos, JumpKind.TRACK, reuseRunner = false)
    }

    /**
     * (Re)construit la chaîne pour [t] et la démarre à [videoMs] (axe vidéo). Si [reuseRunner] est vrai (changement de
     * piste, A10), le flux vidéo et ses blocs en mémoire sont gardés intacts et seul le flux FLAC est remplacé.
     */
    private fun start(t: EpisodeTrack?, videoMs: Long, kind: JumpKind?, reuseRunner: Boolean) {
        val from = if (track != null || dvdAudioTracks.isNotEmpty()) positionMs else 0L
        failed = false
        track = t
        map = t?.timeMap() ?: FlacTimeMap(null)
        renderersFactory.silenceEdges.active = map.silences.isNotEmpty()
        probe.skips.clear(); probe.stats.clear(); probe.flags.clear(); syncSeconds = 0
        if (t != null) {
            LightLog.i("Piste ${t.id} « ${t.track.label} » " +
                (if (t.fromCatalog) "catalogue" else "nom de fichier, décalage 0 (hors catalogue)") +
                " décalage=${t.track.offsetMs} ms paliers=${map.steps.size} rate=${t.track.rateFactor}" +
                if (map.silences.isEmpty()) "" else " silences=" + map.silences.joinToString(",") { "${it.lengthUs / 1000}ms@${map.toVideoMs(it.clockUs / 1000) / 1000}s" })
        } else {
            LightLog.i("Audio DVD (${dvdAudioTracks.size} piste(s) : ${dvdAudioTracks.joinToString { it.label }})")
        }
        jump = kind?.let { Jump(it, from, videoMs, SystemClock.elapsedRealtime()) }
        (surface as? LightVideoView)?.markDiscontinuity(dropPending = true)
        // changement de piste : pas d'attente (la vidéo est déjà là), sauf si le départ était déjà retenu
        val t0 = depart?.t0 ?: startedAt
        // FEAT-056 : entre la VF et le son du DVD, le flux est refait → attente comme après un saut
        if (kind != JumpKind.TRACK || !reuseRunner || gate.starting) hold(t0) else gate.restart()
        pendingStart = { ms -> startAt(t, ms, reuseRunner) }
        locate(videoMs) { startAt(t, videoMs, reuseRunner) }
    }

    /** Démarrage qui attend son emplacement : un saut demandé entre-temps le lance à la nouvelle position. */
    private var pendingStart: ((Long) -> Unit)? = null

    private fun startAt(t: EpisodeTrack?, videoMs: Long, reuseRunner: Boolean) {
        pendingStart = null
        loaded.reset()
        val videoByte = if (videoMs > 0) timeline.seekPoint(videoMs * 90).first * SECTOR else 0L
        val existing = runner
        val r = if (reuseRunner && existing != null && t != null) {
            val (flac, flacFetcher) = flacStreamOf(t)
            existing.switchStream(1, flac, flacFetcher)
            existing.locked { it.reader(0, videoByte) }
            existing
        } else {
            flux(t, initialVideoByte = if (videoMs > 0) videoByte else null)
        }
        player.setMediaSource(source(t, r), map.flacMs(videoMs))
        player.prepare()
    }

    private fun onVideoFrameRendered() {
        if (released || pendingMs != null) return
        val now = SystemClock.elapsedRealtime()
        jump?.let { it.frame = true; it.markFrame(now) }
        depart?.let { if (it.imageMs < 0) it.imageMs = now - it.t0 }
        maybeEndJump()
        runner?.onFirstFrame()                   // FEAT-030c : fin de l'anticipation de démarrage / de saut
        if (firstFrameLogged) return
        firstFrameLogged = true
        val ms = now - startedAt
        LightLog.i("Lecture 1re image $label en $ms ms (depuis le choix de l'épisode)")
        runner?.let { r ->
            r.onFirstFrame()
            // S7 / A9 : ligne de démarrage (temps jusqu'à la 1re image, octets lus avant, débit mesuré)
            LightLog.i(String.format(Locale.ROOT, "Réseau démarrage 1re image en %d ms lus_avant=%.2f Mo requêtes=%d débit=%s",
                ms, net.bytes.get() / 1e6, r.locked { it.requests }, mbps(r)))
        }
    }

    /** FEAT-050 — position demandée pendant que son emplacement est cherché dans la vidéo (lecteur encore à l'ancienne). */
    @Volatile private var pendingMs: Long? = null
    private var locateId = 0
    private val locator = java.util.concurrent.Executors.newCachedThreadPool()
    private val navFetcher: RangeFetcher by lazy {
        localIsoFile?.let { f -> FileRangeFetcher(f).also { localCloseables += it } } ?: DriveRangeFetcher(isoUrl, token, LOCATE_MAX_MS.toInt())
    }

    /**
     * FEAT-050 S1 / S4 — cherche l'emplacement de [videoMs], puis appelle [then] : tout de suite si les repères connus
     * suffisent, sinon après 3 petites lectures au plus ([LOCATE_MAX_MS] au total). Un nouveau saut remplace le précédent.
     */
    private fun locate(videoMs: Long, then: () -> Unit) {
        if (released || locator.isShutdown) return
        val id = ++locateId
        val tl = timeline
        val t = videoMs * 90
        val j = jump
        val done = { reads: Int ->
            if (!released && id == locateId) {
                locateId++
                pendingMs = null
                j?.method = tl.seekMethod(t)
                j?.reads = reads
                then()
            }
        }
        if (videoMs <= 0 || !tl.needsReads(t)) { done(0); return }
        pendingMs = videoMs
        val fetcher = navFetcher
        val count = java.util.concurrent.atomic.AtomicInteger()
        try {
            locator.execute {
                tl.refine(t) { sector ->
                    if (released || id != locateId) return@refine null
                    count.incrementAndGet()
                    val out = java.io.ByteArrayOutputStream(SECTOR)
                    runCatching { fetcher.fetch(sector * SECTOR, SECTOR.toLong()) { b, o, n -> out.write(b, o, n) } }
                        .onFailure { LightLog.w("Saut : lecture du repère impossible (${it.javaClass.simpleName})") }
                        .map { out.toByteArray() }.getOrNull()
                }
                main.post { done(count.get()) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            return
        }
        main.postDelayed({ done(count.get()) }, LOCATE_MAX_MS)
    }

    private fun maybeEndJump() {
        val j = jump ?: return
        if (pendingMs != null || !j.frame || player.playbackState != Player.STATE_READY || (player.playWhenReady && !player.isPlaying)) return
        jump = null
        LightLog.i(JumpLog.line(j.kind, j.fromMs, j.toMs, SystemClock.elapsedRealtime() - j.t0, j.detail()) + " piste=${track?.id}" + j.arrival(map))
    }

    /** S3 — saut à [videoMs] (axe vidéo) ; « terminé » quand une image et le son sont joués ensemble. */
    fun seekTo(videoMs: Long, kind: JumpKind) {
        val to = videoMs.coerceIn(0, durationMs)
        jump = Jump(kind, positionMs, to, SystemClock.elapsedRealtime())
        probe.stats.clear(); syncSeconds = 0
        (surface as? LightVideoView)?.markDiscontinuity(dropPending = true)
        hold(SystemClock.elapsedRealtime())
        locate(to) {
            pendingStart?.let { it(to); return@locate }
            (surface as? LightVideoView)?.markDiscontinuity(dropPending = true)
            loaded.reset()
            vobSubCollector?.reset()
            val videoByte = timeline.seekPoint(to * 90).first * SECTOR
            runner?.onSeek(videoByte)
            player.seekTo(map.flacMs(to))
        }
    }

    /** S2 / A10 — changement de piste à la même position : vidéo gardée en mémoire (0 octet relu), seul le FLAC change. */
    fun switchTrack(t: EpisodeTrack) {
        if (t.id == track?.id) return
        val pos = positionMs
        logSync()
        start(t, pos, JumpKind.TRACK, reuseRunner = track != null)      // depuis le son du DVD : pas de flux FLAC à remplacer
    }

    fun togglePause() { userPlay = !userPlay; player.playWhenReady = userPlay && gate.open }

    /** FEAT-043 S1/S3 — pause explicite (minuteur de sommeil, touche PAUSE). */
    fun pause() { userPlay = false; player.playWhenReady = false }

    /** FEAT-043 S1 — reprise explicite (touche PLAY). */
    fun play() { userPlay = true; player.playWhenReady = gate.open }

    /** FEAT-043 S4 — vitesse de lecture sur l'horloge FLAC maître Media3 (`0,75×`..`1,5×`). */
    fun setPlaybackSpeed(factor: Float) {
        val f = factor.coerceIn(0.5f, 2.0f)
        player.setPlaybackSpeed(f)
        probe.speed = f
        (surface as? LightVideoView)?.setPlaybackSpeed(f)
    }

    /** Lecture voulue par l'utilisateur (la porte de mise en mémoire peut la retenir). */
    val isPlaying: Boolean get() = userPlay

    /** S4 / FEAT-030c S5 : Réessayer reprend à la position courante (source « seekable ») ; le réseau a de nouveau 30 s. */
    fun retry() {
        runner?.retry()
        userPlay = true
        hold(SystemClock.elapsedRealtime())
        player.prepare()
    }

    /** S8 : rejouer avec une autre piste après une erreur du FLAC. */
    fun retryWith(t: EpisodeTrack) {
        val pos = positionMs
        userPlay = true
        start(t, pos, JumpKind.TRACK, reuseRunner = runner != null && track != null)
        player.playWhenReady = gate.open
    }

    private var totalLogged = false
    private fun logTotal() {
        if (totalLogged) return
        totalLogged = true
        sample()
        logSync()
        (surface as? LightVideoView)?.flushReport()
        window.total()?.let { LightLog.i(it.line("Lecture bilan total") + " position=${positionMs / 1000} s") }
        if (runner != null) {
            logNet()
            LightLog.i(String.format(Locale.ROOT, "Réseau bilan total %d s reçus=%.1f Mo mises_en_mémoire=%d (%d ms) pic_mémoire=%d Mo",
                netTotalSeconds, net.bytes.get() / 1e6, gate.stalls, gate.stalledMs, (runner?.locked { it.peakMemory } ?: 0) shr 20))
        }
    }

    fun release() {
        if (released) return
        logTotal()
        released = true
        main.removeCallbacks(tick)
        main.removeCallbacks(departTick)
        locator.shutdown()
        player.release()
        runner?.close(); runner = null
        localCloseables.forEach { runCatching { it.close() } }
        localCloseables.clear()
    }

    companion object {
        /** Threads de décodage (tranches) du décodeur intégré (FEAT-030a2 Q4). */
        const val THREADS = 2
        const val SYNC_WINDOW_S = 25
        /** FEAT-030c — période de la porte de mise en mémoire. */
        const val GATE_MS = 250L
        /** FEAT-048 — même porte pendant l'attente du départ. */
        const val DEPART_TICK_MS = 50L
        /** FEAT-050 — temps au plus pour chercher l'emplacement d'un saut sans table de temps. */
        const val LOCATE_MAX_MS = 2_000L

        /** FEAT-030c — l'erreur de flux (S5 / S6) d'une erreur de lecture, s'il y en a une. */
        fun fluxError(e: Throwable): FluxException? {
            var c: Throwable? = e
            while (c != null) { if (c is FluxException) return c; c = c.cause }
            return null
        }

        /** Cause lisible d'une erreur de lecture (S4, S8) et si elle vient du FLAC : Drive, réseau, FLAC, sinon le code. */
        fun message(e: PlaybackException): Pair<String, Boolean> {
            fluxError(e)?.let { return it.userMessage to false }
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
