package io.github.manadthan.lmplight.core

import java.nio.ByteBuffer
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-045 A5 — l'image d'avant n'est utilisée que si les deux images se suivent vraiment. */
class FieldHistoryTest {
    private val w = 720; private val h = 576
    /** Décor lisse et contrasté, propre à chaque [scene] ; [level] : amplitude, [noise] : grain. */
    private fun picture(scene: Int, level: Double = 80.0, noise: Double = 0.0, shift: Int = 0, seed: Long = 1): ByteBuffer {
        val r = Random(seed); val b = ByteBuffer.allocateDirect(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val v = 20 + level * (1 + Math.sin((x + shift) / (31.0 + 7 * scene) + scene * 2) * Math.cos(y / (23.0 + 5 * scene) + scene))
            b.put((v + noise * r.nextGaussian()).toInt().coerceIn(0, 255).toByte())
        }
        return b
    }
    private fun FieldHistory.show(i: Int, p: ByteBuffer, interlaced: Boolean = true) = onFrame(i * 40_000L, interlaced, w, h, p, w)

    @Test fun followingPicturesAreCompared() {
        val x = FieldHistory()
        assertFalse(x.show(0, picture(1, noise = 3.0)))
        for (i in 1..5) assertTrue(x.show(i, picture(1, noise = 3.0, seed = i.toLong())))
        assertTrue("une image perdue", x.show(7, picture(1)))
        val line = x.take(true)!!
        assertTrue(line, line.startsWith("Peigne bilan images=7 sans_précédente=1 coupes=0 ") && line.endsWith("deux_trames=oui"))
        assertNull(x.take(true))
    }

    @Test fun slowPanIsNotACut() {
        val x = FieldHistory(); x.show(0, picture(1))
        for (i in 1..20) assertTrue(x.show(i, picture(1, noise = 2.0, shift = 4 * i, seed = i.toLong())))
    }

    /** Éclair ou gros personnage devant un décor fixe : le décor garde ses deux trames. */
    @Test fun largeMotionOverAStillSceneIsNotACut() {
        val x = FieldHistory(); val still = picture(1); x.show(0, still)
        val p = ByteBuffer.allocateDirect(w * h)
        for (y in 0 until h) for (c in 0 until w) p.put(if (c < w * 55 / 100) (255 - (still.get(y * w + c).toInt() and 0xFF)).toByte() else still.get(y * w + c))
        assertTrue(x.show(1, p))
    }

    @Test fun breaksForgetThePreviousPicture() {
        val p = picture(1)
        val x = FieldHistory(); x.show(0, p)
        assertFalse("saut en avant", x.show(250, p)); assertTrue(x.show(251, p))
        assertFalse("saut en arrière", x.show(10, p)); assertTrue(x.show(11, p))
        x.reset(); assertFalse("rupture signalée", x.show(12, p))
        assertFalse("image progressive", x.show(13, p, interlaced = false)); assertFalse("après elle", x.show(14, p))
        assertFalse("autre définition", x.onFrame(15 * 40_000L, true, 704, 480, p, w))
    }

    @Test fun sceneCutsAreFound() {
        for (level in listOf(80.0, 30.0, 8.0)) {                                  // jusqu'à un plan très sombre
            val x = FieldHistory(); var i = 0
            for (scene in 1..6) {
                assertFalse("coupe vers le plan $scene, niveau $level", x.show(i++, picture(scene, level, 1.0, seed = i.toLong())))
                assertTrue("2e image du plan $scene, niveau $level", x.show(i++, picture(scene, level, 1.0, seed = i.toLong())))
            }
            assertEquals(true, x.take(false)!!.contains("coupes=5 "))
        }
    }

    /** FEAT-093 A1 — LumaGrid échantillonné une fois donne exactement les mêmes résultats et bilans que le scan direct. */
    @Test fun sharedLumaGridMatchesDirectScan() {
        val direct = FieldHistory()
        val shared = FieldHistory()
        val grid = LumaGrid()
        val seq = listOf(
            0 to picture(1, noise = 2.0, seed = 1),
            1 to picture(1, noise = 2.0, shift = 4, seed = 2),
            2 to picture(1, noise = 2.0, shift = 8, seed = 3),
            3 to picture(2, noise = 1.0, seed = 4),       // coupe
            4 to picture(2, noise = 1.0, seed = 5),
            5 to picture(3, level = 8.0, noise = 1.0, seed = 6), // coupe sombre
            6 to picture(3, level = 8.0, noise = 1.0, seed = 7),
        )
        for ((i, buf) in seq) {
            val t = i * 40_000L
            grid.sample(w, h, buf, w)
            assertEquals("image $i", direct.onFrame(t, true, w, h, buf, w), shared.onFrame(t, true, grid))
        }
        assertEquals(direct.take(true), shared.take(true))
    }
}
