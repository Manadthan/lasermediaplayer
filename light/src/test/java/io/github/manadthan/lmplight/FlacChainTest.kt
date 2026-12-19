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
import com.sun.net.httpserver.HttpServer
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.FlacTimeMap
import io.github.manadthan.lmplight.core.FrameSkips
import io.github.manadthan.lmplight.core.LightCatalog
import io.github.manadthan.lmplight.core.LightDisc
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmpplus.stream.FileByteSource
import io.github.manadthan.lmpplus.stream.GoogleToken
import org.junit.AfterClass
import org.junit.BeforeClass
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.ceil

/**
 * FEAT-030b A2 (horodatages présentés au lecteur par l'extracteur réel, ép. 103 VF du catalogue embarqué, ISO de
 * référence `-Plight.iso`) et A3 (FLAC VF ép. 103 `-Plight.flac` servi par un faux Drive à requêtes `Range`, lu par
 * l'extracteur FLAC de Media3 à travers [DriveFileDataSource]). Sautés sans les médias.
 */
@UnstableApi
class FlacChainTest {
    companion object {
        private val results = LinkedHashMap<String, String>()

        /**
         * `ParsableByteArray` de Media3 lit `Build.FINGERPRINT` (null dans le android.jar des tests JVM) : valeur posée
         * avant le 1er usage, sinon l'extracteur FLAC échoue à l'initialisation (test seulement).
         */
        @BeforeClass @JvmStatic fun fingerprint() {
            val f = android.os.Build::class.java.getField("FINGERPRINT")
            if (f.get(null) != null) return
            val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe").apply { isAccessible = true }.get(null) as sun.misc.Unsafe
            @Suppress("DEPRECATION")
            unsafe.putObject(unsafe.staticFieldBase(f), unsafe.staticFieldOffset(f), "jvm-test")
        }

        @AfterClass @JvmStatic fun report() {
            if (results.isEmpty()) return
            val text = results.entries.joinToString("\n") { "${it.key}\t${it.value}" }
            println(text)
            System.getProperty("light.flacreport")?.let { File("$it.light") }?.let { it.parentFile?.mkdirs(); it.writeText(text + "\n") }
        }

        val catalog = listOf("../plus/src/main/assets/default_catalog.json", "plus/src/main/assets/default_catalog.json")
            .map(::File).first { it.isFile }
    }

    private class Track : TrackOutput {
        val times = ArrayList<Long>()
        var format: Format? = null
        override fun format(format: Format) { this.format = format }
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val buf = ByteArray(length)
            return input.read(buf, 0, length)
        }
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { data.skipBytes(length) }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { times += timeUs }
    }

    private class Output : ExtractorOutput {
        val track = Track()
        var seekMap: SeekMap? = null
        override fun track(id: Int, type: Int): TrackOutput = track
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }
    }

    private class Virtual(val file: FileByteSource, val tl: EpisodeTimeline, start: Long) : DataReader {
        var pos = start
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= tl.totalSectors * SECTOR) return C.RESULT_END_OF_INPUT
            val (iso, count) = tl.runsFrom(pos / SECTOR).first()
            val n = minOf(length.toLong(), count * SECTOR - pos % SECTOR).toInt()
            val b = file.read(iso * SECTOR + pos % SECTOR, n)
            System.arraycopy(b, 0, buffer, offset, b.size)
            pos += b.size
            return b.size
        }
    }

    @Test fun a2PresentedTimestamps() {
        val iso = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }
        assumeTrue("ISO de référence absent (-Plight.iso)", iso != null)
        FileByteSource(iso!!).use { file ->
            val disc = LightDisc.open(file)
            val ref = disc.episodes.first()
            val cat = LightCatalog.merge(emptyList(), catalog.readText()).catalog
            val vf = LightCatalog.mapping(cat, disc.discId, disc.label, disc.volume, ref.episode)!!.externalAudioTracks.first { it.id == "fr_vf" }
            val map = FlacTimeMap(vf)
            val tl = EpisodeTimeline.build(disc.cells(ref)) { s -> file.read(s * SECTOR, SECTOR) }
            val skips = FrameSkips()
            val ex = EpisodeExtractor(tl, map, skips)
            val decisions = ArrayList<Triple<Long, Long, Boolean>>()        // position vidéo, horodatage, présentée
            ex.scheduler.onDecision = { v, ts, show -> decisions += Triple(v, ts, show) }
            val out = Output()
            ex.init(out)
            assertEquals("durée sur l'axe FLAC", map.toFlacUs(tl.duration * 100 / 9), out.seekMap!!.durationUs)
            val input = DefaultExtractorInput(Virtual(file, tl, 0), 0, C.LENGTH_UNSET.toLong())
            val ph = PositionHolder()
            while (ex.read(input, ph) != Extractor.RESULT_END_OF_INPUT) Unit
            // tout ce qui sort de l'extracteur est horodaté à l'instant FLAC (A1) ; décisions = images émises
            assertEquals(out.track.times.size, decisions.size)
            assertEquals(out.track.times.sorted(), decisions.map { it.second }.sorted())
            for ((v, ts, _) in decisions) assertTrue("image $v µs : $ts ≠ ${map.toFlacUs(v)}", abs(ts - map.toFlacUs(v)) <= 10)
            decisions.zipWithNext().forEach { (a, b) -> assertTrue("ordre d'affichage", b.first > a.first) }
            val shown = decisions.filter { it.third }
            shown.zipWithNext().forEach { (a, b) -> assertTrue("présentées : ${a.second} puis ${b.second}", b.second > a.second) }
            assertEquals(decisions.count { !it.third }, skips.size)
            val frameUs = 1_000_000 / 23.976                               // durée d'une image (titre 3 : 23,976 i/s)
            // A2 : à chaque palier, images sautées (recule) ou répétées (avance) = ⌈|Δ| / image⌉
            val lines = ArrayList<String>()
            var bad = 0
            for ((fromMs, delta) in map.steps) {
                val at = fromMs * 1000
                val near = decisions.filter { it.first in (at - 3 * frameUs.toLong())..(at + 12 * frameUs.toLong()) }
                val expected = ceil(abs(delta) * 1000 / frameUs).toInt()
                val got = if (delta < 0) near.count { !it.third } else {
                    val s = near.filter { it.third }
                    val (a, b) = s.zipWithNext().first { (a, b) -> a.first < at && b.first >= at }
                    val hold = (b.second - a.second) - (b.first - a.first)         // affichage prolongé de l'image d'avant
                    assertEquals("palier +$delta ms à $fromMs ms : prolongation", delta * 1000.0, hold.toDouble(), 1_000.0)
                    ceil(hold / frameUs).toInt()
                }
                // images de 2 ou 3 trames (télécinéma, 33,4 / 50,1 ms) : la règle suit la durée réelle de l'image
                val lo = ceil(abs(delta) * 1000 / 50_050.0).toInt()
                val hi = ceil(abs(delta) * 1000 / 33_367.0).toInt()
                assertTrue("palier $delta ms à $fromMs ms : $got images, attendu ${lo}..$hi", got in lo..hi)
                if (got != expected) bad++
                lines += "$fromMs:${if (delta > 0) "+" else ""}$delta→${if (delta < 0) "sautées" else "répétées"}=$got/$expected"
            }
            // aucun autre trou > 1 image : entre deux images présentées hors paliers, écart = durée de l'image ± 1 ms
            var holes = 0
            for ((a, b) in shown.zipWithNext()) {
                val nearStep = map.steps.any { (f, _) -> b.first in f * 1000..(f * 1000 + 12 * frameUs.toLong()) } || a.second == 0L
                val extra = (b.second - a.second) - (b.first - a.first)
                if (!nearStep && abs(extra) > 1_000) holes++
            }
            assertEquals("trous hors paliers", 0, holes)
            assertTrue("paliers dont le compte diffère de ⌈|Δ| / 41,7 ms⌉ : $bad / ${map.steps.size} ($lines)", bad <= map.steps.size / 10)
            results["A2 ép. 103 VF"] = "images=${decisions.size} présentées=${shown.size} sautées=${skips.size} paliers=${map.steps.size} " +
                "trous_hors_paliers=$holes conformes_⌈|Δ|/41,7ms⌉=${map.steps.size - bad}/${map.steps.size} " + lines.joinToString(" ")
        }
    }

    /** Faux Google Drive : `GET /drive/v3/files/<id>?alt=media` avec `Range`, jeton exigé, octets envoyés comptés. */
    private class FakeDrive(val file: File) : AutoCloseable {
        val sent = AtomicLong()
        val requests = AtomicInteger()
        val ranged = AtomicInteger()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/drive/v3/files/flac-id") { x ->
                requests.incrementAndGet()
                if (x.requestHeaders.getFirst("Authorization") != "Bearer jeton-test") { x.sendResponseHeaders(401, -1); x.close(); return@createContext }
                val size = file.length()
                val range = x.requestHeaders.getFirst("Range")
                var start = 0L; var end = size - 1
                if (range != null) {
                    ranged.incrementAndGet()
                    val m = Regex("""bytes=(\d+)-(\d*)""").find(range)!!
                    start = m.groupValues[1].toLong()
                    if (m.groupValues[2].isNotEmpty()) end = minOf(end, m.groupValues[2].toLong())
                    x.responseHeaders.add("Content-Range", "bytes $start-$end/$size")
                }
                val len = end - start + 1
                x.sendResponseHeaders(if (range != null) 206 else 200, len)
                try {
                    RandomAccessFile(file, "r").use { raf ->
                        raf.seek(start)
                        val buf = ByteArray(16 * 1024)
                        var left = len
                        while (left > 0) {
                            val n = raf.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                            x.responseBody.write(buf, 0, n)
                            sent.addAndGet(n.toLong()); left -= n
                        }
                    }
                } catch (_: java.io.IOException) { } finally { x.close() }   // client parti : lecture arrêtée
            }
            start()
        }
        val url get() = "http://127.0.0.1:${server.address.port}/drive/v3/files/flac-id?alt=media"
        override fun close() = server.stop(0)
    }

    @Test fun a3FlacByRanges() {
        val flac = System.getProperty("light.flac")?.let(::File)?.takeIf { it.isFile }
        assumeTrue("FLAC de référence absent (-Plight.flac)", flac != null)
        FakeDrive(flac!!).use { drive ->
            val token = object : GoogleToken {
                override fun get() = "jeton-test"
                override fun refresh() = "jeton-test"
            }
            val net = NetCounter()
            val ds = DriveFileDataSource(drive.url, token, net)
            val ex = FlacExtractor()
            val out = Output()
            ex.init(out)
            var input: DefaultExtractorInput? = null
            fun openAt(pos: Long) {
                ds.close()
                val len = ds.openAt(pos)                         // = open(DataSpec) sans android.net.Uri (bouchon en JVM)
                input = DefaultExtractorInput(ds, pos, if (len == C.LENGTH_UNSET.toLong()) C.LENGTH_UNSET.toLong() else pos + len)
            }
            /** Lit jusqu'à l'échantillon (bloc FLAC) qui contient [targetUs] ; renvoie (1er échantillon, celui-là). */
            fun readUntil(targetUs: Long): Pair<Long, Long> {
                val ph = PositionHolder()
                val before = out.track.times.size
                while (true) {
                    val r = ex.read(input!!, ph)
                    if (r == Extractor.RESULT_SEEK) { openAt(ph.position); continue }
                    if (r == Extractor.RESULT_END_OF_INPUT) break
                    val t = out.track.times
                    if (t.size > before + 1 && t.last() > targetUs) break
                }
                val got = out.track.times.subList(before, out.track.times.size)
                return got.first() to got.last { it <= targetUs }
            }
            openAt(0)
            val (first, _) = readUntil(0)
            val startBytes = net.bytes.get()
            assertEquals(0L, first)
            assertTrue("$startBytes octets lus avant le 1er échantillon", startBytes <= 1_000_000)
            val map = out.seekMap!!
            val durationUs = map.durationUs
            val blockUs = 4096 * 1_000_000L / 48_000
            val lines = ArrayList<String>()
            val perSeek = ArrayList<Long>()
            for (target in listOf(0L, 312_000_000L, 754_000_000L, durationUs - 5_000_000)) {
                val sp = map.getSeekPoints(target).first
                ex.seek(sp.position, target)
                val b0 = net.bytes.get()
                openAt(sp.position)
                val (firstSample, atTarget) = readUntil(target)
                val bytes = net.bytes.get() - b0
                perSeek += bytes
                assertTrue("recherche ${target / 1e6} s : bloc ${atTarget / 1e6} s", target - atTarget in 0..blockUs)
                assertTrue("recherche ${target / 1e6} s : $bytes octets", bytes <= 1_500_000)
                lines += String.format(Locale.ROOT, "%.1fs:point=%.1fs,bloc=%.3fs,%dKo", target / 1e6, firstSample / 1e6, atTarget / 1e6, bytes / 1000)
            }
            ds.close()
            val median = perSeek.sorted().let { (it[1] + it[2]) / 2 }
            assertTrue("médiane $median octets par recherche", median <= 1_500_000)
            assertTrue("fichier entier jamais lu : ${drive.sent.get()} / ${flac.length()}", net.bytes.get() < flac.length() / 4)
            assertTrue("requêtes à plages", drive.ranged.get() >= 4)
            results["A3 FLAC VF ép. 103"] = "taille=${flac.length() / 1000} Ko seektable=${map.javaClass.simpleName} avant_1er_échantillon=${startBytes / 1000} Ko " +
                "médiane_recherche=${median / 1000} Ko total_lu=${net.bytes.get() / 1000} Ko requêtes=${drive.requests.get()} (plages=${drive.ranged.get()}) " +
                lines.joinToString(" ")
        }
    }
}
