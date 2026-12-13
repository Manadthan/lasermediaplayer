package io.github.manadthan.lmpplus.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-025b A3 (repli des filtres coûteux, S4/S5) et A4 (chemin de rendu, S1/S7). */
class FilterGovernorTest {
    private val soft = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT)
    private val slow = FrameSample(renderMs = 34.0, budgetMs = 33.3, late = 0)
    private val fast = FrameSample(renderMs = 16.0, budgetMs = 33.3, late = 0)

    /** [n] images rendues ; renvoie les filtres coupés pendant ce passage. */
    private fun FilterGovernor.feed(n: Int, sample: FrameSample, eligible: Boolean = true): List<FilterGovernor.Cut> {
        val cuts = ArrayList<FilterGovernor.Cut>()
        repeat(n) { onFrame(apply(soft), eligible, sample)?.let(cuts::add) }
        return cuts
    }

    @Test
    fun oneFilterPerWindowInCostOrderThenNothingElse() {
        val g = FilterGovernor()
        // échauffement 15 + fenêtre 30 -> CAS ; puis 15 + 30 -> gamut ; puis LUT ; puis plus rien à couper
        val cuts = g.feed(45 * 5, slow)
        assertEquals(listOf(FilterGovernor.Filter.CAS, FilterGovernor.Filter.GAMUT, FilterGovernor.Filter.LUT), cuts.map { it.filter })
        val eff = g.apply(soft)
        assertEquals(0f, eff.casStrength)
        assertEquals(GamutMode.OFF, eff.gamut)
        assertEquals(ColorLutMode.OFF, eff.colorLut)
        // jamais touchés : deblock, deband, chroma, overscan, réglages de couleur de base, mise à l'échelle
        assertEquals(soft.deblockStrength, eff.deblockStrength)
        assertEquals(soft.debandStrength, eff.debandStrength)
        assertEquals(soft.chromaSharpen, eff.chromaSharpen)
        assertEquals(soft.overscanX, eff.overscanX)
        assertEquals(soft.gamma, eff.gamma)
        assertEquals(soft.upscaleMode, eff.upscaleMode)
        assertEquals(33.3, cuts[0].budgetMs, 1e-9)
        assertEquals(34.0, cuts[0].medianRenderMs, 1e-9)
    }

    @Test
    fun fastRenderCutsNothingAndLateFramesAlsoTrigger() {
        assertTrue(FilterGovernor().feed(500, fast).isEmpty())
        // rendu rapide mais 2 images sur 30 en retard (> 5 %) -> CAS coupé
        val g = FilterGovernor()
        var i = 0
        var cut: FilterGovernor.Cut? = null
        repeat(45) { cut = cut ?: g.onFrame(g.apply(soft), true, fast.copy(late = if (i++ % 15 == 14) 1 else 0)) }
        assertNotNull(cut)
        assertEquals(FilterGovernor.Filter.CAS, cut!!.filter)
    }

    @Test
    fun waitsWhileAnime4kIsStillRunning() {
        // S4 : seulement après Anime4K à « aucune » (eligible = faux tant qu'une chaîne tourne)
        val g = FilterGovernor()
        assertTrue(g.feed(300, slow, eligible = false).isEmpty())
        assertEquals(FilterGovernor.Filter.CAS, g.feed(45, slow).single().filter)
    }

    @Test
    fun skipsFiltersInactiveInTheProfileAndIgnoresUncountedFrames() {
        val noCas = soft.copy(casStrength = 0f)
        val g = FilterGovernor()
        var cut: FilterGovernor.Cut? = null
        repeat(45) { cut = cut ?: g.onFrame(g.apply(noCas), true, slow) }
        assertEquals(FilterGovernor.Filter.GAMUT, cut!!.filter)
        val h = FilterGovernor()
        repeat(200) { assertNull(h.onFrame(soft, true, slow.copy(counted = false))) }
    }

    @Test
    fun resetRestoresProfileFiltersAndIsNotRemembered() {
        // S5 : changement de profil / d'interrupteur -> filtres rétablis ; nouvelle instance (lecture) -> rien de coupé
        val g = FilterGovernor()
        g.feed(90, slow)
        assertEquals(2, g.cut.size)
        g.reset()
        assertTrue(g.cut.isEmpty())
        assertEquals(soft, g.apply(soft))
        assertTrue(FilterGovernor().cut.isEmpty())
    }

    @Test
    fun logLineFormat() {
        assertEquals(
            "Filtres repli : CAS coupé · budget 33.3 ms, retard 36.7 % (rendu médian 34.1 ms, lecture en cours)",
            FilterGovernor.format(FilterGovernor.Cut(FilterGovernor.Filter.CAS, 34.1, 33.3, 36.7)),
        )
    }

    @Test
    fun pipelinePathAndFallback() {
        // A4 / S1 : passe source + passe écran pour Soft, Upscale (Anime4K ou « aucune »), Personnalisé
        assertEquals(PipelinePath.TWO_PASS, PipelinePlan.choose(soft, compareSplitShown = false, colorFboOk = true))
        val up = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_UPSCALE)
        assertEquals(PipelinePath.TWO_PASS, PipelinePlan.choose(up, compareSplitShown = false, colorFboOk = true))
        // FSR (TV Series) et écran partagé FEAT-022 : passe unique d'avant
        val tv = VideoFilterConfig.fromPreset(VideoFilterPreset.TV_SERIES)
        assertEquals(PipelinePath.SINGLE, PipelinePlan.choose(tv, compareSplitShown = false, colorFboOk = true))
        assertEquals(PipelinePath.SINGLE, PipelinePlan.choose(up, compareSplitShown = true, colorFboOk = true))
        // S7 : FBO de la passe source refusé -> passe unique, sans écran noir
        assertEquals(PipelinePath.SINGLE, PipelinePlan.choose(soft, compareSplitShown = false, colorFboOk = false))
    }
}
