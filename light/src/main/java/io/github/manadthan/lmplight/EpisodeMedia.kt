package io.github.manadthan.lmplight

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.FluxRunner
import io.github.manadthan.lmplight.core.FlacTimeMap
import io.github.manadthan.lmplight.core.FrameFlagMap
import io.github.manadthan.lmplight.core.FrameFlags
import io.github.manadthan.lmplight.core.FrameScheduler
import io.github.manadthan.lmplight.core.FrameSkips
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmplight.core.SequenceInfo
import io.github.manadthan.lmplight.core.VideoFrame
import io.github.manadthan.lmplight.core.VideoSink
import io.github.manadthan.lmplight.core.VobDemuxer
import io.github.manadthan.lmpplus.stream.HttpRoute
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.GoogleToken
import java.io.IOException
import java.net.HttpURLConnection
import java.util.concurrent.atomic.AtomicLong

/** Octets reçus du réseau pendant la lecture (ligne `Lecture bilan`). */
class NetCounter { val bytes = AtomicLong() }

/**
 * FEAT-030c — octets d'un flux de [FluxRunner] (0 : vidéo de l'épisode = flux « virtuel » des secteurs des cellules ;
 * 1 : FLAC de la piste) pour Media3, sans serveur HTTP local : blocs en mémoire (vidéo) ou dans le cache disque (FLAC),
 * demandés à Google Drive par plages exactes, anticipés au-delà du tampon de Media3. Lecture bloquante tant que le
 * bloc manque ; erreurs définitives = [io.github.manadthan.lmplight.core.FluxException] (S5 / S6).
 * (FEAT-030a : `EpisodeDataSource`, plages lues en continu sans cache, remplacée.)
 */
@UnstableApi
class FluxDataSource(
    private val runner: FluxRunner,
    private val stream: Int,
    private val onOpen: ((Int) -> Unit)? = null,
    private val onRead: ((Int) -> Unit)? = null,
) : BaseDataSource(true) {
    private val size = runner.engine.streams[stream].size
    private var uri: Uri? = null
    private var pos = 0L
    private var left = 0L

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        if (dataSpec.position > size) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        pos = dataSpec.position
        left = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length, size - pos) else size - pos
        runner.open(stream, pos)
        onOpen?.invoke(stream)
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val n = runner.read(stream, pos, buffer, offset, minOf(length.toLong(), left).toInt())
        if (n <= 0) return C.RESULT_END_OF_INPUT
        onRead?.invoke(stream)
        pos += n; left -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() { if (uri != null) { uri = null; transferEnded() } }
}

/**
 * FEAT-030c — horodatage du dernier échantillon chargé par Media3, par flux (0 : vidéo, 1 : FLAC) : tampon de Media3 =
 * dernier chargé − position de lecture ([FluxRunner.buffered]). Remis à zéro à chaque saut / reconstruction.
 */
class Loaded {
    private val last = longArrayOf(Long.MIN_VALUE, Long.MIN_VALUE)
    @Synchronized fun sample(stream: Int, timeUs: Long) { if (timeUs > last[stream]) last[stream] = timeUs }
    @Synchronized fun reset() { last.fill(Long.MIN_VALUE) }
    /** Tampon (ms) du flux [stream] devant [positionUs] (0 si rien de chargé). */
    @Synchronized fun bufferedMs(stream: Int, positionUs: Long): Long =
        if (last[stream] == Long.MIN_VALUE) 0 else ((last[stream] - positionUs) / 1000).coerceAtLeast(0)
}

/** FEAT-030c — extracteur enveloppé (FLAC de Media3) : note l'horodatage de chaque échantillon dans [Loaded]. */
@UnstableApi
class LoadedExtractor(
    private val inner: Extractor,
    private val loaded: Loaded,
    private val stream: Int,
    private val onSample: (() -> Unit)? = null,
) : Extractor by inner {
    override fun init(output: ExtractorOutput) = inner.init(object : ExtractorOutput by output {
        override fun track(id: Int, type: Int): TrackOutput {
            val t = output.track(id, type)
            return object : TrackOutput by t {
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
                    t.sampleMetadata(timeUs, flags, size, offset, cryptoData)
                    loaded.sample(stream, timeUs)
                    onSample?.invoke()
                }
            }
        }
    })
}

/**
 * FEAT-030b — un fichier Google Drive (FLAC d'une piste) lu par plages HTTP (`alt=media` + `Range: bytes=<position>-`,
 * toujours) : l'extracteur FLAC de Media3 ne lit que ce qu'il lui faut (en-tête, `SEEKTABLE`, puis les trames à jouer).
 * `HttpURLConnection` directement (testable sur JVM) ; jeton refusé (401) → renouvelé une fois ; autres codes →
 * [DriveClient.failure]. Le jeton n'est jamais journalisé.
 */
@UnstableApi
class DriveFileDataSource(
    private val mediaUrl: String,
    private val token: GoogleToken,
    private val net: NetCounter,
    private val timeoutMs: Int = 15_000,
) : BaseDataSource(true) {
    private var uri: Uri? = null
    private var conn: HttpURLConnection? = null
    private var stream: java.io.InputStream? = null
    private var left = 0L
    private var started = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val length = openAt(dataSpec.position, dataSpec.length)
        started = true
        transferStarted(dataSpec)
        return length
    }

    /** Ouvre la plage [position].. ([length] octets, ou jusqu'à la fin) ; renvoie sa longueur (tests : sans `Uri`). */
    fun openAt(position: Long, length: Long = C.LENGTH_UNSET.toLong()): Long {
        var c = connect(position, length, token.get())
        if (c.responseCode == 401) { c.disconnect(); c = connect(position, length, token.refresh()) }   // jeton expiré
        val code = c.responseCode
        if (code == 416) { c.disconnect(); throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE) }
        if (code !in 200..299) {
            val body = runCatching { c.errorStream?.use { it.readBytes() } }.getOrNull()
            c.disconnect()
            throw DriveClient.failure(code, body)
        }
        val total = if (code == 206) c.getHeaderField("Content-Range")?.substringAfterLast('/')?.toLongOrNull() else null
        var n = c.getHeaderField("Content-Length")?.toLongOrNull() ?: total?.let { it - position } ?: C.LENGTH_UNSET.toLong()
        if (code == 200 && position > 0) {                       // plage ignorée par le serveur : sauter le début
            val inp = c.inputStream
            var skip = position
            val trash = ByteArray(8192)
            while (skip > 0) {
                val k = inp.skip(skip)
                if (k > 0) {
                    skip -= k
                } else {
                    val r = inp.read(trash, 0, minOf(skip, trash.size.toLong()).toInt())
                    if (r < 0) {
                        c.disconnect()
                        throw IOException("fin de flux avant la position demandée ($position)")
                    }
                    skip -= r
                }
            }
            if (n != C.LENGTH_UNSET.toLong()) n = (n - position).coerceAtLeast(0L)
        }
        if (length != C.LENGTH_UNSET.toLong()) n = if (n == C.LENGTH_UNSET.toLong()) length else minOf(n, length)
        conn = c
        stream = c.inputStream
        left = n
        return n
    }

    private fun connect(position: Long, length: Long, bearer: String): HttpURLConnection {
        val c = HttpRoute.open(mediaUrl)
        c.connectTimeout = timeoutMs
        c.readTimeout = timeoutMs
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "LMPLight")
        c.setRequestProperty("Authorization", "Bearer $bearer")
        c.setRequestProperty("Accept-Encoding", "identity")
        val end = if (length != C.LENGTH_UNSET.toLong()) (position + length - 1).toString() else ""
        c.setRequestProperty("Range", "bytes=$position-$end")
        return c
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val want = if (left == C.LENGTH_UNSET.toLong()) length else minOf(length.toLong(), left).toInt()
        val s = stream ?: throw IOException("flux Google Drive fermé")
        val n = s.read(buffer, offset, want)
        if (n < 0) {
            if (left != C.LENGTH_UNSET.toLong()) throw IOException("réponse tronquée de Google Drive")
            return C.RESULT_END_OF_INPUT
        }
        if (left != C.LENGTH_UNSET.toLong()) left -= n
        net.bytes.addAndGet(n.toLong())
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        runCatching { stream?.close() }
        stream = null
        conn?.disconnect(); conn = null
        left = 0
        uri = null
        if (started) { started = false; transferEnded() }
    }
}

/**
 * FEAT-030a — extracteur Media3 du flux virtuel : démuxe chaque secteur ([VobDemuxer] de light-core) et fournit les
 * images MPEG-2 à `MediaCodecVideoRenderer` (`video/mpeg2`, `csd-0` = en-tête de séquence + extension). Saut : au
 * prorata des secteurs dans la cellule, reprise au pack NAV suivant ([EpisodeTimeline.seekPoint]).
 * FEAT-030b — les images sont horodatées sur l'axe du FLAC de la piste ([FlacTimeMap] : l'horloge de lecture est le
 * son) ; aux paliers qui reculent, les images qui précéderaient la dernière présentée sont marquées dans [skips]
 * (décodées, pas affichées : [FrameScheduler]). Durée et `SeekMap` sur l'axe du FLAC.
 */
@UnstableApi
class EpisodeExtractor(
    private val timeline: EpisodeTimeline,
    private val map: FlacTimeMap = FlacTimeMap(null),
    skips: FrameSkips = FrameSkips(),
    private val loaded: Loaded? = null,
    private val flags: FrameFlagMap? = null,
    private val initialSequence: SequenceInfo? = null,
    private val onSequenceSeen: ((SequenceInfo) -> Unit)? = null,
    private val onKeyFrame: (() -> Unit)? = null,
    private val dvdAudioTracks: List<io.github.manadthan.lmplight.core.DvdAudioTrack> = emptyList(),
    private val spuSink: io.github.manadthan.lmplight.core.SpuSink? = null,
) : Extractor {
    private lateinit var track: TrackOutput
    private val audioOutputs = HashMap<Int, TrackOutput>()
    private val sector = ByteArray(SECTOR)
    private val sample = ParsableByteArray()
    private val audioSample = ParsableByteArray()
    private var emittedSequence: SequenceInfo? = null
    /** Accès des tests (A2) aux décisions de l'ordonnanceur. */
    val scheduler = FrameScheduler(map, skips)
    private val audioSink = if (dvdAudioTracks.isEmpty()) null else io.github.manadthan.lmplight.core.AudioSink { streamId, _, pts90k, data, offset, length ->
        val out = audioOutputs[streamId] ?: return@AudioSink
        audioSample.reset(data, offset + length)
        audioSample.position = offset
        out.sampleData(audioSample, length)
        val ts = pts90k * 100 / 9
        out.sampleMetadata(ts, C.BUFFER_FLAG_KEY_FRAME, length, 0, null)
    }
    private val demuxer = VobDemuxer(timeline, object : VideoSink {
        override fun onSequence(info: SequenceInfo) {
            onSequenceSeen?.invoke(info)
            if (info == emittedSequence) return
            emittedSequence = info
            track.format(formatOf(info))
        }

        override fun onFrame(frame: VideoFrame) {
            sample.reset(frame.data)
            track.sampleData(sample, frame.data.size)
            val ts = scheduler.onFrame(frame.pts * 100 / 9, Math.round(frame.duration * 100 / 9))
            flags?.put(ts, FrameFlags(frame.progressiveFrame, frame.topFieldFirst, frame.repeatFirstField))
            track.sampleMetadata(ts, if (frame.key) C.BUFFER_FLAG_KEY_FRAME else 0, frame.data.size, 0, null)
            loaded?.sample(0, ts)
            if (frame.key) onKeyFrame?.invoke()
        }
    }, audioSink, spuSink)

    private fun formatOf(info: SequenceInfo): Format {
        val par = info.displayAspect?.let { (it * info.height / info.width).toFloat() } ?: 1f
        return Format.Builder()
            .setSampleMimeType(MimeTypes.VIDEO_MPEG2)
            .setWidth(info.width)
            .setHeight(info.height)
            .setPixelWidthHeightRatio(par)
            .setFrameRate((90_000.0 / info.framePeriod).toFloat())
            .setInitializationData(listOf(info.csd))
            .build()
    }

    override fun sniff(input: ExtractorInput) = true

    override fun init(output: ExtractorOutput) {
        track = output.track(0, C.TRACK_TYPE_VIDEO)
        initialSequence?.let {
            emittedSequence = it
            track.format(formatOf(it))
        }
        dvdAudioTracks.filter { it.codec.supported }.forEachIndexed { idx, t ->
            val out = output.track(idx + 1, C.TRACK_TYPE_AUDIO)
            val fb = Format.Builder()
                .setId("dvd-${t.streamId}")
                .setSampleMimeType(t.codec.mime)
                .setChannelCount(t.channels.coerceAtLeast(1))
                .setSampleRate(48_000)
                .setLanguage(t.lang.ifEmpty { null })
                .setLabel(t.label)
            if (t.codec == io.github.manadthan.lmplight.core.DvdAudioCodec.LPCM) fb.setPcmEncoding(C.ENCODING_PCM_16BIT_BIG_ENDIAN)
            out.format(fb.build())
            audioOutputs[t.streamId] = out
        }
        output.endTracks()
        output.seekMap(object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = map.toFlacUs(timeline.duration * 100 / 9)
            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val (v, t) = timeline.seekPoint(map.toVideoUs(timeUs) * 9 / 100)
                return SeekMap.SeekPoints(SeekPoint(map.toFlacUs(t * 100 / 9), v * SECTOR))
            }
        })
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val v = input.position / SECTOR
        if (!input.readFully(sector, 0, SECTOR, true)) {
            demuxer.flush()
            scheduler.flush()
            return Extractor.RESULT_END_OF_INPUT
        }
        demuxer.feed(v, sector)
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        if (position > 0 || timeUs > 0) demuxer.resync()
        scheduler.reset()
    }

    override fun release() {}
}
