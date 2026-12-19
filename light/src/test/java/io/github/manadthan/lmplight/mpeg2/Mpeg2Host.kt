package io.github.manadthan.lmplight.mpeg2

import io.github.manadthan.lmplight.core.Mpeg2EsParser
import io.github.manadthan.lmplight.core.VideoFrame
import io.github.manadthan.lmplight.core.VideoSink
import org.junit.Assert.assertTrue
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest

/**
 * FEAT-030a2 — décodeur intégré compilé pour l'hôte (`light.native`, tâche :light:hostNative : même code C que
 * l'APK, FFmpeg de la même version), piloté comme le fait [Mpeg2Decoder].
 */
class Mpeg2Host(threads: Int = 2) : AutoCloseable {
    class Out(val pts: Long, val md5: String, val flags: Long)

    val handle: Long
    private val info = LongArray(Mpeg2Native.INFO)
    private var input = ByteBuffer.allocateDirect(256 * 1024)
    private var frame = ByteBuffer.allocateDirect(720 * 576 * 3 / 2)
    val out = ArrayList<Out>()
    var packets = 0L; private set

    init {
        ensureLoaded()
        val err = arrayOfNulls<String>(1)
        handle = Mpeg2Native.nativeOpen(threads, null, err)
        assertTrue("ouverture : ${err[0]}", handle != 0L)
    }

    val errors: Long get() = info[7]
    val frames: Long get() = info[6]

    /** Décode un paquet ; l'image rendue (s'il y en a une) est ajoutée à [out] avec la MD5 de ses plans Y, U, V. */
    fun decode(data: ByteArray, off: Int = 0, len: Int = data.size, pts: Long = 0) {
        if (input.capacity() < len) input = ByteBuffer.allocateDirect(len * 2)
        input.clear(); input.put(data, off, len); input.flip()
        packets++
        if (Mpeg2Native.nativeDecode(handle, input, 0, len, pts, info) == 1) take()
    }

    fun drain() { while (Mpeg2Native.nativeDrain(handle, info) == 1) take() }

    fun flush() = Mpeg2Native.nativeFlush(handle)

    private fun take() {
        val w = info[0].toInt(); val h = info[1].toInt()
        val size = w * h + 2 * ((w + 1) / 2) * ((h + 1) / 2)
        if (frame.capacity() < size) frame = ByteBuffer.allocateDirect(size)
        check(Mpeg2Native.nativeCopy(handle, frame, w, (w + 1) / 2) == 0)
        val bytes = ByteArray(size)
        frame.clear(); frame.get(bytes)
        out += Out(info[2], md5(bytes), info[3])
    }

    override fun close() = Mpeg2Native.nativeClose(handle)

    companion object {
        fun ensureLoaded() {
            val s = Mpeg2Native.status
            assertTrue("bibliothèque hôte (${System.getProperty("light.native")}) : ${s.error}", s.available)
        }

        fun md5(b: ByteArray): String = MessageDigest.getInstance("MD5").digest(b).joinToString("") { "%02x".format(it) }

        /** Découpe un flux élémentaire MPEG-2 en images (unités d'accès, ordre de décodage) avec le parseur de light-core. */
        fun split(es: ByteArray): List<VideoFrame> {
            val frames = ArrayList<VideoFrame>()
            val p = Mpeg2EsParser(object : VideoSink { override fun onFrame(frame: VideoFrame) { frames += frame } })
            p.feed(es, 0, es.size, 0, 0)
            p.flush()
            return frames
        }

        fun resource(name: String): ByteArray =
            requireNotNull(Mpeg2Host::class.java.getResourceAsStream("/$name")) { "ressource $name" }.use { it.readBytes() }

        /** Ligne du résumé lu par le labo (tools/light_check.py) : `-Plight.mpeg2report`. */
        @Synchronized fun report(key: String, value: String) {
            println("$key\t$value")
            System.getProperty("light.mpeg2report")?.let(::File)?.let { it.parentFile?.mkdirs(); it.appendText("$key\t$value\n") }
        }
    }
}
