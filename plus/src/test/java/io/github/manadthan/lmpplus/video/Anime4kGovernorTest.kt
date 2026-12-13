package io.github.manadthan.lmpplus.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FEAT-022 A3 / FEAT-022b A2 / FEAT-025 A1-A5 : chaîne Anime4K par GPU, repli selon le budget d'image de la source,
 * échec de compilation, plafond de départ mémorisé.
 */
class Anime4kGovernorTest {

    private fun ok(budget: Double = 33.4, render: Double = 15.0, late: Int = 0, counted: Boolean = true) =
        FrameSample(render, budget, late, counted)

    /** [n] images de [chain] ; renvoie les replis. */
    private fun feed(g: Anime4kGovernor, chain: Anime4kChain, n: Int, s: (Int) -> FrameSample): List<Anime4kGovernor.Event.Degrade> =
        (0 until n).flatMap { g.onFrame(chain, s(it)) }.filterIsInstance<Anime4kGovernor.Event.Degrade>()

    @Test
    fun autoChainPerGpu() {
        // FEAT-025 A4 : Adreno 5xx/6xx (Galaxy Tab S3 : Restore seul mesuré à 36-45 ms) -> léger d'emblée
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Adreno (TM) 530"))
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Adreno (TM) 650"))
        // RP6 (Adreno 740), Mali-G710 : Restore + CNN ×2
        assertEquals(Anime4kChain.RESTORE_CNN, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Adreno (TM) 740"))
        assertEquals(Anime4kChain.RESTORE_CNN, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Mali-G710"))
        // Inconnu, anciens Adreno/Mali, rendu logiciel : léger (inchangé)
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, null))
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Adreno (TM) 430"))
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Mali-G57"))
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "PowerVR Rogue GE8320"))
        // Modes explicites et non-Anime4K
        assertEquals(Anime4kChain.RESTORE_CNN, GpuTier.initialChain(UpscaleMode.ANIME4K_RESTORE_CNN, "Adreno (TM) 530"))
        assertNull(GpuTier.initialChain(UpscaleMode.FSR, "Adreno (TM) 740"))
        assertNull(GpuTier.initialChain(UpscaleMode.BICUBIC_AR, "Adreno (TM) 740"))
        assertTrue(GpuTier.supportsAnime4kRestore("Adreno (TM) 530"))
        assertFalse(GpuTier.supportsAnime4kCnn("Adreno (TM) 530"))
    }

    @Test
    fun chainOrderAndCap() {
        // FEAT-022b / FEAT-025 : Restore+CNN -> Restore -> léger -> aucune ; le CNN ×2 seul n'est jamais un repli
        assertEquals(Anime4kChain.RESTORE, Anime4kChain.RESTORE_CNN.lower())
        assertEquals(Anime4kChain.LIGHT, Anime4kChain.RESTORE.lower())
        assertEquals(Anime4kChain.LIGHT, Anime4kChain.CNN.lower())
        assertEquals(Anime4kChain.NONE, Anime4kChain.LIGHT.lower())
        assertNull(Anime4kChain.NONE.lower())
        assertEquals(Anime4kChain.RESTORE, Anime4kChain.RESTORE_CNN.cappedBy(Anime4kChain.RESTORE))
        assertEquals(Anime4kChain.CNN, Anime4kChain.CNN.cappedBy(Anime4kChain.RESTORE))
        assertEquals(Anime4kChain.LIGHT, Anime4kChain.LIGHT.cappedBy(Anime4kChain.RESTORE))
        assertEquals(Anime4kChain.NONE, Anime4kChain.RESTORE_CNN.cappedBy(Anime4kChain.NONE))
        assertEquals(Anime4kChain.LIGHT, Anime4kChain.fromStorageName("LIGHT"))
        assertNull(Anime4kChain.fromStorageName("inconnue"))
    }

    @Test
    fun thresholdIsRelativeToSourceBudget() {
        // A1 : pour 33,4 / 41,7 / 16,7 ms, rendu médian 0,75 × budget -> repli ; 0,65 × budget -> non
        for (budget in listOf(33.4, 41.7, 16.7)) {
            val slow = Anime4kGovernor(warmupFrames = 0)
            val d = feed(slow, Anime4kChain.RESTORE_CNN, 30) { ok(budget, 0.75 * budget) }
            assertEquals("budget $budget", 1, d.size)
            assertEquals(budget, d[0].budgetMs, 1e-9)
            val fine = Anime4kGovernor(warmupFrames = 0)
            assertTrue("budget $budget", feed(fine, Anime4kChain.RESTORE_CNN, 300) { ok(budget, 0.65 * budget) }.isEmpty())
        }
    }

    @Test
    fun lateFramesAlsoTriggerDegrade() {
        // A1 : 2 images en retard sur 30 (6,7 %) -> repli ; 1 sur 30 (3,3 %) -> non (rendu rapide dans les deux cas)
        val g = Anime4kGovernor(warmupFrames = 0)
        val d = feed(g, Anime4kChain.RESTORE_CNN, 30) { i -> ok(late = if (i == 3 || i == 17) 1 else 0) }
        assertEquals(1, d.size)
        assertEquals(6.7, d[0].latePercent, 0.05)
        val h = Anime4kGovernor(warmupFrames = 0)
        assertTrue(feed(h, Anime4kChain.RESTORE_CNN, 30) { i -> ok(late = if (i == 3) 1 else 0) }.isEmpty())
        // Une image sautée compte autant de retards que d'images perdues
        val k = Anime4kGovernor(warmupFrames = 0)
        assertEquals(1, feed(k, Anime4kChain.RESTORE_CNN, 30) { i -> ok(late = if (i == 5) 2 else 0) }.size)
    }

    @Test
    fun degradesOneStepPerWindowDownToNone() {
        // A2 : décision en 30 images (+ échauffement), un cran par fenêtre, Restore -> léger -> aucune
        val g = Anime4kGovernor(windowFrames = 30, warmupFrames = 15)
        g.start(Anime4kChain.RESTORE)
        assertTrue(feed(g, Anime4kChain.RESTORE, 44) { ok(render = 40.0) }.isEmpty())   // 15 d'échauffement + 29
        val d1 = feed(g, Anime4kChain.RESTORE, 1) { ok(render = 40.0) }
        assertEquals(listOf(Anime4kChain.LIGHT), d1.map { it.to })
        assertEquals(Anime4kChain.LIGHT, g.effective(Anime4kChain.RESTORE_CNN))
        // Une fenêtre ne compte que la chaîne courante : le léger repart de l'échauffement
        val d2 = feed(g, Anime4kChain.LIGHT, 45) { ok(render = 32.0) }
        assertEquals(listOf(Anime4kChain.NONE), d2.map { it.to })
        assertEquals(Anime4kChain.NONE, g.effective(Anime4kChain.RESTORE_CNN))
        assertEquals(Anime4kChain.NONE, g.cadenceCap)
        assertEquals(
            "Anime4K repli léger x2 -> aucune (Bicubic AR) : rendu médian 32.0 ms > seuil (lecture en cours) · budget 33.4 ms, retard 0.0 %",
            Anime4kGovernor.formatDegrade(d2[0]),
        )
    }

    @Test
    fun fastGpuNeverDegrades() {
        // S5 : RP6, cadence tenue
        val g = Anime4kGovernor()
        assertTrue(feed(g, Anime4kChain.RESTORE_CNN, 3000) { ok(render = 18.0) }.isEmpty())
        assertEquals(Anime4kChain.RESTORE_CNN, g.effective(Anime4kChain.RESTORE_CNN))
        assertNull(g.cadenceCap)
    }

    @Test
    fun warmupIgnoresStartupSpikes() {
        // Compilation des shaders, premiers FBO : 15 images lentes au début ne déclenchent rien
        val g = Anime4kGovernor()
        assertTrue(feed(g, Anime4kChain.RESTORE_CNN, 300) { i -> if (i < 15) ok(render = 200.0, late = 3) else ok(render = 18.0) }.isEmpty())
    }

    @Test
    fun pausesAreNotCounted() {
        // A3 : images non comptées (pause, menu, saut) : ni dans la fenêtre, ni dans le retard
        val g = Anime4kGovernor(warmupFrames = 0)
        assertTrue(feed(g, Anime4kChain.RESTORE_CNN, 100) { ok(render = 90.0, late = 5, counted = false) }.isEmpty())
        val r = g.flushReport()
        assertNull(r)
    }

    @Test
    fun failureCapsBelowFailedChainButIsNotRemembered() {
        // S6 : CNN ×2 indisponible dans Restore+CNN : Restore seul ; puis léger ; puis aucune ; jamais mémorisé
        val g = Anime4kGovernor()
        assertEquals(Anime4kChain.RESTORE, g.markFailed(Anime4kChain.RESTORE_CNN))
        assertEquals(Anime4kChain.RESTORE, g.effective(Anime4kChain.RESTORE_CNN))
        assertEquals(Anime4kChain.LIGHT, g.markFailed(Anime4kChain.RESTORE))
        assertEquals(Anime4kChain.NONE, g.markFailed(Anime4kChain.LIGHT))
        assertNull(g.markFailed(Anime4kChain.NONE))
        assertNull(g.cadenceCap)
        val h = Anime4kGovernor()
        assertEquals(Anime4kChain.LIGHT, h.markFailed(Anime4kChain.CNN))
        assertEquals(Anime4kChain.LIGHT, h.effective(Anime4kChain.CNN))
    }

    @Test
    fun startCapFromMemory() {
        // A5 / S2 : Auto démarre sur la chaîne mémorisée ; S3 : un mode explicite repart de sa chaîne
        assertEquals(Anime4kChain.LIGHT, Anime4kStartPolicy.startCap(UpscaleMode.ANIME4K_AUTO, Anime4kChain.RESTORE_CNN, Anime4kChain.LIGHT))
        assertEquals(Anime4kChain.RESTORE_CNN, Anime4kStartPolicy.startCap(UpscaleMode.ANIME4K_AUTO, Anime4kChain.RESTORE_CNN, null))
        // La mémoire ne relève jamais la chaîne du GPU
        assertEquals(Anime4kChain.LIGHT, Anime4kStartPolicy.startCap(UpscaleMode.ANIME4K_AUTO, Anime4kChain.LIGHT, Anime4kChain.RESTORE_CNN))
        assertEquals(Anime4kChain.RESTORE_CNN,
            Anime4kStartPolicy.startCap(UpscaleMode.ANIME4K_RESTORE_CNN, Anime4kChain.RESTORE_CNN, Anime4kChain.NONE))
        // Clé : GPU + mode, sans caractères spéciaux
        assertEquals("a4k_cap_Adreno_TM_530_ANIME4K_AUTO", Anime4kStartPolicy.key("Adreno (TM) 530", UpscaleMode.ANIME4K_AUTO))
        assertTrue(Anime4kStartPolicy.key(null, UpscaleMode.ANIME4K_CNN).startsWith(Anime4kMemory.PREFIX))
        // Lecture suivante : le gouverneur part du plafond mémorisé
        val g = Anime4kGovernor()
        g.start(Anime4kChain.NONE)
        assertEquals(Anime4kChain.NONE, g.effective(Anime4kChain.LIGHT))
        assertNull(g.cadenceCap)
    }

    @Test
    fun reportCountsLateFramesAndIgnoresPauses() {
        val g = Anime4kGovernor(reportEvery = 300)
        val reports = ArrayList<Anime4kGovernor.Event.Report>()
        reports += g.onFrame(Anime4kChain.RESTORE_CNN, ok(counted = false)).filterIsInstance<Anime4kGovernor.Event.Report>()
        repeat(3) { reports += g.onFrame(Anime4kChain.RESTORE_CNN, ok(late = 1)).filterIsInstance<Anime4kGovernor.Event.Report>() }
        repeat(297) { reports += g.onFrame(Anime4kChain.RESTORE_CNN, ok()).filterIsInstance<Anime4kGovernor.Event.Report>() }
        assertEquals(1, reports.size)
        val r = reports[0]
        assertEquals(300, r.frames)
        assertEquals(3, r.lateFrames)
        assertEquals(
            "Anime4K bilan chaîne=Restore+CNN x2 images=300 retard=3 (1.0 %) rendu_médian=15.0 ms",
            Anime4kGovernor.formatReport(r),
        )
    }

    @Test
    fun chainChangeFlushesPartialReport() {
        val g = Anime4kGovernor(reportEvery = 300)
        repeat(50) { g.onFrame(Anime4kChain.RESTORE_CNN, ok(render = 10.0)) }
        val ev = g.onFrame(Anime4kChain.CNN, ok(render = 10.0)).filterIsInstance<Anime4kGovernor.Event.Report>()
        assertEquals(1, ev.size)
        assertEquals(Anime4kChain.RESTORE_CNN, ev[0].chain)
        assertEquals(50, ev[0].frames)
    }

    @Test
    fun medianHelper() {
        assertEquals(2.0, Anime4kGovernor.median(listOf(3.0, 1.0, 2.0)), 1e-9)
        assertEquals(2.5, Anime4kGovernor.median(listOf(4.0, 1.0, 2.0, 3.0)), 1e-9)
        assertEquals(0.0, Anime4kGovernor.median(emptyList()), 1e-9)
    }
}
