package io.github.manadthan.lmplight.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/** FEAT-105 A1, A5 — trames AC-3 reconstituées et datées à partir des paquets du DVD ; décodeur annoncé. */
class Ac3Test {
    /** En-têtes d'un DVD à 48 kHz : code de taille 8 = 384 octets (96 kbit/s, piste japonaise de la Dragon Box), 28 = 1 536 octets (384 kbit/s). */
    private fun frame(code: Int, seed: Int): ByteArray {
        val b = Random(seed).nextBytes(MenuAc3Demuxer.ac3FrameSize(code))
        for (i in b.indices) if (b[i] == 0x0B.toByte()) b[i] = 0
        b[0] = 0x0B; b[1] = 0x77; b[4] = code.toByte()
        return b
    }

    /** Paquets comme sur le disque : [size] octets de son, instant de la première trame qui y commence, sinon celui du paquet d'avant. */
    private fun packets(frames: List<ByteArray>, size: Int, startUs: Long = 1_000_000): List<Pair<ByteArray, Long>> {
        val starts = frames.runningFold(0) { a, f -> a + f.size }.dropLast(1)
        val all = frames.fold(ByteArray(0)) { a, f -> a + f }
        var last = 0L
        return (all.indices step size).map { o ->
            starts.indexOfFirst { it >= o && it < o + size }.let { if (it >= 0) last = startUs + it * Ac3Framer.FRAME_US }
            all.copyOfRange(o, minOf(o + size, all.size)) to last
        }
    }

    private fun Ac3Framer.feed(p: Pair<ByteArray, Long>) = feed(p.first, 0, p.first.size, p.second)

    @Test fun framesAreWholeAndDated() {
        for ((code, size) in listOf(8 to 2010, 28 to 2010, 36 to 2010, 28 to 100, 8 to 7)) {
            val frames = List(60) { frame(code, it) }
            val framer = Ac3Framer()
            val out = packets(frames, size).flatMap { framer.feed(it) } + framer.feed(byteArrayOf(0x0B, 0x77, 0, 0, code.toByte()) to 1_000_000 + 60 * Ac3Framer.FRAME_US)
            assertEquals("$code/$size", 60, out.size)
            out.forEachIndexed { i, f ->
                assertArrayEquals(frames[i], f.data)
                assertEquals("trame $i ($code/$size)", 1_000_000 + i * Ac3Framer.FRAME_US, f.timeUs)
            }
            assertEquals(0L, framer.lost); assertEquals(0L, framer.maxGapUs)
        }
    }

    /** Saut : le paquet d'arrivée commence par la fin d'une trame, où un faux début peut se trouver. */
    @Test fun afterAJump() {
        val frames = List(20) { frame(28, it) }
        frames[2][700] = 0x0B; frames[2][701] = 0x77; frames[2][704] = 8
        val framer = Ac3Framer()
        packets(frames, 2010).take(3).forEach { framer.feed(it) }
        framer.reset()
        assertNull(framer.expectedUs)
        val tail = frames[2].copyOfRange(600, 1536) + frames[3] + frames[4] + frames[5]
        val out = framer.feed(tail to 5_000_000)
        assertArrayEquals(frames[3], out[0].data)
        assertEquals(listOf(5_000_000L, 5_032_000L, 5_064_000L), out.map { it.timeUs })
        assertEquals(936L, framer.lost)
        assertEquals(5_096_000L, framer.expectedUs)
    }

    /** Octets abîmés : la suite repart sur une vraie trame, à son heure. */
    @Test fun damagedStream() {
        val frames = List(40) { frame(28, it) }
        val framer = Ac3Framer()
        val out = packets(frames, 2010).flatMapIndexed { i, p -> framer.feed(if (i == 10) ByteArray(p.first.size) to p.second else p) }
        assertTrue("${out.size}", out.size in 35..39)
        assertTrue(framer.lost > 0)
        val last = out.last()
        assertEquals(1_000_000 + frames.indexOfFirst { it.contentEquals(last.data) } * Ac3Framer.FRAME_US, last.timeUs)
        repeat(200) { framer.feed(Random(it).nextBytes(2010) to it * 1000L) }
    }

    @Test fun announcedDecoder() {
        val lib = IntegratedDecoder("9.1", null, "mpeg2video,ac3", "LGPL version 2.1 or later")
        assertEquals("son AC-3 : MediaCodec OMX.dolby.ac3.decoder\n", Ac3Rule.render(listOf(DecoderInfo("OMX.dolby.ac3.decoder", "audio/ac3")), lib))
        assertEquals("son AC-3 : décodeur intégré (aucun décodeur audio/ac3 MediaCodec)\n", Ac3Rule.render(listOf(DecoderInfo("c2.android.flac.decoder", "audio/flac")), lib))
        assertEquals("son AC-3 : aucun décodeur\n", Ac3Rule.render(emptyList(), lib.copy(decoders = "mpeg2video")))
    }
}
