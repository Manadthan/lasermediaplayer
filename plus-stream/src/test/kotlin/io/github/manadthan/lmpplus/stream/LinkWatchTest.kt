package io.github.manadthan.lmpplus.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.concurrent.CopyOnWriteArrayList

/** FEAT-006a2 A2 (S7) — réseau perdu pendant la lecture : réessai 30 s, reprise si le réseau revient, abandon sinon. */
class LinkWatchTest {
    private val mib = 1024L * 1024

    /** Une source qui coupe ([down]) puis revient. */
    private class Flaky(size: Long) : ByteSource {
        private val inner = FakeSource(size)
        @Volatile var down = false
        var requests = 0
        override val size = inner.size
        override fun read(position: Long, length: Int): ByteArray {
            synchronized(this) { requests++ }
            if (down) throw IOException("réseau coupé")
            return inner.read(position, length)
        }
    }

    private fun get(url: String, a: Long, n: Int): ByteArray {
        val c = URL(url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        c.readTimeout = 10_000
        c.setRequestProperty("Range", "bytes=$a-${a + n - 1}")
        return try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
    }

    private fun expected(a: Long, n: Int) = ByteArray(n) { FakeSource.byteAt(a + it) }

    @Test fun `garde - reessaie pendant la fenetre, puis perdu, definitivement`() {
        var now = 0L
        val link = LinkWatch(retryMs = 30_000, pauseMs = 1_000, clock = { now }, sleep = { now += it })
        val seen = ArrayList<LinkWatch.State>()
        link.listen { seen += it }
        var calls = 0
        // revient au 5e essai (4 s de panne)
        assertEquals(42, link.guard { calls++; if (calls < 5) throw IOException("coupé"); 42 })
        assertEquals(listOf(LinkWatch.State.RETRYING, LinkWatch.State.OK), seen)
        // ne revient pas : abandon à 30 s
        val t0 = now
        try { link.guard<Int> { throw IOException("coupé") }; fail() } catch (_: IOException) {}
        assertEquals(30_000L, now - t0)
        assertEquals(LinkWatch.State.LOST, link.state)
        // perdu = définitif : plus aucun essai
        var after = 0
        try { link.guard { after++ }; fail() } catch (_: IOException) {}
        assertEquals(0, after)
    }

    @Test fun `garde - lecture fermee, aucune nouvelle tentative`() {
        val link = LinkWatch(retryMs = 30_000, pauseMs = 1, sleep = {})
        var calls = 0
        try { link.guard({ true }) { calls++; throw IOException("fermée") }; fail() } catch (_: IOException) {}
        assertEquals(1, calls)
        assertEquals(LinkWatch.State.OK, link.state)
    }

    @Test fun `S7 - reseau coupe puis revenu, la lecture reprend ou elle etait, octets exacts`() {
        val src = Flaky(32 * mib)
        val link = LinkWatch(retryMs = 5_000, pauseMs = 50)
        val states = CopyOnWriteArrayList<LinkWatch.State>()
        link.listen { states += it }
        CachedSource(src, timeoutMs = 1_000).use { c ->
            LocalIsoServer(c, link = link).start().use { s ->
                assertArrayEquals(expected(0, 4096), get(s.url, 0, 4096))
                src.down = true
                // déjà en cache : servi sans réseau (la lecture continue sur le cache)
                assertArrayEquals(expected(100, 4096), get(s.url, 100, 4096))
                assertEquals(LinkWatch.State.OK, link.state)
                Thread { Thread.sleep(400); src.down = false }.start()
                val t0 = System.nanoTime()
                val at = 20 * mib + 123
                assertArrayEquals(expected(at, 64 * 1024), get(s.url, at, 64 * 1024))   // bloc absent : attend le réseau
                assertTrue((System.nanoTime() - t0) / 1_000_000 >= 300)
                assertEquals(listOf(LinkWatch.State.RETRYING, LinkWatch.State.OK), states.distinct())
                assertEquals(LinkWatch.State.OK, link.state)
            }
        }
    }

    @Test fun `S7 - reseau non revenu, reponse interrompue apres la fenetre, etat perdu`() {
        val src = Flaky(32 * mib)
        val link = LinkWatch(retryMs = 800, pauseMs = 50)
        CachedSource(src, timeoutMs = 1_000).use { c ->
            LocalIsoServer(c, link = link).start().use { s ->
                src.down = true
                val t0 = System.nanoTime()
                val r = runCatching { get(s.url, 10 * mib, 64 * 1024) }
                val ms = (System.nanoTime() - t0) / 1_000_000
                assertTrue("réponse complète inattendue", r.isFailure || r.getOrNull()!!.size < 64 * 1024)
                assertTrue("abandon trop tôt : $ms ms", ms >= 750)
                assertTrue("abandon trop tard : $ms ms", ms < 5_000)
                assertEquals(LinkWatch.State.LOST, link.state)
            }
        }
    }

    @Test fun `S4 - annulation - sources fermees, plus aucune requete`() {
        val c = Cancellation()
        var closed = 0
        c.onCancel { closed++ }
        c.cancel()
        c.onCancel { closed++ }                     // enregistrée après l'annulation : fermée tout de suite
        assertEquals(2, closed)
        try { c.check(); fail() } catch (_: CancelledException) {}
    }
}
