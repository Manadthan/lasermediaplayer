package io.github.manadthan.lmplight

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.flac.FlacExtractor
import io.github.manadthan.lmplight.core.FlacTimeMap
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.catalog.SegmentOffset
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteOrder
import java.nio.ShortBuffer
import java.nio.channels.FileChannel
import kotlin.math.abs

/**
 * FEAT-056 A3b / A4 — la chaîne réelle (extracteur FLAC de Media3 + [SilenceExtractor]) sur un FLAC produit ici par ffmpeg
 * (bruit, donc chaque échantillon est reconnaissable), relu par ffmpeg : silences exacts, aucun échantillon perdu ni répété,
 * sauts avant, dans et après les silences. Avec `$LMP_FILM_FLAC` : aussi sur un vrai film. Sauté sans ffmpeg.
 */
@UnstableApi
class FilmSilenceTest {
    @Before fun fingerprint() = FlacChainTest.fingerprint()

    private class Track : TrackOutput {
        class Sample(val timeUs: Long, val data: ByteArray)
        val samples = ArrayList<Sample>()
        var format: Format? = null
        private val buf = ByteArrayOutputStream()
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val b = ByteArray(length); val n = input.read(b, 0, length); if (n > 0) buf.write(b, 0, n); return n
        }
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val b = ByteArray(length); data.readBytes(b, 0, length); buf.write(b, 0, length)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            val all = buf.toByteArray(); buf.reset(); buf.write(all, all.size - offset, offset)
            samples += Sample(timeUs, all.copyOfRange(all.size - offset - size, all.size - offset))
        }
    }

    private class Output : ExtractorOutput {
        val track = Track(); var seekMap: SeekMap? = null
        override fun track(id: Int, type: Int): TrackOutput = track
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }
    }

    /** Lecture d'un fichier comme `ProgressiveMediaPeriod` : ouverture à une position, reprise sur demande de l'extracteur. */
    private class Chain(val file: File, map: FlacTimeMap) : AutoCloseable {
        private val raf = RandomAccessFile(file, "r")
        val out = Output()
        val ex = SilenceExtractor(FlacExtractor(), map).also { it.init(out) }
        private lateinit var input: DefaultExtractorInput
        private fun openAt(pos: Long) {
            raf.seek(pos)
            input = DefaultExtractorInput(DataReader { b, o, n -> raf.read(b, o, n) }, pos, file.length())
        }
        init { openAt(0) }
        fun read(untilUs: Long = Long.MAX_VALUE) {
            val ph = PositionHolder()
            while (out.track.samples.lastOrNull().let { it == null || it.timeUs <= untilUs }) when (ex.read(input, ph)) {
                Extractor.RESULT_SEEK -> openAt(ph.position)
                Extractor.RESULT_END_OF_INPUT -> return
            }
        }
        fun seek(timeUs: Long) {
            val p = out.seekMap!!.getSeekPoints(timeUs).first.position
            out.track.samples.clear(); ex.seek(p, timeUs); openAt(p)
        }
        override fun close() = raf.close()
    }

    private fun run(vararg cmd: String): ByteArray {
        val p = ProcessBuilder(*cmd).redirectError(ProcessBuilder.Redirect.to(File("/dev/null"))).start()
        val out = p.inputStream.readBytes()
        assertEquals(cmd.joinToString(" "), 0, p.waitFor())
        return out
    }
    private val ffmpeg by lazy { runCatching { run("ffmpeg", "-version"); true }.getOrDefault(false) }
    /** Son décodé par ffmpeg, lu sur disque (un film entier fait 340 Mo). */
    private fun pcm(f: File): ShortBuffer {
        val raw = File(f.absoluteFile.parentFile.takeIf { it.name.startsWith("light-film") } ?: work, f.name + ".pcm")
        run("ffmpeg", "-v", "error", "-xerror", "-y", "-i", f.path, "-f", "s16le", raw.path)
        return RandomAccessFile(raw, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, raw.length()) }.order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    }
    private lateinit var work: File
    private fun ShortBuffer.part(from: Int, to: Int): ShortBuffer = duplicate().apply { position(from); limit(to) }.slice()
    private fun assertSame(what: String, a: ShortBuffer, b: ShortBuffer) = assertTrue(what, a == b)

    private fun decode(format: Format, samples: List<Track.Sample>, dir: File): ShortBuffer {
        val f = File(dir, "sortie.flac")
        val head = format.initializationData.first().copyOf()
        head[4] = 0x80.toByte()                                        // dernier bloc de métadonnées
        for (i in 21..25) head[i] = if (i == 21) (head[i].toInt() and 0xF0).toByte() else 0      // nombre total : inconnu
        for (i in 26..41) head[i] = 0                                  // MD5 : inconnu
        f.outputStream().buffered().use { o -> o.write(head); samples.forEach { o.write(it.data) } }
        return pcm(f)
    }

    private fun verify(flac: File, map: FlacTimeMap, rate: Int, dir: File): String {
        work = dir
        val original = pcm(flac)
        Chain(flac, map).use { c ->
            c.read()
            val s = ArrayList(c.out.track.samples)
            val block = 4096
            // horodatages continus : aucune coupure vue par le lecteur
            val frameUs = { n: Int -> n * 1_000_000L / rate }
            s.zipWithNext().forEach { (a, b) -> assertTrue("trou à ${a.timeUs}", b.timeUs - a.timeUs in 1..frameUs(block) + 2) }
            val decoded = decode(c.out.track.format!!, s, dir)
            // attendu : le son d'origine, avec des zéros exacts aux limites de trame
            var at = 0; var from = 0; var sum = 0L
            for (z in map.silences) {
                val cut = Math.round(z.flacUs * rate / 1e6 / block).toInt() * block
                assertSame("son avant ${z.flacUs}", original.part(from, cut), decoded.part(at, at + cut - from))
                at += cut - from; from = cut
                val n = Math.round(z.lengthUs * rate / 1e6).toInt()
                assertTrue("silence ${z.flacUs}", decoded.part(at, at + n).let { b -> (0 until n).all { b[it].toInt() == 0 } })
                assertTrue("place du silence", abs(at * 1e6 / rate - z.clockUs) <= frameUs(block) / 2 + 2)
                at += n; sum += z.lengthUs
            }
            assertSame("fin", original.part(from, original.limit()), decoded.part(at, decoded.limit()))
            assertEquals(s.last().timeUs, map.silences.sumOf { it.lengthUs } + (original.limit() - 1L) / block * block * 1_000_000L / rate, 3L)
            // sauts : les échantillons à l'instant demandé sont ceux de la lecture continue
            val reference = s.associate { it.timeUs to it.data }
            val targets = map.silences.flatMap { z -> listOf(z.clockUs - 200_000, z.clockUs - 20_000, z.clockUs, z.clockUs + z.lengthUs / 2,
                z.endUs - 20_000, z.endUs - 1_000, z.endUs, z.endUs + 1_000, z.endUs + 20_000, z.endUs + 60_000, z.endUs + 200_000) } + listOf(0L, 5_000_000L, 20_000_000L)
            for (t in targets.filter { it >= 0 && it < s.last().timeUs }) {
                c.seek(t); c.read(t + 2_000_000)
                val got = c.out.track.samples
                val kept = got.filter { it.timeUs >= t }               // SampleQueue jette ce qui précède l'instant
                assertTrue("saut $t : 1er bloc ${kept.first().timeUs}", kept.first().timeUs - t <= frameUs(block) + 2)
                kept.forEach { k -> assertArrayEquals("saut $t, bloc ${k.timeUs}",
                    (reference[k.timeUs] ?: reference[k.timeUs - 1] ?: reference[k.timeUs + 1]), k.data) }
                got.zipWithNext().forEach { (a, b) -> assertTrue("saut $t : trou à ${a.timeUs}", b.timeUs - a.timeUs in 1..frameUs(block) + 2) }
            }
            return "blocs=${s.size} échantillons=${decoded.limit()} silences=${map.silences.size} sauts=${targets.size}"
        }
    }

    private fun assertEquals(a: Long, b: Long, tolerance: Long) = assertTrue("$a ≠ $b", abs(a - b) <= tolerance)

    private fun map(lead: Long, vararg s: Pair<Long, Long>) =
        FlacTimeMap(ExternalAudioTrack("fr_vf", "VF", "fr", "a.flac", lead, 1.0, s.map { SegmentOffset(it.first, it.second) }), silences = true)

    @Test fun synthetic() {
        assumeTrue("ffmpeg absent", ffmpeg)
        val dir = File(System.getProperty("java.io.tmpdir"), "light-film-${System.nanoTime()}").apply { mkdirs() }
        try {
            for ((rate, channels) in listOf(48_000 to 1, 44_100 to 1)) {
                val f = File(dir, "bruit.flac")
                run("ffmpeg", "-v", "error", "-y", "-f", "lavfi", "-i", "anoisesrc=r=$rate:d=60:a=0.5:seed=7", "-ac", "$channels", "-sample_fmt", "s16",
                    "-frame_size", "4096", f.path)
                for (m in listOf(map(-13_697), map(1_835, 20_000L to 419L, 40_000L to -610L), map(-6_841, 15_000L to -6_800L, 30_000L to -7_500L)))
                    println("FEAT-056 $rate Hz : " + verify(f, m, rate, dir))
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun realFilm() {
        val flac = System.getenv("LMP_FILM_FLAC")?.let(::File)?.takeIf { it.isFile }
        assumeTrue("LMP_FILM_FLAC absent", flac != null && ffmpeg)
        val dir = File(System.getProperty("java.io.tmpdir"), "light-film-${System.nanoTime()}").apply { mkdirs() }
        // paliers du film 2, départ du film 4
        try { println("FEAT-056 vrai film : " + verify(flac!!, map(-13_697, 773_900L to -15_113L, 1_711_000L to -16_142L, 2_448_000L to -17_240L), 48_000, dir)) }
        finally { dir.deleteRecursively() }
    }
}
