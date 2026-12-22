package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/** FEAT-030c — cœur du flux optimisé : réglages Q1-Q6, porte de mise en mémoire, débit, cache disque (A5), moteur, coupures (A6). */
class FluxTest {
    private fun quota() = DriveClient.failure(403, """{"error":{"errors":[{"reason":"downloadQuotaExceeded"}],"code":403}}""".toByteArray())

    @Test fun q6RetriesThenGiveUp() {
        val r = RetryState()
        assertEquals(listOf(1_000L, 2_000L, 4_000L, null), List(4) { r.next(FailureKind.TRANSIENT) })
        val n = RetryState()
        repeat(100) { assertEquals(FluxPolicy.NET_RETRY_MS, n.next(FailureKind.NETWORK)) }    // S5 : le lecteur abandonne à 30 s
        assertNull(RetryState().next(FailureKind.FATAL))
    }

    @Test fun s6Classification() {
        assertEquals(FailureKind.FATAL, FluxFailures.kind(DriveClient.failure(401, null)))
        assertEquals(FluxException.Kind.AUTH, FluxFailures.fatal(DriveClient.failure(401, null)).kind)
        assertEquals(FailureKind.FATAL, FluxFailures.kind(quota()))
        assertEquals(FluxException.Kind.QUOTA, FluxFailures.fatal(quota()).kind)
        assertEquals("Quota de téléchargement Google Drive dépassé pour ce fichier, réessayer plus tard.", FluxFailures.fatal(quota()).userMessage)
        assertEquals("Reconnexion à Google nécessaire.", FluxFailures.fatal(DriveClient.failure(401, null)).userMessage)
        assertEquals(FailureKind.TRANSIENT, FluxFailures.kind(DriveClient.failure(503, null)))
        assertEquals(FailureKind.TRANSIENT, FluxFailures.kind(DriveClient.failure(429, null)))
        assertEquals(FailureKind.TRANSIENT, FluxFailures.kind(SocketTimeoutException()))
        assertEquals(FluxException.Kind.SERVER, FluxFailures.fatal(DriveClient.failure(503, null)).kind)
        assertEquals(FailureKind.NETWORK, FluxFailures.kind(ConnectException()))
        assertEquals(FailureKind.NETWORK, FluxFailures.kind(java.net.UnknownHostException()))
        assertEquals(FailureKind.NETWORK, FluxFailures.kind(DriveException(DriveException.Kind.NETWORK, null, null, "x")))
        assertEquals(FailureKind.FATAL, FluxFailures.kind(DriveClient.failure(404, null)))
    }

    @Test fun q1Gate() {
        val g = BufferGate()
        // démarrage à 2 s : pas de mise en mémoire tant que l'avance n'a pas atteint 3 s (sauf < 0,5 s)
        assertTrue(g.update(2_000, false, 0))
        assertTrue(g.update(1_000, false, 100))
        assertTrue(g.update(3_500, false, 200))                 // armée
        assertTrue(g.update(2_100, false, 300))
        assertFalse(g.update(1_900, false, 400))                // < 2 s → mise en mémoire
        assertEquals(19, g.percent(1_900))
        assertFalse(g.update(9_900, false, 1_400))
        assertTrue(g.update(10_000, false, 2_400))              // reprise à 10 s
        assertEquals(1, g.stalls); assertEquals(2_000, g.stalledMs)
        assertTrue(g.update(1_000, true, 2_500))                // fin en mémoire : pas de mise en mémoire
        g.restart()
        assertTrue(g.update(1_500, false, 3_000))               // juste après un saut : désarmée
        assertFalse(g.update(400, false, 3_100))                // plancher 0,5 s
        assertTrue(g.update(100, true, 3_200))                  // la fin arrive : reprise
    }

    /** FEAT-048 S1 / S3 — départ retenu jusqu'à 6 s d'avance, sans compter de mise en mémoire ; immédiat si tout est là. */
    @Test fun feat048GateHoldsDeparture() {
        val g = BufferGate()
        g.restart(hold = true)
        assertTrue(g.starting && !g.open)
        assertFalse(g.update(3_000, false, 0))
        assertEquals(50, g.percent(3_000)); assertEquals(99, g.percent(6_000))
        assertFalse("lecteur pas prêt", g.update(20_000, false, 100, ready = false))
        assertTrue(g.update(6_000, false, 200))
        assertTrue(g.open); assertEquals(0, g.stalls); assertEquals(0L, g.stalledMs)
        assertFalse("ensuite : règle de lecture", g.update(1_900, false, 300))
        assertEquals(1, g.stalls)
        g.restart(hold = true)
        assertTrue("fin de l'épisode en mémoire", g.update(500, true, 400))
        g.restart()
        assertTrue("changement de piste : pas d'attente", g.open)
        assertEquals(99, g.percent(Long.MAX_VALUE))
    }

    /** FEAT-048 S7 — besoin noté au journal : débit de la vidéo et du FLAC, sans les flux déjà complets. */
    @Test fun feat048NeedMbps() {
        val size = 100L * FluxPolicy.BLOCK                                  // 1 Mo/s = 8 Mbit/s
        fun engine() = FluxEngine(listOf(FluxStream("vidéo", size, RamStorage(), { it / 1_000 })))
        val e = engine(); e.reader(0, 0)
        assertEquals(8.0, e.needMbps(), 0.1)
        e.reader(0, size)
        assertEquals(0.0, e.needMbps(), 0.0)
    }

    @Test fun s7Meter() {
        val m = ThroughputMeter()
        m.start(0)
        for (t in 1..10) m.bytes(250_000, t * 100L)             // 2,5 Mo en 1 s = 20 Mbit/s
        m.stop(1_000)
        assertEquals(20.0, m.mbps(5_000)!!, 0.01)               // inactif ensuite : la durée de réception seule compte
        assertNull(ThroughputMeter().mbps(0))
    }

    @Test fun a5FlacDiskCacheLru() {
        val dir = Files.createTempDirectory("flac").toFile()
        try {
            var now = 1_000_000L
            val cache = FlacDiskCache(dir, maxBytes = 1_000_000, clock = { now })
            val block = 1000
            fun fill(id: String, size: Long) = cache.open(id, size, block).also { s ->
                for (b in 0 until (size + block - 1) / block) s.put(b, ByteArray(minOf(block.toLong(), size - b * block).toInt()) { (b + it).toByte() })
            }
            val a = fill("a", 400_000); a.close(); assertTrue(File(dir, "${a.key}.flac").isFile)
            File(dir, "${a.key}.flac").setLastModified(now); now += 10_000
            val b = fill("b", 400_000); b.close(); File(dir, "${b.key}.flac").setLastModified(now); now += 10_000
            assertTrue(cache.open("a", 400_000, block).also { it.close() }.wasComplete)       // relu depuis le disque
            File(dir, "${a.key}.flac").setLastModified(now); now += 10_000
            val c = fill("c", 400_000); c.close()
            // 3 × 400 ko > 1 Mo : le moins récemment ouvert (b) est évincé
            assertFalse(File(dir, "${b.key}.flac").exists())
            assertTrue(File(dir, "${a.key}.flac").isFile && File(dir, "${c.key}.flac").isFile)
            assertTrue(cache.usedBytes() <= 1_000_000)
            // contenu relu à l'identique
            val again = cache.open("c", 400_000, block)
            val out = ByteArray(1000); again.read(7, 0, out, 0, 1000)
            assertArrayEquals(ByteArray(1000) { (7 + it).toByte() }, out)
            again.close()
            // partiel : la carte des blocs survit à la fermeture
            val p = cache.open("p", 5_000, block); p.put(2, ByteArray(block)); p.close()
            val p2 = cache.open("p", 5_000, block); assertTrue(p2.has(2) && !p2.has(0)); p2.close()
            assertEquals(300L shl 20, FluxPolicy.FLAC_DISK_BYTES)
        } finally { dir.deleteRecursively() }
    }

    /** Flux synthétique : 1 octet = 1 µs·8 (1 Mo/s ≈ 8 Mbit/s). */
    private fun stream(size: Long, storage: BlockStorage = RamStorage()) = FluxStream("v", size, storage, { it / 1000 })

    @Test fun engineNeverRefetchesAndRespectsMemory() {
        val st = stream(200L shl 20)
        val e = FluxEngine(listOf(st), storeBytes = 20L shl 20)
        e.reader(0, 0)
        e.onFirstFrame()
        val asked = HashSet<Long>()
        var pos = 0L
        repeat(4000) { step ->
            val r = e.next()
            if (r != null) {
                for (k in 0 until r.count) {
                    val b = r.first + k
                    assertFalse("bloc $b déjà en mémoire", e.has(0, b))
                    asked += b
                    e.onBlock(r, b, ByteArray(st.blockLength(b)))
                }
                e.onDone(r)
            }
            assertTrue("mémoire ${e.memoryBytes}", e.memoryBytes <= 20L shl 20)
            // lecture à 1 Mo/s, 10 ms par pas
            if (step % 3 == 0 && e.read(0, pos, ByteArray(10_000), 0, 10_000).also { if (it > 0) pos += it } >= 0) e.reader(0, pos)
            e.buffered(0, 0)
        }
        assertTrue(e.peakMemory <= 20L shl 20)
        assertTrue("avance ${e.aheadMs(0)}", e.aheadMs(0) > 5_000)
    }

    @Test fun engineStartupIsShortThenTargets() {
        val st = stream(100L shl 20)
        val e = FluxEngine(listOf(st))
        e.reader(0, 0)
        val got = ArrayList<FluxRequest>()
        while (true) { val r = e.next() ?: break; got += r; for (k in 0 until r.count) e.onBlock(r, r.first + k, ByteArray(st.blockLength(r.first + k))); e.onDone(r) }
        // avant la 1re image : ≤ 2 s + 1 bloc (2 Mo + 128 Kio à 1 Mo/s)
        assertTrue("${e.bytes} octets avant la 1re image", e.bytes <= 2_000_000 + 2 * FluxPolicy.BLOCK)
        e.onFirstFrame()
        while (true) { val r = e.next() ?: break; for (k in 0 until r.count) e.onBlock(r, r.first + k, ByteArray(st.blockLength(r.first + k))); e.onDone(r) }
        assertTrue("avance ${e.aheadMs(0)}", e.aheadMs(0) >= FluxPolicy.TARGET_AHEAD_MS)
    }

    @Test fun engineUrgentDemandFirst() {
        val st = stream(100L shl 20)
        val e = FluxEngine(listOf(st))
        e.reader(0, 0); e.onFirstFrame()
        val a = e.next()!!; val b = e.next()!!
        assertNull(e.next())                                    // 2 requêtes d'anticipation au plus
        e.reader(0, 50L shl 20); e.demand(0, (50L shl 20) / FluxPolicy.BLOCK)
        val u = e.next()!!                                       // place réservée : le bloc attendu
        assertTrue(u.urgent); assertEquals((50L shl 20) / FluxPolicy.BLOCK, u.first)
        assertNull(e.next())
        listOf(a, b, u).forEach(e::onDone)
    }

    /** A6 (cœur) — coupure de 10 s : reprise seule ; de 60 s : « Réseau perdu » après 30 s, « Réessayer » reprend. */
    @Test fun a6NetworkCuts() {
        for (cut in listOf(10_000L, 60_000L)) {
            val now = AtomicLong(0)
            val down = AtomicBoolean(false)
            val size = 4L shl 20
            val data = ByteArray(size.toInt()) { (it * 7).toByte() }
            val st = stream(size)
            val runner = FluxRunner(FluxEngine(listOf(st)), listOf(RangeFetcher { pos, len, sink ->
                if (down.get()) throw ConnectException("mode avion")
                sink(data.copyOfRange(pos.toInt(), (pos + len).toInt()), 0, len.toInt())
            }), clock = { now.get() }, sleep = { ms -> now.addAndGet(ms); Thread.sleep(2) })
            try {
                val buf = ByteArray(1000)
                assertEquals(1000, runner.read(0, 0, buf, 0, 1000))
                down.set(true)
                val err = AtomicReference<Throwable?>()
                val got = AtomicLong(-1)
                val t = Thread {
                    try { got.set(runner.read(0, 3L shl 20, buf, 0, 1000).toLong()) } catch (e: Throwable) { err.set(e) }
                }.apply { start() }
                val deadline = System.currentTimeMillis() + 20_000
                while (now.get() < cut && t.isAlive && System.currentTimeMillis() < deadline) Thread.sleep(2)
                if (cut <= FluxPolicy.NET_LOST_MS) {
                    down.set(false)
                    t.join(10_000)
                    assertNull("coupure ${cut / 1000} s : ${err.get()}", err.get())
                    assertEquals(1000L, got.get())
                    assertArrayEquals(data.copyOfRange(3 shl 20, (3 shl 20) + 1000), buf)
                } else {
                    t.join(10_000)
                    val e = err.get() as FluxException
                    assertEquals(FluxException.Kind.NETWORK_LOST, e.kind)
                    assertEquals("Réseau perdu.", e.userMessage)
                    down.set(false)
                    runner.retry()
                    assertEquals(1000, runner.read(0, 3L shl 20, buf, 0, 1000))         // reprend à la position
                    assertArrayEquals(data.copyOfRange(3 shl 20, (3 shl 20) + 1000), buf)
                }
                assertTrue(runner.engine.retries >= 5)
            } finally { runner.close() }
        }
    }

    /** A6 (cœur) — 503 ×2 puis 200 : attentes 1 s puis 2 s, aucune erreur ; 503 toujours : 3 essais puis le message. */
    @Test fun a6ServerErrors() {
        for (fails in listOf(2, 99)) {
            val sleeps = ArrayList<Long>()
            var calls = 0
            val st = stream(FluxPolicy.BLOCK.toLong())              // un seul bloc : une seule requête à la fois
            val runner = FluxRunner(FluxEngine(listOf(st)), listOf(RangeFetcher { _, len, sink ->
                if (calls++ < fails) throw DriveClient.failure(503, null)
                sink(ByteArray(len.toInt()), 0, len.toInt())
            }), sleep = { synchronized(sleeps) { sleeps += it } })
            try {
                val buf = ByteArray(100)
                if (fails == 2) {
                    assertEquals(100, runner.read(0, 0, buf, 0, 100))
                    assertEquals(listOf(1_000L, 2_000L), synchronized(sleeps) { sleeps.take(2) })
                } else {
                    val e = try { runner.read(0, 0, buf, 0, 100); null } catch (e: FluxException) { e }
                    assertEquals(FluxException.Kind.SERVER, e!!.kind)
                    assertEquals(listOf(1_000L, 2_000L, 4_000L), synchronized(sleeps) { sleeps.toList() })
                }
            } finally { runner.close() }
        }
    }

    /** FEAT-030b A10 — switchStream remplace uniquement le flux FLAC : 0 octet vidéo jeté ni relu. */
    @Test fun switchStreamPreservesVideoRam() {
        val size = 8L shl 20
        val vData = ByteArray(size.toInt()) { (it * 3).toByte() }
        val a1Data = ByteArray((2 shl 20)) { 1 }
        val a2Data = ByteArray((2 shl 20)) { 2 }
        val videoFetches = AtomicLong()
        val video = FluxStream("vidéo", size, RamStorage(), { it / 1000 })
        val flac1 = FluxStream("flac", a1Data.size.toLong(), RamStorage(), { it / 1000 })
        val runner = FluxRunner(
            FluxEngine(listOf(video, flac1)),
            listOf(
                RangeFetcher { pos, len, sink ->
                    videoFetches.addAndGet(len)
                    sink(vData.copyOfRange(pos.toInt(), (pos + len).toInt()), 0, len.toInt())
                },
                RangeFetcher { pos, len, sink -> sink(a1Data.copyOfRange(pos.toInt(), (pos + len).toInt()), 0, len.toInt()) },
            ),
        )
        try {
            val buf = ByteArray(4096)
            assertEquals(4096, runner.read(0, 0, buf, 0, buf.size))
            assertEquals(4096, runner.read(1, 0, buf, 0, buf.size))
            assertEquals(1.toByte(), buf[0])
            runner.onFirstFrame()
            // attendre que la vidéo ait plusieurs blocs en mémoire
            val deadline = System.currentTimeMillis() + 5_000
            while (runner.locked { it.aheadMs(0) } < 2_000 && System.currentTimeMillis() < deadline) Thread.sleep(10)
            val vAheadBefore = runner.locked { it.aheadMs(0) }
            val vBytesBefore = videoFetches.get()
            assertTrue("avance vidéo avant changement : $vAheadBefore", vAheadBefore >= 2_000)

            // changement de piste : seul le flux 1 change
            val flac2 = FluxStream("flac", a2Data.size.toLong(), RamStorage(), { it / 1000 })
            runner.switchStream(1, flac2, RangeFetcher { pos, len, sink ->
                sink(a2Data.copyOfRange(pos.toInt(), (pos + len).toInt()), 0, len.toInt())
            })
            assertEquals(4096, runner.read(1, 0, buf, 0, buf.size))
            assertEquals(2.toByte(), buf[0])
            // relire la vidéo au même endroit : 0 octet vidéo relu
            val vBuf = ByteArray(4096)
            assertEquals(4096, runner.read(0, 0, vBuf, 0, vBuf.size))
            assertArrayEquals(vData.copyOfRange(0, 4096), vBuf)
            assertEquals("0 octet vidéo relu", 0L, runner.locked { it.refetchedBytes })
            assertTrue("avance vidéo gardée : ${runner.locked { it.aheadMs(0) }}", runner.locked { it.aheadMs(0) } >= vAheadBefore)
            assertTrue("pas de nouvelle requête vidéo inutile", videoFetches.get() >= vBytesBefore)
        } finally { runner.close() }
    }

    /** FEAT-030b A11 — onSeek annule les requêtes périmées sans compter de nouvel essai ni d'erreur. */
    @Test fun onSeekCancelsStaleRequests() {
        val size = 32L shl 20
        val data = ByteArray(size.toInt()) { (it * 5).toByte() }
        val st = FluxStream("vidéo", size, RamStorage(), { it / 1000 })
        val runner = FluxRunner(FluxEngine(listOf(st)), listOf(RangeFetcher { pos, len, sink ->
            // simule un transfert lent pour laisser le saut l'interrompre
            var p = pos.toInt(); var left = len.toInt()
            while (left > 0) {
                val n = minOf(left, 32 * 1024)
                sink(data, p, n); p += n; left -= n
                Thread.sleep(5)
            }
        }))
        try {
            val buf = ByteArray(1024)
            assertEquals(1024, runner.read(0, 0, buf, 0, buf.size))
            runner.onFirstFrame()
            Thread.sleep(20)
            val target = 16L shl 20
            runner.onSeek(target)
            assertEquals(1024, runner.read(0, target, buf, 0, buf.size))
            assertArrayEquals(data.copyOfRange(target.toInt(), target.toInt() + 1024), buf)
            assertEquals("0 nouvel essai sur annulation de saut", 0, runner.locked { it.retries })
            assertNull("aucune erreur fatale", runner.failure())
        } finally { runner.close() }
    }
}
