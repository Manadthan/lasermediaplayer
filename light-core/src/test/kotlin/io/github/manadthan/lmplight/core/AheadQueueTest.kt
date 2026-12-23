package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** FEAT-055 A1-A3 — images préparées d'avance : la vraie file, avec un lecteur, un processeur graphique et un écran simulés. */
class AheadQueueTest {
    private class Img(val i: Int, val epoch: Int = 0) : AheadQueue.Item() {
        val releases = AtomicInteger(); var prepared = false; var heavyMs = 0.0
    }
    private class Result(val late: Int, val groups: Int, val dropped: Int, val maxUs: Double, val shown: Int)

    /**
     * Mesures de la tablette : 12 ms de processeur et 23 + 2 ms de GPU par image (37 ms), et toutes les 30 s un dessin de 60 à 80 ms.
     * [ahead] faux : tout est dessiné au dernier moment, comme avant.
     */
    private fun play(ahead: Boolean, deltas: List<Double>, seconds: Int, seed: Long, spikeOnScreen: Boolean = false): Result {
        val ms = 1e6; val hz = 59.65; val period = 1e9 / hz
        val r = Random(seed)
        val dropped = AtomicInteger()
        val q = AheadQueue<Img>(AheadQueue.SLOTS) { it.releases.incrementAndGet() }
        val targets = ArrayList<Double>(); var pts = 1e9
        while (pts < 1e9 + seconds * 1e9) { targets += Math.round(pts / period) * period; pts += deltas[targets.size % deltas.size] * ms }
        val lead = (VsyncScheduler.renderLeadUs(1.0, ahead) + VsyncScheduler.MEDIA3_WINDOW_US) * 1000.0
        var loop = 0.0
        val handed = targets.map { t -> while (loop < t - lead) loop += (8 + 4 * r.nextDouble()) * ms; loop }
        val spikes = HashMap<Int, Double>()
        var at = 30e9; while (at < seconds * 1e9) { spikes[targets.indexOfFirst { it > at + r.nextDouble() * 1e9 }] = 60 + 20 * r.nextDouble(); at += 30e9 }

        var now = 0.0; var gpuFree = 0.0; var fed = 0
        fun feed() { while (fed < handed.size && handed[fed] <= now) dropped.addAndGet(q.add(Img(fed++), if (ahead) AheadQueue.MAX_PENDING else 3)) }
        fun work(cpu: Double, gpu: Double) { now += cpu * ms; gpuFree = maxOf(gpuFree, now) + gpu * ms; feed() }
        fun heavy(i: Img) {
            val extra = if (spikeOnScreen) 0.0 else (spikes[i.i] ?: 37.0) - 37.0
            work(10 + 4 * (r.nextDouble() - 0.5) + extra, 23 + 4 * (r.nextDouble() - 0.5)); i.prepared = true
        }
        var target1 = 0.0; var target2 = 0.0; var late = 0; var groups = 0; var lastLate = -99; var worst = 0.0; var shown = 0; var last = -1
        while (shown + dropped.get() < targets.size) {
            feed()
            if (q.peek() == null) { now = handed[fed]; continue }
            q.waitTurn(target2.toLong(), ahead, { now.toLong() }, { w, _ ->
                now = minOf(now + w * ms, maxOf(now, handed.getOrElse(fed) { Double.MAX_VALUE })); feed()
            }) { heavy(it); true }
            val f = q.next()!!
            assertTrue("ordre", f.i > last); last = f.i
            if (!f.prepared) heavy(f)
            work(2.0 + if (spikeOnScreen) (spikes[f.i] ?: 37.0) - 37.0 else 0.0, 2.0)
            val t = targets[f.i]
            val asked = VsyncScheduler.presentationNs(t.toLong(), period).toDouble()
            val seen = maxOf(Math.ceil(asked / period), Math.ceil(gpuFree / period) + 1) * period
            if (seen > t + period / 2) { late++; if (f.i - lastLate > 3) groups++; lastLate = f.i; worst = maxOf(worst, seen - t) }
            target2 = target1; target1 = t; shown++
            assertTrue(q.slotsInUse <= AheadQueue.SLOTS)
        }
        return Result(late, groups, dropped.get(), worst, shown)
    }

    /** A1 — 10 min avec un pic de 60 à 80 ms toutes les 30 s : aucun retard, là où le dessin au dernier moment en montre. */
    @Test fun a1SpikesAbsorbed() {
        for ((name, deltas) in listOf("PAL" to listOf(40.0), "NTSC 2:3" to listOf(33.3667, 50.05))) for (seed in 1L..3L) {
            val before = play(false, deltas, 600, seed); val after = play(true, deltas, 600, seed)
            println("FEAT-055 $name graine $seed : avant ${before.groups} groupes (${before.late} images), après ${after.groups} (${after.late}), perdues ${after.dropped}")
            assertTrue("la simulation doit montrer le défaut : ${before.groups}", before.groups >= 5)
            assertEquals("retards", 0, after.late)
            assertEquals("perdues", 0, after.dropped)
        }
    }

    /** Pic pendant la passe écran elle-même : pas pire qu'avant, et aucune image perdue. */
    @Test fun spikeInScreenPass() {
        val before = play(false, listOf(40.0), 600, 1, spikeOnScreen = true); val after = play(true, listOf(40.0), 600, 1, spikeOnScreen = true)
        println("FEAT-055 pic en passe écran : avant ${before.groups}, après ${after.groups}")
        assertTrue(after.groups <= before.groups)
        assertEquals(0, after.dropped)
    }

    /** A2 — saut pendant une préparation : rien d'ancien n'est montré, l'attente s'arrête, chaque image est rendue une fois. */
    @Test fun a2JumpDuringPrepare() {
        val given = ArrayList<Img>()
        val q = AheadQueue<Img>(3) { it.releases.incrementAndGet(); given += it }
        val old = List(3) { Img(it) }; old.forEach { q.add(it, 6) }
        var waits = 0
        q.waitTurn(100_000_000, true, { 0L }, { _, _ -> waits++ }) { f ->
            if (f === old[1]) { q.clear(); assertEquals("pas rendue pendant qu'elle sert", 0, f.releases.get()) }
            true
        }
        assertEquals(0, waits)
        assertEquals(listOf(1, 1, 1), old.map { it.releases.get() })
        assertNull(q.next()); assertEquals(0, q.slotsInUse)
        val new = Img(10, 1); q.add(new, 6)
        assertEquals(0, q.prepare()!!.slot); assertTrue(q.done(new, true))
        assertEquals(new, q.next()); assertEquals(0, new.releases.get())
    }

    /** A2 — pause : l'image à l'écran garde sa réserve ; reprise : la suivante est encore prête. Changement de profil : idem. */
    @Test fun a2PauseKeepsShownSlot() {
        val q = AheadQueue<Img>(3) { it.releases.incrementAndGet() }
        val f = List(5) { Img(it) }; f.forEach { q.add(it, 6) }
        repeat(3) { q.done(q.prepare()!!, true) }
        assertNull("trois réserves", q.prepare())
        assertEquals(f[0], q.next()); val s = f[0].slot
        assertNull("réserve de l'image à l'écran intouchable", q.prepare())
        assertEquals(s, f[0].slot)
        assertEquals(f[1], q.next()); assertEquals(-1, f[0].slot)
        assertEquals(f[3], q.prepare()); assertEquals("réserve libérée reprise", s, f[3].slot); q.done(f[3], true)
        q.clear(); assertEquals("saut : l'image à l'écran reste", 1, q.slotsInUse)
        q.forgetSlots(); assertEquals(0, q.slotsInUse)
        assertTrue(q.reserveCurrent()); q.freeCurrent(); assertEquals(0, q.slotsInUse)
    }

    /** A2 — lecteur et dessin sur deux fils, sauts au hasard : aucune image d'avant un saut n'est montrée après, tout est rendu. */
    @Test fun a2Threads() {
        val all = ArrayList<Img>(); val epoch = AtomicInteger()
        val q = AheadQueue<Img>(3) { it.releases.incrementAndGet() }
        var stop = false; var stale = 0; var shown = 0; var current: Img? = null
        val gl = thread {
            while (true) {
                val end = synchronized(all) { stop }
                q.waitTurn(System.nanoTime() + 300_000, true, System::nanoTime) { Thread.yield(); true }
                val before = epoch.get()
                val n = q.next()
                if (n != null) { if (n.epoch < before) stale++; current?.releases?.incrementAndGet(); current = n; shown++ } else if (end) break
            }
        }
        val r = Random(5)
        repeat(20_000) { i ->
            if (r.nextInt(50) == 0) { q.clear(); epoch.incrementAndGet() }
            val f = Img(i, epoch.get()); all += f; q.add(f, 6)
            if (i % 20 == 0) Thread.sleep(0, 200_000)
        }
        synchronized(all) { stop = true }
        gl.join(20_000); assertFalse("fil de dessin bloqué", gl.isAlive)
        current?.releases?.incrementAndGet()
        assertTrue(shown > 100); assertEquals(0, stale)
        assertTrue("chaque image rendue une seule fois", all.all { it.releases.get() == 1 })
    }

    /** A3 — S4 : textures refusées, l'avance s'arrête sans boucler et l'image suit le chemin habituel. */
    @Test fun a3Fallback() {
        val q = AheadQueue<Img>(3) { it.releases.incrementAndGet() }
        val f = List(3) { Img(it) }; f.forEach { q.add(it, 6) }
        var tries = 0; var now = 0L
        q.waitTurn(20_000_000, true, { now }, { w, _ -> now += w * 1_000_000 }) { tries++; false }
        assertEquals(1, tries); assertEquals(20_000_000, now)
        assertEquals(f[0], q.next()); assertEquals(-1, f[0].slot); assertEquals(0, f[0].releases.get())
        // heure aberrante : pas d'attente
        q.waitTurn(now + 500_000_000, true, { now }, { _, _ -> error("attente") }) { error("préparation") }
        // sans avance : aucune préparation, trop d'images : la plus ancienne est rendue
        q.waitTurn(now, false, { now }) { error("préparation") }
        assertEquals(1, q.add(Img(3), 2)); assertEquals(1, f[1].releases.get())
    }

    /** A3 — S5 : la ligne d'à-coup dit où est passé le temps. */
    @Test fun a3StepsInLine() {
        val p = 1e9 / 60; val h = HitchLog()
        fun frame(i: Int, late: Int, s: FrameSteps?) = (1e9 + i * 3 * p).let { t ->
            h.onFrame(FrameTrace(i * 50_000L, t.toLong(), (t - 150e6).toLong(), (t - 10e6).toLong(), (t + late * p).toLong(), s), p, 1.0)
        }
        for (i in 0..9) assertNull(frame(i, 0, null))
        val t = (1e9 + 30 * p).toLong()
        val line = frame(10, 1, FrameSteps(8.0, 5.0, 61.0, 12.0, 3.0, t - 40_000_000))!!
        assertTrue(line, "attente=8 envoi=5 dessin_gl=61 cpu=12 remise_écran=3 prête=40 ms avant cause=" in line)
        assertTrue(FrameSteps(1.0, 1.0, 1.0, 1.0, 1.0, 0).text(t).endsWith("prête=non"))
    }
}
