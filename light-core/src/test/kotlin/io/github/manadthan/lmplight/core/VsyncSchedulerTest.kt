package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random

/** FEAT-045b A1-A4 — affichage calé, sur un écran simulé à 59,65 Hz (mesuré sur la Tab S3). */
class VsyncSchedulerTest {
    private val hz = 59.65
    private val period = 1e9 / hz
    private val dvd = listOf(33_366.7, 50_050.0)          // DBZ : horodatages 2:3
    private val pal = listOf(40_000.0)

    private fun ceilVsync(t: Double) = Math.ceil(t / period) * period

    /**
     * Lecteur et écran simulés : boucle du lecteur toutes les 10 ms (± 2), position du son à ± 2 ms, rendu de 5 à 15 ms
     * puis GPU de 18 ms, composition un rafraîchissement avant l'affichage. [late] : retard ajouté à une image (ms).
     */
    private fun scheduled(deltas: List<Double>, n: Int, speed: Double = 1.0, seed: Long = 1, late: (Int) -> Double = { 0.0 }): DisplayCadence {
        val r = Random(seed)
        val s = VsyncScheduler(60.0); val c = DisplayCadence(60.0)
        s.setSpeed(speed); c.setSpeed(speed)
        var pts = 0.0; var vsyncAt = -1L; var loop = 0.0
        val targets = ArrayList<Long>()
        for (i in 0 until n) {
            val due = 1e9 + pts * 1000 / speed
            val lead = (VsyncScheduler.renderLeadUs(speed) + VsyncScheduler.MEDIA3_WINDOW_US) * 1000 / speed
            while (loop < due - lead) loop += (8 + 4 * r.nextDouble()) * 1e6
            if (loop.toLong() / 1_000_000_000 != vsyncAt) {
                vsyncAt = loop.toLong() / 1_000_000_000
                val v = (Math.floor(loop / period) * period).toLong(); s.onVsync(v); c.onVsync(v)
            }
            val position = (loop - 1e9) * speed / 1000 + (r.nextDouble() - 0.5) * 4_000
            val target = s.plan(pts.toLong(), position.toLong(), loop.toLong())!!
            // FEAT-099 : dessinée quand la suivante est remise (tour de boucle suivant son avance), au plus tard à l'heure limite ;
            // au plus deux images d'avance : le dessin attend l'heure de l'avant-dernière (comme LightVideoView)
            val next = due + deltas[i % deltas.size] * 1000 / speed - lead + (8 + 4 * r.nextDouble()) * 1e6
            val start = maxOf(loop, minOf(next, NextImage.deadlineNs(target).toDouble()), targets.getOrNull(i - 2)?.toDouble() ?: 0.0); targets += target
            val done = start + (23 + 10 * r.nextDouble() + late(i)) * 1e6
            val asked = VsyncScheduler.presentationNs(target, s.period).toDouble()
            val shown = maxOf(ceilVsync(asked), ceilVsync(done) + period)
            c.onShown(shown.toLong(), pts.toLong(), target)
            pts += deltas[i % deltas.size]
        }
        return c
    }

    /** A1 — règle actuelle (affichage dès que prêt, gigue 15-20 ms) : défauts de la Tab S3 reproduits. */
    @Test fun a1CurrentRuleIsIrregular() {
        for (jitter in listOf(15.0, 20.0)) for ((deltas, range) in listOf(dvd to 12.0..21.0, pal to 3.0..9.0)) {
            val r = Random(1); val c = DisplayCadence(hz); var pts = 0.0; c.onVsync(0)
            for (i in 0 until 10_000) { c.onFrame((pts * 1000 + r.nextDouble() * jitter * 1e6).toLong(), pts.toLong()); pts += deltas[i % deltas.size] }
            val rep = c.take()!!
            assertTrue("gigue $jitter : ${rep.line}", rep.irregularPct in range)
        }
    }

    /** A2 — calé : aucune image mal placée, à toutes les vitesses ; aucune dérive. */
    @Test fun a2ScheduledIsRegular() {
        for (deltas in listOf(dvd, pal)) for (speed in listOf(0.75, 1.0, 1.5)) for (seed in 1L..3L) {
            val r = scheduled(deltas, 10_000, speed, seed).take()!!
            assertEquals(r.line, 0, r.misplaced)
            assertEquals(10_000, r.placed)
            assertTrue(r.line, "décalage=0." in r.line || "décalage=-0." in r.line)
            if (speed == 1.0) { println("FEAT-045b calé : ${r.line}"); assertEquals("rattrapage jamais visible : ${r.line}", 0, r.irregular) }
        }
    }

    /** A3 — une image en retard de 40 ms ne décale pas les suivantes. */
    @Test fun a3LateFrameRecovers() {
        for (deltas in listOf(dvd, pal)) {
            val r = scheduled(deltas, 500, late = { if (it == 250) 40.0 else 0.0 }).take()!!
            assertTrue(r.line, r.misplaced in 1..2)
        }
    }

    /** A4 — affichage immédiat sans heure d'écran ou hors plage ; après une rupture, visé recalculé dès la 1re image. */
    @Test fun a4BreaksAndFallback() {
        val s = VsyncScheduler(60.0)
        assertFalse(s.ready)
        assertNull("heure de l'écran inconnue", s.plan(0, 0, 0))
        s.onVsync(1_000_000_000)
        assertNull("position d'avant le saut", s.plan(60_000_000, 0, 1_000_000_000))
        assertNull(s.plan(0, 200_000, 1_000_000_000))
        val a = s.plan(50_000, 0, 1_000_000_000)!!
        assertEquals(1_050e6, a.toDouble(), period / 2 + 1e6)
        s.discontinuity()
        val b = s.plan(900_050_000, 900_000_000, 2_000_000_000)!!
        assertEquals(2_050e6, b.toDouble(), period / 2 + 1e6)
        s.setRefreshRate(0.0)
        assertFalse("fréquence invalide", s.ready)
    }

    /** L'horloge du son saute (nouveau départ) : suivie après quelques images, un écart isolé est ignoré. */
    @Test fun clockStepFollowed() {
        val s = VsyncScheduler(60.0); s.onVsync(0)
        fun at(i: Int, shiftUs: Long) = s.plan(i * 40_000L, i * 40_000L - 50_000 + shiftUs, i * 40_000_000L)!!.toDouble() - i * 40e6
        for (i in 0..50) at(i, 0)
        assertEquals(50e6, at(51, 60_000), 9e6)
        for (i in 52..60) at(i, 60_000)
        assertEquals(-10e6, at(61, 60_000), 9e6)
    }

    /** S5 — chaque à-coup est noté avec sa cause ; une lecture régulière n'écrit rien. */
    @Test fun hitchLines() {
        val p = 1e9 / 60; val h = HitchLog()
        fun frame(i: Int, lateShown: Int = 0, lateDraw: Double = 0.0, lateHand: Double = 0.0, shift: Int = 0): String? {
            val t = (i * 3 + shift) * p + 1e9
            return h.onFrame(FrameTrace(i * 50_000L, t.toLong(), (t - 65e6 + lateHand * 1e6).toLong(), (t - 50e6 + lateDraw * 1e6).toLong(),
                (t + lateShown * p).toLong()), p, 1.0)
        }
        for (i in 0..99) assertNull(frame(i))
        assertEquals("Affichage à-coup à 0:05.0 affiché=4 visé=3 attendu=3.0 remise=65 ms avant dessin=10 ms avant cause=dessin tardif",
            frame(100, lateShown = 1, lateDraw = 40.0))
        assertTrue(frame(101)!!.endsWith("cause=écran"))
        assertTrue(frame(102, lateShown = 1, lateHand = 30.0)!!.endsWith("cause=image remise tard par le lecteur"))
        frame(103)
        assertTrue(frame(104, shift = 3)!!.endsWith("cause=horloge du son"))
        h.reset(); assertNull("coupure", frame(200))
        assertEquals(5, h.count)
        repeat(20) { frame(201 + it, lateShown = it % 2) }
        assertNull("nombre de lignes borné", frame(300, lateShown = 5))
        h.window(); assertEquals(0, h.count)
    }

    /** S5 — décalage constant accepté, ligne du journal complète. */
    @Test fun reportLine() {
        val c = DisplayCadence(60.0); c.suffix = "mesure=écran calage=oui"
        val p = 1e9 / 60
        for (i in 0..100) c.onShown((i * 2 * p + p + (if (i == 50) p else 0.0)).toLong(), i * 33_333L, (i * 2 * p).toLong())
        val r = c.take(); assertNotNull(r)
        assertTrue(r!!.line, r.line.endsWith("irréguliers=2 (2.0 %) mal_placées=1/101 (1.0 %) décalage=1.0 mesure=écran calage=oui"))
        c.onShown(0, 0, null); c.discontinuity()
        assertNull(c.take())
    }
}
