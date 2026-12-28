package io.github.manadthan.lmplight.core

import java.nio.ByteBuffer
import java.util.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** FEAT-046 A4 / A5 — l'historique se vide à chaque rupture, et une image n'est débruitée qu'une fois. */
class GrainHistoryTest {
    private val w = 720; private val h = 480
    private fun picture(scene: Int, seed: Int = 0): ByteBuffer {
        val r = Random(seed.toLong()); val b = ByteBuffer.allocateDirect(w * h)
        for (y in 0 until h) for (x in 0 until w) {
            val v = 20 + 80 * (1 + Math.sin(x / (31.0 + 7 * scene) + scene * 2) * Math.cos(y / (23.0 + 5 * scene) + scene))
            b.put((v + 2 * r.nextGaussian()).toInt().coerceIn(0, 255).toByte())
        }
        return b
    }
    private val a = List(4) { picture(1, it) }
    private val other = picture(4)

    private fun GrainHistory.show(i: Int, active: Boolean = true, p: ByteBuffer = a[i % 4], progressive: Boolean = true, width: Int = w): GrainStep {
        onFrame(i * 41_708L, progressive, width, h, p, w)
        return step(active)
    }
    private fun started(images: Int = 3) = GrainHistory().also { for (i in 0 until images) it.show(i) }

    @Test fun followingPicturesAreBlended() {
        val x = GrainHistory()
        assertEquals(GrainStep.START, x.show(0))
        for (i in 1..5) assertEquals(GrainStep.BLEND, x.show(i))
        assertEquals("Grain bilan images=6 sans_précédente=1", x.take())
        assertNull(x.take())
    }

    /** 2:3 : images de 33 et 50 ms. */
    @Test fun filmTimestampsFollow() {
        val x = GrainHistory(); var t = 0L
        for (i in 0..7) {
            x.onFrame(t, true, w, h, a[i % 4], w)
            assertEquals(if (i == 0) GrainStep.START else GrainStep.BLEND, x.step(true))
            t += if (i % 2 == 0) 33_367L else 50_050L
        }
    }

    @Test fun redrawnPictureIsNotDenoisedTwice() {
        val x = started()
        repeat(3) { assertEquals(GrainStep.REUSE, x.step(true)) }
        // « Original » maintenu en pause, puis relâché : la même image, déjà débruitée
        assertEquals(GrainStep.OFF, x.step(false)); assertEquals(GrainStep.REUSE, x.step(true))
        assertEquals(GrainStep.BLEND, x.show(3))
        assertEquals("Grain bilan images=4 sans_précédente=1", x.take())
    }

    @Test fun everyBreakStartsAgain() {
        started().let { assertEquals("saut en avant", GrainStep.START, it.show(300)); assertEquals(GrainStep.BLEND, it.show(301)) }
        started(9).let { assertEquals("saut en arrière", GrainStep.START, it.show(2)); assertEquals(GrainStep.BLEND, it.show(3)) }
        started().let { it.onSeek(); assertEquals("saut court ou autre épisode", GrainStep.START, it.show(3)); assertEquals(GrainStep.BLEND, it.show(4)) }
        started().let { assertEquals("changement de plan", GrainStep.START, it.show(3, p = other)); assertEquals(GrainStep.BLEND, it.show(4, p = other)) }
        started().let { assertEquals("autre définition", GrainStep.START, it.show(3, width = 704)) }
        started().let { it.forget(); assertEquals("textures perdues", GrainStep.START, it.show(3)) }
    }

    /** Une image montrée sans débruitage (autre profil, « Original ») coupe l'historique. */
    @Test fun otherProfilesAndOriginalStartAgain() {
        val x = started()
        assertEquals(GrainStep.OFF, x.show(3, active = false))
        assertEquals(GrainStep.START, x.show(4)); assertEquals(GrainStep.BLEND, x.show(5))
    }

    /** Profil changé en pause : l'image affichée est débruitée sans rien emprunter. */
    @Test fun profileChosenOnAStillPicture() {
        val x = GrainHistory()
        x.show(0, active = false); x.show(1, active = false)
        assertEquals(GrainStep.START, x.step(true)); assertEquals(GrainStep.REUSE, x.step(true)); assertEquals(GrainStep.BLEND, x.show(2))
    }

    /** FEAT-064 A6 — images désentrelacées débruitées elles aussi, sans rien emprunter quand la nature des images change. */
    @Test fun interlacedPicturesAreBlendedAmongThemselves() {
        val x = started()
        assertEquals("progressif → entrelacé", GrainStep.START, x.show(3, progressive = false))
        for (i in 4..6) assertEquals(GrainStep.BLEND, x.show(i, progressive = false))
        assertEquals(GrainStep.REUSE, x.step(true))
        assertEquals("entrelacé → progressif", GrainStep.START, x.show(7)); assertEquals(GrainStep.BLEND, x.show(8))
        assertEquals("Grain bilan images=9 sans_précédente=3 entrelacées=4", x.take())
        assertEquals(GrainStep.START, x.show(9, progressive = false)); x.onSeek()
        assertEquals("saut", GrainStep.START, x.show(10, progressive = false))
        assertEquals("changement de plan", GrainStep.START, x.show(11, p = other, progressive = false))
    }

    /** FEAT-093 A1 — GrainHistory avec LumaGrid partagé produit exactement les mêmes étapes que le scan direct. */
    @Test fun sharedLumaGridMatchesDirectScan() {
        val direct = GrainHistory()
        val shared = GrainHistory()
        val grid = LumaGrid()
        val frames = listOf(
            Triple(0, a[0], true),
            Triple(1, a[1], true),
            Triple(2, a[2], false),   // transition progressif -> entrelacé
            Triple(3, a[3], false),
            Triple(4, other, false),  // changement de plan
            Triple(5, other, false),
        )
        for ((i, buf, prog) in frames) {
            val t = i * 41_708L
            direct.onFrame(t, prog, w, h, buf, w)
            grid.sample(w, h, buf, w)
            shared.onFrame(t, prog, grid)
            assertEquals("image $i", direct.step(true), shared.step(true))
        }
        assertEquals(direct.take(), shared.take())
    }
}
