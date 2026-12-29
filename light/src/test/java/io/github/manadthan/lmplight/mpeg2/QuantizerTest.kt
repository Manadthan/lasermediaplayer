package io.github.manadthan.lmplight.mpeg2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

/** FEAT-100 S1 — quantificateur de chaque macrobloc rendu par le vrai code natif, sur des images encodées avec un quantificateur connu. */
class QuantizerTest {
    private val ffmpeg = System.getProperty("light.ffmpeg") ?: "ffmpeg"

    /** Quantificateurs des images d'une mire de 12 images (sauf la dernière) encodée à l'échelle [q] (table linéaire de MPEG-2 : 2 × [q]). */
    private fun decoded(q: Int): List<ByteArray> {
        val p = ProcessBuilder(ffmpeg, "-v", "error", "-f", "lavfi", "-i", "testsrc2=size=720x480:rate=25", "-frames:v", "12", "-pix_fmt", "yuv420p",
            "-c:v", "mpeg2video", "-qmin", "$q", "-qmax", "$q", "-q:v", "$q", "-bf", "2", "-g", "12", "-f", "mpeg2video", "-").redirectError(File("/dev/null")).start()
        val es = p.inputStream.readBytes(); assertEquals("code de sortie de ffmpeg", 0, p.waitFor())
        val info = LongArray(Mpeg2Native.INFO); val input = ByteBuffer.allocateDirect(1 shl 20); val quant = ByteBuffer.allocateDirect(120 * 68)
        val out = ArrayList<ByteArray>(); var drained = 0
        Mpeg2Host(2).use { host ->
            assertEquals("rien avant la première image", -1, Mpeg2Native.nativeQuant(host.handle, quant))
            fun take() {
                assertEquals("tampon trop petit", -1, Mpeg2Native.nativeQuant(host.handle, ByteBuffer.allocateDirect(10)))
                val n = Mpeg2Native.nativeQuant(host.handle, quant); assertEquals("45 × 30 macroblocs", 45 * 30, n)
                out += ByteArray(n).also { quant.clear(); quant.get(it) }
            }
            for ((n, f) in Mpeg2Host.split(es).withIndex()) {
                input.clear(); input.put(f.data); input.flip()
                if (Mpeg2Native.nativeDecode(host.handle, input, 0, f.data.size, n.toLong(), info) == 1) take()
            }
            // FFmpeg n'exporte rien pour la dernière image du flux, rendue au vidage : le filtre s'en passe alors
            while (Mpeg2Native.nativeDrain(host.handle, info) == 1) { drained++; assertEquals("image du vidage", -1, Mpeg2Native.nativeQuant(host.handle, quant)) }
            assertEquals("une seule image au vidage", 1, drained)
        }
        return out
    }

    @Test fun quantizerOfEveryMacroblockIsReported() {
        assumeTrue("ffmpeg absent", runCatching { ProcessBuilder(ffmpeg, "-version").redirectErrorStream(true).start().let { it.inputStream.readBytes(); it.waitFor() } == 0 }.getOrDefault(false))
        Mpeg2Host.ensureLoaded()
        for (q in listOf(2, 6, 14)) {
            val images = decoded(q); assertEquals(11, images.size)
            assertTrue("échelle $q", images.all { image -> image.all { it.toInt() == 2 * q } })
        }
    }
}
