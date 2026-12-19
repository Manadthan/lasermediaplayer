package io.github.manadthan.lmplight.mpeg2

import android.os.Handler
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.video.DecoderVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener

/**
 * FEAT-030a2 — renderer vidéo Media3 du décodeur intégré (comme les extensions vp9 / av1 de Media3) : images YUV
 * rendues par `VideoDecoderGLSurfaceView` (conversion YUV → RVB en GL), ou sur une Surface en YV12 (variante de Q2).
 * Les `DecoderCounters` (décodées, affichées, perdues, sautées) restent ceux de `Lecture bilan`.
 */
@UnstableApi
class Mpeg2VideoRenderer(
    handler: Handler?,
    listener: VideoRendererEventListener?,
    private val threads: Int,
    private val stats: Mpeg2Stats,
) : DecoderVideoRenderer(0, handler, listener, 50) {
    private var decoder: Mpeg2Decoder? = null

    override fun getName() = "Mpeg2VideoRenderer"

    override fun supportsFormat(format: Format): Int = when {
        !MimeTypes.VIDEO_MPEG2.equals(format.sampleMimeType, ignoreCase = true) ->
            RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        !Mpeg2Native.status.available -> RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        else -> RendererCapabilities.create(C.FORMAT_HANDLED, RendererCapabilities.ADAPTIVE_SEAMLESS,
            RendererCapabilities.TUNNELING_NOT_SUPPORTED)
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): Mpeg2Decoder {
        // 8 images d'avance (≈ 330 ms à 24 i/s) : absorbe les à-coups du fil de décodage
        val input = if (format.maxInputSize != Format.NO_VALUE) format.maxInputSize else 256 * 1024
        return Mpeg2Decoder(8, 8, input, threads, format.initializationData.firstOrNull(), stats).also { decoder = it }
    }

    override fun renderOutputBufferToSurface(outputBuffer: VideoDecoderOutputBuffer, surface: Surface) {
        val data = outputBuffer.data
        val r = if (data == null) -1 else Mpeg2Native.nativeRenderSurface(surface, data, outputBuffer.width,
            outputBuffer.height, outputBuffer.yStride, outputBuffer.uvStride)
        outputBuffer.release()
        if (r != 0) throw Mpeg2DecoderException("rendu sur la Surface impossible ($r)")
    }

    override fun setDecoderOutputMode(outputMode: Int) {
        decoder?.outputMode = outputMode
    }

    override fun canReuseDecoder(decoderName: String, oldFormat: Format, newFormat: Format) =
        DecoderReuseEvaluation(decoderName, oldFormat, newFormat, DecoderReuseEvaluation.REUSE_RESULT_YES_WITHOUT_RECONFIGURATION, 0)
}
