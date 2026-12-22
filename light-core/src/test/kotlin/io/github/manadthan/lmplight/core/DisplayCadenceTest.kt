package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-044 S8 / A7b — régularité d'affichage sur des suites simulées à 60 Hz. */
class DisplayCadenceTest {
    private val vs = 1e9 / 60

    /** [n] images à [fps] dessinées à leur heure + 3 ms + [late] ; relevé de la grille toutes les secondes. */
    private fun run(c: DisplayCadence, n: Int, fps: Double, from: Int = 0, skip: Set<Int> = emptySet(),
                    late: (Int) -> Double = { 0.0 }) {
        for (i in from until from + n) {
            val t = i / fps * 1e9 + 3e6 + late(i) * 1e6
            if (i % fps.toInt() == 0) c.onVsync((Math.floor(t / vs) * vs).toLong())
            if (i !in skip) c.onFrame(t.toLong(), Math.round(i / fps * 1e6))
        }
    }

    @Test fun regularSequences() {
        for ((fps, lo, hi) in listOf(Triple(24000 / 1001.0, 2, 3), Triple(25.0, 2, 3), Triple(30000 / 1001.0, 2, 2))) {
            val c = DisplayCadence(60.0); run(c, 601, fps)
            val r = c.take()!!
            assertEquals(600, r.intervals)
            assertEquals(60 / fps, r.ratio, 0.01)
            // 29,97 i/s sur 60 Hz pile : un intervalle de 3 toutes les 1 000 images environ est inévitable
            assertTrue("$fps : ${r.line}", r.irregular <= if (lo == hi) 1 else 0)
            assertEquals(r.line, 600 - r.irregular, (lo..hi).sumOf { r.histogram[it - 1] })
        }
    }

    @Test fun softTelecineTimestamps() {
        // DBZ : 23,976 i/s avec des horodatages alternés 33 / 50 ms
        val c = DisplayCadence(60.0); var pts = 0.0
        c.onVsync(0)
        for (i in 0..300) { c.onFrame((pts * 1000 + 3e6).toLong(), Math.round(pts)); pts += if (i % 2 == 0) 33_366.7 else 50_050.0 }
        val r = c.take()!!
        assertEquals(2.5, r.ratio, 0.01)
        assertEquals(r.line, 0, r.irregular)
        assertEquals(150.0, r.histogram[1].toDouble(), 3.0)
    }

    @Test fun jitterAndMissingFrame() {
        // Une image sur 10 en retard de 20 ms : l'intervalle s'allonge puis se raccourcit
        val c = DisplayCadence(60.0); run(c, 601, 25.0, late = { if (it % 10 == 5) 20.0 else 0.0 })
        val j = c.take()!!
        assertTrue(j.line, j.irregularPct > 9.0)
        // Une image manquante : exactement un intervalle irrégulier, cadence vidéo inchangée
        run(c, 600, 25.0, from = 601, skip = setOf(900))
        val m = c.take()!!
        assertEquals(m.line, 1, m.irregular)
        assertEquals(1, m.histogram[3])
        assertEquals(2.4, m.ratio, 0.01)
    }

    @Test fun pauseSeekAndSpeedExcluded() {
        val c = DisplayCadence(60.0); run(c, 100, 25.0)
        // Pause de 40 images : aucune trace
        c.discontinuity(); run(c, 100, 25.0, from = 140)
        var r = c.take()!!
        assertEquals(198, r.intervals); assertEquals(r.line, 0, r.irregular)
        // Sans signal, un retour en arrière des horodatages n'est pas compté non plus
        c.onFrame((250 / 25.0 * 1e9).toLong(), 0L)
        c.discontinuity(); run(c, 50, 25.0, from = 260); r = c.take()!!
        assertEquals(0, r.irregular)
        // Changement de vitesse : fenêtre abandonnée, puis r tient compte de la vitesse
        run(c, 50, 25.0, from = 310); c.setSpeed(1.25)
        assertNull(c.take())
        for (i in 0..200) c.onFrame((20e9 + i / 31.25 * 1e9 + 3e6).toLong(), Math.round(i / 25.0 * 1e6) + 20_000_000)
        r = c.take()!!
        assertEquals(1.92, r.ratio, 0.01); assertEquals(r.line, 0, r.irregular)
    }

    @Test fun reportLineFormat() {
        val c = DisplayCadence(60.0)
        assertNull(c.take())
        run(c, 26, 25.0)
        val r = c.take(); assertNotNull(r)
        assertTrue(r!!.line, Regex("""Affichage bilan intervalles=25 écran=60\.00 Hz vidéo=25\.00 i/s r=2\.40 1:0 2:\d+ 3:\d+ 4\+:0 irréguliers=0 \(0\.0 %\)""").matches(r.line))
    }
}
