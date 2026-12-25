package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-064 S1 / S3 / S5 — règle des images entières (les vraies images : `FieldChoiceTest` de light). */
class WholeFramesTest {
    private val clean = FieldVotes(300, 0, 900, moving = 300, movingInside = 298)
    private val still = FieldVotes(0, 0, 900)
    private val combed = FieldVotes(100, 90, 900, moving = 300, movingInside = 100, combed = 180)
    private val slow = FieldVotes(5, 5, 900, moving = 40, movingInside = 5)
    private val ahead = 9

    private var next = 0
    private fun WholeFrames.feed(n: Int, votes: (Int) -> FieldVotes): List<Boolean> = (0 until n).map {
        val i = next++
        onDecoded(i * 40_000L, if (i == 0) null else votes(it))
        i >= ahead && whole((i - ahead) * 40_000L)
    }

    @Test fun startsAfterEnoughProofAndStaysOnStillImages() {
        val w = WholeFrames(); val r = w.feed(200) { clean }
        assertEquals(WholeFrames.PROOF, r.indexOf(true)); assertTrue(r.drop(WholeFrames.PROOF).all { it })
        assertTrue("scène fixe : état gardé", w.feed(100) { still }.all { it })
        assertEquals(300 - WholeFrames.PROOF, w.take()); assertEquals(0, w.take())
    }

    @Test fun stillImagesProveNothing() = assertFalse(WholeFrames().feed(500) { still }.any { it })

    @Test fun oneDoubtStopsBeforeItIsOnScreen() {
        for (bad in listOf(combed, slow)) {
            val w = WholeFrames(); next = 0; w.feed(100) { clean }
            val r = w.feed(1 + WholeFrames.PROOF - 1) { if (it == 0) bad else clean }
            assertFalse("arrêt dès le décodage, 8 images avant l'écran", r.any { it })
            assertTrue("reprise après une nouvelle preuve", w.feed(20) { clean }.drop(1).all { it })
        }
    }

    @Test fun fineDrawingIsNotAComb() {
        val fine = FieldVotes(300, 0, 900, moving = 300, movingInside = 298, combed = 12)
        assertTrue(WholeFrames().feed(200) { fine }.drop(WholeFrames.PROOF).all { it })
    }

    @Test fun loneDoubtOnASettledDiscOnlySkipsItsImage() {
        val w = WholeFrames(); w.feed(WholeFrames.SETTLED + 10) { clean }
        val r = w.feed(60) { if (it == 0) combed else still }
        assertEquals("seule l'image douteuse", 59, r.count { it }); assertFalse(r[ahead - 1])
        val s = w.feed(60) { if (it < WholeFrames.DOUBTS) combed else still }
        assertFalse("vrai entrelacé : arrêt", s.drop(WholeFrames.DOUBTS).any { it })
    }

    @Test fun convertedFilmNeverStarts() = assertFalse(WholeFrames().feed(1000) { if (it % 25 < 13) clean else combed }.any { it })

    @Test fun seekKeepsTheNatureButNotTheImages() {
        val w = WholeFrames(); w.feed(100) { clean }
        val at = 90 * 40_000L
        assertTrue(w.whole(at)); w.reset(); assertTrue("image redessinée", w.whole(at))
        w.onDecoded(9_000_000, null); assertFalse("pas encore comparée", w.whole(9_000_000))
        w.onDecoded(9_040_000, still); w.onDecoded(9_080_000, still); assertTrue(w.whole(9_040_000))
        w.forget(); w.onDecoded(0, null); w.onDecoded(40_000, clean); assertFalse("nouveau décodeur", w.whole(0))
    }

    @Test fun wholeImageIsNotDeinterlaced() {
        val f = FrameFlags(progressiveFrame = false, topFieldFirst = true, repeatFirstField = false)
        assertEquals(DeinterlaceAction.NONE, DeinterlaceRule.decide(f, { true }) { true })
        assertEquals(DeinterlaceAction.BOTTOM_FIELD, DeinterlaceRule.decide(f, { false }) { true })
    }
}
