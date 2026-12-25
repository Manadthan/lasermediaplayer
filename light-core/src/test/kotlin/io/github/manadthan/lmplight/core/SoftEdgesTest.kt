package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-065 S2 à S4, S6 — décision et force (la mesure sur de vraies images : `FieldChoiceTest` de light). */
class SoftEdgesTest {
    private fun edges(v: Int, h: Int, n: Int = 300) = IntArray(2 * SoftEdges.BUCKETS).also { it[v] = n; it[SoftEdges.BUCKETS + h] = n }
    private fun SoftEdges.play(n: Int, e: IntArray?, eligible: Boolean = true): List<Float> = (0 until n).map { onDecoded(e); onImage(eligible); strength }

    @Test fun softDiscIsSharpenedProgressively() {
        val r = SoftEdges().play(100, edges(33, 21))
        assertEquals(1f, r.last(), 1e-5f)
        assertTrue(r.zipWithNext().all { (a, b) -> b - a in 0f..0.0501f })
    }

    @Test fun sharpDiscOrBlurredSceneIsLeftAlone() {
        for (e in listOf(edges(22, 21), edges(33, 32), edges(20, 30), edges(25, 21), edges(24, 14))) assertTrue(SoftEdges().play(300, e).all { it == 0f })
    }

    @Test fun sharpTitlesOfASoftDiscAreLeftAlone() {
        val s = SoftEdges(); s.play(100, edges(33, 21))
        val r = s.play(300, edges(22, 16))
        assertTrue("3,2 s au plus", r.drop(80).all { it == 0f }); assertEquals("retour de l'épisode", 1f, s.play(120, edges(33, 21)).last(), 1e-5f)
    }

    @Test fun stateHoldsBetweenTheThresholdsAndWithoutEdges() {
        val s = SoftEdges(); s.play(100, edges(33, 21))
        assertEquals("écart de 0,6 px : gardé", 1f, s.play(200, edges(27, 21)).last(), 1e-5f)
        assertEquals("noir : gardé", 1f, s.play(200, IntArray(2 * SoftEdges.BUCKETS)).last(), 1e-5f)
        assertEquals("disque net", 0f, s.play(200, edges(22, 21)).last(), 1e-5f)
        assertTrue("jamais assez de contours", SoftEdges().play(300, edges(33, 21, n = 5)).all { it == 0f })
    }

    @Test fun deinterlacedImageIsNeverSharpened() {
        val s = SoftEdges(); s.play(100, edges(33, 21))
        s.onImage(eligible = false); assertEquals(0f, s.strength, 0f)
        s.onImage(eligible = true); assertEquals("reprise progressive", 0.05f, s.strength, 1e-5f)
    }

    @Test fun reportAndMissingMeasure() {
        val s = SoftEdges(); assertNull(s.take())
        s.play(100, null, eligible = false); assertNull("images désentrelacées : rien à dire", s.take())
        assertTrue(s.play(100, null).all { it == 0f }); assertEquals("Piqué bilan images=100 mesure=absente", s.take())
        s.play(100, edges(33, 21)); assertEquals("Piqué bilan images=100 accentuées=99 verticale=3.4 horizontale=2.2 coût=0.00 ms", s.take())
        s.forget(); assertTrue(s.play(1, null).last() < 1f)
    }
}
