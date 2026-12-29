package io.github.manadthan.lmplight

import android.content.Context
import android.os.Handler
import android.os.SystemClock
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import androidx.media3.exoplayer.mediacodec.MediaCodecAdapter
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import io.github.manadthan.lmplight.ac3.Ac3AudioRenderer
import io.github.manadthan.lmplight.core.FieldChooser
import io.github.manadthan.lmplight.core.FrameFlagMap
import io.github.manadthan.lmplight.core.FrameSkips
import io.github.manadthan.lmplight.core.SyncStats
import io.github.manadthan.lmplight.mpeg2.Mpeg2Stats
import io.github.manadthan.lmplight.mpeg2.Mpeg2VideoRenderer
import java.nio.ByteBuffer

/**
 * FEAT-030b / 030e — ce que partagent l'extracteur et le renderer vidéo d'une lecture : images à ne pas présenter
 * ([FrameSkips]), drapeaux MPEG-2 par horodatage ([FrameFlagMap], désentrelacement auto) et mesure de l'écart
 * image / son au rendu ([SyncStats], S9).
 */
class SyncProbe(
    val skips: FrameSkips = FrameSkips(),
    val stats: SyncStats = SyncStats(),
    val flags: FrameFlagMap = FrameFlagMap(),
    /** FEAT-045 S3 : trame gardée de chaque image entrelacée. */
    val fields: FieldChooser = FieldChooser(),
) {
    @Volatile var onStreamOffset: ((Long) -> Unit)? = null
    /** Vitesse de lecture : l'heure d'affichage visée est dans le futur (FEAT-045b). */
    @Volatile var speed = 1f

    /**
     * Écart (µs) d'une image d'horodatage [bufferUs] (domaine du renderer) affichée à [releaseNanoTime]
     * (`System.nanoTime`) : horloge de lecture (son) extrapolée depuis ([positionUs], [elapsedRealtimeUs]).
     */
    fun record(bufferUs: Long, positionUs: Long, elapsedRealtimeUs: Long, releaseNanoTime: Long) {
        val nowNs = System.nanoTime()
        val clockNow = positionUs + (SystemClock.elapsedRealtimeNanos() / 1000 - elapsedRealtimeUs)
        stats.record(bufferUs - (clockNow + ((releaseNanoTime - nowNs) / 1000 * speed).toLong()))
    }
}

/**
 * FEAT-030b — renderer MediaCodec de Light : saute (sans l'afficher) une image marquée par l'extracteur, et mesure
 * l'écart image / son de chaque image affichée (instant d'affichage prévu par `VideoFrameReleaseHelper`).
 */
@UnstableApi
class LightVideoRenderer(
    context: Context,
    selector: MediaCodecSelector,
    handler: Handler?,
    listener: VideoRendererEventListener?,
    private val probe: SyncProbe,
) : MediaCodecVideoRenderer(context, selector, 5_000, handler, listener, 50) {
    private var lastBufferUs = 0L
    private var lastPositionUs = 0L
    private var lastElapsedUs = 0L

    override fun processOutputBuffer(
        positionUs: Long, elapsedRealtimeUs: Long, codec: MediaCodecAdapter?, buffer: ByteBuffer?, bufferIndex: Int,
        bufferFlags: Int, sampleCount: Int, bufferPresentationTimeUs: Long, isDecodeOnlyBuffer: Boolean,
        isLastBuffer: Boolean, format: Format,
    ): Boolean {
        if (codec != null && !isDecodeOnlyBuffer && !isLastBuffer &&
            (bufferPresentationTimeUs - outputStreamOffsetUs) in probe.skips) {
            skipOutputBuffer(codec, bufferIndex, bufferPresentationTimeUs - outputStreamOffsetUs)
            return true
        }
        lastBufferUs = bufferPresentationTimeUs; lastPositionUs = positionUs; lastElapsedUs = elapsedRealtimeUs
        return super.processOutputBuffer(positionUs, elapsedRealtimeUs, codec, buffer, bufferIndex, bufferFlags,
            sampleCount, bufferPresentationTimeUs, isDecodeOnlyBuffer, isLastBuffer, format)
    }

    override fun renderOutputBufferV21(codec: MediaCodecAdapter, index: Int, presentationTimeUs: Long, releaseTimeNs: Long) {
        if (state == Renderer.STATE_STARTED) probe.record(lastBufferUs, lastPositionUs, lastElapsedUs, releaseTimeNs)
        super.renderOutputBufferV21(codec, index, presentationTimeUs, releaseTimeNs)
    }
}

/**
 * FEAT-030b — renderers de Light : son par défaut de Media3 (`MediaCodecAudioRenderer` → `AudioTrack`, horloge de la
 * lecture : décodage `audio/flac` MediaCodec) ; vidéo MediaCodec ([LightVideoRenderer]) ou décodeur intégré
 * ([Mpeg2VideoRenderer], FEAT-030a2). Pas de sous-titres, métadonnées ni images (FEAT-030d).
 * FEAT-104 — puis [Ac3AudioRenderer] : son AC-3 du DVD quand MediaCodec ne sait pas le lire.
 */
@UnstableApi
class LightRenderersFactory(
    context: Context,
    private val probe: SyncProbe,
    private val mpeg2: Mpeg2Stats?,
    private val threads: Int,
) : DefaultRenderersFactory(context) {
    @Volatile var mpeg2Renderer: Mpeg2VideoRenderer? = null; private set
    /** FEAT-056 : bords des silences d'un film. */
    val silenceEdges = SilenceEdgesProcessor()

    override fun buildAudioSink(context: Context, enableFloatOutput: Boolean, enableAudioOutputPlaybackParams: Boolean): AudioSink? =
        if (!silenceEdges.film) super.buildAudioSink(context, enableFloatOutput, enableAudioOutputPlaybackParams)
        else DefaultAudioSink.Builder(context)
            .setEnableFloatOutput(enableFloatOutput)
            .setEnableAudioOutputPlaybackParameters(enableAudioOutputPlaybackParams)
            .setAudioProcessors(arrayOf(silenceEdges))
            .build()

    override fun buildAudioRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
        audioSink: AudioSink, eventHandler: Handler, eventListener: AudioRendererEventListener, out: ArrayList<Renderer>,
    ) {
        super.buildAudioRenderers(context, extensionRendererMode, mediaCodecSelector, enableDecoderFallback, audioSink, eventHandler, eventListener, out)
        out += Ac3AudioRenderer(eventHandler, eventListener, audioSink)
    }

    override fun buildVideoRenderers(
        context: Context, extensionRendererMode: Int, mediaCodecSelector: MediaCodecSelector, enableDecoderFallback: Boolean,
        eventHandler: Handler, eventListener: VideoRendererEventListener, allowedVideoJoiningTimeMs: Long, out: ArrayList<Renderer>,
    ) {
        out += if (mpeg2 != null) Mpeg2VideoRenderer(eventHandler, eventListener, threads, mpeg2, probe).also { mpeg2Renderer = it }
            else LightVideoRenderer(context, mediaCodecSelector, eventHandler, eventListener, probe)
    }

    override fun buildTextRenderers(context: Context, output: androidx.media3.exoplayer.text.TextOutput, outputLooper: android.os.Looper,
                                    extensionRendererMode: Int, out: ArrayList<Renderer>) {}

    override fun buildMetadataRenderers(context: Context, output: androidx.media3.exoplayer.metadata.MetadataOutput,
                                        outputLooper: android.os.Looper, extensionRendererMode: Int, out: ArrayList<Renderer>) {}

    override fun buildCameraMotionRenderers(context: Context, extensionRendererMode: Int, out: ArrayList<Renderer>) {}

    override fun buildImageRenderers(context: Context, out: ArrayList<Renderer>) {}
}
