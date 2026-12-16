package io.github.manadthan.lmpplus.video

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-025 A1/A3/A10, FEAT-025b A2, FEAT-028 A2 : cadence de la source (télécinéma logiciel), retard, images sautées, bilan de rendu S7. */
class RenderCadenceTest {

    /** Intervalles d'un DVD DBZ en télécinéma logiciel affiché à 60 Hz : images de 2 puis 3 trames. */
    private val softTelecine = listOf(1000.0 * 2 / 59.94, 1000.0 * 3 / 59.94)

    /** Rend chaque image [renderMs] après son arrivée ; renvoie les mesures. */
    private fun play(c: SourceCadence, n: Int, renderMs: Double, start: Double = 0.0): List<FrameSample> {
        var t = start
        return (0 until n).map { i ->
            t += softTelecine[i % 2]
            c.onArrival(t)
            c.onRendered(t, t + renderMs)
        }
    }

    @Test
    fun budgetIsTheShortFrameOfSoftTelecine() {
        val c = SourceCadence(refreshMs = 1000.0 / 59.94)
        assertEquals(1000.0 * 1001 / 30000, c.budgetMs(), 1e-9)   // défaut avant 8 intervalles
        val s = play(c, 200, renderMs = 12.0)
        assertEquals(33.4, c.budgetMs(), 0.05)
        // Les images de 3 trames (50,05 ms) ne sont pas des retards (≠ seuil fixe de 50 ms de FEAT-022)
        assertTrue(s.drop(1).all { it.counted && it.late == 0 })
        assertFalse(s.first().counted)
        assertEquals(12.0, s.last().renderMs, 1e-9)
    }

    @Test
    fun budgetFollowsYadif2xCadence() {
        val c = SourceCadence()
        var t = 0.0
        repeat(100) { t += 1000.0 / 59.94; c.onArrival(t); c.onRendered(t, t + 5.0) }
        assertEquals(16.7, c.budgetMs(), 0.05)
    }

    @Test
    fun skippedFramesCountAsLate() {
        // Le GPU ne suit pas : 2 images arrivent avant le rendu suivant -> 1 image sautée
        val c = SourceCadence()
        play(c, 20, renderMs = 10.0)
        var t = (0 until 20).sumOf { softTelecine[it % 2] }
        t += 33.4; c.onArrival(t)
        t += 50.0; c.onArrival(t)
        val s = c.onRendered(t, t + 10.0)
        assertTrue(s.counted)
        assertEquals(1, s.late)
    }

    @Test
    fun frameShownMoreThanOneRefreshLateIsLate() {
        val c = SourceCadence()
        val s = play(c, 20, renderMs = 10.0)
        assertTrue(s.last().late == 0)
        // Image suivante arrivée 33,4 ms après, rendue 60 ms plus tard que prévu (> 1 trame)
        val lastArrival = (0 until 20).sumOf { softTelecine[it % 2] }
        val a = lastArrival + 33.4
        c.onArrival(a)
        val late = c.onRendered(a + 50.0, a + 70.0)   // fin 60 ms après la fin précédente + 33,4
        assertEquals(1, late.late)
    }

    @Test
    fun pauseIsNotCounted() {
        // A3 : 5 s sans image (pause, menu, saut) -> image suivante non comptée, budget inchangé
        val c = SourceCadence()
        play(c, 50, renderMs = 10.0)
        val before = c.budgetMs()
        c.onArrival(100_000.0)
        val s = c.onRendered(100_000.0, 100_010.0)
        assertFalse(s.counted)
        assertEquals(before, c.budgetMs(), 1e-9)
        c.reset()
        c.onArrival(200_000.0)
        assertFalse(c.onRendered(200_000.0, 200_010.0).counted)
    }

    @Test
    fun renderReportEvery300FramesAndOnLabelChange() {
        // A10 : bilan toutes les 300 images comptées, clos au changement de profil
        val r = RenderReport(every = 300)
        val soft = "profil=ANIME_90S_SOFT upscale=BICUBIC_AR filtres=cas,deband"
        assertTrue(r.onFrame(soft, FrameSample(5.0, 33.4, 0, counted = false)).isEmpty())
        val out = ArrayList<RenderReport.Summary>()
        repeat(299) { i -> out += r.onFrame(soft, FrameSample(if (i % 10 == 0) 30.0 else 20.0, 33.4, if (i < 6) 1 else 0)) }
        assertTrue(out.isEmpty())
        out += r.onFrame(soft, FrameSample(20.0, 33.4, 0))
        assertEquals(1, out.size)
        val s = out[0]
        assertEquals(300, s.frames)
        assertEquals(6, s.late)
        assertEquals(2.0, s.latePercent, 1e-9)
        assertEquals(20.0, s.medianRenderMs, 1e-9)
        assertEquals(30.0, s.p95RenderMs, 1e-9)
        assertEquals(
            "Rendu bilan profil=ANIME_90S_SOFT upscale=BICUBIC_AR filtres=cas,deband images=300 retard=6 (2.0 %) " +
                "rendu_médian=20.0 ms rendu_p95=30.0 ms budget=33.4 ms gpu=indisponible cpu_gl=? source=?",
            RenderReport.format(s),
        )
        // Changement de profil à chaud : le bilan partiel est clos, un nouveau commence
        repeat(40) { r.onFrame(soft, FrameSample(21.0, 33.4, 0)) }
        val closed = r.onFrame("profil=PURIST upscale=BILINEAR filtres=aucun", FrameSample(3.0, 33.4, 0))
        assertEquals(1, closed.size)
        assertEquals(40, closed[0].frames)
        assertEquals(soft, closed[0].label)
        val tail = r.flush()
        assertEquals(1, tail?.frames)
        assertNull(r.flush())
    }

    @Test
    fun reportLabelListsActiveFiltersAndChain() {
        val soft = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT)
        val l = RenderReport.label(soft, null)
        assertTrue(l, l.startsWith("profil=ANIME_90S_SOFT upscale=BICUBIC_AR filtres="))
        assertTrue(l, l.contains("deband") && l.contains("lut") && !l.contains("crt"))
        val up = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_UPSCALE)
        assertTrue(RenderReport.label(up, Anime4kChain.LIGHT).contains("upscale=ANIME4K_AUTO[léger x2]"))
        assertTrue(RenderReport.label(up, Anime4kChain.NONE).contains("upscale=ANIME4K_AUTO[aucune (Bicubic AR)]"))
        assertEquals("profil=PURIST upscale=BILINEAR filtres=aucun",
            RenderReport.label(VideoFilterConfig.fromPreset(VideoFilterPreset.PURIST), null))
    }

    @Test
    fun reportLabelOfTheLightProfileFeat029() {
        val light = VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_LIGHT)
        assertEquals("profil=ANIME_90S_LIGHT upscale=BILINEAR filtres=cas,couleur,gamut,overscan",
            RenderReport.label(light, null))
        assertEquals("profil=ANIME_90S_LIGHT upscale=BILINEAR filtres=cas,gamut",
            RenderReport.label(light.applyToggles(VideoFilterToggles.ALL_ON.copy(colorLut = false, overscan = false)), null))
        // Les autres profils gardent « lut » (format lu par rp6-report)
        assertTrue(RenderReport.label(VideoFilterConfig.fromPreset(VideoFilterPreset.ANIME_90S_SOFT), null).contains(",lut,"))
    }

    @Test
    fun percentileHelper() {
        assertEquals(0.0, RenderReport.percentile(emptyList(), 0.95), 1e-9)
        assertEquals(95.0, RenderReport.percentile((1..100).map { it.toDouble() }, 0.95), 1e-9)
    }

    /** FEAT-025b A2 : arrivées irrégulières (décodage logiciel de la Tab S3) autour d'une moyenne de [meanMs]. */
    private fun jitteryBudget(meanMs: Double, refreshMs: Double, jitterMs: Double): Pair<Double, Double> {
        val c = SourceCadence(refreshMs = refreshMs)
        val rnd = java.util.Random(25)
        var t = 0.0
        val deltas = ArrayList<Double>()
        repeat(240) { i ->
            // alternance rapide / lente (rafales) + bruit : moyenne conservée
            val d = meanMs + (if (i % 2 == 0) -jitterMs else jitterMs) + (rnd.nextDouble() - 0.5) * 4.0
            deltas += d
            t += d; c.onArrival(t); c.onRendered(t, t + 5.0)
        }
        val p10 = deltas.takeLast(120).sorted()[11]
        return c.budgetMs() to p10
    }

    @Test
    fun budgetIsRoundedToTheScreenFrameDespiteJitter() {
        // 24 i/s sur 60 Hz, gigue : 10e centile 20-29 ms (mesure Tab S3, APK 238) -> budget 2 trames = 33,3 ms
        val (b24, p10) = jitteryBudget(1000.0 * 1001 / 24000, 1000.0 / 60, jitterMs = 15.0)
        assertTrue("p10 simulé $p10", p10 in 20.0..29.0)
        assertEquals(33.33, b24, 0.05)
        // 60 i/s (Yadif 2×) -> 1 trame ; 30 i/s -> 2 trames ; 24 i/s sur 120 Hz (RP6 sur secteur) -> 5 trames
        assertEquals(16.67, jitteryBudget(1000.0 * 1001 / 60000, 1000.0 / 60, 3.0).first, 0.05)
        assertEquals(33.33, jitteryBudget(1000.0 * 1001 / 30000, 1000.0 / 60, 6.0).first, 0.05)
        assertEquals(41.67, jitteryBudget(1000.0 * 1001 / 24000, 1000.0 / 120, 15.0).first, 0.05)
    }

    @Test
    fun budgetRoundingRule() {
        assertEquals(33.33, SourceCadence.budgetFor(41.7, 1000.0 / 60), 0.01)
        assertEquals(16.67, SourceCadence.budgetFor(16.68, 1000.0 / 60), 0.01)   // à peine plus d'une trame
        assertEquals(16.67, SourceCadence.budgetFor(16.2, 1000.0 / 60), 0.01)    // tolérance 5 %
        assertEquals(16.67, SourceCadence.budgetFor(5.0, 1000.0 / 60), 0.01)     // au moins une trame
        assertEquals(33.33, SourceCadence.budgetFor(40.0, 1000.0 / 60), 0.01)    // PAL 25 i/s
        // la période d'écran suit l'écran (RP6 : 60 -> 120 Hz)
        val c = SourceCadence()
        var t = 0.0
        repeat(50) { t += 1000.0 * 1001 / 24000; c.onArrival(t) }
        assertEquals(33.33, c.budgetMs(), 0.05)
        c.setRefreshMs(1000.0 / 120)
        assertEquals(41.67, c.budgetMs(), 0.05)
    }

    @Test
    fun diagnosticsCpuAndSourceRateFeat028() {
        // FEAT-028 A2 : source à 23,976 i/s avec une pause de 5 s (exclue), temps processeur du thread GL
        val c = SourceCadence()
        val r = RenderReport(every = 300)
        r.gpuSupported = true
        val label = "profil=PURIST upscale=BILINEAR filtres=aucun"
        val period = 1000.0 * 1001.0 / 24000.0
        var t = 0.0
        val out = ArrayList<RenderReport.Summary>()
        repeat(302) { i ->
            t += if (i == 150) 5000.0 else period
            c.onArrival(t)
            out += r.onFrame(label, c.onRendered(t, t + 6.0, cpuMs = 4.0 + (i % 3), cpuSubmitMs = 1.5))
        }
        assertEquals(1, out.size)
        val s = out[0]
        assertEquals(23.976, s.sourceFps, 0.01)
        assertEquals(5.0, s.medianCpuMs, 1e-9)
        assertEquals(1.5, s.medianCpuSubmitMs, 1e-9)
        assertTrue(RenderReport.format(s), RenderReport.format(s).endsWith(
            "budget=33.3 ms gpu=aucune mesure cpu_gl=5.0 ms (soumission 1.5) source=24.0 i/s"))
        // Le début de la ligne est inchangé (lu par les rp6-report de FEAT-025)
        assertTrue(RenderReport.format(s).startsWith("Rendu bilan $label images=300 retard=0 (0.0 %) rendu_médian=6.0 ms"))
    }

    @Test
    fun gpuMediansPerPassAndOtherLabelIgnoredFeat028() {
        val r = RenderReport(every = 4)
        r.gpuSupported = true
        val soft = "profil=ANIME_90S_SOFT upscale=BICUBIC_AR filtres=cas"
        r.onFrame(soft, FrameSample(30.0, 33.4, 0))
        r.onGpu(GpuFrame(soft, mapOf(GpuPass.PRE to 2.0, GpuPass.SOURCE to 3.0, GpuPass.SCREEN to 20.0)))
        r.onGpu(GpuFrame(soft, mapOf(GpuPass.PRE to 2.4, GpuPass.SOURCE to 3.2, GpuPass.SCREEN to 22.0)))
        r.onGpu(GpuFrame(soft, mapOf(GpuPass.PRE to 2.2, GpuPass.SOURCE to 3.4, GpuPass.SCREEN to 21.0)))
        r.onGpu(GpuFrame("profil=PURIST upscale=BILINEAR filtres=aucun", mapOf(GpuPass.DIRECT to 1.0)))
        repeat(2) { r.onFrame(soft, FrameSample(30.0, 33.4, 0)) }
        val s = r.onFrame(soft, FrameSample(30.0, 33.4, 0)).single()
        assertEquals(26.6, s.gpu!!.totalMs, 1e-9)
        assertTrue(RenderReport.format(s), RenderReport.format(s).contains(
            "budget=33.4 ms gpu=26.6 ms (pré 2.2 · source 3.2 · écran 21.0) cpu_gl=? source=?"))
    }
}
