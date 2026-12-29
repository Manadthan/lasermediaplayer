package io.github.manadthan.lmplight.ac3

import android.os.Handler
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import androidx.media3.decoder.CryptoConfig
import androidx.media3.decoder.DecoderException
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.decoder.SimpleDecoder
import androidx.media3.decoder.SimpleDecoderOutputBuffer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DecoderAudioRenderer
import io.github.manadthan.lmplight.LightLog
import io.github.manadthan.lmplight.core.Ac3Framer

@UnstableApi
class Ac3DecoderException(message: String, cause: Throwable? = null) : DecoderException(message, cause)

/**
 * FEAT-105 — décodeur Media3 (`SimpleDecoder`, fil propre) : un échantillon = un paquet de son du DVD, dont les trames AC-3 sont
 * reconstituées par [Ac3Framer]. En cours de lecture, un paquet qui n'en termine aucune donne un tampon vide, pas un tampon « sauté » :
 * Media3 y verrait une coupure du son.
 */
@UnstableApi
class Ac3Decoder : SimpleDecoder<DecoderInputBuffer, SimpleDecoderOutputBuffer, Ac3DecoderException>(
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<DecoderInputBuffer>(BUFFERS) as Array<DecoderInputBuffer>),
    @Suppress("UNCHECKED_CAST") (arrayOfNulls<SimpleDecoderOutputBuffer>(BUFFERS) as Array<SimpleDecoderOutputBuffer>)) {
    private val decoder = Ac3FrameDecoder()
    private val framer = Ac3Framer()
    private var packet = ByteArray(PACKET_BYTES)

    init {
        if (!decoder.opened) throw Ac3DecoderException("ouverture du décodeur AC-3 intégré impossible")
        setInitialInputBufferSize(PACKET_BYTES)
    }

    /** Trames remplacées par du silence. */
    val errors: Long get() = decoder.errors

    override fun getName() = Ac3FrameDecoder.NAME
    override fun createInputBuffer() = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_DIRECT)
    override fun createOutputBuffer() = SimpleDecoderOutputBuffer { releaseOutputBuffer(it) }
    override fun createUnexpectedDecodeException(error: Throwable) = Ac3DecoderException("erreur inattendue du décodeur AC-3 intégré", error)

    override fun decode(inputBuffer: DecoderInputBuffer, outputBuffer: SimpleDecoderOutputBuffer, reset: Boolean): Ac3DecoderException? {
        if (reset) { framer.reset(); decoder.flush() }
        val data = inputBuffer.data ?: return null
        val n = data.remaining()
        if (packet.size < n) packet = ByteArray(n)
        data.get(packet, 0, n)
        val frames = framer.feed(packet, 0, n, inputBuffer.timeUs)
        val timeUs = frames.firstOrNull()?.timeUs ?: framer.expectedUs
        if (timeUs == null) { outputBuffer.shouldBeSkipped = true; return null }      // départ : la première trame n'est pas encore complète
        val out = outputBuffer.init(timeUs, frames.size * Ac3FrameDecoder.PCM_BYTES)
        frames.forEachIndexed { i, f -> decoder.decode(f.data, out, i * Ac3FrameDecoder.PCM_BYTES) }
        return null
    }

    override fun release() {
        super.release()   // attend la fin du fil de décodage
        if (errors > 0) LightLog.w("Son AC-3 : $errors trames illisibles remplacées par du silence")
        decoder.close()
    }

    private companion object {
        const val BUFFERS = 16
        const val PACKET_BYTES = 2048
    }
}

/** FEAT-105 — son AC-3 du DVD sur un appareil sans décodeur `audio/ac3` ; proposé à Media3 après MediaCodec, qui garde la priorité. */
@UnstableApi
class Ac3AudioRenderer(handler: Handler?, listener: AudioRendererEventListener?, sink: AudioSink) :
    DecoderAudioRenderer<Ac3Decoder>(handler, listener, sink) {
    override fun getName() = "Ac3AudioRenderer"

    override fun supportsFormatInternal(format: Format): Int = when {
        format.sampleMimeType != MimeTypes.AUDIO_AC3 -> C.FORMAT_UNSUPPORTED_TYPE
        !Ac3Native.available || !sinkSupportsFormat(PCM) -> C.FORMAT_UNSUPPORTED_SUBTYPE
        else -> C.FORMAT_HANDLED
    }

    override fun createDecoder(format: Format, cryptoConfig: CryptoConfig?) = Ac3Decoder()
    override fun getOutputFormat(decoder: Ac3Decoder): Format = PCM

    private companion object {
        val PCM: Format = Util.getPcmFormat(C.ENCODING_PCM_16BIT, Ac3FrameDecoder.CHANNELS, Ac3Framer.SAMPLE_RATE)
    }
}
