package io.github.manadthan.lmpplus.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-028 A1 : requêtes de temps GPU en anneau, résultats asynchrones, discontinuité. */
class GpuPassTimingsTest {

    /** Fausses requêtes : un résultat devient prêt [latency] appels à [tick] après la fin de sa requête. */
    private class FakeQueries(var latency: Int = 2) : TimerQueries {
        var now = 0
        var nextNs = 1_000_000L
        var disjointFlag = false
        val readyAt = HashMap<Int, Int>()
        val value = HashMap<Int, Long>()
        var activeId = -1
        var deleted = false
        override fun generate(count: Int) = IntArray(count) { 100 + it }
        override fun begin(id: Int) { check(activeId < 0) { "une seule requête active" }; activeId = id; readyAt.remove(id) }
        override fun end() { value[activeId] = nextNs; readyAt[activeId] = now + latency; activeId = -1 }
        override fun available(id: Int) = (readyAt[id] ?: Int.MAX_VALUE) <= now
        override fun resultNs(id: Int) = value.getValue(id)
        override fun disjoint() = disjointFlag.also { disjointFlag = false }
        override fun delete(ids: IntArray) { deleted = true }
        fun tick() { now++ }
    }

    private fun frame(t: GpuPassTimings, q: FakeQueries, tag: String, vararg passes: Pair<GpuPass, Long>) {
        t.beginFrame()
        for ((p, ns) in passes) { q.nextNs = ns; t.begin(p); t.end() }
        t.endFrame(tag)
    }

    @Test
    fun resultsArriveLateAndAreAttachedToTheirFrame() {
        val q = FakeQueries(latency = 2)
        val t = GpuPassTimings(q, ring = 4)
        val got = ArrayList<GpuFrame>()
        for (i in 1..6) {
            got += t.poll()
            frame(t, q, "img$i", GpuPass.PRE to i * 1_000_000L, GpuPass.SCREEN to 10_000_000L)
            q.tick()
        }
        got += t.poll()
        assertEquals(listOf("img1", "img2", "img3", "img4", "img5"), got.map { it.tag })
        assertEquals(3.0, got[2].passMs.getValue(GpuPass.PRE), 1e-9)
        assertEquals(13.0, got[2].totalMs, 1e-9)
        assertEquals(setOf(GpuPass.PRE, GpuPass.SCREEN), got[0].passMs.keys)
        assertEquals(0, t.dropped)
    }

    @Test
    fun resultNotReadyWhenSlotReusedIsDropped() {
        // Résultats 6 images en retard avec un anneau de 4 : chaque image est abandonnée, jamais d'attente
        val q = FakeQueries(latency = 6)
        val t = GpuPassTimings(q, ring = 4)
        val got = ArrayList<GpuFrame>()
        repeat(10) { i -> got += t.poll(); frame(t, q, "img$i", GpuPass.DIRECT to 500_000L); q.tick() }
        assertTrue(got.isEmpty())
        assertEquals(6, t.dropped)
    }

    @Test
    fun disjointDiscardsPendingMeasures() {
        val q = FakeQueries(latency = 1)
        val t = GpuPassTimings(q, ring = 4)
        frame(t, q, "a", GpuPass.PRE to 1_000_000L)
        frame(t, q, "b", GpuPass.PRE to 1_000_000L)
        q.tick()
        q.disjointFlag = true
        assertTrue(t.poll().isEmpty())
        assertEquals(2, t.dropped)
        frame(t, q, "c", GpuPass.PRE to 2_000_000L)
        q.tick()
        assertEquals(listOf("c"), t.poll().map { it.tag })
    }

    @Test
    fun droppedPassAndAbandonedFrame() {
        val q = FakeQueries(latency = 0)
        val t = GpuPassTimings(q, ring = 4)
        t.beginFrame()
        t.begin(GpuPass.PRE); t.end()
        t.begin(GpuPass.ANIME4K); t.end()
        t.dropPass(GpuPass.ANIME4K)          // upscaling simple : rien dessiné
        t.begin(GpuPass.SCREEN); t.begin(GpuPass.SOURCE) // deuxième begin ignoré (une seule requête active)
        t.endFrame("x")
        t.beginFrame(); t.begin(GpuPass.DIRECT); t.abandonFrame()
        val got = t.poll()
        assertEquals(1, got.size)
        assertEquals(setOf(GpuPass.PRE, GpuPass.SCREEN), got[0].passMs.keys)
        t.release()
        assertTrue(q.deleted)
    }
}
