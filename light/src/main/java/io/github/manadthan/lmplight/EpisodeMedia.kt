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
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.SeekPoint
import androidx.media3.extractor.TrackOutput
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmplight.core.SequenceInfo
import io.github.manadthan.lmplight.core.VideoFrame
import io.github.manadthan.lmplight.core.VideoSink
import io.github.manadthan.lmplight.core.VobDemuxer
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.GoogleToken
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong

/** Octets reçus du réseau pendant la lecture (ligne `Lecture bilan`). */
class NetCounter { val bytes = AtomicLong() }

/**
 * FEAT-030a — les octets d'un épisode : le flux « virtuel » de [EpisodeTimeline] (suite des secteurs des cellules),
 * lu sur Google Drive par plages HTTP (`alt=media` + `Range`, une requête par suite contiguë de secteurs, lue en
 * continu). Jeton refusé (401) → renouvelé une fois. Pas de cache ni de lecture anticipée propre (FEAT-030c) : le
 * tampon de Media3 suffit au go/no-go.
 */
@UnstableApi
class EpisodeDataSource(
    private val timeline: EpisodeTimeline,
    private val mediaUrl: String,
    private val token: GoogleToken,
    private val net: NetCounter,
) : BaseDataSource(true) {
    private val http: HttpDataSource = DefaultHttpDataSource.Factory()
        .setUserAgent("LMPLight")
        .setConnectTimeoutMs(15_000)
        .setReadTimeoutMs(15_000)
        .setAllowCrossProtocolRedirects(true)
        .createDataSource()
    private var uri: Uri? = null
    private var runs: List<Pair<Long, Long>> = emptyList()
    private var run = 0
    private var runPos = 0L         // octet de l'ISO où reprendre dans la suite en cours
    private var runLeft = 0L
    private var left = 0L
    private var upstreamOpen = false

    override fun open(dataSpec: DataSpec): Long {
        uri = dataSpec.uri
        transferInitializing(dataSpec)
        val total = timeline.totalSectors * SECTOR
        if (dataSpec.position > total) throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
        left = if (dataSpec.length != C.LENGTH_UNSET.toLong()) minOf(dataSpec.length, total - dataSpec.position) else total - dataSpec.position
        if (left > 0) {
            runs = timeline.runsFrom(dataSpec.position / SECTOR)
            run = 0
            val intra = dataSpec.position % SECTOR
            runPos = runs[0].first * SECTOR + intra
            runLeft = runs[0].second * SECTOR - intra
            openUpstream()
        }
        transferStarted(dataSpec)
        return left
    }

    private fun openUpstream() {
        val spec = DataSpec.Builder().setUri(mediaUrl).setPosition(runPos).setLength(minOf(runLeft, left)).build()
        try {
            http.setRequestProperty("Authorization", "Bearer " + token.get())
            http.open(spec)
        } catch (e: HttpDataSource.InvalidResponseCodeException) {
            if (e.responseCode != 401) throw DriveClient.failure(e.responseCode, e.responseBody)
            http.setRequestProperty("Authorization", "Bearer " + token.refresh())     // jeton expiré
            try { http.open(spec) } catch (e2: HttpDataSource.InvalidResponseCodeException) {
                throw DriveClient.failure(e2.responseCode, e2.responseBody)
            }
        }
        upstreamOpen = true
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        if (runLeft == 0L) {
            http.close(); upstreamOpen = false
            run++
            runPos = runs[run].first * SECTOR
            runLeft = runs[run].second * SECTOR
            openUpstream()
        }
        val n = http.read(buffer, offset, minOf(length.toLong(), runLeft, left).toInt())
        if (n == C.RESULT_END_OF_INPUT) throw IOException("réponse tronquée de Google Drive")
        runPos += n; runLeft -= n; left -= n
        net.bytes.addAndGet(n.toLong())
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        if (upstreamOpen) { upstreamOpen = false; http.close() }
        if (uri != null) { uri = null; transferEnded() }
    }
}

/**
 * FEAT-030a — extracteur Media3 du flux virtuel : démuxe chaque secteur ([VobDemuxer] de light-core) et fournit les
 * images MPEG-2 à `MediaCodecVideoRenderer` (`video/mpeg2`, `csd-0` = en-tête de séquence + extension). Saut : au
 * prorata des secteurs dans la cellule, reprise au pack NAV suivant ([EpisodeTimeline.seekPoint]).
 */
@UnstableApi
class EpisodeExtractor(private val timeline: EpisodeTimeline) : Extractor {
    private lateinit var track: TrackOutput
    private val sector = ByteArray(SECTOR)
    private val sample = ParsableByteArray()
    private val demuxer = VobDemuxer(timeline, object : VideoSink {
        override fun onSequence(info: SequenceInfo) {
            val par = info.displayAspect?.let { (it * info.height / info.width).toFloat() } ?: 1f
            track.format(Format.Builder()
                .setSampleMimeType(MimeTypes.VIDEO_MPEG2)
                .setWidth(info.width)
                .setHeight(info.height)
                .setPixelWidthHeightRatio(par)
                .setFrameRate((90_000.0 / info.framePeriod).toFloat())
                .setInitializationData(listOf(info.csd))
                .build())
        }

        override fun onFrame(frame: VideoFrame) {
            sample.reset(frame.data)
            track.sampleData(sample, frame.data.size)
            track.sampleMetadata(frame.pts * 100 / 9, if (frame.key) C.BUFFER_FLAG_KEY_FRAME else 0, frame.data.size, 0, null)
        }
    })

    override fun sniff(input: ExtractorInput) = true

    override fun init(output: ExtractorOutput) {
        track = output.track(0, C.TRACK_TYPE_VIDEO)
        output.endTracks()
        output.seekMap(object : SeekMap {
            override fun isSeekable() = true
            override fun getDurationUs() = timeline.duration * 100 / 9
            override fun getSeekPoints(timeUs: Long): SeekMap.SeekPoints {
                val (v, t) = timeline.seekPoint(timeUs * 9 / 100)
                return SeekMap.SeekPoints(SeekPoint(t * 100 / 9, v * SECTOR))
            }
        })
    }

    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int {
        val v = input.position / SECTOR
        if (!input.readFully(sector, 0, SECTOR, true)) {
            demuxer.flush()
            return Extractor.RESULT_END_OF_INPUT
        }
        demuxer.feed(v, sector)
        return Extractor.RESULT_CONTINUE
    }

    override fun seek(position: Long, timeUs: Long) {
        if (position > 0 || timeUs > 0) demuxer.resync()
    }

    override fun release() {}
}
