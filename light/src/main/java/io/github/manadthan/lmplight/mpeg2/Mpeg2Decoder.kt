package io.github.manadthan.lmplight.mpeg2

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.VideoDecoderOutputBuffer
import io.github.manadthan.lmplight.core.DecodeTimes
import io.github.manadthan.lmplight.core.FieldChooser
import io.github.manadthan.lmplight.core.FieldVotes
import io.github.manadthan.lmplight.core.SoftEdges
import java.nio.ByteBuffer

/** FEAT-030a2 — erreur du décodeur intégré (ouverture impossible, rendu Surface refusé). */
@UnstableApi
class Mpeg2DecoderException(message: String, cause: Throwable? = null) : DecoderException(message, cause)

/** Compteurs du décodeur intégré lus par le lecteur (`Lecture bilan`, S5) : images sautées et temps de décodage. */
class Mpeg2Stats {
    @Volatile var errors = 0L
    val times = DecodeTimes()
}

/**
 * FEAT-030a2 — décodeur Media3 (`SimpleDecoder`, fil propre) autour de [Mpeg2Native] : un échantillon = une image
 * MPEG-2 (démuxeur de FEAT-030a), sortie YUV 4:2:0 dans le [VideoDecoderOutputBuffer] (rendu GL ou Surface).
 * FFmpeg rend les images dans l'ordre d'affichage : l'horodatage de sortie est celui de l'image rendue, pas celui de
 * l'échantillon d'entrée. Sans image (retard du réordonnancement, image corrompue ou perdue — S3) le tampon est
 * sauté ; les images sautées par le décodeur sont comptées dans [stats]. Jamais d'exception pour un flux abîmé.
 */
@UnstableApi
class Mpeg2Decoder(
    inputBuffers: Int,
    outputBuffers: Int,
    initialInputSize: Int,
    threads: Int,
    extradata: ByteArray?,
    private val stats: Mpeg2Stats,
    /** FEAT-030b : vrai pour une image à ne pas présenter (horodatage de sortie, domaine du renderer). */
    private val skip: ((Long) -> Boolean)? = null,
    /** FEAT-045 S3 : reçoit la comparaison des trames de chaque image décodée. */
    private val fields: FieldChooser? = null,
) : SimpleDecoder<DecoderInputBuffer, VideoDecoderOutputBuffer, Mpeg2DecoderException>(
    // tableaux remplis par SimpleDecoder (createInputBuffer / createOutputBuffer)
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<DecoderInputBuffer>(inputBuffers) as Array<DecoderInputBuffer>),
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<VideoDecoderOutputBuffer>(outputBuffers) as Array<VideoDecoderOutputBuffer>)) {

    private val handle: Long
    private val info = LongArray(Mpeg2Native.INFO)
    /** FEAT-100 — quantificateurs de l'image décodée : un octet par macrobloc de 16 × 16 points (1 920 × 1 088 au plus). */
    private val quant = ByteBuffer.allocateDirect(120 * 68)
    /** Erreurs des décodeurs précédents de la même lecture (compteur cumulé). */
    private val errorsBase = stats.errors

    /** Mode de sortie du renderer (`C.VIDEO_OUTPUT_MODE_*`). */
    @Volatile var outputMode: Int = C.VIDEO_OUTPUT_MODE_NONE

    init {
        fields?.run { wholeFrames.forget(); softEdges.forget() }
        Mpeg2Native.status.error?.let { throw Mpeg2DecoderException(it) }
        val err = arrayOfNulls<String>(1)
        handle = Mpeg2Native.nativeOpen(threads, extradata, err)
        if (handle == 0L) throw Mpeg2DecoderException("ouverture du décodeur intégré impossible : ${err[0]}")
        setInitialInputBufferSize(initialInputSize)
    }

    override fun getName() = "lmplight-ffmpeg-mpeg2video"

    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)

    override fun createOutputBuffer() = VideoDecoderOutputBuffer { releaseOutputBuffer(it) }

    override fun createUnexpectedDecodeException(error: Throwable) =
        Mpeg2DecoderException("erreur inattendue du décodeur intégré", error)

    override fun decode(inputBuffer: DecoderInputBuffer, outputBuffer: VideoDecoderOutputBuffer, reset: Boolean): Mpeg2DecoderException? {
        if (reset) { Mpeg2Native.nativeFlush(handle); fields?.reset() }
        val data = inputBuffer.data ?: return null
        val t0 = System.nanoTime()
        val got = Mpeg2Native.nativeDecode(handle, data, data.position(), data.remaining(), inputBuffer.timeUs, info)
        if (got < 0) return Mpeg2DecoderException("échantillon hors d'un tampon direct")
        if (got == 1) {
            val w = info[0].toInt()
            val h = info[1].toInt()
            val mode = outputMode
            quant.clear()
            val blocks = Mpeg2Native.nativeQuant(handle, quant)
            quant.limit(blocks.coerceAtLeast(0))
            outputBuffer.init(info[2], mode, quant.takeIf { blocks > 0 })
            fields?.onDecoded(info[2],
                if (info[10] >= 0) FieldVotes(info[8].toInt(), info[9].toInt(), info[10].toInt(),
                    info[12].toInt(), info[13].toInt(), info[14].toInt()) else null, info[11] / 1e6)
            fields?.run {                                 // FEAT-065 : image désentrelacée, jamais accentuée, donc pas mesurée
                if (info[3] and Mpeg2Native.FLAG_INTERLACED == 0L || wholeFrames.proven) {
                    val edges = IntArray(2 * SoftEdges.BUCKETS)
                    val ns = Mpeg2Native.nativeEdges(handle, edges)
                    softEdges.onDecoded(edges.takeIf { ns >= 0 }, ns / 1e6)
                }
            }
            if (skip?.invoke(info[2]) == true) {          // FEAT-030b : décodée (référence), pas présentée
                outputBuffer.shouldBeSkipped = true
                stats.times.record(System.nanoTime() - t0)
                stats.errors = errorsBase + info[7]
                return null
            }
            if (mode == C.VIDEO_OUTPUT_MODE_YUV || mode == C.VIDEO_OUTPUT_MODE_SURFACE_YUV) {
                val cs = if (info[3] and Mpeg2Native.FLAG_BT709 != 0L) VideoDecoderOutputBuffer.COLORSPACE_BT709
                    else VideoDecoderOutputBuffer.COLORSPACE_BT601
                val uv = (w + 1) / 2
                if (!outputBuffer.initForYuvFrame(w, h, w, uv, cs) ||
                    Mpeg2Native.nativeCopy(handle, outputBuffer.data!!, w, uv) != 0) outputBuffer.shouldBeSkipped = true
            } else {
                outputBuffer.width = w
                outputBuffer.height = h
            }
        } else {
            outputBuffer.shouldBeSkipped = true
        }
        stats.times.record(System.nanoTime() - t0)
        stats.errors = errorsBase + info[7]
        return null
    }

    override fun release() {
        super.release()   // attend la fin du fil de décodage
        Mpeg2Native.nativeClose(handle)
    }
}
