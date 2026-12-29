package io.github.manadthan.lmplight.ac3

import io.github.manadthan.lmplight.core.Ac3Framer
import io.github.manadthan.lmplight.mpeg2.Mpeg2Native
import java.nio.ByteBuffer

/** FEAT-105 — décodeur AC-3 de `liblmplight.so` (FFmpeg réduit, `lmp_ac3.c`), chargée par [Mpeg2Native.status]. */
object Ac3Native {
    val available: Boolean get() = Mpeg2Native.status.hasAc3

    @JvmStatic external fun nativeOpen(): Long
    /** Trame entière → [Ac3FrameDecoder.PCM_BYTES] octets écrits dans le tampon direct [out] : 1 décodée, 0 illisible (silence), -1 refusée. */
    @JvmStatic external fun nativeDecode(handle: Long, data: ByteArray, offset: Int, size: Int, out: ByteBuffer, at: Int): Int
    @JvmStatic external fun nativeFlush(handle: Long)
    @JvmStatic external fun nativeClose(handle: Long)
    @JvmStatic external fun nativeOpenCount(): Int
}

/**
 * FEAT-105 — une trame AC-3 entière → 1 536 instants à 48 kHz, stéréo, 16 bits ; silence si elle est illisible.
 * À fermer par le fil qui s'en sert, une fois fini : la mémoire native est libérée tout de suite.
 */
class Ac3FrameDecoder : AutoCloseable {
    private var handle = if (Ac3Native.available) Ac3Native.nativeOpen() else 0L
    val opened: Boolean get() = handle != 0L
    /** Trames remplacées par du silence. */
    @Volatile var errors = 0L; private set

    /** Écrit [PCM_BYTES] octets dans le tampon direct [out], à partir de l'octet [at]. */
    fun decode(frame: ByteArray, out: ByteBuffer, at: Int) {
        val r = Ac3Native.nativeDecode(handle, frame, 0, frame.size, out, at)
        check(r >= 0) { "trame AC-3 de ${frame.size} octets refusée" }
        if (r == 0) errors++
    }

    fun flush() = Ac3Native.nativeFlush(handle)

    override fun close() {
        Ac3Native.nativeClose(handle)
        handle = 0
    }

    companion object {
        const val NAME = "lmplight-ffmpeg-ac3"
        const val CHANNELS = 2
        const val PCM_BYTES = Ac3Framer.SAMPLES * CHANNELS * 2
    }
}
