package io.github.manadthan.lmplight.mpeg2

import android.os.Handler
import android.os.SystemClock
import android.view.Surface
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.VideoDecoderOutputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.RendererCapabilities
import androidx.media3.exoplayer.source.MediaSource
import io.github.manadthan.lmplight.LightVideoView
import io.github.manadthan.lmplight.SyncProbe
import io.github.manadthan.lmplight.core.FieldChooser
import io.github.manadthan.lmplight.core.VsyncScheduler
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
    /** FEAT-030b : images à ne pas présenter (paliers qui reculent) et mesure de l'écart image / son. */
    private val probe: SyncProbe? = null,
) : DecoderVideoRenderer(0, handler, listener, 50) {
    private var decoder: Mpeg2Decoder? = null
    @Volatile private var streamOffsetUs = 0L
    /** FEAT-045b — vue qui cale les images sur l'écran ; null : image affichée dès que rendue. */
    @Volatile var view: LightVideoView? = null
    /** Avance donnée à la position vue par Media3 (µs) : négative = retard ([RELEASE_COMPENSATION_US]). */
    private var leadUs = -RELEASE_COMPENSATION_US
    private var lastPositionUs = 0L
    private var lastElapsedUs = 0L

    override fun getName() = "Mpeg2VideoRenderer"

    override fun supportsFormat(format: Format): Int = when {
        !MimeTypes.VIDEO_MPEG2.equals(format.sampleMimeType, ignoreCase = true) ->
            RendererCapabilities.create(C.FORMAT_UNSUPPORTED_TYPE)
        !Mpeg2Native.status.available -> RendererCapabilities.create(C.FORMAT_UNSUPPORTED_SUBTYPE)
        else -> RendererCapabilities.create(C.FORMAT_HANDLED, RendererCapabilities.ADAPTIVE_SEAMLESS,
            RendererCapabilities.TUNNELING_NOT_SUPPORTED)
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?): Mpeg2Decoder {
        // Images d'avance : absorbe les à-coups du fil de décodage, et choix de la trame des disques entrelacés (FEAT-045)
        val input = if (format.maxInputSize != Format.NO_VALUE) format.maxInputSize else 256 * 1024
        return Mpeg2Decoder(8, FieldChooser.OUTPUT_BUFFERS, input, threads, format.initializationData.firstOrNull(), stats,
            probe?.let { p -> { timeUs: Long -> (timeUs - streamOffsetUs) in p.skips } }, probe?.fields).also { decoder = it }
    }

    override fun onStreamChanged(formats: Array<out Format>, startPositionUs: Long, offsetUs: Long,
                                 mediaPeriodId: MediaSource.MediaPeriodId) {
        streamOffsetUs = offsetUs
        probe?.onStreamOffset?.invoke(offsetUs)
        super.onStreamChanged(formats, startPositionUs, offsetUs, mediaPeriodId)
    }

    /**
     * FEAT-030d (correction 4, retour Tab S3 APK 269 : écart image / son constant de +23-24 ms, p95 28,6 ms, sans
     * dérive) — `DecoderVideoRenderer` rend une image dès qu'elle est en avance de moins de 30 ms, sans heure d'affichage
     * programmée (contrairement au chemin MediaCodec) : les images partent ≈ 24 ms trop tôt. Le renderer voit l'horloge
     * retardée de [RELEASE_COMPENSATION_US] : il rend l'image au plus près de son heure. Horloge de la lecture (son),
     * décalages du catalogue et mesure (`SyncProbe`, horloge vraie) inchangés.
     */
    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        lastPositionUs = positionUs; lastElapsedUs = elapsedRealtimeUs
        // FEAT-045b : calée, l'image est remise plus tôt et l'écran l'affiche à son heure ; sinon, comme avant
        val v = view
        leadUs = if (v != null && v.paced) VsyncScheduler.renderLeadUs(v.speed.toDouble(), v.ahead) else -RELEASE_COMPENSATION_US
        super.render(positionUs + leadUs, elapsedRealtimeUs)
    }

    // Media3 juge le retard sur la position avancée : mêmes seuils réels qu'avant FEAT-045b
    override fun shouldDropOutputBuffer(earlyUs: Long, elapsedRealtimeUs: Long) =
        super.shouldDropOutputBuffer(earlyUs + leadUs + RELEASE_COMPENSATION_US, elapsedRealtimeUs)

    override fun shouldDropBuffersToKeyframe(earlyUs: Long, elapsedRealtimeUs: Long) =
        super.shouldDropBuffersToKeyframe(earlyUs + leadUs + RELEASE_COMPENSATION_US, elapsedRealtimeUs)

    /** Position du son maintenant (µs, axe des images). */
    private fun clockUs(): Long =
        lastPositionUs + ((SystemClock.elapsedRealtimeNanos() / 1000 - lastElapsedUs) * (view?.speed ?: 1f)).toLong()

    /** FEAT-030b S9 / FEAT-045b S1 : image remise à GL ; en lecture, la vue vise un rafraîchissement de l'écran. */
    override fun renderOutputBuffer(outputBuffer: VideoDecoderOutputBuffer, presentationTimeUs: Long, outputFormat: Format) {
        val now = System.nanoTime()
        val started = state == Renderer.STATE_STARTED
        val shownAt = view?.plan(outputBuffer.timeUs, if (started) clockUs() else null, now)
        if (started) probe?.record(outputBuffer.timeUs, lastPositionUs, lastElapsedUs, shownAt ?: now)
        super.renderOutputBuffer(outputBuffer, presentationTimeUs, outputFormat)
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

    companion object {
        /** Correction de l'avance de rendu du décodeur intégré (mesurée sur Tab S3 : +24 ms ; visé : médiane ≤ 15 ms). */
        const val RELEASE_COMPENSATION_US = 20_000L
    }
}
