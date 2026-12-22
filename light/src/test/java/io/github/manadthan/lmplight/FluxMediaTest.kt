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
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import io.github.manadthan.lmplight.core.BlockStorage
import io.github.manadthan.lmplight.core.BufferGate
import io.github.manadthan.lmplight.core.DriveRangeFetcher
import io.github.manadthan.lmplight.core.EpisodeChapters
import io.github.manadthan.lmplight.core.EpisodeRangeFetcher
import io.github.manadthan.lmplight.core.EpisodeTimeline
import io.github.manadthan.lmplight.core.FlacClock
import io.github.manadthan.lmplight.core.FlacTimeMap
import io.github.manadthan.lmplight.core.FluxEngine
import io.github.manadthan.lmplight.core.FluxException
import io.github.manadthan.lmplight.core.FluxPolicy
import io.github.manadthan.lmplight.core.FluxRequest
import io.github.manadthan.lmplight.core.FluxRunner
import io.github.manadthan.lmplight.core.FluxStream
import io.github.manadthan.lmplight.core.LightCatalog
import io.github.manadthan.lmplight.core.LightDisc
import io.github.manadthan.lmplight.core.RamStorage
import io.github.manadthan.lmplight.core.RetryState
import io.github.manadthan.lmplight.core.FailureKind
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmpplus.stream.FileByteSource
import io.github.manadthan.lmpplus.stream.GoogleToken
import io.github.manadthan.lmpplus.stream.DriveException
import org.junit.AfterClass
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.BeforeClass
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.util.BitSet
import java.util.Locale
import java.util.Random
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * FEAT-030c — preuves cloud du flux optimisé (A1-A6) sur le vrai ISO Vol. 18 (`-Plight.iso`, ép. 103) et le vrai FLAC
 * VF ép. 103 (`-Plight.flac`) :
 * - **faux Drive** HTTP (requêtes `Range`, jeton exigé, débit partagé, RTT, pannes scriptées) + le vrai [FluxRunner]
 *   et les vrais extracteurs Media3 (A1 en temps réel, A6 : 401 / 403 quota / 503 / délai dépassé) ;
 * - **simulateur à horloge simulée** (A1-A6 sur l'épisode complet) : le vrai [FluxEngine] et la vraie [BufferGate],
 *   un réseau simulé (débit partagé entre requêtes, RTT, coupures, nouveaux essais Q6 / S5), un modèle du chargement
 *   de Media3 (tampon 10-15 s ≤ 16 Mo, démarrage à 2 s, reprise à 10 s) ; correspondances octet → instant mesurées en
 *   faisant passer le vrai ISO dans [EpisodeExtractor] et le vrai FLAC dans `FlacExtractor`.
 * Résumé dans `<light.flacreport>.flux` (lu par le labo). Sautés sans les médias.
 */
@UnstableApi
class FluxMediaTest {
    companion object {
        private val results = LinkedHashMap<String, String>()
        /** Modèle : décodage de la 1re image après « prêt » (Media3 + MediaCodec), compté dans les temps simulés. */
        const val DECODE_MS = 40L
        private val isoFile = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }
        private val flacFile = System.getProperty("light.flac")?.let(::File)?.takeIf { it.isFile }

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
            System.getProperty("light.flacreport")?.let { File("$it.flux") }?.let { it.parentFile?.mkdirs(); it.writeText(text + "\n") }
        }

        private val catalog = listOf("../plus/src/main/assets/default_catalog.json", "plus/src/main/assets/default_catalog.json")
            .map(::File).first { it.isFile }

        /** L'épisode de référence (ép. 103), sa chronologie, ses chapitres, la piste VF, les correspondances octet → instant. */
        private val fixture: Fixture by lazy { Fixture(isoFile!!, flacFile!!) }
    }

    private fun media() {
        assumeTrue("ISO de référence absent (-Plight.iso)", isoFile != null)
        assumeTrue("FLAC de référence absent (-Plight.flac)", flacFile != null)
    }

    // --- correspondances mesurées avec les vrais extracteurs -----------------------------------------------------

    private class Track : TrackOutput {
        var maxTs = Long.MIN_VALUE
        var count = 0
        override fun format(format: Format) {}
        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val buf = ByteArray(length); return input.read(buf, 0, length)
        }
        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { data.skipBytes(length) }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            maxTs = maxOf(maxTs, timeUs); count++
        }
    }

    private class Output : ExtractorOutput {
        val track = Track()
        var seekMap: SeekMap? = null
        override fun track(id: Int, type: Int): TrackOutput = track
        override fun endTracks() {}
        override fun seekMap(seekMap: SeekMap) { this.seekMap = seekMap }
    }

    /** Octet lu → plus grand horodatage sorti (µs, axe du FLAC = horloge de lecture), en escalier. */
    class StepMap(val pos: LongArray, val ts: LongArray) {
        fun at(p: Long): Long { var i = pos.binarySearch(p); if (i < 0) i = -i - 2; return if (i < 0) Long.MIN_VALUE else ts[i] }
        /** Début de la trame (octet) qui contient [t] : fin de la précédente. */
        fun frameStart(t: Long): Long { var i = ts.binarySearch(t); if (i < 0) i = -i - 1; return if (i <= 0) 0 else pos[i - 1] }
        /** Plus petit octet dont l'horodatage atteint [t]. */
        fun posOf(t: Long): Long { var i = ts.binarySearch(t); if (i < 0) i = -i - 1; return if (i >= pos.size) pos.last() else pos[i] }
    }

    class Fixture(iso: File, flac: File) {
        val file = FileByteSource(iso)
        val disc = LightDisc.open(file)
        val ref = disc.episodes.first()
        val tl = EpisodeTimeline.build(disc.cells(ref)) { s -> file.read(s * SECTOR, SECTOR) }
        val chapters = EpisodeChapters.of(tl, disc.cellChapters(ref))
        val vf = LightCatalog.mapping(LightCatalog.merge(emptyList(), catalog.readText()).catalog, disc.discId, disc.label, disc.volume, ref.episode)!!
            .externalAudioTracks.first { it.id == "fr_vf" }
        val map = FlacTimeMap(vf)
        val videoSize = tl.totalSectors * SECTOR
        val flacSize = flac.length()
        val flacFile = flac
        val video: StepMap
        val videoSeek: SeekMap
        val flacMap: StepMap
        val durationUs: Long

        init {
            // vidéo : tout l'épisode dans le vrai extracteur, horodatages sur l'axe du FLAC (FEAT-030b)
            val ex = EpisodeExtractor(tl, map)
            val out = Output()
            ex.init(out)
            videoSeek = out.seekMap!!
            durationUs = videoSeek.durationUs
            val input = DefaultExtractorInput(VirtualReader(file, tl), 0, C.LENGTH_UNSET.toLong())
            val ph = PositionHolder()
            val p = ArrayList<Long>(); val t = ArrayList<Long>()
            var last = Long.MIN_VALUE
            while (ex.read(input, ph) != Extractor.RESULT_END_OF_INPUT) {
                if (out.track.maxTs > last) { last = out.track.maxTs; p += input.position; t += last }
            }
            p += videoSize; t += durationUs
            video = StepMap(p.toLongArray(), t.toLongArray())
            // FLAC : lu en entier par l'extracteur de Media3
            val fx = FlacExtractor()
            val fo = Output()
            fx.init(fo)
            RandomAccessFile(flac, "r").use { raf ->
                val reader = DataReader { buf, off, len -> val n = raf.read(buf, off, len); if (n < 0) C.RESULT_END_OF_INPUT else n }
                val fin = DefaultExtractorInput(reader, 0, flacSize)
                val fp = ArrayList<Long>(); val ft = ArrayList<Long>()
                var flast = Long.MIN_VALUE
                while (fx.read(fin, ph) != Extractor.RESULT_END_OF_INPUT) {
                    if (fo.track.maxTs > flast) { flast = fo.track.maxTs; fp += fin.position; ft += flast }
                }
                fp += flacSize; ft += Long.MAX_VALUE / 4
                flacMap = StepMap(fp.toLongArray(), ft.toLongArray())
            }
        }

        /** Besoin (FEAT-030c §3) : octets des cellules + du FLAC / durée de l'épisode, Mbit/s. */
        val needMbps: Double get() = (videoSize + flacSize) * 8.0 / durationUs

        fun videoClock() = FluxStream.videoClock(tl)
        fun flacClock() = FlacClock(flacSize, tl.duration / 90).also { c ->
            RandomAccessFile(flacFile, "r").use { val b = ByteArray(64); it.readFully(b); c.learn(b) }
        }
    }

    private class VirtualReader(val file: FileByteSource, val tl: EpisodeTimeline, var pos: Long = 0) : DataReader {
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

    // --- faux Google Drive -----------------------------------------------------------------------------------------

    /**
     * Faux Drive : `GET /drive/v3/files/{iso,flac}?alt=media` + `Range`, jeton exigé ; débit partagé entre requêtes
     * ([mbps]), RTT ([rttMs], avant l'en-tête de réponse) ; [fault] : réponse forcée par n° de requête (code, corps)
     * ou délai (code 0 : ne répond pas). Compte les octets envoyés et vérifie que chaque plage de l'ISO est dans une cellule.
     */
    private class FakeDrive(val iso: File, val flac: File, val tl: EpisodeTimeline?, val mbps: Double, val rttMs: Long) : AutoCloseable {
        val sent = AtomicLong()
        val requests = AtomicInteger()
        val outside = AtomicInteger()
        @Volatile var token = "jeton-1"
        @Volatile var fault: ((Int) -> Pair<Int, String>?)? = null
        private var free = System.nanoTime()
        private val cells = tl?.cells?.map { it.cell.firstSector * SECTOR until (it.cell.lastSector + 1) * SECTOR }
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            executor = Executors.newCachedThreadPool()
            createContext("/drive/v3/files/") { x -> handle(x) }
            start()
        }

        private fun pace(n: Int) {
            if (mbps <= 0) return
            val until = synchronized(this) {
                free = maxOf(free, System.nanoTime()) + (n * 8_000.0 / mbps).toLong()      // ns pour n octets
                free
            }
            val wait = until - System.nanoTime()
            if (wait > 0) Thread.sleep(wait / 1_000_000, (wait % 1_000_000).toInt())
        }

        private fun handle(x: HttpExchange) {
            val k = requests.incrementAndGet()
            try {
                if (rttMs > 0) Thread.sleep(rttMs)
                fault?.invoke(k)?.let { (code, body) ->
                    if (code == 0) { Thread.sleep(body.toLong()); x.close(); return }
                    val b = body.toByteArray(); x.sendResponseHeaders(code, if (b.isEmpty()) -1 else b.size.toLong())
                    if (b.isNotEmpty()) x.responseBody.write(b)
                    x.close(); return
                }
                if (x.requestHeaders.getFirst("Authorization") != "Bearer $token") { x.sendResponseHeaders(401, -1); x.close(); return }
                val f = if (x.requestURI.path.endsWith("/iso")) iso else flac
                val size = f.length()
                val m = Regex("""bytes=(\d+)-(\d*)""").find(x.requestHeaders.getFirst("Range") ?: "")!!
                val start = m.groupValues[1].toLong()
                val end = if (m.groupValues[2].isEmpty()) size - 1 else minOf(size - 1, m.groupValues[2].toLong())
                if (f === iso && cells != null && cells.none { start in it && end in it }) outside.incrementAndGet()
                x.responseHeaders.add("Content-Range", "bytes $start-$end/$size")
                x.sendResponseHeaders(206, end - start + 1)
                RandomAccessFile(f, "r").use { raf ->
                    raf.seek(start)
                    val buf = ByteArray(16 * 1024)
                    var left = end - start + 1
                    while (left > 0) {
                        val n = raf.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                        pace(n)
                        x.responseBody.write(buf, 0, n)
                        sent.addAndGet(n.toLong()); left -= n
                    }
                }
            } catch (_: Exception) { } finally { x.close() }
        }

        fun url(name: String) = "http://127.0.0.1:${server.address.port}/drive/v3/files/$name?alt=media"
        override fun close() = server.stop(0)
    }

    /** Jeton : renouvelé auprès du faux Drive ; [revoked] : le renouvellement donne un jeton encore refusé (accès retiré). */
    private inner class Token(val drive: FakeDrive) : GoogleToken {
        val refreshes = AtomicInteger()
        @Volatile var current = drive.token
        @Volatile var revoked = false
        override fun get() = current
        override fun refresh(): String { refreshes.incrementAndGet(); current = if (revoked) "révoqué" else drive.token; return current }
    }

    private fun runnerOn(drive: FakeDrive, token: GoogleToken, sleep: (Long) -> Unit = Thread::sleep, timeoutMs: Int = FluxPolicy.HTTP_TIMEOUT_MS): FluxRunner {
        val fx = fixture
        val video = FluxStream("vidéo", fx.videoSize, RamStorage(), fx.videoClock())
        val flac = FluxStream("flac", fx.flacSize, RamStorage(), fx.flacClock())
        return FluxRunner(FluxEngine(listOf(video, flac)),
            listOf(EpisodeRangeFetcher(fx.tl, DriveRangeFetcher(drive.url("iso"), token, timeoutMs)), DriveRangeFetcher(drive.url("flac"), token, timeoutMs)),
            sleep = sleep)
    }

    private class RunnerReader(val r: FluxRunner, val s: Int, var pos: Long) : DataReader {
        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val n = r.read(s, pos, buffer, offset, length)
            if (n <= 0) return C.RESULT_END_OF_INPUT
            pos += n; return n
        }
    }

    /**
     * A1 (temps réel) — faux Drive 20 Mbit/s / RTT 80 ms, vrai [FluxRunner], vrais extracteurs : temps et octets jusqu'à
     * ce que Media3 ait 2 s de vidéo **et** de FLAC (démarrage, Q2) ; 5 démarrages, médiane. Intégrité : octets lus = ISO.
     */
    @Test fun a1RealTimeStartup() {
        media()
        val fx = fixture
        val times = ArrayList<Long>(); val bytes = ArrayList<Long>(); var outside = 0
        repeat(5) {
            FakeDrive(isoFile!!, fx.flacFile, fx.tl, 20.0, 80).use { drive ->
                val r = runnerOn(drive, Token(drive))
                try {
                    val t0 = System.nanoTime()
                    val vex = EpisodeExtractor(fx.tl, fx.map); val vo = Output(); vex.init(vo)
                    val fex = FlacExtractor(); val fo = Output(); fex.init(fo)
                    r.open(0, 0); r.open(1, 0)
                    val vin = DefaultExtractorInput(RunnerReader(r, 0, 0), 0, fx.videoSize)
                    val fin = DefaultExtractorInput(RunnerReader(r, 1, 0), 0, fx.flacSize)
                    val ph = PositionHolder()
                    val need = FluxPolicy.START_AHEAD_MS * 1000
                    // les deux chargements de Media3 en parallèle (deux fils, comme ses deux périodes)
                    val tf = Thread { while (fo.track.maxTs < need) check(fex.read(fin, ph) != Extractor.RESULT_END_OF_INPUT) }.apply { start() }
                    while (vo.track.maxTs < need) check(vex.read(vin, PositionHolder()) != Extractor.RESULT_END_OF_INPUT)
                    tf.join()
                    times += (System.nanoTime() - t0) / 1_000_000
                    r.onFirstFrame()
                    bytes += r.locked { it.bytes }
                    // intégrité : 4 Mo du flux virtuel relus par le runner = ISO
                    val got = ByteArray(65536)
                    var p = 0L
                    while (p < 4_000_000) {
                        val n = r.read(0, p, got, 0, got.size)
                        val want = ByteArray(n); VirtualReader(fx.file, fx.tl, p).read(want, 0, n)
                        assertArrayEquals("octets du flux à $p", want, got.copyOf(n)); p += n
                    }
                    outside += drive.outside.get()
                } finally { r.close() }
            }
        }
        val mt = times.sorted()[2]; val mb = bytes.sorted()[2]
        assertEquals("plages de l'ISO hors des cellules", 0, outside)
        assertTrue("octets avant la 1re image : $bytes", bytes.max() <= 3_000_000)
        assertTrue("temps jusqu'à 2 s en mémoire : $times ms", mt <= 2_000)
        results["A1 temps réel 20 Mbit/s RTT 80 ms"] = String.format(Locale.ROOT, "médiane=%d ms (%s) octets_avant_médiane=%.2f Mo max=%.2f Mo hors_cellules=%d",
            mt, times.joinToString(","), mb / 1e6, bytes.max() / 1e6, outside)
    }

    /** A6 (faux Drive) — 401 puis renouvellement ; 401 après renouvellement ; 403 quota ; 503 ×2 puis 200 ; délai dépassé. */
    @Test fun a6DriveErrors() {
        media()
        val fx = fixture
        val uncaught = ArrayList<Throwable>()
        val old = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> synchronized(uncaught) { uncaught += e } }
        val lines = ArrayList<String>()
        try {
            fun case(name: String, setup: (FakeDrive, Token) -> Unit, timeoutMs: Int = FluxPolicy.HTTP_TIMEOUT_MS, check: (Result<Int>, List<Long>, Token, FluxRunner) -> Unit) {
                FakeDrive(isoFile!!, fx.flacFile, fx.tl, 0.0, 0).use { drive ->
                    val token = Token(drive)
                    setup(drive, token)
                    val sleeps = ArrayList<Long>()
                    val r = runnerOn(drive, token, sleep = { synchronized(sleeps) { sleeps += it } }, timeoutMs = timeoutMs)
                    try {
                        val res = runCatching { r.read(1, 0, ByteArray(1000), 0, 1000) }
                        check(res, synchronized(sleeps) { sleeps.toList() }, token, r)
                        lines += "$name→" + (res.exceptionOrNull()?.let { (it as? FluxException)?.kind?.name ?: it.javaClass.simpleName } ?: "lu") +
                            "/attentes=${synchronized(sleeps) { sleeps.joinToString("+") }}"
                    } finally { r.close() }
                }
            }
            // jeton expiré : renouvelé, sans interruption
            case("401→renouvelé", { d, t -> t.current = "périmé"; d.token = "jeton-2" }) { res, _, t, _ ->
                assertEquals(1000, res.getOrThrow()); assertTrue(t.refreshes.get() >= 1)
            }
            // accès révoqué : 401 après renouvellement → « Reconnexion à Google nécessaire »
            case("401×2", { _, t -> t.current = "révoqué"; t.revoked = true }) { res, _, _, _ ->
                val e = res.exceptionOrNull() as FluxException
                assertEquals(FluxException.Kind.AUTH, e.kind); assertEquals("Reconnexion à Google nécessaire.", e.userMessage)
            }
            case("403 quota", { d, _ -> d.fault = { 403 to """{"error":{"errors":[{"domain":"usageLimits","reason":"downloadQuotaExceeded"}],"code":403}}""" } }) { res, sl, _, _ ->
                val e = res.exceptionOrNull() as FluxException
                assertEquals(FluxException.Kind.QUOTA, e.kind); assertTrue(sl.isEmpty())
                assertEquals("Quota de téléchargement Google Drive dépassé pour ce fichier, réessayer plus tard.", e.userMessage)
            }
            case("503×2", { d, _ -> d.fault = { k -> if (k <= 2) 503 to "" else null } }) { res, sl, _, _ ->
                assertEquals(1000, res.getOrThrow()); assertEquals(listOf(1_000L, 2_000L), sl.take(2))
            }
            case("délai dépassé", { d, _ -> d.fault = { 0 to "1500" } }, timeoutMs = 300) { res, sl, _, _ ->
                val e = res.exceptionOrNull() as FluxException
                assertEquals(FluxException.Kind.SERVER, e.kind); assertEquals(listOf(1_000L, 2_000L, 4_000L), sl.filter { it >= 1000 }.take(3))
            }
            Thread.sleep(300)
            assertTrue("exceptions non rattrapées : $uncaught", synchronized(uncaught) { uncaught.isEmpty() })
        } finally { Thread.setDefaultUncaughtExceptionHandler(old) }
        results["A6 faux Drive"] = lines.joinToString(" ") + " exceptions_non_rattrapées=0"
    }

    // --- simulateur à horloge simulée ------------------------------------------------------------------------------

    /** Présence des blocs seulement (pas d'octets) : la mémoire comptée est celle qu'occuperaient les blocs. */
    private class Presence(private val size: Long, private val evict: Boolean) : BlockStorage {
        private val set = BitSet()
        private val sizes = HashMap<Long, Int>()
        override var memoryBytes = 0L; private set
        override val evictable get() = evict
        override fun has(block: Long) = set.get(block.toInt())
        override fun put(block: Long, data: ByteArray) { if (!has(block)) { set.set(block.toInt()); if (evict) { sizes[block] = data.size; memoryBytes += data.size } } }
        override fun read(block: Long, offset: Int, out: ByteArray, at: Int, length: Int) {}
        override fun remove(block: Long) { if (evict && has(block)) { set.clear(block.toInt()); memoryBytes -= sizes.remove(block) ?: 0 } }
        override fun blocks(): List<Long> { val o = ArrayList<Long>(); var i = set.nextSetBit(0); while (i >= 0) { o += i.toLong(); i = set.nextSetBit(i + 1) }; return o }
    }

    /**
     * Simulation de la lecture de l'ép. 103 : réseau [mbps] / [rttMs] (gigue ±20 ms, graine [seed]), [cuts] (ms
     * simulées : réseau absent). Pas de 10 ms. Les blocs reçus sont comptés (pas copiés).
     */
    private inner class Sim(val mbps: Double, val rttMs: Long, seed: Long = 1, val cuts: List<LongRange> = emptyList(),
                            val jitterMs: Int = 20, val rateAt: (Long) -> Double = { mbps },
                            /** Règle d'avant FEAT-048 : départ dès que Media3 est prêt. */
                            val legacy: Boolean = false,
                            /** FEAT-050 : chronologie du lecteur (repères), celle de référence par défaut. */
                            val tl: EpisodeTimeline? = null) {
        val fx = fixture
        val clock = if (tl != null) FluxStream.videoClock(tl) else fx.videoClock()
        fun videoStart(us: Long): Long = if (tl != null) tl.seekPoint(fx.map.toVideoUs(us) * 9 / 100).first * SECTOR
            else fx.videoSeek.getSeekPoints(us).first.position
        val rnd = Random(seed)
        val engine = FluxEngine(listOf(
            FluxStream("vidéo", fx.videoSize, Presence(fx.videoSize, true), clock),
            FluxStream("flac", fx.flacSize, Presence(fx.flacSize, false), fx.flacClock())))
        val gate = BufferGate().apply { restart(hold = !legacy) }
        var now = 0L
        val dt = 10L
        private inner class Transfer(val r: FluxRequest, var startAt: Long) {
            var block = r.first; var filled = 0L; val retry = RetryState()
        }
        private val transfers = ArrayList<Transfer>()
        var lostSince: Long? = null
        // Media3 (modèle) : positions de lecture des deux flux, horloge de lecture (µs, axe FLAC)
        val reader = LongArray(2)
        var playUs = 0L
        var ready = false
        var needUs = FluxPolicy.START_AHEAD_MS * 1000
        var userPlay = true
        var firstFrameAt: Long? = null
        var bytesBeforeFirst = 0L
        var error: FluxException? = null
        var playing = false
        // mesures
        var media3Stalls = 0
        var media3Waiting = false
        val blockedSince = arrayOfNulls<Long>(2)
        var unblocks = 0
        val aheadLog = ArrayList<Pair<Long, Long>>()      // (instant de lecture µs, avance ms)
        val resumes = ArrayList<Triple<Long, Long, Long>>() // (instant, avance vidéo, avance FLAC) à chaque reprise après mise en mémoire
        var peakMemory = 0L
        var seekStart: Long? = null
        var lastSeekMs: Long? = null
        var primeAt: Long? = null

        private fun down() = cuts.any { now in it }
        private fun rtt() = rttMs + rnd.nextInt(2 * jitterMs + 1) - jitterMs

        fun bufferedUs(): Long = minOf(fx.video.at(reader[0]), fx.flacMap.at(reader[1]))
        fun atEnd() = reader[0] >= fx.videoSize && reader[1] >= fx.flacSize
        fun aheadMs(): Long = minOf(engine.aheadMs(0), engine.aheadMs(1))

        fun step() {
            now += dt
            // réseau
            val rate = rateAt(now) * 1e6 / 8 * dt / 1000                                 // octets par pas
            val receiving = transfers.filter { now >= it.startAt }
            if (down()) {
                for (t in receiving) {                                            // connexion coupée / refusée
                    if (lostSince == null) lostSince = now
                    t.retry.next(FailureKind.NETWORK)!!.let { t.startAt = now + it + rtt(); t.filled = 0; engine.retries++ }
                }
            } else if (receiving.isNotEmpty()) {
                val share = rate / receiving.size
                for (t in receiving) {
                    var budget = share
                    val st = engine.streams[t.r.stream]
                    while (budget > 0 && t.block < t.r.first + t.r.count) {
                        val len = st.blockLength(t.block)
                        val take = minOf(budget, (len - t.filled).toDouble())
                        t.filled += take.toLong(); budget -= take
                        if (t.filled >= len) { engine.onBlock(t.r, t.block, ByteArray(len)); t.block++; t.filled = 0; lostSince = null }
                        if (take < 1) break
                    }
                    if (t.block >= t.r.first + t.r.count) { engine.onDone(t.r); transfers.remove(t) }
                }
            }
            if (error == null) while (true) { val r = engine.next() ?: break; transfers += Transfer(r, now + rtt()) }
            // Media3 : charge tant que le tampon < 15 s et < 16 Mo (lecture en mémoire : instantanée)
            for (s in 0..1) {
                val st = engine.streams[s]
                val map = if (s == 0) fx.video else fx.flacMap
                val capPos = map.posOf(playUs + FluxPolicy.PLAYER_MAX_BUFFER_MS * 1000L)
                val bytesCap = (if (s == 0) fx.video.posOf(playUs) else fx.flacMap.posOf(playUs)) + FluxPolicy.PLAYER_BUFFER_BYTES
                val want = minOf(capPos, bytesCap, st.size)
                if (reader[s] < want) {
                    val end = engine.contiguousEnd(s, reader[s])
                    reader[s] = maxOf(reader[s], minOf(end, want))
                    engine.reader(s, reader[s])
                    val blocked = reader[s] < want && reader[s] < st.size
                    engine.demand(s, if (blocked) reader[s] / st.block else null)
                    // filet du démarrage (comme FluxRunner.read) : lecteur bloqué ≥ 2 s avant la 1re image
                    blockedSince[s] = if (blocked) blockedSince[s] ?: now else null
                    if (!engine.primed && blockedSince[s]?.let { now - it >= FluxPolicy.START_UNBLOCK_MS } == true) { engine.onFirstFrame(); unblocks++ }
                } else { engine.demand(s, null); blockedSince[s] = null }
            }
            val buffered = bufferedUs() - playUs
            // lecture
            if (!ready && error == null && (buffered >= needUs || atEnd())) {
                ready = true
                if (firstFrameAt == null) firstFrameAt = now + DECODE_MS
                primeAt = now + DECODE_MS
                seekStart?.let { lastSeekMs = now + DECODE_MS - it; seekStart = null }
                if (media3Waiting) { media3Waiting = false; resumes += Triple(playUs, (fx.video.at(reader[0]) - playUs) / 1000, (fx.flacMap.at(reader[1]) - playUs) / 1000) }
            }
            primeAt?.let { if (now >= it) { primeAt = null; if (!engine.primed) { engine.onFirstFrame(); if (bytesBeforeFirst == 0L) bytesBeforeFirst = engine.bytes } } }
            if (ready && buffered <= 0 && !atEnd()) { ready = false; needUs = FluxPolicy.RESUME_MS * 1000; media3Stalls++; media3Waiting = true }
            // comme le lecteur (EpisodePlayer.gateTick) : tampon de Media3 mis à jour avant d'interroger la porte
            engine.buffered(0, (fx.video.at(reader[0]) - playUs) / 1000); engine.buffered(1, (fx.flacMap.at(reader[1]) - playUs) / 1000)
            val ahead = aheadMs()
            val was = gate.buffering
            val go = if (gate.starting) userPlay && gate.update(ahead, engine.complete(0) && engine.complete(1), now, ready)
                else !userPlay || seekStart != null || firstFrameAt == null || gate.update(ahead, engine.complete(0) && engine.complete(1), now)
            if (was && !gate.buffering) resumes += Triple(playUs, engine.aheadMs(0), engine.aheadMs(1))
            // S5 : pendant une mise en mémoire, 30 s sans réseau → « Réseau perdu »
            if (error == null && (!gate.open || !ready) && lostSince != null && now - lostSince!! >= FluxPolicy.NET_LOST_MS) {
                error = FluxException(FluxException.Kind.NETWORK_LOST, "simulé"); ready = false
            }
            playing = ready && go && userPlay && error == null && playUs < fx.durationUs
            if (playing) playUs += dt * 1000
            val media3Bytes = (reader[0] - fx.video.posOf(playUs)).coerceAtLeast(0) + (reader[1] - fx.flacMap.posOf(playUs)).coerceAtLeast(0)
            peakMemory = maxOf(peakMemory, engine.memoryBytes + minOf(media3Bytes, FluxPolicy.PLAYER_BUFFER_BYTES.toLong()))
            if (firstFrameAt != null && playing) aheadLog += playUs to ahead
        }

        /** Démarre à [startUs] (axe FLAC). */
        fun start(startUs: Long = 0) {
            playUs = startUs
            reader[0] = videoStart(startUs)
            reader[1] = if (startUs == 0L) 0 else fx.flacMap.frameStart(startUs)
            engine.reader(0, reader[0]); engine.reader(1, reader[1])
        }

        fun runUntil(stop: () -> Boolean, maxMs: Long = 4_000_000) { val end = now + maxMs; while (!stop() && now < end) step() }

        /** Saut à [toUs] (axe FLAC) ; renvoie (temps jusqu'à « terminé » en ms, octets relus — déjà reçus avant — pendant le saut). */
        fun seek(toUs: Long): Pair<Long, Long> {
            val b0 = engine.refetchedBytes
            val n0 = engine.bytes
            val to = toUs.coerceIn(0, fx.durationUs - 1)
            playUs = to
            reader[0] = videoStart(to)
            reader[1] = fx.flacMap.frameStart(to)
            transfers.clear()
            engine.cancelActive()
            engine.reader(0, reader[0]); engine.reader(1, reader[1])
            ready = false; needUs = FluxPolicy.SEEK_START_MS * 1000
            gate.restart(hold = !legacy)
            engine.restart()
            seekStart = now
            runUntil({ seekStart == null })
            newBytes = engine.bytes - n0
            return lastSeekMs!! to engine.refetchedBytes - b0
        }

        /**
         * FEAT-030b A10 — changement de piste à la position courante : seul le flux FLAC (1) est remplacé (nouvel ID,
         * cache disque vide), la vidéo en mémoire est gardée intacte. Renvoie (temps ms, octets vidéo relus, mises en mémoire).
         */
        fun switchTrack(): Triple<Long, Long, Int> {
            val videoRefetchBefore = engine.refetchedBytes
            val stallsBefore = gate.stalls + media3Stalls
            transfers.removeAll { it.r.stream == 1 }
            engine.replaceStream(1, FluxStream("flac", fx.flacSize, Presence(fx.flacSize, false), fx.flacClock()))
            // la vidéo repart à la position courante depuis la RAM (0 octet réseau) ; le FLAC lit son en-tête puis la position
            reader[0] = fx.videoSeek.getSeekPoints(playUs).first.position
            reader[1] = fx.flacMap.frameStart(playUs)
            engine.reader(0, reader[0]); engine.reader(1, reader[1])
            ready = false; needUs = FluxPolicy.SEEK_START_MS * 1000
            gate.restart()
            seekStart = now
            runUntil({ seekStart == null })
            val ms = lastSeekMs!!
            // poursuivre 30 s après le changement de piste pour vérifier 0 mise en mémoire
            runUntil({ false }, 30_000)
            return Triple(ms, engine.refetchedBytes - videoRefetchBefore, (gate.stalls + media3Stalls) - stallsBefore)
        }
        var newBytes = 0L
    }

    /** A1 (simulé) — 5 démarrages (gigue du RTT, graines 1-5) ; A2 — épisode complet à 20 Mbit/s ; A5 — pic mémoire. */
    @Test fun a1a2a5Simulated() {
        media()
        val fx = fixture
        val starts = (1L..5L).map { seed ->
            val s = Sim(20.0, 80, seed); s.start(); s.runUntil({ s.engine.primed }, 60_000)
            s.firstFrameAt!! to s.bytesBeforeFirst
        }
        val t = starts.map { it.first }.sorted(); val b = starts.map { it.second }
        assertTrue("A1 temps simulé jusqu'à la 1re image : $t", t[2] <= 2_000)
        assertTrue("A1 octets avant la 1re image : $b", b.max() <= 3_000_000)
        results["A1 simulé 20 Mbit/s RTT 80±20 ms"] = String.format(Locale.ROOT, "médiane=%d ms (%s) octets_avant=%s Mo",
            t[2], t.joinToString(","), b.joinToString(",") { String.format(Locale.ROOT, "%.2f", it / 1e6) })

        val s = Sim(20.0, 80)
        s.start()
        s.runUntil({ s.playUs >= fx.durationUs - 1 })
        val after10 = s.aheadLog.filter { it.first >= 10_000_000 }
        val minAhead = after10.minOf { it.second }
        val total = fx.videoSize + fx.flacSize
        assertTrue("A2 fin de l'épisode atteinte", s.playUs >= fx.durationUs - 1)
        assertTrue("A2 avance minimale après 10 s : $minAhead ms", minAhead >= 10_000)
        assertEquals("A2 mises en mémoire", 0, s.gate.stalls)
        assertEquals("A2 tampon de Media3 vidé", 0, s.media3Stalls)
        assertTrue("A2 octets lus ${s.engine.bytes} > 1,05 × $total", s.engine.bytes <= 1.05 * total)
        val maxAhead = s.aheadLog.filter { it.second != Long.MAX_VALUE }.maxOf { it.second }
        val wall = s.now / 1000.0
        results["A2 épisode complet 20 Mbit/s"] = String.format(Locale.ROOT,
            "durée=%.1f s temps_simulé=%.1f s avance_min(après 10 s)=%.1f s avance_max=%.1f s mises_en_mémoire=%d tampon_vide=%d " +
            "octets_lus=%.1f Mo cellules+FLAC=%.1f Mo ratio=%.4f requêtes=%d besoin=%.2f Mbit/s",
            fx.durationUs / 1e6, wall, minAhead / 1000.0, maxAhead / 1000.0, s.gate.stalls, s.media3Stalls, s.engine.bytes / 1e6, total / 1e6,
            s.engine.bytes.toDouble() / total, s.engine.requests, fx.needMbps)
        assertTrue("A5 pic mémoire ${s.peakMemory}", s.peakMemory <= FluxPolicy.MEMORY_BYTES)
        results["A5 mémoire"] = String.format(Locale.ROOT, "pic=%.1f Mo (blocs %.1f Mo + tampon Media3 ≤ %d Mo) borne=%d Mo ; cache disque FLAC : FluxTest.a5FlacDiskCacheLru (300 Mo, LRU)",
            s.peakMemory / 1048576.0, s.engine.peakMemory / 1048576.0, FluxPolicy.PLAYER_BUFFER_BYTES shr 20, FluxPolicy.MEMORY_BYTES shr 20)
    }

    /**
     * FEAT-048 — réseau « Tab S3 », calé sur les journaux du 2026-12-22 (1re image 4,1 s, gel dans 25 démarrages sur 32,
     * 7,9 s de gel médian) : 5 Mbit/s pendant 8 s puis 11,5 Mbit/s, temps de réponse 200 ± 50 ms.
     */
    private fun tabS3(seed: Long, legacy: Boolean = false) =
        Sim(11.5, 200, seed, jitterMs = 50, rateAt = { if (it < 8_000) 5.0 else 11.5 }, legacy = legacy)

    private class Start(val image: Long, val depart: Long, val stalls: Int, val stallMs: Long)

    /** Démarrages de l'ép. 103 à 5 positions × 4 graines sur le réseau de la Tab S3 ; gels comptés [windowMs] après le départ. */
    private fun starts(legacy: Boolean, windowMs: Long) = listOf(0L, 300L, 600L, 900L, 1200L).flatMap { pos ->
        (1L..4L).map { seed ->
            val s = tabS3(seed, legacy)
            s.start(pos * 1_000_000)
            if (pos > 0) s.needUs = FluxPolicy.SEEK_START_MS * 1000            // reprise : prête dès 0,8 s, comme un saut
            val t0 = s.playUs
            s.runUntil({ s.playUs > t0 })
            val depart = s.now
            s.runUntil({ s.now >= depart + windowMs || s.gate.buffering || s.media3Waiting })
            var ms = 0L; val n = s.gate.stalls + s.media3Stalls
            if (n > 0) { val at = s.now; s.runUntil({ !s.gate.buffering && !s.media3Waiting }); ms = s.now - at }
            Start(s.firstFrameAt!!, depart, n, ms)
        }
    }

    /** FEAT-048 A1 / A2 — le gel des journaux Tab S3 est reproduit avec l'ancienne règle, et disparaît avec la nouvelle. */
    @Test fun feat048StartWithoutFreeze() {
        media()
        val old = starts(legacy = true, windowMs = 5_000)
        val frozen = old.filter { it.stalls > 0 }.map { it.stallMs }.sorted()
        fun med(l: List<Long>) = l.sorted().let { (it[(it.size - 1) / 2] + it[it.size / 2]) / 2 }
        val before = med(old.map { it.depart + it.stallMs })
        val new = starts(legacy = false, windowMs = 30_000)
        val after = med(new.map { it.depart })
        val stalls = new.count { it.stalls > 0 }
        val line = "ancienne règle : gels=${frozen.size}/20 durée_médiane=${if (frozen.isEmpty()) 0 else med(frozen)} ms départ_réel=$before ms ; " +
            "nouvelle : gels=$stalls/20 en 30 s 1re_image=${med(new.map { it.image })} ms départ=$after ms max=${new.maxOf { it.depart }} ms " +
            "(${after * 100 / before} %)"
        println("FEAT-048 $line")
        results["FEAT-048 A1/A2 démarrages Tab S3"] = line
        assertTrue("A1 $line", frozen.size >= 12 && med(frozen) in 4_000L..14_000L)
        assertEquals("A2 $line", 0, stalls)
        assertTrue("A2 $line", after * 100 <= before * 80)
    }

    /**
     * FEAT-048 A4 — 10 sauts longs (tout est à télécharger) à 11,5 Mbit/s : 0 gel dans les 30 s, image d'arrivée aussi rapide
     * qu'avec l'ancienne règle ; −10 s : aucune attente ajoutée. (Sauts mixtes, image ≤ 1,5 s : [a11SeeksAtTabS3Rate].)
     */
    @Test fun feat048Seeks() {
        media()
        class R(val image: Long, val depart: Long, val stalls: Int)
        fun run(legacy: Boolean): R {
            val s = Sim(11.5, 80, legacy = legacy)
            s.start(); s.runUntil({ s.playUs >= 60_000_000 })
            val image = ArrayList<Long>(); val depart = ArrayList<Long>(); var frozen = 0
            for (min in listOf(5, 10, 3, 15, 8, 20, 12, 2, 18, 6)) {
                val t0 = s.now; val n0 = s.gate.stalls + s.media3Stalls
                image += s.seek(min * 60_000_000L).first
                val at = s.playUs
                s.runUntil({ s.playUs > at }); depart += s.now - t0
                s.runUntil({ false }, 30_000)
                if (s.gate.stalls + s.media3Stalls > n0) frozen++
                val t1 = s.now
                val ready = s.seek(s.playUs - 10_000_000).first; val back = s.playUs
                s.runUntil({ s.playUs > back })
                assertTrue("retour de 10 s : prêt en $ready ms, départ en ${s.now - t1} ms", s.now - t1 <= ready + 50)
                s.runUntil({ false }, 5_000)
            }
            return R(image.sorted()[5], depart.sorted()[5], frozen)
        }
        val old = run(legacy = true); val new = run(legacy = false)
        val line = "sauts longs 11,5 Mbit/s : ancienne règle image=${old.image} ms départ=${old.depart} ms gels=${old.stalls}/10 ; " +
            "nouvelle image=${new.image} ms départ=${new.depart} ms gels=${new.stalls}/10"
        println("FEAT-048 $line")
        results["FEAT-048 A4 sauts"] = line
        assertEquals(line, 0, new.stalls)
        assertTrue(line, new.image <= old.image * 1.1)
    }

    /**
     * FEAT-050 A3 — 20 reprises, table de temps du DVD puis repères lus dans la vidéo : le vrai extracteur sort l'image
     * demandée (à une image près) sans commencer après elle ; avance annoncée = avance réelle ; 0 gel en 30 s.
     */
    @Test fun feat050Resumes() {
        media()
        val fx = fixture
        val tables = fx.disc.seekTables(fx.ref)
        for (withTable in listOf(true, false)) {
            var worstImage = 0L; var worstAhead = 0L; var stalls = 0; var reads = 0
            for (n in 0 until 20) {
                val us = 20_000_000L + n * 68_300_000L
                val tl = EpisodeTimeline(fx.tl.cells)
                tl.attach(if (withTable) tables else tables.map { io.github.manadthan.lmplight.core.CellSeek(it.vobus, emptyList()) })
                val t = fx.map.toVideoUs(us) * 9 / 100
                val r = tl.refine(t) { s -> fx.file.read(s * SECTOR, SECTOR) }
                reads = maxOf(reads, r)
                // image : vrai extracteur, depuis l'endroit trouvé
                val times = ArrayList<Long>()
                val track = object : TrackOutput {
                    val inner = Track()
                    override fun format(format: Format) = inner.format(format)
                    override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int) =
                        inner.sampleData(input, length, allowEndOfInput, sampleDataPart)
                    override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) = inner.sampleData(data, length, sampleDataPart)
                    override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) { times += timeUs }
                }
                var seekMap: SeekMap? = null
                val ex = EpisodeExtractor(tl, fx.map)
                ex.init(object : ExtractorOutput {
                    override fun track(id: Int, type: Int): TrackOutput = track
                    override fun endTracks() {}
                    override fun seekMap(m: SeekMap) { seekMap = m }
                })
                val at = seekMap!!.getSeekPoints(us).first.position
                ex.seek(at, us)
                val input = DefaultExtractorInput(VirtualReader(fx.file, tl, at), at, C.LENGTH_UNSET.toLong())
                val ph = PositionHolder()
                while ((times.maxOrNull() ?: 0) < us + 500_000 && ex.read(input, ph) != Extractor.RESULT_END_OF_INPUT) { }
                assertTrue("reprise ${us / 1000} ms : 1re image ${times.min()}", times.min() <= us)
                worstImage = maxOf(worstImage, times.minOf { kotlin.math.abs(it - us) })
                // départ simulé sur le réseau de la Tab S3
                val s = Sim(11.5, 200, n + 1L, jitterMs = 50, rateAt = { if (it < 8_000) 5.0 else 11.5 }, tl = tl)
                s.start(us); s.needUs = FluxPolicy.SEEK_START_MS * 1000
                s.runUntil({ s.playUs > us })
                val real = (fx.video.at(s.engine.contiguousEnd(0, s.reader[0])) - s.playUs) / 1000
                worstAhead = maxOf(worstAhead, kotlin.math.abs(s.engine.aheadMs(0) - real))
                val from = s.now
                s.runUntil({ s.now >= from + 30_000 })
                stalls += s.gate.stalls + s.media3Stalls
            }
            val line = "20 reprises ${if (withTable) "avec table" else "sans table"} : image à ${worstImage / 1000} ms au pire, " +
                "avance fausse de $worstAhead ms au pire, gels=$stalls, lectures ≤ $reads"
            println("FEAT-050 $line")
            results["FEAT-050 A3 ${if (withTable) "table" else "sans table"}"] = line
            assertTrue(line, worstImage <= 42_000)
            assertTrue(line, worstAhead <= 1_000)
            assertEquals(line, 0, stalls)
            assertTrue(line, reads <= if (withTable) 0 else 3)
        }
    }

    /** FEAT-048 A5 — réseau lent, coupure pendant l'attente, pause pendant l'attente. */
    @Test fun feat048SlowCutPause() {
        media()
        val slow = Sim(6.0, 80); slow.start(); slow.runUntil({ slow.playUs > 0 })
        assertTrue("départ à ${slow.aheadMs()} ms d'avance", slow.aheadMs() in 5_900..7_500)
        val cut = Sim(5.0, 80, cuts = listOf(3_000L until 63_000L)); cut.start(); cut.runUntil({ cut.error != null }, 60_000)
        assertEquals(FluxException.Kind.NETWORK_LOST, cut.error?.kind)
        assertEquals("rien n'a été joué", 0L, cut.playUs)
        val pause = Sim(11.5, 80); pause.start(); pause.userPlay = false; pause.runUntil({ false }, 30_000)
        assertEquals("pause pendant l'attente", 0L, pause.playUs)
        pause.userPlay = true; pause.runUntil({ pause.playUs > 0 }, 100)
        assertTrue("reprise immédiate", pause.playUs > 0)
    }

    /** A3 — 6 Mbit/s (< besoin) : mises en mémoire annoncées, reprise à ≥ 10 s d'avance vidéo **et** FLAC. */
    @Test fun a3SlowNetwork() {
        media()
        val fx = fixture
        val s = Sim(6.0, 80)
        s.start()
        s.runUntil({ s.playUs >= 600_000_000 })                       // 10 min de lecture
        // mises en mémoire annoncées : porte (avance < 2 s) ou Media3 lui-même (tampon vide) — « Mise en mémoire… » dans les deux cas ;
        // un seul lecteur, une seule horloge : image et son s'arrêtent et repartent ensemble
        val stalls = s.gate.stalls + s.media3Stalls
        assertTrue("A3 mises en mémoire annoncées", stalls >= 1)
        assertTrue("A3 reprises ${s.resumes.size} / mises en mémoire $stalls", s.resumes.size >= stalls - 1)
        for ((at, v, f) in s.resumes) assertTrue("A3 reprise à ${at / 1_000_000} s : vidéo $v ms, FLAC $f ms", v >= 10_000 && f >= 10_000)
        results["A3 6 Mbit/s (besoin ${String.format(Locale.ROOT, "%.2f", fx.needMbps)} Mbit/s)"] = String.format(Locale.ROOT,
            "10 min lues en %.1f s simulées ; mises_en_mémoire=%d (porte) + %d (tampon Media3 vide) ; porte %.1f s au total ; reprises=%d, avance à la reprise vidéo≥%.1f s FLAC≥%s",
            s.now / 1000.0, s.gate.stalls, s.media3Stalls, s.gate.stalledMs / 1000.0, s.resumes.size, s.resumes.minOf { it.second } / 1000.0,
            s.resumes.minOf { it.third }.let { if (it >= Long.MAX_VALUE / 4000) "fin" else String.format(Locale.ROOT, "%.1f s", it / 1000.0) })
    }

    /** A4 — 10 sauts (±10 s, chapitres, curseur) à 20 Mbit/s : −10 s juste après +10 s = 0 octet ; « terminé » ≤ 1,5 s (médiane). */
    @Test fun a4Seeks() {
        media()
        val fx = fixture
        val s = Sim(20.0, 80)
        s.start()
        s.runUntil({ s.playUs >= 60_000_000 })
        val ch = fx.chapters.startsMs.map { fx.map.toFlacUs(it * 1000) }
        val plan = listOf<Pair<String, (Long) -> Long>>(
            "+10 s" to { it + 10_000_000 }, "-10 s" to { it - 10_000_000 },
            "chapitre suivant" to { p -> ch.firstOrNull { it > p + 1_000_000 } ?: p }, "-10 s" to { it - 10_000_000 },
            "curseur 50 %" to { fx.durationUs / 2 }, "+10 s" to { it + 10_000_000 }, "-10 s" to { it - 10_000_000 },
            "chapitre précédent" to { p -> ch.lastOrNull { it < p - 3_000_000 } ?: 0 }, "curseur 80 %" to { fx.durationUs * 8 / 10 },
            "chapitre suivant" to { p -> ch.firstOrNull { it > p + 1_000_000 } ?: p })
        val lines = ArrayList<String>(); val times = ArrayList<Long>()
        var prev: String? = null
        for ((name, target) in plan) {
            val (ms, again) = s.seek(target(s.playUs))
            times += ms
            lines += String.format(Locale.ROOT, "%s:%dms/reçus=%dKo/relus=%dKo", name, ms, s.newBytes / 1000, again / 1000)
            if (name == "-10 s" && prev == "+10 s") assertEquals("−10 s juste après +10 s : octets relus", 0L, again)
            prev = name
            s.runUntil({ false }, 15_000)                                  // 15 s de lecture entre deux sauts
        }
        val med = times.sorted().let { (it[4] + it[5]) / 2 }
        assertTrue("A4 médiane « terminé » $med ms ($times)", med <= 1_500)
        assertEquals("A4 octets relus sur les 10 sauts", 0L, s.engine.refetchedBytes)
        results["A4 10 sauts 20 Mbit/s"] = "médiane=$med ms relus_total=${s.engine.refetchedBytes} " + lines.joinToString(" ")
    }

    /**
     * FEAT-030b A10 (correctif Tab S3) — changement de piste à 12:57 (2e FLAC sous un 2e ID sur le faux Drive, cache
     * vide) : 0 octet vidéo relu, 0 mise en mémoire, bascule ≤ 1 s (à 20 Mbit/s et à 11,5 Mbit/s, débit mesuré Tab S3) ;
     * également vérifié avec le vrai [FluxRunner] + [FakeDrive] + [EpisodeExtractor] (`initialSequence` : 0 lecture à 0).
     */
    @Test fun a10TrackSwitchNoVideoRefetch() {
        media()
        val fx = fixture
        val lines = ArrayList<String>()
        for (mbps in listOf(20.0, 11.5)) {
            val s = Sim(mbps, 80)
            s.start()
            s.runUntil({ s.playUs >= 120_000_000 })                         // 2 min de lecture (avance vidéo pleine)
            val aheadBefore = s.engine.aheadMs(0)
            assertTrue("avance vidéo avant piste ($mbps Mbit/s) : $aheadBefore ms", aheadBefore >= 20_000)
            val (ms, videoRefetch, stalls) = s.switchTrack()
            assertEquals("0 octet vidéo relu ($mbps Mbit/s)", 0L, videoRefetch)
            assertEquals("0 mise en mémoire au changement de piste ($mbps Mbit/s)", 0, stalls)
            assertTrue("changement de piste ≤ 1 s ($mbps Mbit/s) : $ms ms", ms <= 1_000)
            lines += String.format(Locale.ROOT, "%.1fMbit/s:%dms/vidéo_relu=%d/mises_en_mémoire=%d", mbps, ms, videoRefetch, stalls)
        }
        // temps réel : vrai FluxRunner + FakeDrive (2e piste = même FLAC sous un 2e ID "flac-jp") + initialSequence
        FakeDrive(isoFile!!, fx.flacFile, fx.tl, 20.0, 80).use { drive ->
            val token = Token(drive)
            val r = runnerOn(drive, token)
            try {
                // sonde de l'en-tête de séquence depuis les 4 premiers secteurs de la 1re cellule
                val head = fx.file.read(fx.tl.cells.first().cell.firstSector * SECTOR, 4 * SECTOR)
                val seq = EpisodeTimeline.probeSequence(fx.tl, head)
                assertTrue("SequenceInfo sondée depuis les 4 premiers secteurs", seq != null)

                val vex = EpisodeExtractor(fx.tl, fx.map, initialSequence = seq)
                val vo = Output(); vex.init(vo)
                assertTrue("Format vidéo annoncé dès init()", vo.track.count == 0 && vo.seekMap != null)

                r.open(0, 0); r.open(1, 0)
                val vin = DefaultExtractorInput(RunnerReader(r, 0, 0), 0, fx.videoSize)
                while (vo.track.maxTs < 3_000_000L) check(vex.read(vin, PositionHolder()) != Extractor.RESULT_END_OF_INPUT)
                r.onFirstFrame()
                val deadline = System.currentTimeMillis() + 5_000
                while (r.locked { it.aheadMs(0) } < 5_000 && System.currentTimeMillis() < deadline) Thread.sleep(20)
                val videoSentBefore = drive.sent.get()
                val t0 = System.nanoTime()
                // changement de piste vers flac-jp (2e ID sur le faux Drive) : 0 octet vidéo relu
                val flac2 = FluxStream("flac", fx.flacSize, RamStorage(), fx.flacClock())
                r.switchStream(1, flac2, DriveRangeFetcher(drive.url("flac-jp"), token))
                val posUs = 2_000_000L
                val vPos = fx.videoSeek.getSeekPoints(posUs).first.position
                val vex2 = EpisodeExtractor(fx.tl, fx.map, initialSequence = seq)
                val vo2 = Output(); vex2.init(vo2); vex2.seek(vPos, posUs)
                val fex2 = FlacExtractor(); val fo2 = Output(); fex2.init(fo2)
                r.open(0, vPos); r.open(1, 0)
                val vin2 = DefaultExtractorInput(RunnerReader(r, 0, vPos), vPos, fx.videoSize)
                val fin2 = DefaultExtractorInput(RunnerReader(r, 1, 0), 0, fx.flacSize)
                val ph = PositionHolder()
                while (vo2.track.maxTs < posUs + FluxPolicy.SEEK_START_MS * 1000) check(vex2.read(vin2, ph) != Extractor.RESULT_END_OF_INPUT)
                while (fo2.track.maxTs < FluxPolicy.SEEK_START_MS * 1000) check(fex2.read(fin2, PositionHolder()) != Extractor.RESULT_END_OF_INPUT)
                val realMs = (System.nanoTime() - t0) / 1_000_000
                assertEquals("0 octet vidéo relu dans FluxRunner", 0L, r.locked { it.refetchedBytes })
                assertTrue("changement de piste temps réel ≤ 1 s : $realMs ms", realMs <= 1_000)
                lines += String.format(Locale.ROOT, "temps_réel:%dms/vidéo_relu=0/octets_avant=%.2fMo", realMs, videoSentBefore / 1e6)
            } finally { r.close() }
        }
        results["FEAT-030b A10 changement de piste"] = lines.joinToString(" ")
    }

    /** FEAT-030b A11 (correctif Tab S3) — 10 sauts à 11,5 Mbit/s (débit Wi-Fi mesuré sur Tab S3) : médiane ≤ 1,5 s. */
    @Test fun a11SeeksAtTabS3Rate() {
        media()
        val fx = fixture
        val s = Sim(11.5, 80)
        s.start()
        s.runUntil({ s.playUs >= 60_000_000 })
        val ch = fx.chapters.startsMs.map { fx.map.toFlacUs(it * 1000) }
        val plan = listOf<Pair<String, (Long) -> Long>>(
            "+10 s" to { it + 10_000_000 }, "-10 s" to { it - 10_000_000 },
            "chapitre suivant" to { p -> ch.firstOrNull { it > p + 1_000_000 } ?: p }, "-10 s" to { it - 10_000_000 },
            "curseur 50 %" to { fx.durationUs / 2 }, "+10 s" to { it + 10_000_000 }, "-10 s" to { it - 10_000_000 },
            "chapitre précédent" to { p -> ch.lastOrNull { it < p - 3_000_000 } ?: 0 }, "curseur 80 %" to { fx.durationUs * 8 / 10 },
            "chapitre suivant" to { p -> ch.firstOrNull { it > p + 1_000_000 } ?: p })
        val times = ArrayList<Long>()
        for ((_, target) in plan) {
            val (ms, _) = s.seek(target(s.playUs))
            times += ms
            s.runUntil({ false }, 15_000)
        }
        val med = times.sorted().let { (it[4] + it[5]) / 2 }
        assertTrue("A11 11,5 Mbit/s médiane $med ms ($times)", med <= 1_500)
        results["FEAT-030b A11 10 sauts 11.5 Mbit/s"] = "médiane=$med ms max=${times.max()} ms (${times.joinToString(",")})"
    }

    /** A6 (simulé) — coupure de 10 s : la lecture continue sur l'avance ; de 60 s : mise en mémoire, « Réseau perdu », « Réessayer » reprend à la position. */
    @Test fun a6CutsSimulated() {
        media()
        val fx = fixture
        val lines = ArrayList<String>()
        run {
            val s = Sim(20.0, 80, cuts = listOf(120_000L until 130_000L))
            s.start()
            s.runUntil({ s.playUs >= 300_000_000 })
            assertNull("coupure 10 s : ${s.error}", s.error)
            assertEquals("coupure 10 s : mises en mémoire", 0, s.gate.stalls)
            lines += "coupure_10s→lecture continue, mises_en_mémoire=0, nouveaux_essais=${s.engine.retries}"
        }
        run {
            val cut = 120_000L until 180_000L
            val s = Sim(20.0, 80, cuts = listOf(cut))
            s.start()
            s.runUntil({ s.error != null || s.now > cut.last + 10_000 })
            val e = s.error
            assertTrue("coupure 60 s : « Réseau perdu » attendu", e?.kind == FluxException.Kind.NETWORK_LOST)
            assertTrue("coupure 60 s : mise en mémoire avant le message", s.gate.stalls + s.media3Stalls >= 1)
            val errAt = s.now
            val pos = s.playUs
            assertTrue("lecture continuée sur l'avance pendant la coupure (${(errAt - cut.first) / 1000} s)", errAt - cut.first >= 30_000)
            s.runUntil({ s.now > cut.last })                               // réseau revenu
            assertEquals("position gardée", pos, s.playUs)
            s.error = null; s.lostSince = null; s.gate.restart(hold = true); s.needUs = FluxPolicy.START_AHEAD_MS * 1000   // « Réessayer »
            val t0 = s.now
            s.runUntil({ s.playUs > pos + 30_000_000 }, 300_000)
            assertTrue("reprise après « Réessayer »", s.playUs > pos + 30_000_000)
            lines += String.format(Locale.ROOT, "coupure_60s→lecture sur l'avance puis mise en mémoire, « Réseau perdu » à %d s de coupure, " +
                "« Réessayer » : reprise à la même position (%d s), 30 s relues en %.1f s simulées", (errAt - cut.first) / 1000, pos / 1_000_000, (s.now - t0) / 1000.0)
        }
        results["A6 coupures (simulé)"] = lines.joinToString(" ; ")
    }

}
