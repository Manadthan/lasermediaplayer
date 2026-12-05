package io.github.manadthan.dbzdvd.stream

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
        CachedSource(src).use { c -> for (b in 0L until 40) c.block(b) }
        assertTrue("requêtes=${src.ranges.size}", src.ranges.size <= 10)
        assertTrue(src.ranges.all { it.second <= 8 * BLOCK })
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
            assertEquals(0, second.ranges.size)
            assertEquals(0, c.refetchedFromDisk)
            c.read(15 * mib, 10)                                              // bloc jamais lu : demandé
            assertEquals(1, second.ranges.size)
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

    @Test fun `serveur - plages, HEAD, 416, stats, tete prechargee a la 1re requete`() {
        val src = FakeSource(10 * mib)
        val c = CachedSource(src)
        LocalIsoServer(c, head = listOf(SectorRange(2048, 10))).start().use { s ->   // secteur 2048 = bloc 4
            val (code, h, body) = get(s.url, "bytes=${mib - 5}-${mib + 4}")
            assertEquals(206, code)
            assertEquals("bytes ${mib - 5}-${mib + 4}/${10 * mib}", h["Content-Range"])
            assertArrayEquals(ByteArray(10) { FakeSource.byteAt(mib - 5 + it) }, body)
            Thread.sleep(200)
            assertTrue("tête (bloc 4) demandée", src.ranges.any { it.first == 4 * mib })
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
            assertTrue(synchronized(src) { src.ranges.drop(1) }.all { it.first % BLOCK == 0L })   // puis les blocs entiers
            assertEquals(1 + 1, synchronized(src) { src.ranges.size })         // 1 plage + 1 requête de 3 blocs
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
}
