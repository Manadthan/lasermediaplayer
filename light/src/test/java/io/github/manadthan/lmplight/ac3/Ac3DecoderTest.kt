package io.github.manadthan.lmplight.ac3

import androidx.media3.common.util.UnstableApi
import io.github.manadthan.lmplight.core.Ac3Framer
import io.github.manadthan.lmplight.core.DvdAudioCodec
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.LightDisc
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmplight.core.VideoFrame
import io.github.manadthan.lmplight.core.VideoSink
import io.github.manadthan.lmplight.core.VobDemuxer
import io.github.manadthan.lmplight.mpeg2.Mpeg2Host
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.sqrt
import kotlin.random.Random

/**
 * FEAT-104 A2, A3 — décodeur AC-3 intégré compilé pour l'hôte (même code C que l'APK). A2 : sons synthétiques, trames abîmées, mémoire.
 * A3 : paquets de vrais disques passés dans [Ac3Decoder], comme le fait Media3, comparés au `ffmpeg` du labo : épisode 103 du Vol. 18
 * (`-Plight.iso`) et épisode 1 de la Dragon Box US (`LIGHT_EXTRACTS`), l'un des disques refusés par la Retroid Pocket 6.
 */
@UnstableApi
class Ac3DecoderTest {
    private fun frames(name: String): List<ByteArray> {
        val b = Mpeg2Host.resource(name)
        return Ac3Framer().feed(b + b.copyOf(5), 0, b.size + 5, 0).map { it.data }
    }

    private fun decode(frames: List<ByteArray>): Pair<ShortArray, Long> {
        Mpeg2Host.ensureLoaded()
        val out = ByteBuffer.allocateDirect(frames.size * Ac3FrameDecoder.PCM_BYTES).order(ByteOrder.nativeOrder())
        val errors = Ac3FrameDecoder().use { d ->
            assertTrue(d.opened)
            frames.forEachIndexed { i, f -> d.decode(f, out, i * Ac3FrameDecoder.PCM_BYTES) }
            d.errors
        }
        return ShortArray(out.capacity() / 2).also { out.asShortBuffer().get(it) } to errors
    }

    /** Valeur efficace d'une voie, 1 000 premiers instants exclus. */
    private fun rms(pcm: ShortArray, channel: Int): Double {
        val v = (1000 until pcm.size / 2).map { pcm[2 * it + channel].toDouble() }
        return sqrt(v.sumOf { it * it } / v.size)
    }

    @Test fun a2Synthetic() {
        val (mono, e1) = decode(frames("synthetic-mono.ac3"))
        assertTrue(mono.indices.step(2).all { mono[it] == mono[it + 1] })
        assertEquals(20 * 2 * Ac3Framer.SAMPLES, mono.size)
        assertEquals("sinus à 0,5", 0.5 * 32768 / sqrt(2.0), rms(mono, 0), 300.0)
        val (center, e2) = decode(frames("synthetic-center51.ac3"))
        assertTrue("voix au centre entendue des deux côtés", rms(center, 0) > 3000 && abs(rms(center, 0) - rms(center, 1)) < 1.0)
        val (left, e3) = decode(frames("synthetic-left.ac3"))
        assertEquals("gauche", 0.5 * 32768 / sqrt(2.0), rms(left, 0), 300.0)
        assertTrue("droite muette : ${rms(left, 1)}", rms(left, 1) < 10)
        assertEquals(0L, e1 + e2 + e3)
        assertEquals("décodeurs fermés", 0, Ac3Native.nativeOpenCount())
    }

    @Test fun a2DamagedFrames() {
        val good = frames("synthetic-center51.ac3")
        val rnd = Random(104)
        val bad = List(5000) { i ->
            val f = good[i % good.size].copyOf()
            when (i % 4) {
                0 -> rnd.nextBytes(f, 5, f.size)
                1 -> repeat(20) { f[rnd.nextInt(5, f.size)] = rnd.nextInt().toByte() }
                2 -> return@List rnd.nextBytes(rnd.nextInt(1, 3841))
                else -> return@List f.copyOf(rnd.nextInt(1, f.size))
            }
            f
        }
        val (_, errors) = decode(bad)
        assertTrue("trames illisibles comptées : $errors", errors > 1000)
        val (pcm, e) = decode(listOf(ByteArray(1536)))
        assertTrue("silence", e == 1L && pcm.all { it == 0.toShort() })
        assertEquals("décodeurs fermés", 0, Ac3Native.nativeOpenCount())
    }

    private class Packet(val data: ByteArray, val timeUs: Long)

    /** Paquets AC-3 de [seconds] s de l'épisode, par piste, horodatés comme par `EpisodeExtractor`. */
    private fun packets(iso: File, episode: Int, seconds: Int): Map<Int, List<Packet>> = FileByteSource(iso).use { src ->
        val d = LightDisc.open(src, iso.name)
        val tl = EpisodeTimeline.build(d.cells(d.episodes.first { it.episode == episode })) { s -> src.read(s * SECTOR, SECTOR) }
        val out = HashMap<Int, ArrayList<Packet>>()
        val demuxer = VobDemuxer(tl, object : VideoSink { override fun onFrame(frame: VideoFrame) {} }, { id, codec, pts, b, o, n ->
            if (codec == DvdAudioCodec.AC3 && pts < seconds * 90_000L) out.getOrPut(id) { ArrayList() } += Packet(b.copyOfRange(o, o + n), pts * 100 / 9)
        })
        val (start, count) = tl.runsFrom(0).first()
        for (v in 0 until minOf(count, seconds * 700L)) demuxer.feed(v, src.read((start + v) * SECTOR, SECTOR), 0)
        out
    }

    /** Pilote [Ac3Decoder] comme `DecoderAudioRenderer` : paquets en entrée, son en sortie, instants contrôlés. */
    private fun play(packets: List<Packet>): ShortArray {
        val pcm = java.io.ByteArrayOutputStream()
        val decoder = Ac3Decoder()
        var i = 0; var ended = false; var expected = -1L
        val limit = System.nanoTime() + 60_000_000_000
        while (!ended) {
            check(System.nanoTime() < limit) { "décodeur bloqué" }
            val input = if (i <= packets.size) decoder.dequeueInputBuffer() else null
            if (input != null) {
                if (i == packets.size) input.addFlag(androidx.media3.common.C.BUFFER_FLAG_END_OF_STREAM)
                else { val p = packets[i]; input.timeUs = p.timeUs; input.ensureSpaceForWrite(p.data.size); input.data!!.put(p.data); input.flip() }
                decoder.queueInputBuffer(input); i++
            }
            val out = decoder.dequeueOutputBuffer()
            if (out == null) { if (input == null) Thread.sleep(1); continue }
            if (out.isEndOfStream) ended = true else {
                if (pcm.size() > 0) assertEquals("aucun tampon sauté en cours de lecture", 0, out.skippedOutputBufferCount)
                val n = out.data!!.remaining()
                if (expected >= 0) assertTrue("instant ${out.timeUs}, attendu $expected", abs(out.timeUs - expected) <= 12_000)
                expected = out.timeUs + n / 4 * 1_000_000L / Ac3Framer.SAMPLE_RATE
                val b = ByteArray(n); out.data!!.get(b); pcm.write(b)
            }
            out.release()
        }
        assertEquals("trames illisibles", 0L, decoder.errors)
        decoder.release()
        val b = ByteBuffer.wrap(pcm.toByteArray()).order(ByteOrder.nativeOrder()).asShortBuffer()
        return ShortArray(b.remaining()).also { b.get(it) }
    }

    private fun compare(name: String, iso: File, episode: Int, tracks: Map<Int, Int>) {
        val ffmpeg = System.getProperty("light.ffmpeg") ?: "ffmpeg"
        assumeTrue("ffmpeg du labo absent ($ffmpeg)", runCatching { ProcessBuilder(ffmpeg, "-version").start().waitFor() == 0 }.getOrDefault(false))
        Mpeg2Host.ensureLoaded()
        val all = packets(iso, episode, 60)
        assertEquals(tracks.keys, all.keys)
        for ((id, channels) in tracks) {
            val pcm = play(all.getValue(id))
            assertTrue("$name : ${pcm.size / 2} instants", pcm.size / 2 / Ac3Framer.SAMPLE_RATE in 58..61)
            val es = File.createTempFile("ac3-$name", ".ac3")
            val raw = File.createTempFile("ac3-$name", ".pcm")
            try {
                es.outputStream().buffered().use { o -> all.getValue(id).forEach { o.write(it.data) } }
                val p = ProcessBuilder(ffmpeg, "-hide_banner", "-nostdin", "-loglevel", "error", "-y", "-downmix", "stereo", "-i", es.path, "-f", "s16le", raw.path)
                    .redirectError(ProcessBuilder.Redirect.INHERIT).start()
                assertTrue(p.waitFor(2, TimeUnit.MINUTES)); assertEquals(0, p.exitValue())
                val rb = ByteBuffer.wrap(raw.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
                val ref = ShortArray(rb.remaining()).also { rb.get(it) }
                var worst = 0; var energy = 0.0
                val n = minOf(pcm.size / 2, ref.size / channels)
                for (k in 0 until n) for (c in 0..1) {
                    val r = ref[k * channels + if (channels == 2) c else 0].toInt()
                    worst = maxOf(worst, abs(pcm[2 * k + c] - r)); energy += r.toDouble() * r
                }
                assertTrue("$name : son présent", sqrt(energy / n) > 100)
                assertTrue("$name %x : écart maximal $worst".format(id), worst <= 1)
                Mpeg2Host.report("FEAT-104 A3 $name %x".format(id), "$n instants, écart maximal $worst / 32768")
            } finally { es.delete(); raw.delete() }
        }
        assertEquals("décodeurs fermés", 0, Ac3Native.nativeOpenCount())
    }

    @Test fun a3Volume18() {
        val iso = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }
        assumeTrue("ISO de référence absent (-Plight.iso)", iso != null)
        compare("Vol. 18", iso!!, 103, mapOf(0x80 to 2))
    }

    @Test fun a3DragonBox() {
        val iso = System.getenv("LIGHT_EXTRACTS")?.let { File(it, "DRAGON_BOX_S1_D1.iso") }?.takeIf { it.isFile }
        assumeTrue("extrait de la Dragon Box absent (LIGHT_EXTRACTS)", iso != null)
        compare("Dragon Box S1 D1", iso!!, 1001, mapOf(0x80 to 2, 0x81 to 1))
    }
}
