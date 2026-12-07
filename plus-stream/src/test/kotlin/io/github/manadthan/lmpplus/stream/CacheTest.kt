package io.github.manadthan.lmpplus.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger

/** Source factice : octet n = f(n), aucune donnée stockée (taille quelconque, > 2 Go possible). */
class FakeSource(
    override val size: Long,
    private val delayMs: Long = 0,
    private val failing: Boolean = false,
) : ByteSource {
    val ranges = mutableListOf<Pair<Long, Int>>()
    val current = AtomicInteger()
    var maxConcurrent = 0
    override fun read(position: Long, length: Int): ByteArray {
        val now = current.incrementAndGet()
        try {
            synchronized(this) { ranges += position to length; maxConcurrent = maxOf(maxConcurrent, now) }
            if (delayMs > 0) Thread.sleep(delayMs)
            if (failing) throw IOException("réseau coupé")
            val n = minOf(length.toLong(), size - position).toInt()
            return ByteArray(n) { byteAt(position + it) }
        } finally {
            current.decrementAndGet()
        }
    }
    companion object { fun byteAt(p: Long) = ((p * 31) xor (p ushr 11)).toByte() }
}

/** FEAT-005 — cache par blocs, source à plages bornées, serveur local. */
class CacheTest {
    @get:Rule val tmp = TemporaryFolder()

    private val mib = BLOCK.toLong()
    private fun index(discId: String = "d1", size: Long = 100 * mib, version: String? = null) = DvdIndex(
        size = size, sourceVersion = version, discId = discId, volumeId = "V", dvdcssDir = "x",
        files = emptyList(), titles = emptyList(), css = emptyList(), head = listOf(SectorRange(0, 600), SectorRange(5120, 10)),
    )

    // ---- A1 : clé, disque, éviction ------------------------------------------------------------------------------
    @Test fun `cle - identite d'index, version, sans identite pas de disque`() {
        val a = CacheKey.of(100 * mib, "etag-1", index())!!
        val b = CacheKey.of(100 * mib, "etag-2", index())!!
        assertNotEquals(a, b)                                                // S5 : ISO remplacé = autre dossier
        assertTrue(a.startsWith(CacheKey.prefix(100 * mib, index())) && b.startsWith(CacheKey.prefix(100 * mib, index())))
        assertEquals(CacheKey.of(100 * mib, null, index(version = "etag-1")), a)   // version prise dans l'index
        assertTrue(CacheKey.of(100 * mib, "v", null)!!.startsWith("noindex-"))
        assertNull(CacheKey.of(100 * mib, null, null))
        assertTrue(a.matches(Regex("[0-9a-zA-Z-]+")))                        // pas d'ETag brute dans le nom
    }

    @Test fun `disque - taille max jamais depassee, LRU, persistance`() {
        val root = tmp.newFolder()
        val d = DiskCache(root, 3 * mib)
        for (b in 0L until 3) d.put("k", b, ByteArray(BLOCK) { b.toByte() })
        assertEquals(3 * mib, d.totalBytes)
        d.get("k", 0)                                                       // 0 devient le plus récent
        d.put("k", 3, ByteArray(BLOCK))
        assertTrue(d.totalBytes <= 3 * mib)
        assertEquals(setOf(0L, 2L, 3L), d.blocks("k"))                       // 1 évincé (le moins récent)
        for (b in 10L until 20) { d.put("autre", b, ByteArray(BLOCK)); assertTrue(d.totalBytes <= 3 * mib) }
        val d2 = DiskCache(root, 3 * mib)                                    // relancement de l'appli (Q9)
        assertEquals(d.blocks("autre"), d2.blocks("autre"))
        assertEquals(3 * mib, d2.totalBytes)
        assertTrue(DiskCache(root, 1 * mib).totalBytes <= mib)               // taille max réduite : éviction au démarrage
    }

    @Test fun `disque - autres versions du meme disque supprimees`() {
        val d = DiskCache(tmp.newFolder(), 10 * mib)
        d.put("d1-5-aaaa", 0, ByteArray(10)); d.put("d1-5-bbbb", 0, ByteArray(10)); d.put("d2-5-aaaa", 0, ByteArray(10))
        d.dropOtherVersions("d1-5-", keep = "d1-5-bbbb")
        assertEquals(emptySet<Long>(), d.blocks("d1-5-aaaa"))
        assertEquals(setOf(0L), d.blocks("d1-5-bbbb"))
        assertEquals(setOf(0L), d.blocks("d2-5-aaaa"))
        assertEquals(20L, d.totalBytes)
    }

    // ---- A2 : plages bornées, parallélisme, délai, contenu ------------------------------------------------------
    @Test fun `contenu exact a travers les blocs, plages bornees et alignees`() {
        val src = FakeSource(10 * mib + 1234)
        CachedSource(src).use { c ->
            for ((p, n) in listOf(0L to 100, mib - 10 to 50, 3 * mib + 7 to (2 * mib).toInt(), c.size - 500 to 500)) {
                assertArrayEquals(ByteArray(n) { FakeSource.byteAt(p + it) }, c.read(p, n))
            }
            for ((p, n) in src.ranges) {
                assertEquals(0L, p % BLOCK)
                assertTrue("plage de $n octets", n in 1..8 * BLOCK)
            }
        }
    }

    @Test fun `lecture sequentielle - fenetre qui grandit, peu de requetes`() {
        val src = FakeSource(64 * mib)
        CachedSource(src, adaptiveWindow = false).use { c -> for (b in 0L until 40) c.block(b) }
        assertTrue("requêtes=${src.ranges.size}", src.ranges.size <= 12)
        assertTrue("avance", src.ranges.sumOf { it.second.toLong() } <= 48L * BLOCK)   // jamais plus d'une fenêtre d'avance
        assertTrue(src.ranges.all { it.second <= 8 * BLOCK })
    }

    @Test fun `lecture sequentielle par chunk - la fenetre avance aussi sur les blocs deja recus`() {
        val src = FakeSource(64 * mib, delayMs = 20)
        CachedSource(src, adaptiveWindow = false).use { c ->
            var p = 0L
            while (p < 40L * BLOCK) { val (_, _, n) = c.chunk(p); p += minOf(n, 64 * 1024) }   // lectures de 64 Kio
        }
        assertTrue("requêtes=${src.ranges.size}", src.ranges.size <= 12)
        assertTrue("avance", src.ranges.sumOf { it.second.toLong() } <= 48L * BLOCK)   // jamais plus d'une fenêtre d'avance
    }

    @Test fun `au plus 4 requetes simultanees`() {
        val src = FakeSource(200 * mib, delayMs = 80)
        CachedSource(src, maxWindowBlocks = 1).use { c ->
            c.prefetch((0 until 30).map { SectorRange(it * 10L * 512, 1) })  // 30 blocs isolés
            val threads = (0 until 8).map { k -> Thread { c.block(150L + k * 3) } }
            threads.forEach { it.start() }; threads.forEach { it.join() }
            Thread.sleep(1200)
        }
        assertTrue("max=${src.maxConcurrent}", src.maxConcurrent in 1..4)
    }

    @Test fun `S7 source muette - erreur dans le delai, source en erreur - erreur`() {
        CachedSource(FakeSource(10 * mib, delayMs = 3000), timeoutMs = 300).use { c ->
            val t0 = System.nanoTime()
            try { c.block(2); fail() } catch (_: IOException) {}
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 1500)
        }
        CachedSource(FakeSource(10 * mib, failing = true)).use { c ->
            try { c.read(0, 10); fail() } catch (_: IOException) {}
        }
    }

    // ---- S4 / A6 : 2e ouverture --------------------------------------------------------------------------------
    @Test fun `S4 deuxieme ouverture - rien de ce qui est en cache n'est redemande`() {
        val root = tmp.newFolder()
        val key = CacheKey.of(20 * mib, "v1", index(size = 20 * mib))!!
        val first = FakeSource(20 * mib)
        CachedSource(first, DiskCache(root), key).use { c -> c.read(0, (5 * mib).toInt()); c.read(12 * mib, 1000) }
        Thread.sleep(100)
        val second = FakeSource(20 * mib)
        CachedSource(second, DiskCache(root), key).use { c ->
            assertArrayEquals(ByteArray((5 * mib).toInt()) { FakeSource.byteAt(it.toLong()) }, c.read(0, (5 * mib).toInt()))
            c.read(12 * mib, 1000)
            Thread.sleep(100)
            // aucune plage ne touche les blocs en cache (0-4, 12) ; la lecture anticipée peut demander les suivants
            val inCache = { r: Pair<Long, Int> -> (r.first / mib..(r.first + r.second - 1) / mib).any { it < 5 || it == 12L } }
            assertTrue(synchronized(second) { second.ranges.toList() }.none(inCache))
            assertEquals(0, c.refetchedFromDisk)
            c.read(15 * mib, 10)                                              // bloc jamais lu : demandé
            assertTrue(synchronized(second) { second.ranges.toList() }.any { 15 * mib in it.first until it.first + it.second })
            assertEquals(0, c.refetchedFromDisk)
        }
    }

    @Test fun `S8 sans index ni version - lecture en memoire seulement`() {
        val src = FakeSource(5 * mib)
        CachedSource(src, DiskCache(tmp.newFolder()), key = null).use { c ->
            assertArrayEquals(ByteArray(10) { FakeSource.byteAt(mib + it) }, c.read(mib, 10))
            assertTrue(c.diskAtOpen.isEmpty())
        }
    }

    @Test fun `bloc servi des son arrivee, sans attendre la fin de sa requete`() {
        val src = object : ByteSource {
            val inner = FakeSource(64 * mib)
            override val size = inner.size
            override fun read(position: Long, length: Int) = inner.read(position, length)
            override fun readPieces(position: Long, length: Int, piece: Int, sink: (Int, ByteArray) -> Unit) {
                var o = 0
                while (o < length) {                                         // 150 ms par Mio
                    val n = minOf(piece, length - o); Thread.sleep(150L * n / BLOCK); sink(o, read(position + o, n)); o += n
                }
            }
        }
        CachedSource(src).use { c ->
            c.block(0)
            val t0 = System.nanoTime()
            assertEquals(FakeSource.byteAt(BLOCK.toLong()), c.block(1)[0])        // requête des blocs 1-2
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("attente $ms ms", ms < 270)                                 // 1 morceau, pas 2
            assertEquals(FakeSource.byteAt(2L * BLOCK + 5), c.block(2)[5])
        }
    }

    @Test fun `HTTP - morceaux livres dans l'ordre, contenu exact`() {
        LocalIsoServer(CachedSource(FakeSource(8 * mib))).start().use { srv ->
            val http = HttpByteSource(srv.url, knownSize = 8L * mib)
            val got = mutableListOf<Int>()
            val out = ByteArray(3 * BLOCK + 100)
            http.readPieces(mib.toLong() - 50, out.size, BLOCK) { off, d -> got += off; System.arraycopy(d, 0, out, off, d.size) }
            assertEquals(listOf(0, BLOCK, 2 * BLOCK, 3 * BLOCK), got)
            assertArrayEquals(ByteArray(out.size) { FakeSource.byteAt(mib - 50L + it) }, out)
        }
    }

    // ---- serveur local -------------------------------------------------------------------------------------------
    private fun get(url: String, range: String?, method: String = "GET"): Triple<Int, Map<String, String>, ByteArray> {
        val c = URL(url).openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
        c.requestMethod = method
        range?.let { c.setRequestProperty("Range", it) }
        val code = c.responseCode
        val h = c.headerFields.filterKeys { it != null }.mapValues { it.value.first() }
        val body = if (code < 400 && method == "GET") c.inputStream.use { it.readBytes() } else ByteArray(0)
        return Triple(code, h, body)
    }

    @Test fun `serveur - plages, HEAD, 416, stats, tete prechargee des le demarrage`() {
        val src = FakeSource(10 * mib)
        val c = CachedSource(src)
        LocalIsoServer(c, head = listOf(SectorRange(2048, 10))).start().use { s ->   // secteur 2048 = bloc 4
            Thread.sleep(200)
            assertTrue("tête (bloc 4) demandée avant toute requête", src.ranges.any { it.first == 4 * mib })
            val (code, h, body) = get(s.url, "bytes=${mib - 5}-${mib + 4}")
            assertEquals(206, code)
            assertEquals("bytes ${mib - 5}-${mib + 4}/${10 * mib}", h["Content-Range"])
            assertArrayEquals(ByteArray(10) { FakeSource.byteAt(mib - 5 + it) }, body)
            val (hc, hh, _) = get(s.url, null, "HEAD")
            assertEquals(200, hc); assertEquals("${10 * mib}", hh["Content-Length"]); assertEquals("bytes", hh["Accept-Ranges"])
            assertEquals(416, get(s.url, "bytes=${20 * mib}-").first)
            val stats = String(get(s.url.replace("/disc.iso", "/stats"), null).third)
            assertTrue(stats, stats.contains("\"requests\":") && stats.contains("\"served_bytes\":"))
        }
        c.close()
    }

    @Test fun `serveur - plage ouverte sur un ISO de plus de 2 Go, lue en partie`() {
        val size = 7_937_382_400L
        val src = FakeSource(size)
        CachedSource(src).use { c ->
            LocalIsoServer(c).start().use { s ->
                val conn = URL(s.url).openConnection(java.net.Proxy.NO_PROXY) as HttpURLConnection
                conn.setRequestProperty("Range", "bytes=1000-")
                assertEquals(206, conn.responseCode)
                assertEquals("${size - 1000}", conn.getHeaderField("Content-Length"))
                val b = conn.inputStream.use { it.readNBytes(3 * BLOCK) }
                assertArrayEquals(ByteArray(3 * BLOCK) { FakeSource.byteAt(1000L + it) }, b)
                conn.disconnect()
                Thread.sleep(300)
                val fetched = src.ranges.sumOf { it.second.toLong() }
                // lu : 3 Mio + ce que les tampons TCP du client ont accepté + la fenêtre d'avance ; jamais l'ISO entier
                // (le ratio réel octets réseau / octets utiles est mesuré avec VLC, critère A5)
                assertTrue("lu à la source : $fetched", fetched <= 32 * mib)
            }
        }
    }

    @Test fun `serveur - source muette, la reponse s'interrompt`() {
        CachedSource(FakeSource(10 * mib, delayMs = 5000), timeoutMs = 300).use { c ->
            LocalIsoServer(c).start().use { s ->
                Socket("127.0.0.1", s.port).use { sock ->
                    sock.soTimeout = 3000
                    sock.getOutputStream().write("GET /disc.iso HTTP/1.1\r\nHost: x\r\nRange: bytes=0-99\r\n\r\n".toByteArray())
                    val all = sock.getInputStream().readAllBytes()            // connexion fermée sans corps complet
                    assertTrue(String(all).startsWith("HTTP/1.1 206"))
                    assertTrue(all.size < 300)
                }
            }
        }
    }

    @Test fun `serveur - ecoute explicitement sur IPv4 127_0_0_1`() {
        CachedSource(FakeSource(2 * mib)).use { c ->
            LocalIsoServer(c).start().use { s ->
                assertTrue("attendu Inet4Address, reçu ${s.bindAddress}", s.bindAddress is java.net.Inet4Address)
                assertEquals("127.0.0.1", s.bindAddress.hostAddress)
                assertEquals("http://127.0.0.1:${s.port}/disc.iso", s.url)
            }
        }
    }

    // ---- S1 : priorité au menu ------------------------------------------------------------------------------------
    @Test fun `S1 tete - plages du menu d'abord, servies sans attendre les blocs`() {
        val src = FakeSource(50 * mib, delayMs = 150)
        CachedSource(src).use { c ->
            c.prefetch(listOf(SectorRange(0, 1536)), urgent = listOf(SectorRange(0, 400)))
            val (data, off, len) = c.chunk(1000)                               // attend la plage, pas le bloc
            assertEquals(400 * SECTOR - 1000, len)
            assertEquals(FakeSource.byteAt(1000), data[off])
            assertEquals(0L to 400 * SECTOR, synchronized(src) { src.ranges.first() })
            Thread.sleep(600)
            // puis les blocs de fond, un à un ; du bloc 0, seule la suite de la plage déjà reçue est demandée
            // (source limitée par sa latence : les blocs de fond partent en parallèle, l'ordre d'arrivée varie)
            assertEquals(listOf(400L * SECTOR to (BLOCK - 400 * SECTOR).toInt(), mib to BLOCK, 2 * mib to BLOCK),
                synchronized(src) { src.ranges.drop(1).sortedBy { it.first } })
            assertArrayEquals(ByteArray(BLOCK) { FakeSource.byteAt(it.toLong()) }, c.block(0))   // bloc recomposé exact
        }
    }

    @Test fun `saut sur une source lente - deux blocs d'un coup, un seul sur une source rapide`() {
        val slow = FakeSource(64 * mib, delayMs = 1000)
        CachedSource(slow).use { c -> c.block(0); c.block(30) }                // latence 1 s mesurée : fenêtre 4
        assertEquals(30 * mib to 2 * BLOCK, synchronized(slow) { slow.ranges.last() })
        val slowMenu = FakeSource(64 * mib, delayMs = 1000)                    // même source, saut hors des titres
        CachedSource(slowMenu, titleBlocks = listOf(20L..29L)).use { c -> c.block(0); c.block(30) }
        assertEquals(30 * mib to BLOCK, synchronized(slowMenu) { slowMenu.ranges.last() })
        val fast = FakeSource(64 * mib)
        CachedSource(fast).use { c -> c.block(0); c.block(30) }
        assertEquals(30 * mib to BLOCK, synchronized(fast) { fast.ranges.last() })
        // débit limité (4G : 1 bloc ≈ 0,56 s, attente ≈ 0,1 s) : 1 bloc au saut, le 2e prendrait le débit du suivant
        val thin = object : ByteSource {
            val inner = FakeSource(64 * mib)
            override val size = inner.size
            override fun read(position: Long, length: Int) = inner.read(position, length)
            val requests = mutableListOf<Pair<Long, Int>>()
            override fun readPieces(position: Long, length: Int, piece: Int, sink: (Int, ByteArray) -> Unit) {
                synchronized(requests) { requests += position to length }
                Thread.sleep(100); var o = 0
                while (o < length) { Thread.sleep(600); val n = minOf(piece, length - o); sink(o, read(position + o, n)); o += n }
            }
        }
        CachedSource(thin).use { c ->
            for (b in 0L until 4) c.block(b)                                   // 1er bloc ≈ 700 ms, puis 600 ms : fenêtre 5
            c.block(40)
        }
        assertEquals(40 * mib to BLOCK, synchronized(thin.requests) { thin.requests.first { it.first == 40 * mib } })
    }

    @Test fun `fenetre adaptee a la latence de la source`() {
        assertEquals(2, CachedSource.windowCap(60.0, 170.0, 8))      // Wi-Fi : 2 Mio d'avance suffisent
        assertEquals(5, CachedSource.windowCap(1270.0, 170.0, 8))    // Drive (1,1 s par requête)
        assertEquals(3, CachedSource.windowCap(100.0, 840.0, 8))     // Wi-Fi ancien (10 Mbit/s)
        assertEquals(8, CachedSource.windowCap(5000.0, 200.0, 8))    // borne haute
        val src = FakeSource(64 * mib)                                  // source locale, instantanée
        CachedSource(src).use { c -> for (b in 0L until 40) c.block(b) }
        assertTrue("max=${src.ranges.maxOf { it.second }}", src.ranges.drop(1).all { it.second <= 2 * BLOCK })
    }

    @Test fun `tete de fond - source lente, en parallele sans retarder les lectures de VLC`() {
        val src = FakeSource(200 * mib, delayMs = 200)
        CachedSource(src).use { c ->
            c.prefetch(listOf(SectorRange(0, 40L * BLOCK / SECTOR)))        // 40 blocs de tête, en fond
            Thread.sleep(50)
            val t0 = System.nanoTime()
            c.block(150)                                                       // lecture de VLC ailleurs
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("attente $ms ms", ms < 400)                             // pas derrière les 40 Mio de fond
            assertTrue("max=${src.maxConcurrent}", src.maxConcurrent <= 4)    // ≤ 3 de fond + 1 demandé (Q5)
            assertTrue(synchronized(src) { src.ranges.filter { it.first < 40L * BLOCK } }
                .all { it.second == BLOCK })
        }
    }

    @Test fun `S4 tete deja en cache - aucune requete a la reouverture`() {
        val root = tmp.newFolder()
        val key = "k"
        CachedSource(FakeSource(50 * mib), DiskCache(root), key).use { c -> for (b in 0L until 3) c.block(b) }
        val src = FakeSource(50 * mib)
        CachedSource(src, DiskCache(root), key).use { c ->
            c.prefetch(listOf(SectorRange(0, 1536)), urgent = listOf(SectorRange(0, 400)))
            c.chunk(0); c.chunk(2 * mib)
            Thread.sleep(200)
            assertEquals(0, src.ranges.size)
        }
    }

    @Test fun `blocs des titres d'un index`() {
        val idx = DvdIndexer.index(SyntheticDvd().source())
        val tb = idx.titleBlocks()
        val vobs = idx.files.filter { it.kind == FileKind.TITLE_VOB }
        assertTrue(vobs.isNotEmpty())
        for (f in vobs) assertTrue(tb.any { f.sector * SECTOR / BLOCK in it && (f.sector * SECTOR + f.length - 1) / BLOCK in it })
    }

    @Test fun `plages du menu d'un index - IFO et debut des menus`() {
        val idx = DvdIndexer.index(SyntheticDvd().source())
        val crit = idx.menuCritical()
        val covered = { s: Long -> crit.any { s >= it.sector && s < it.sector + it.count } }
        assertTrue(covered(0) && covered(SyntheticDvd.VMG_IFO + SyntheticDvd.VMG_IFO_N - 1))   // disque -> fin de VIDEO_TS.IFO
        assertTrue(covered(SyntheticDvd.VTS_IFO) && covered(SyntheticDvd.VTS_IFO + SyntheticDvd.VTS_IFO_N - 1))
        assertTrue(covered(SyntheticDvd.VMG_VOB) && covered(SyntheticDvd.VTS_MENU))
        assertTrue(!covered(SyntheticDvd.VTS_VOB1 + 10) && !covered(SyntheticDvd.VMG_BUP))      // ni titres ni BUP
    }

    @Test fun `taille connue par l'index - pas de requete de taille, ISO remplace detecte`() {
        val img = ByteArray(4 * BLOCK) { it.toByte() }
        var total = img.size
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        var hits = 0
        server.createContext("/iso") { ex ->
            hits++
            val m = Regex("""bytes=(\d+)-(\d+)""").find(ex.requestHeaders.getFirst("Range"))!!
            val a = m.groupValues[1].toInt(); val b = m.groupValues[2].toInt()
            ex.responseHeaders.add("Content-Range", "bytes $a-$b/$total")
            ex.sendResponseHeaders(206, (b - a + 1).toLong()); ex.responseBody.use { it.write(img, a, b - a + 1) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/iso"
            val h = HttpByteSource(url, knownSize = img.size.toLong())
            assertEquals(img.size.toLong(), h.size); assertEquals(0, hits)
            assertArrayEquals(img.copyOfRange(10, 20), h.read(10, 10))
            total = img.size + 2048                                               // ISO remplacé côté source
            try { h.read(10, 10); fail() } catch (_: IOException) {}
        } finally { server.stop(0) }
    }

    // ---- FEAT-005b : débuts de chapitres, service au fil des octets, abandon ---------------------------------------
    private fun thinSource(size: Long, msPerMib: Long, firstMs: Long = 0, cut: () -> Boolean = { false }) = object : ByteSource {
        val inner = FakeSource(size)
        override val size = size
        val requests = mutableListOf<Pair<Long, Int>>()
        val current = AtomicInteger()
        var maxConcurrent = 0
        @Volatile var stopped = 0
        override fun read(position: Long, length: Int) = inner.read(position, length)
        override fun readPieces(position: Long, length: Int, piece: Int, sink: (Int, ByteArray) -> Unit) {
            val now = current.incrementAndGet()
            synchronized(requests) { requests += position to length; maxConcurrent = maxOf(maxConcurrent, now) }
            try {
                if (cut()) throw IOException("réseau coupé")
                Thread.sleep(firstMs); var o = 0
                while (o < length) {
                    val n = minOf(piece, length - o); Thread.sleep(maxOf(1L, msPerMib * n / BLOCK))
                    if (cut()) throw IOException("réseau coupé")
                    sink(o, read(position + o, n)); o += n
                }
            } catch (e: Throwable) { stopped++; throw e } finally { current.decrementAndGet() }
        }
    }

    private fun chapterIndex(chapters: List<Long>) = DvdIndex(
        size = 4000L * mib, discId = "d", volumeId = "V", dvdcssDir = "x", files = emptyList(),
        titles = listOf(IndexedTitle(2, 1, 2, chapters.drop(2)), IndexedTitle(1, 1, 1, chapters)), css = emptyList(), head = emptyList(),
    )

    @Test fun `chapitres - un bloc par debut distinct, suivant si peu d'octets apres, budget 32`() {
        val spm = mib / SECTOR                                                  // secteurs par Mio
        val idx = chapterIndex(listOf(10 * spm + 5, 10 * spm + 20, 20 * spm + spm - 10, 30 * spm))
        // 10+5 et 10+20 : même bloc ; 20 + (512-10) : moins de 256 Kio après -> bloc 21 aussi ; titre 1 d'abord
        assertEquals(listOf(10L, 20L, 21L, 30L), idx.chapterBlocks())
        val many = chapterIndex((0L until 50).map { (100 + 3 * it) * spm })
        assertEquals(32, many.chapterBlocks().size)
        assertEquals(DvdIndex.CHAPTER_BUDGET_BLOCKS, 32)
    }

    @Test fun `chapitres - prefetch apres la tete, 32 Mo au plus, 4 requetes au plus`() {
        val src = FakeSource(4000 * mib, delayMs = 300)                         // limitée par sa latence (Drive)
        val chapters = (0L until 32).map { 100 + 7 * it }
        // avec le cache disque de l'appli : la mémoire (32 Mo) ne garde pas tout à côté de la lecture anticipée
        CachedSource(src, DiskCache(tmp.newFolder()), "k").use { c ->
            c.prefetch(listOf(SectorRange(0, 2L * BLOCK / SECTOR)), chapters = chapters)
            val t0 = System.nanoTime()
            while (c.chapterRequests < 32 && (System.nanoTime() - t0) < 10_000_000_000) Thread.sleep(20)
            Thread.sleep(400)
            assertEquals(32, c.chapterRequests)
            assertEquals(32L * mib, c.chapterBytes)                             // S2 : 32 Mo
            assertTrue("max=${src.maxConcurrent}", src.maxConcurrent <= 4)      // S2 : 4 requêtes simultanées
            assertTrue("bg=${c.maxBackground}", c.maxBackground in 2..3)       // en parallèle sur source lente
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("durée $ms ms", ms < 32 * 300 / 2)                       // pas un par un
            // la tête (blocs 0-1) d'abord
            val order = synchronized(src) { src.ranges.map { it.first / mib } }
            assertTrue(order.toString(), order.indexOf(1L) in 0..3)            // la tête part avec le 1er lot de fond
            // saut de chapitre : servi du cache, sans attendre la source (300 ms par requête)
            val t1 = System.nanoTime()
            for (b in chapters) assertEquals(FakeSource.byteAt(b * mib + 3), c.chunk(b * mib + 3).let { it.first[it.second] })
            assertTrue((System.nanoTime() - t1) / 1_000_000 < 250)
        }
    }

    @Test fun `chapitres - source limitee par son debit, un a la fois et jamais pendant une lecture de VLC`() {
        val src = thinSource(400 * mib, msPerMib = 200, firstMs = 20)           // 4G : 1 Mio ≈ 0,2 s ici
        CachedSource(src).use { c ->
            c.block(0)                                                          // latence mesurée : débit limité
            c.prefetch(emptyList(), chapters = (0L until 10).map { 200 + 5 * it })
            Thread.sleep(50)
            c.block(100)                                                        // lecture de VLC pendant le fond
            Thread.sleep(3000)
            assertEquals(1, c.maxBackground)
            assertTrue("max=${src.maxConcurrent}", src.maxConcurrent <= 2)
        }
    }

    @Test fun `bloc en cours servi au fil des octets`() {
        val src = thinSource(64 * mib, msPerMib = 800)                          // 1 Mio en 0,8 s, 64 Kio en 50 ms
        CachedSource(src).use { c ->
            val t0 = System.nanoTime()
            val (data, off, len) = c.chunk(5 * mib + 10)
            val ms = (System.nanoTime() - t0) / 1_000_000
            assertTrue("attente $ms ms", ms < 300)                              // pas le Mio entier
            assertTrue(len in 1 until BLOCK)
            assertEquals(FakeSource.byteAt(5 * mib + 10), data[off])
            val all = c.read(5 * mib, BLOCK)                                    // contenu exact une fois complet
            assertArrayEquals(ByteArray(BLOCK) { FakeSource.byteAt(5 * mib + it) }, all)
        }
    }

    @Test fun `S3 abandon - file videe, requetes en cours coupees, plus aucune requete`() {
        val src = thinSource(4000 * mib, msPerMib = 2000, firstMs = 300)
        val c = CachedSource(src)
        c.block(0)
        c.prefetch(emptyList(), chapters = (0L until 32).map { 100 + 3 * it })
        Thread.sleep(500)
        val before = synchronized(src.requests) { src.requests.size }
        assertTrue(before >= 2)
        c.close()
        Thread.sleep(800)
        assertEquals(before, synchronized(src.requests) { src.requests.size })    // plus aucune requête
        assertEquals(0, src.current.get())                                        // en cours : coupées
        assertTrue(c.chapterRequests < 32)
        try { c.chunk(500 * mib); fail("source fermée") } catch (_: IOException) {}
    }

    @Test fun `S3 abandon - arret du serveur ferme la source`() {
        val src = thinSource(400 * mib, msPerMib = 2000)
        val c = CachedSource(src)
        LocalIsoServer(c, chapters = (0L until 8).map { 10L * it }).start().use { Thread.sleep(300) }
        Thread.sleep(500)
        assertEquals(0, src.current.get())
    }

    @Test fun `S4 reseau coupe - chapitre precharge lisible, les autres en erreur`() {
        var cut = false
        val src = thinSource(400 * mib, msPerMib = 10, cut = { cut })
        CachedSource(src, timeoutMs = 2000).use { c ->
            c.prefetch(emptyList(), chapters = listOf(50L, 60L))
            val t0 = System.nanoTime()
            while (c.chapterRequests < 2 || synchronized(src.requests) { src.current.get() } > 0) {
                if ((System.nanoTime() - t0) > 5_000_000_000) fail("préchargement trop long"); Thread.sleep(20)
            }
            Thread.sleep(100)
            cut = true
            assertEquals(FakeSource.byteAt(60 * mib + 7), c.read(60 * mib + 7, 1)[0])
            try { c.chunk(70 * mib); fail("réseau coupé") } catch (_: IOException) {}
        }
    }

    @Test fun `saut de chapitre - la lecture anticipee d'ailleurs est annulee`() {
        val src = thinSource(400 * mib, msPerMib = 400, firstMs = 20)           // débit limité (4G)
        CachedSource(src, titleBlocks = listOf(0L..399L)).use { c ->
            for (b in 0L until 4) c.block(b)                                    // lecture suivie : avance en route
            Thread.sleep(50)
            assertTrue(src.current.get() >= 1)
            val t0 = System.nanoTime()
            val (data, off, _) = c.chunk(200 * mib)                              // saut
            assertEquals(FakeSource.byteAt(200 * mib), data[off])
            Thread.sleep(150)
            assertEquals(1, src.current.get())                                  // seul le bloc du saut reste en cours
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 400)
            assertArrayEquals(ByteArray(10) { FakeSource.byteAt(5 * mib + it) }, c.read(5 * mib, 10))   // redemandé si besoin
        }
    }

    @Test fun `saut au milieu d'un bloc absent - la requete part de la position, le debut du bloc ensuite`() {
        val src = thinSource(64 * mib, msPerMib = 800)                          // 4G lente : 0,5 Mio = 0,4 s
        CachedSource(src).use { c ->
            val pos = 9 * mib + 700 * 1024 + 100
            val t0 = System.nanoTime()
            val (data, off, len) = c.chunk(pos)
            assertTrue("attente ${(System.nanoTime() - t0) / 1_000_000} ms", (System.nanoTime() - t0) / 1_000_000 < 250)
            assertEquals(FakeSource.byteAt(pos), data[off]); assertTrue(len > 0)
            val first = synchronized(src.requests) { src.requests.first() }
            assertEquals(9 * mib + 700 * 1024, first.first)                     // secteur de la position
            assertArrayEquals(ByteArray(BLOCK) { FakeSource.byteAt(9 * mib + it) }, c.block(9))   // bloc complet exact
            assertTrue(synchronized(src.requests) { src.requests.any { it.first == 9 * mib && it.second == 700 * 1024 } })
        }
    }

    @Test fun `debit limite - une lecture de VLC preempte le fond, repris ensuite`() {
        val src = thinSource(400 * mib, msPerMib = 600, firstMs = 20)           // 4G
        CachedSource(src, DiskCache(tmp.newFolder()), "k").use { c ->
            c.block(0)                                                          // débit mesuré
            c.prefetch(emptyList(), chapters = listOf(100L, 200L))
            Thread.sleep(150)                                                   // chapitre 100 en route
            assertEquals(1, src.current.get())
            c.chunk(50 * mib)                                                   // VLC attend le bloc 50
            Thread.sleep(100)
            assertEquals(1, src.current.get())                                  // le fond a cédé tout le débit
            val t0 = System.nanoTime()
            while (c.chapterBytes < 2L * mib + 1 && (System.nanoTime() - t0) < 8_000_000_000) {
                if (synchronized(src.requests) { src.requests.count { it.first == 200 * mib } } > 0 &&
                    src.current.get() == 0) break
                Thread.sleep(50)
            }
            assertArrayEquals(ByteArray(10) { FakeSource.byteAt(100 * mib + it) }, c.read(100 * mib, 10))
            assertTrue(synchronized(src.requests) { src.requests.count { it.first == 100 * mib } } >= 2)   // repris
        }
    }

    @Test fun `saut au milieu d'un bloc sur source lente - requete de plusieurs blocs non alignee, contenu exact`() {
        val src = thinSource(64 * mib, msPerMib = 50, firstMs = 1500)           // latence élevée (Drive) : saut = 2 blocs et plus
        CachedSource(src).use { c ->
            c.block(0)
            val pos = 30 * mib + 700 * 1024 + 2048 + 5
            val (data, off, _) = c.chunk(pos)
            assertEquals(FakeSource.byteAt(pos), data[off])
            val req = synchronized(src.requests) { src.requests.first { it.first == 30 * mib + 702 * 1024 } }
            assertTrue("requête $req", req.second > BLOCK)                      // au-delà du bloc 30 : morceaux à cheval
            assertArrayEquals(ByteArray(3 * BLOCK) { FakeSource.byteAt(30 * mib + it) }, c.read(30 * mib, 3 * BLOCK))
        }
    }

    @Test fun `debit limite - VLC a l'arret (menu fixe), le prechargement reprend`() {
        val src = thinSource(400 * mib, msPerMib = 100, firstMs = 20)
        CachedSource(src, titleBlocks = listOf(0L..399L)).use { c ->
            c.chunk(10 * mib)                                                   // lecture d'un titre, sans avance pleine
            c.prefetch(emptyList(), chapters = listOf(100L, 200L))
            val t0 = System.nanoTime()
            while (c.chapterRequests < 2 && (System.nanoTime() - t0) < 6_000_000_000) Thread.sleep(50)
            assertEquals(2, c.chapterRequests)                                  // VLC ne lit plus : le fond repart
        }
    }

    @Test fun `chapitre deja demande par une lecture anticipee annulee - precharge quand meme`() {
        val src = thinSource(400 * mib, msPerMib = 300, firstMs = 20)
        CachedSource(src, DiskCache(tmp.newFolder()), "k", titleBlocks = listOf(0L..399L)).use { c ->
            for (b in 0L until 4) c.block(b)                                    // avance en route sur les blocs suivants
            val ahead = synchronized(src.requests) { src.requests.last().let { (it.first + it.second - 1) / mib } }   // dernier bloc
            c.prefetch(emptyList(), chapters = listOf(ahead))                   // chapitre = bloc de cette avance
            c.chunk(200 * mib)                                                  // saut : l'avance est annulée
            val t0 = System.nanoTime()
            while (c.chapterRequests < 1 && (System.nanoTime() - t0) < 8_000_000_000) Thread.sleep(50)
            assertEquals(1, c.chapterRequests)
        }
    }
}
