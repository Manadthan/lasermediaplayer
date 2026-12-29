package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-045 A4 / A5 — décision de trame (les votes viennent ici de la règle ; les vraies images : `FieldChoiceTest` de light). */
class FieldChooserTest {
    private val inside = FieldVotes(900, 10, 1000)
    private val across = FieldVotes(10, 900, 1000)

    /** Décode [n] images dont les votes sont [votes] (image → votes), et rend la trame de chacune avec [ahead] images d'avance. */
    private fun run(c: FieldChooser, n: Int, ahead: Int = FieldChooser.AHEAD, votes: (Int) -> FieldVotes): List<Boolean> {
        val out = ArrayList<Boolean>()
        for (i in 0 until n) {
            c.onDecoded(i * 40_000L, if (i == 0) null else votes(i - 1))
            if (i >= ahead) out += c.keepBottom((i - ahead) * 40_000L)
        }
        return out
    }

    @Test fun switchesAheadOfTheChange() {
        val r = run(FieldChooser(), 200) { if (it / 50 % 2 == 0) inside else across }
        assertEquals("un changement par bascule du disque", 3, r.zipWithNext().count { (a, b) -> a != b })
        val first = r.indexOf(true)
        assertTrue("bascule quelques images avant le changement : $first", first in 40..50)
    }

    @Test fun keepsTheFieldWithoutEnoughMotionOrFramesAhead() {
        assertFalse("un personnage bouge sur un décor fixe", run(FieldChooser(), 300) { FieldVotes(10, 250, 1000) }.any { it })
        assertFalse("autant de votes des deux côtés", run(FieldChooser(), 300) { FieldVotes(450, 450, 1000) }.any { it })
        assertFalse("pas assez d'images d'avance", run(FieldChooser(), 300, ahead = 5) { across }.any { it })
    }

    @Test fun redrawResetAndDisable() {
        val c = FieldChooser()
        run(c, 60) { across }
        val at = 50 * 40_000L
        assertTrue(c.keepBottom(at)); repeat(5) { assertTrue("image redessinée en pause", c.keepBottom(at)) }
        c.reset()
        assertTrue("l'image à l'écran garde sa trame après un saut", c.keepBottom(at))
        c.onDecoded(10_000_000, null)
        assertFalse("1re image après le saut : trame haute", c.keepBottom(10_000_000))
        val d = FieldChooser(); run(d, 60) { across }; d.disable()
        assertFalse(d.enabled); assertFalse(d.keepBottom(at)); assertFalse(d.keepBottom(at + 40_000))
    }

    @Test fun progressiveSourceIsNeverCompared() {
        val c = FieldChooser()
        for (i in 0..50) { c.onDecoded(i * 40_000L, null); assertFalse(c.keepBottom(i * 40_000L)) }
        assertNull("pas de bilan sans comparaison", c.take())
    }

    @Test fun report() {
        val c = FieldChooser(); run(c, 100) { across }
        val line = c.take()
        assertTrue(line!!, line.startsWith("Trame bilan images=91 basse=") && "avance_médiane=9" in line && "changements=0" in line)
    }

    @Test fun bottomFieldOnlyWhenTopFieldFirst() {
        val tff = FrameFlags(false, true, false)
        assertEquals(DeinterlaceAction.BOTTOM_FIELD, DeinterlaceRule.decide(tff) { true })
        assertEquals(DeinterlaceAction.TOP_FIELD, DeinterlaceRule.decide(tff) { false })
        assertEquals(DeinterlaceAction.NONE, DeinterlaceRule.decide(FrameFlags(true, true, false)) { error("progressive : rien à demander") })
    }

    /** S6 : le choix de trame s'arrête avant le profil, un seul message par palier ; hors de cause, il reste. */
    @Test fun slowFieldChoiceStopsBeforeTheProfile() {
        fun slow(g: RenderGovernor) = repeat(300) { g.record(60.0, true) }
        val g = RenderGovernor(ImageProfile.ANIME_90S, AspectMode.SMPTE)
        slow(g)
        val a = g.take(fieldCostMs = 5.0)!!
        assertTrue(a.fieldChoiceOff); assertTrue("trame haute" in a.fallbackMessage.orEmpty())
        assertEquals(ImageProfile.ANIME_90S, g.profile)
        slow(g)
        val b = g.take()!!
        assertFalse(b.fieldChoiceOff); assertEquals(ImageProfile.LIGHT, g.profile)
        slow(g)
        assertFalse("choix rapide : pas en cause", g.take(fieldCostMs = 0.1)!!.fieldChoiceOff)
        assertEquals(ImageProfile.PURIST, g.profile)
        repeat(300) { g.record(5.0, true) }
        assertNull("rapide : aucun repli", g.take(fieldCostMs = 5.0)!!.fallbackMessage)
    }

    /** FEAT-093 A2 — symétrie BFF et modes WEAVE_TOP / WEAVE_BOTTOM dans DeinterlaceRule. */
    @Test fun bffSymmetryAndPerFrameWeave() {
        val tff = FrameFlags(progressiveFrame = false, topFieldFirst = true, repeatFirstField = false)
        val bff = FrameFlags(progressiveFrame = false, topFieldFirst = false, repeatFirstField = false)
        assertEquals(DeinterlaceAction.BOTTOM_FIELD, DeinterlaceRule.decide(bff) { false })
        assertEquals(DeinterlaceAction.TOP_FIELD, DeinterlaceRule.decide(bff) { true })
        assertEquals(DeinterlaceAction.WEAVE_TOP, DeinterlaceRule.decide(tff, weave = { true }) { false })
        assertEquals(DeinterlaceAction.WEAVE_BOTTOM, DeinterlaceRule.decide(tff, weave = { true }) { true })
        assertEquals(DeinterlaceAction.WEAVE_BOTTOM, DeinterlaceRule.decide(bff, weave = { true }) { false })
        assertEquals(DeinterlaceAction.WEAVE_TOP, DeinterlaceRule.decide(bff, weave = { true }) { true })
        assertTrue(DeinterlaceAction.NONE.isWeaveLuma)
        assertTrue(DeinterlaceAction.WEAVE_TOP.isWeaveLuma)
        assertTrue(DeinterlaceAction.WEAVE_BOTTOM.isWeaveLuma)
        assertFalse(DeinterlaceAction.TOP_FIELD.isWeaveLuma)
        assertFalse(DeinterlaceAction.BOTTOM_FIELD.isWeaveLuma)
    }

    /** FEAT-093 A2 — sameDrawing actif uniquement si 0 bloc à peigne et mouvement dans la même image. */
    @Test fun sameDrawingRequiresZeroCombAndStrongInside() {
        val c = FieldChooser()
        val same = FieldVotes(inside = 400, across = 10, detailed = 900, moving = 100, movingInside = 95, combed = 0)
        val combed = FieldVotes(inside = 400, across = 10, detailed = 900, moving = 100, movingInside = 95, combed = 1)
        val across = FieldVotes(inside = 10, across = 400, detailed = 900, moving = 100, movingInside = 5, combed = 0)
        val still = FieldVotes(inside = 400, across = 0, detailed = 900, moving = 2, movingInside = 2, combed = 0)
        val seq = listOf(same, combed, across, still, same)
        for (i in 0..seq.size) c.onDecoded(i * 40_000L, if (i == 0) null else seq[i - 1])
        assertTrue("même dessin sans peigne", c.sameDrawing(0L))
        assertTrue("stable si redessinée en pause", c.sameDrawing(0L))
        assertFalse("1 bloc à peigne suffit à refuser le weave", c.sameDrawing(40_000L))
        assertFalse("across : pas le même dessin", c.sameDrawing(80_000L))
        assertFalse("scène fixe : inutile (HISTORY gère déjà)", c.sameDrawing(120_000L))
        assertTrue("reprise sur image propre", c.sameDrawing(160_000L))
        val line = c.take()!!
        assertTrue("bilan mentionne tissées=2 : $line", "tissées=2" in line)
        c.disable()
        assertFalse("désactivé : jamais weave", c.sameDrawing(160_000L))
    }

    /** FEAT-099 A5 — image suivante connue : une image entière isolée ne l'est plus, une suite le reste. */
    @Test fun aLoneWholeImageIsNotKeptWhole() {
        val c = FieldChooser()
        val same = FieldVotes(inside = 400, across = 10, detailed = 900, moving = 300, movingInside = 290, combed = 0)
        val combed = same.copy(combed = 1)
        val seq = listOf(combed, same, combed, same, same, same, combed)
        for (i in 0..seq.size) c.onDecoded(i * 40_000L, if (i == 0) null else seq[i - 1])
        assertEquals(listOf(false, false, false, true, true, true, false), seq.indices.map { c.sameRun(it * 40_000L) })
        assertTrue("sans image suivante : inchangé", c.sameDrawing(40_000L))
    }
}
