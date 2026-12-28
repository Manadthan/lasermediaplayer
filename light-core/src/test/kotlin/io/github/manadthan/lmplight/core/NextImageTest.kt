package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer

/** FEAT-099 S5 / S7 — quand attendre l'image suivante, et quand s'en servir. */
class NextImageTest {
    private fun grid(w: Int = 720, h: Int = 576, level: (Int, Int) -> Int) = LumaGrid().also { g ->
        val b = ByteBuffer.allocateDirect(w * h)
        for (y in 0 until h) for (x in 0 until w) b.put(y * w + x, level(x, y).toByte())
        g.sample(w, h, b, w)
    }
    private val scene = grid { x, y -> (x / 9 + y / 7) % 200 + 20 }
    private val moved = grid { x, y -> if (x in 200..300) 230 else (x / 9 + y / 7) % 200 + 20 }
    private val other = grid { x, y -> 219 - (x / 5 * 3 + y / 11) % 200 }

    @Test fun usedOnlyWhenItReallyFollows() {
        val n = NextImage()
        assertTrue(n.follows(0, scene, 40_000, moved, true))
        assertFalse("pas arrivée", n.follows(0, scene, 0, null, false))
        assertFalse("changement de plan", n.follows(0, scene, 40_000, other, true))
        assertFalse("saut en avant", n.follows(0, scene, 500_000, moved, true))
        assertFalse("saut en arrière", n.follows(80_000, scene, 40_000, moved, true))
        assertFalse("autre balayage", n.follows(0, scene, 40_000, moved, false))
        assertFalse("autre définition", n.follows(0, scene, 40_000, grid(720, 480) { x, y -> (x / 9 + y / 7) % 200 + 20 }, true))
        n.detail(scene, null, moved)
        val line = n.take()
        assertTrue(line, Regex(" avec_suivante=14 % détail_complet=(8[0-9]) %").matches(line))
        assertEquals("", n.take())
    }

    /** Une image attend sa suivante, jamais plus tard que l'avance de rendu d'avant FEAT-099. */
    @Test fun drawnWhenTheNextArrivesOrAtTheOldHour() {
        val target = 1_000_000_000L; val limit = target - VsyncScheduler.HANDOFF_US * 1000
        assertFalse(NextImage.ready(0, true, target, limit))
        assertFalse(NextImage.ready(1, true, target, limit - 1))
        assertTrue(NextImage.ready(1, true, target, limit))
        assertTrue(NextImage.ready(2, true, target, 0))
        assertTrue("sans calage : tout de suite", NextImage.ready(1, false, 0, 0))
    }

    /** Remise assez tôt : la suivante est là avant l'heure limite, sur les cadences des DVD et à chaque vitesse. */
    @Test fun handedEarlyEnough() {
        for (speed in listOf(0.75, 1.0, 1.25, 1.5, 2.0)) for (gapUs in listOf(33_367L, 40_000L, 50_050L)) {
            val leadNs = (VsyncScheduler.renderLeadUs(speed) + VsyncScheduler.MEDIA3_WINDOW_US) * 1000 / speed
            assertTrue("vitesse $speed, image $gapUs µs", leadNs - gapUs * 1000 / speed >= VsyncScheduler.HANDOFF_US * 1000)
        }
    }

    @Test fun palHasItsOwnBudget() {
        assertEquals(40.0, RenderGovernor.budgetFor(576), 0.0)
        assertEquals(33.3, RenderGovernor.budgetFor(480), 0.0)
        val g = RenderGovernor(ImageProfile.ANIME_90S, AspectMode.SMPTE)
        repeat(100) { g.record(36.0, true) }
        g.setBudget(40.0)
        assertEquals("autre format : mesures reprises à zéro", null, g.take())
        repeat(100) { g.record(36.0, true) }
        assertEquals(null, g.take()!!.fallbackMessage)
        repeat(100) { g.record(41.0, true) }
        assertTrue(g.take()!!.fallbackMessage!!.contains("trop lent"))
    }
}
