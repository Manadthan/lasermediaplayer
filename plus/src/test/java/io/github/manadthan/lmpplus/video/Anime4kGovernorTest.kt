package io.github.manadthan.lmpplus.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-022 A3 / FEAT-022b A2 : choix de la chaîne Anime4K par GPU et logique de repli (cadence, échec). */
class Anime4kGovernorTest {

    @Test
    fun autoChainPerGpu() {
        // Galaxy Tab S3 (Adreno 530) : Restore + CNN ×2 essayé (FEAT-022), plus le léger d'office
        assertEquals(Anime4kChain.RESTORE_CNN, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Adreno (TM) 530"))
        // RP6 (Adreno 740), Mali-G710, Adreno 650
        assertEquals(Anime4kChain.RESTORE_CNN, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Adreno (TM) 740"))
        assertEquals(Anime4kChain.RESTORE_CNN, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Mali-G710"))
        assertEquals(Anime4kChain.RESTORE_CNN, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Adreno (TM) 650"))
        // Inconnu, anciens Adreno/Mali, rendu logiciel : léger
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, null))
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Adreno (TM) 430"))
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "Mali-G57"))
        assertEquals(Anime4kChain.LIGHT, GpuTier.initialChain(UpscaleMode.ANIME4K_AUTO, "PowerVR Rogue GE8320"))
        // Modes explicites et non-Anime4K
        assertEquals(Anime4kChain.RESTORE_CNN, GpuTier.initialChain(UpscaleMode.ANIME4K_RESTORE_CNN, null))
        assertNull(GpuTier.initialChain(UpscaleMode.FSR, "Adreno (TM) 740"))
        assertNull(GpuTier.initialChain(UpscaleMode.BICUBIC_AR, "Adreno (TM) 740"))
        assertTrue(GpuTier.supportsAnime4kRestore("Adreno (TM) 530"))
        assertFalse(GpuTier.supportsAnime4kCnn("Adreno (TM) 530"))
    }

    @Test
    fun chainOrderAndCap() {
        // FEAT-022b : Restore+CNN -> Restore seul -> léger ; le CNN ×2 seul (effet faible) n'est jamais un repli
        assertEquals(Anime4kChain.RESTORE, Anime4kChain.RESTORE_CNN.lower())
        assertEquals(Anime4kChain.LIGHT, Anime4kChain.RESTORE.lower())
        assertEquals(Anime4kChain.LIGHT, Anime4kChain.CNN.lower())
        assertNull(Anime4kChain.LIGHT.lower())
        assertEquals(Anime4kChain.RESTORE, Anime4kChain.RESTORE_CNN.cappedBy(Anime4kChain.RESTORE))
        // Plafond Restore : un CNN choisi dans Personnalisé (coût comparable) reste permis
        assertEquals(Anime4kChain.CNN, Anime4kChain.CNN.cappedBy(Anime4kChain.RESTORE))
        assertEquals(Anime4kChain.LIGHT, Anime4kChain.LIGHT.cappedBy(Anime4kChain.RESTORE))
        assertEquals(Anime4kChain.LIGHT, Anime4kChain.RESTORE.cappedBy(Anime4kChain.LIGHT))
    }

    @Test
    fun fastGpuNeverDegrades() {
        val g = Anime4kGovernor()
        repeat(1000) { assertTrue(g.onFrame(Anime4kChain.RESTORE_CNN, 33.4, 18.0).none { it is Anime4kGovernor.Event.Degrade }) }
        assertEquals(Anime4kChain.RESTORE_CNN, g.effective(Anime4kChain.RESTORE_CNN))
    }

    @Test
    fun slowGpuDegradesStepByStepWithoutRetry() {
        val g = Anime4kGovernor(windowFrames = 120, thresholdMs = 30.0)
        var degrades = 0
        repeat(119) { assertTrue(g.onFrame(Anime4kChain.RESTORE_CNN, 45.0, 42.0).none { it is Anime4kGovernor.Event.Degrade }) }
        val ev = g.onFrame(Anime4kChain.RESTORE_CNN, 45.0, 42.0).filterIsInstance<Anime4kGovernor.Event.Degrade>()
        assertEquals(1, ev.size)
        assertEquals(Anime4kChain.RESTORE, ev[0].to)
        assertEquals(42.0, ev[0].medianRenderMs, 1e-9)
        assertEquals(Anime4kChain.RESTORE, g.effective(Anime4kChain.RESTORE_CNN))
        assertEquals(
            "Anime4K repli Restore+CNN x2 -> Restore : rendu médian 42.0 ms > seuil (lecture en cours)",
            Anime4kGovernor.formatDegrade(ev[0]),
        )
        // Restore seul tient la cadence : pas de nouvel essai de Restore+CNN dans la même lecture
        repeat(600) { degrades += g.onFrame(Anime4kChain.RESTORE, 33.4, 20.0).count { it is Anime4kGovernor.Event.Degrade } }
        assertEquals(0, degrades)
        assertEquals(Anime4kChain.RESTORE, g.effective(Anime4kChain.RESTORE_CNN))
        // Restore trop lent aussi : léger ; léger ne redescend jamais
        repeat(120) { degrades += g.onFrame(Anime4kChain.RESTORE, 40.0, 35.0).count { it is Anime4kGovernor.Event.Degrade } }
        assertEquals(1, degrades)
        assertEquals(Anime4kChain.LIGHT, g.effective(Anime4kChain.RESTORE_CNN))
        repeat(500) { degrades += g.onFrame(Anime4kChain.LIGHT, 40.0, 35.0).count { it is Anime4kGovernor.Event.Degrade } }
        assertEquals(1, degrades)
    }

    @Test
    fun medianNotMeanDrivesDegrade() {
        val g = Anime4kGovernor(windowFrames = 120, thresholdMs = 30.0)
        // 10 pics de 200 ms (rechargement, saut) sur 120 : médiane 20 ms -> pas de repli
        val events = (0 until 120).flatMap { i -> g.onFrame(Anime4kChain.RESTORE_CNN, 33.0, if (i % 12 == 0) 200.0 else 20.0) }
        assertTrue(events.none { it is Anime4kGovernor.Event.Degrade })
    }

    @Test
    fun failureCapsBelowFailedChain() {
        // CNN ×2 indisponible dans Restore+CNN : Restore seul ; Restore indisponible ensuite : léger
        val g = Anime4kGovernor()
        assertEquals(Anime4kChain.RESTORE, g.markFailed(Anime4kChain.RESTORE_CNN))
        assertEquals(Anime4kChain.RESTORE, g.effective(Anime4kChain.RESTORE_CNN))
        assertEquals(Anime4kChain.LIGHT, g.markFailed(Anime4kChain.RESTORE))
        assertEquals(Anime4kChain.LIGHT, g.effective(Anime4kChain.RESTORE_CNN))
        assertNull(g.markFailed(Anime4kChain.LIGHT))
        // Mode CNN de Personnalisé : repli direct vers léger
        val h = Anime4kGovernor()
        assertEquals(Anime4kChain.LIGHT, h.markFailed(Anime4kChain.CNN))
        assertEquals(Anime4kChain.LIGHT, h.effective(Anime4kChain.CNN))
    }

    @Test
    fun reportCountsLateFramesAndIgnoresPauses() {
        val g = Anime4kGovernor(reportEvery = 300, lateMs = 50.0, pauseMs = 1000.0)
        val reports = ArrayList<Anime4kGovernor.Event.Report>()
        // 1re image sans intervalle, une pause de 5 s (ignorée), 3 images en retard (60 ms), le reste à 33 ms
        reports += g.onFrame(Anime4kChain.RESTORE_CNN, null, 15.0).filterIsInstance<Anime4kGovernor.Event.Report>()
        reports += g.onFrame(Anime4kChain.RESTORE_CNN, 5000.0, 15.0).filterIsInstance<Anime4kGovernor.Event.Report>()
        repeat(3) { reports += g.onFrame(Anime4kChain.RESTORE_CNN, 60.0, 15.0).filterIsInstance<Anime4kGovernor.Event.Report>() }
        repeat(296) { reports += g.onFrame(Anime4kChain.RESTORE_CNN, 33.4, 15.0).filterIsInstance<Anime4kGovernor.Event.Report>() }
        assertEquals(1, reports.size)
        val r = reports[0]
        assertEquals(300, r.frames)
        assertEquals(3, r.lateFrames)
        assertEquals(1.0, r.latePercent, 1e-9)
        assertEquals(15.0, r.medianRenderMs, 1e-9)
        assertEquals(
            "Anime4K bilan chaîne=Restore+CNN x2 images=300 retard=3 (1.0 %) rendu_médian=15.0 ms",
            Anime4kGovernor.formatReport(r),
        )
    }

    @Test
    fun chainChangeFlushesPartialReport() {
        val g = Anime4kGovernor(reportEvery = 300)
        repeat(50) { g.onFrame(Anime4kChain.RESTORE_CNN, 33.0, 10.0) }
        val ev = g.onFrame(Anime4kChain.CNN, 33.0, 10.0).filterIsInstance<Anime4kGovernor.Event.Report>()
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
