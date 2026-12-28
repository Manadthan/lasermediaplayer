package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** FEAT-030e — A1 (proportions SMPTE = SmpteCrop de Plus), A2 (désentrelacement auto), S4/Q4/S6 (RenderGovernor), réglages. */
class LightImageTest {
    /** Une image avec son temps de rendu et, si connu, son temps GPU (même période). */
    private fun RenderGovernor.record(renderMs: Double, gpuMs: Double?, deinterlaced: Boolean) {
        record(renderMs, deinterlaced)
        if (gpuMs != null) recordGpu(epoch, mapOf(GpuPass.SCREEN to gpuMs))
    }

    @Test fun a1SmpteProportions() {
        val f = LightSmpteCrop.sideFraction(enabled = true, width = 720, height = 480, aspect = 4f / 3f)
        assertEquals(6f / 720f, f, 1e-7f)
        assertEquals(708, Math.round(720 * (1f - 2f * f)))
        assertEquals(0f, LightSmpteCrop.sideFraction(false, 720, 480, 4f / 3f), 0f)
        assertEquals(0f, LightSmpteCrop.sideFraction(true, 704, 480, 4f / 3f), 0f)
        assertEquals(0f, LightSmpteCrop.sideFraction(true, 1920, 1080, 16f / 9f), 0f)
        assertEquals(0f, LightSmpteCrop.sideFraction(true, 720, 540, 720f / 540f), 0f)

        // Écrans 2048×1536 (Tab S3 paysage), 1536×2048 (portrait), 1920×1080 (16:9)
        for ((vw, vh, expRect) in listOf(
            Triple(2048, 1536, LightSmpteCrop.Rect(0, 0, 2048, 1536)),
            Triple(1536, 2048, LightSmpteCrop.Rect(0, 448, 1536, 1152)),
            Triple(1920, 1080, LightSmpteCrop.Rect(240, 0, 1440, 1080)),
        )) {
            val rect = LightSmpteCrop.viewportRect(vw, vh, 4f / 3f)
            assertEquals("${vw}x$vh", expRect, rect)
            val smpteRatio = LightSmpteCrop.smpteCircleRatio(720, 480, rect, f)
            assertEquals("SMPTE rond ${vw}x$vh", 1.0f, smpteRatio, 0.01f)
            val rawRatio = LightSmpteCrop.smpteCircleRatio(720, 480, rect, 0f)
            assertTrue("brutes plus étroit que SMPTE ($rawRatio)", rawRatio < smpteRatio)
        }

        val m = LightSmpteCrop.cropMatrix(f)
        fun apply(u: Float, v: Float) = floatArrayOf(m[0] * u + m[4] * v + m[12], m[1] * u + m[5] * v + m[13])
        assertArrayEquals(floatArrayOf(f, 0f), apply(0f, 0f), 1e-6f)
        assertArrayEquals(floatArrayOf(1f - f, 1f), apply(1f, 1f), 1e-6f)
        assertArrayEquals(floatArrayOf(0.5f, 0.5f), apply(0.5f, 0.5f), 1e-6f)
    }

    @Test fun a2DeinterlaceRuleMixedSynthetic() {
        val stream = listOf(
            FrameFlags(progressiveFrame = true, topFieldFirst = true, repeatFirstField = false) to DeinterlaceAction.NONE,
            FrameFlags(progressiveFrame = true, topFieldFirst = false, repeatFirstField = true) to DeinterlaceAction.NONE,
            FrameFlags(progressiveFrame = false, topFieldFirst = true, repeatFirstField = false) to DeinterlaceAction.TOP_FIELD,
            FrameFlags(progressiveFrame = false, topFieldFirst = false, repeatFirstField = false) to DeinterlaceAction.BOTTOM_FIELD,
            FrameFlags(progressiveFrame = true, topFieldFirst = true, repeatFirstField = false) to DeinterlaceAction.NONE,
            FrameFlags(progressiveFrame = false, topFieldFirst = true, repeatFirstField = false) to DeinterlaceAction.TOP_FIELD,
        )
        for ((flags, expected) in stream) {
            assertEquals(expected, DeinterlaceRule.decide(flags))
        }
        assertEquals(DeinterlaceAction.NONE, DeinterlaceRule.decide(null))

        val map = FrameFlagMap(maxEntries = 3)
        map.put(100, stream[0].first); map.put(200, stream[2].first); map.put(300, stream[3].first); map.put(400, stream[5].first)
        assertNull(map.get(100))
        assertEquals(DeinterlaceAction.TOP_FIELD, DeinterlaceRule.decide(map.get(200)))
        assertEquals(DeinterlaceAction.BOTTOM_FIELD, DeinterlaceRule.decide(map.get(300)))
        assertEquals(3, map.size())
    }

    /** A2 avec médias — Vol. 18 ép. 103 : 0 image désentrelacée sur 35 473 images progressives. */
    @Test fun a2Vol18Ep103ZeroDeinterlaced() {
        val iso = System.getProperty("light.iso")?.let(::File)?.takeIf { it.isFile }
        assumeTrue("ISO de référence absent (-Plight.iso)", iso != null)
        FileByteSource(iso!!).use { file ->
            val disc = LightDisc.open(file)
            val tl = EpisodeTimeline.build(disc.cells(disc.episodes.first())) { s -> file.read(s * SECTOR, SECTOR) }
            var total = 0
            var deinterlaced = 0
            demuxEpisode(file, tl, object : VideoSink {
                override fun onFrame(frame: VideoFrame) {
                    total++
                    val action = DeinterlaceRule.decide(FrameFlags(frame.progressiveFrame, frame.topFieldFirst, frame.repeatFirstField))
                    if (action != DeinterlaceAction.NONE) deinterlaced++
                }
            })
            assertEquals(35_473, total)
            assertEquals("0 image désentrelacée sur Vol. 18 ép. 103", 0, deinterlaced)
        }
    }

    @Test fun s4q4GovernorFallbackAndRp6ReportFormat() {
        val g = RenderGovernor(ImageProfile.LIGHT, AspectMode.SMPTE, budgetMs = 33.3)
        // Fenêtre 1 : 1 % de retard (≤ 2 %) -> reste en Léger
        repeat(99) { g.record(6.0, 5.2, deinterlaced = false) }
        g.record(40.0, 38.0, deinterlaced = false)
        val r1 = g.take()!!
        assertNull("≤ 2 % de retard : pas de repli", r1.fallbackMessage)
        assertEquals(ImageProfile.LIGHT, g.profile)
        // Vérifier que la ligne correspond à RENDER_RE de tools/rp6_report.py
        val re = Regex("""Rendu bilan .+ images=\d+ retard=\d+ \([\d.]+ %\) rendu_médian=[\d.]+ ms rendu_p95=[\d.]+ ms budget=[\d.]+ ms""")
        assertTrue("format Rendu bilan : ${r1.line}", re.containsMatchIn(r1.line))

        // Fenêtre 2 : 5 % de retard (> 2 %) -> repli automatique à Puriste avec message
        repeat(95) { g.record(10.0, 9.0, deinterlaced = true) }
        repeat(5) { g.record(45.0, 42.0, deinterlaced = true) }
        val r2 = g.take()!!
        assertNotNull("repli attendu à > 2 % de retard", r2.fallbackMessage)
        assertEquals(ImageProfile.PURIST, g.profile)
        assertEquals(100.0, r2.deinterlacedPct, 0.1)

        // Fenêtre 3 : déjà en Puriste -> plus de second message
        repeat(100) { g.record(45.0, null, deinterlaced = false) }
        val r3 = g.take()!!
        assertNull("message une seule fois par lecture", r3.fallbackMessage)
        assertEquals(ImageProfile.PURIST, g.profile)
    }

    @Test fun imageSettingsDefaultsAndPersistence() {
        val backing = HashMap<String, String>()
        val store = object : KeyValueStore {
            override fun get(key: String) = backing[key]
            override fun put(key: String, value: String) { backing[key] = value }
            override fun remove(key: String) { backing.remove(key) }
        }
        val s = LightSettings(store)
        assertEquals(ImageProfile.PURIST, s.imageProfile)
        assertEquals(AspectMode.SMPTE, s.aspectMode)
        assertTrue(s.shadersEnabled)
        assertFalse(s.diagLowBudget)
        assertTrue(s.pacedDisplay)
        s.imageProfile = ImageProfile.LIGHT
        s.aspectMode = AspectMode.RAW
        s.shadersEnabled = false
        s.diagLowBudget = true
        s.pacedDisplay = false
        val s2 = LightSettings(store)
        assertEquals(ImageProfile.LIGHT, s2.imageProfile)
        assertEquals(AspectMode.RAW, s2.aspectMode)
        assertFalse(s2.shadersEnabled)
        assertTrue(s2.diagLowBudget)
        assertFalse(s2.pacedDisplay)
        s.imageProfile = ImageProfile.ANIME_90S
        assertEquals(ImageProfile.ANIME_90S, LightSettings(store).imageProfile)
    }

    /** FEAT-036 A1 — repli progressif Anime 90s → Léger → Puriste (> 2 % retard sur ≥ 100 images), 1 message par palier. */
    @Test fun feat036A1GovernorSteppedFallback() {
        val g = RenderGovernor(ImageProfile.ANIME_90S, AspectMode.SMPTE, budgetMs = 33.3)
        // Fenêtre 1 : 2 % de retard exactement (≤ 2 %) -> reste en Anime 90s
        repeat(98) { g.record(14.0, 12.0, deinterlaced = false) }
        repeat(2) { g.record(40.0, 38.0, deinterlaced = false) }
        val r1 = g.take()!!
        assertNull("≤ 2 % de retard : pas de repli", r1.fallbackMessage)
        assertEquals(ImageProfile.ANIME_90S, g.profile)
        assertTrue("label Anime 90s dans Rendu bilan", r1.line.startsWith("Rendu bilan Anime 90s ("))
        val re = Regex("""Rendu bilan .+ images=\d+ retard=\d+ \([\d.]+ %\) rendu_médian=[\d.]+ ms rendu_p95=[\d.]+ ms budget=[\d.]+ ms""")
        assertTrue("format Rendu bilan compatible rp6-report : ${r1.line}", re.containsMatchIn(r1.line))

        // Fenêtre 2 : 4 % de retard (> 2 %) -> repli d'un cran Anime 90s → Léger
        repeat(96) { g.record(18.0, 16.0, deinterlaced = false) }
        repeat(4) { g.record(42.0, 40.0, deinterlaced = false) }
        val r2 = g.take()!!
        assertNotNull("message attendu au repli Anime 90s → Léger", r2.fallbackMessage)
        assertTrue("message mentionne Léger : ${r2.fallbackMessage}", r2.fallbackMessage!!.contains("Léger"))
        assertEquals(ImageProfile.LIGHT, g.profile)

        // Fenêtre 3 : 1 % de retard en Léger -> reste en Léger
        repeat(99) { g.record(8.0, 7.0, deinterlaced = false) }
        g.record(35.0, 34.0, deinterlaced = false)
        val r3 = g.take()!!
        assertNull(r3.fallbackMessage)
        assertEquals(ImageProfile.LIGHT, g.profile)

        // Fenêtre 4 : 5 % de retard en Léger -> second repli Léger → Puriste
        repeat(95) { g.record(10.0, 9.0, deinterlaced = false) }
        repeat(5) { g.record(45.0, 43.0, deinterlaced = false) }
        val r4 = g.take()!!
        assertNotNull("message attendu au repli Léger → Puriste", r4.fallbackMessage)
        assertTrue("message mentionne Puriste : ${r4.fallbackMessage}", r4.fallbackMessage!!.contains("Puriste"))
        assertEquals(ImageProfile.PURIST, g.profile)

        // Fenêtre 5 : déjà en Puriste -> plus aucun message
        repeat(100) { g.record(50.0, null, deinterlaced = false) }
        val r5 = g.take()!!
        assertNull("aucun message supplémentaire en Puriste", r5.fallbackMessage)
        assertEquals(ImageProfile.PURIST, g.profile)
    }

    /** FEAT-036 A3 — repli propre sur erreur shader ou FBO 2× incomplet (aucune exception). */
    @Test fun feat036A3GlErrorFallback() {
        // Tout disponible → Anime 90s
        assertEquals(
            ImageProfile.ANIME_90S,
            RenderPipelineChoice.resolve(ImageProfile.ANIME_90S, lightOk = true, anime90sOk = true, fbo1xOk = true, fbo2xOk = true),
        )
        // Échec shader Anime 90s → bascule Léger
        assertEquals(
            ImageProfile.LIGHT,
            RenderPipelineChoice.resolve(ImageProfile.ANIME_90S, lightOk = true, anime90sOk = false, fbo1xOk = true, fbo2xOk = true),
        )
        // Échec FBO 2× → bascule Léger
        assertEquals(
            ImageProfile.LIGHT,
            RenderPipelineChoice.resolve(ImageProfile.ANIME_90S, lightOk = true, anime90sOk = true, fbo1xOk = true, fbo2xOk = false),
        )
        // Échec FBO 1× ou lightOk=false → bascule Puriste
        assertEquals(
            ImageProfile.PURIST,
            RenderPipelineChoice.resolve(ImageProfile.ANIME_90S, lightOk = false, anime90sOk = false, fbo1xOk = false, fbo2xOk = false),
        )
        assertEquals(
            ImageProfile.PURIST,
            RenderPipelineChoice.resolve(ImageProfile.LIGHT, lightOk = true, anime90sOk = true, fbo1xOk = false, fbo2xOk = true),
        )
        // Gouverneur : forceFallback descend proprement et renvoie un message journalisable
        val g = RenderGovernor(ImageProfile.ANIME_90S, AspectMode.SMPTE)
        val m1 = g.forceFallback("FBO 2× incomplet", ImageProfile.LIGHT)
        assertNotNull(m1)
        assertEquals(ImageProfile.LIGHT, g.profile)
        val m2 = g.forceFallback("shader Léger invalide", ImageProfile.PURIST)
        assertNotNull(m2)
        assertEquals(ImageProfile.PURIST, g.profile)
        assertNull(g.forceFallback("déjà Puriste", ImageProfile.PURIST))
    }

    /** FEAT-039 A2 — changement de profil Image et de proportions à chaud : fenêtre de mesure réinitialisée. */
    @Test fun feat039A2GovernorHotSwapProfileAndAspect() {
        val g = RenderGovernor(ImageProfile.ANIME_90S, AspectMode.SMPTE)
        repeat(60) { g.record(40.0, 20.0, deinterlaced = false) }
        g.setProfile(ImageProfile.LIGHT)
        assertEquals(ImageProfile.LIGHT, g.profile)
        assertNull("la fenêtre de mesure doit être remise à zéro après changement de profil", g.take())

        repeat(100) { g.record(8.0, 3.0, deinterlaced = false) }
        val r = g.take()!!
        assertNull(r.fallbackMessage)
        assertEquals(ImageProfile.LIGHT, g.profile)

        g.setAspectMode(AspectMode.RAW)
        assertEquals(AspectMode.RAW, g.aspectMode)
        g.setProfile(ImageProfile.PURIST)
        assertEquals(ImageProfile.PURIST, g.profile)
    }

    /** FEAT-041 A2 — écran partagé borné [0,05..0,95], désactivé en Puriste, et alignement VOBSUB SMPTE 708/720. */
    @Test fun feat041A2SplitCompareAndVobSubSmpte() {
        assertEquals(0.05f, SplitCompare.clamp(-0.5f), 0.0001f)
        assertEquals(0.95f, SplitCompare.clamp(1.2f), 0.0001f)
        assertEquals(0.50f, SplitCompare.clamp(0.50f), 0.0001f)
        assertEquals(false, SplitCompare.isAllowed(ImageProfile.PURIST))
        assertEquals(true, SplitCompare.isAllowed(ImageProfile.LIGHT))
        assertEquals(true, SplitCompare.isAllowed(ImageProfile.ANIME_90S))
        assertEquals(1024, SplitCompare.splitPixelX(0, 2048, 0.5f))

        val smpteNtsc = LightSmpteCrop.vobSubSourceRect(smpte = true, width = 720, height = 480, displayAspect = 4f / 3f)
        assertEquals(PixelRect(6, 0, 714, 480), smpteNtsc)
        assertEquals(708, smpteNtsc.width)

        val rawNtsc = LightSmpteCrop.vobSubSourceRect(smpte = false, width = 720, height = 480, displayAspect = 4f / 3f)
        assertEquals(PixelRect(0, 0, 720, 480), rawNtsc)
    }

    private fun map(m: FloatArray, u: Float, v: Float) =
        floatArrayOf(m[0] * u + m[4] * v + m[12], m[1] * u + m[5] * v + m[13])

    /** FEAT-044 A2 — recadrage unique en passe écran : mêmes coins source qu'avant ; « Original » = profil actif. */
    @Test fun feat044A2CropAppliedOnceInScreenPass() {
        assertArrayEquals(floatArrayOf(0.3f, 0.7f), map(RenderGeometry.IDENTITY, 0.3f, 0.7f), 0f)
        for (h in listOf(480, 576)) for (aspect in listOf(4f / 3f, 16f / 9f)) for (smpte in listOf(true, false)) {
            val f = LightSmpteCrop.sideFraction(smpte, 720, h, aspect)
            assertEquals(if (smpte) 6f / 720f else 0f, f, 1e-7f)
            for (p in ImageProfile.entries) {
                val o = if (p == ImageProfile.PURIST) 0f else 0.02f
                val m = RenderGeometry.screenMatrix(p, f)
                // Coins calculés à la main : rognage puis overscan (ordre d'avant FEAT-044), en pixels source
                val x0 = (f * (1 - 2 * o) + o) * 720
                val y0 = o * h
                val c0 = map(m, 0f, 0f)
                val c1 = map(m, 1f, 1f)
                assertEquals("$p $h $aspect $smpte", x0, c0[0] * 720, 0.01f)
                assertEquals(y0, c0[1] * h, 0.01f)
                assertEquals(720 - x0, c1[0] * 720, 0.01f)
                assertEquals(h - y0, c1[1] * h, 0.01f)
            }
        }
        // Puriste choisi comme profil : cadre d'avant, sans overscan
        assertArrayEquals(LightSmpteCrop.cropMatrix(6f / 720f), RenderGeometry.screenMatrix(ImageProfile.PURIST, 6f / 720f), 0f)
    }

    /** FEAT-044 A5 — primaires EBU en 576 lignes, SMPTE-C en 480 ; le blanc reste blanc. */
    @Test fun feat044A5GamutByStandard() {
        assertTrue(LightFilterParams.gamutFor(576) === LightFilterParams.GAMUT_PAL_EBU)
        assertTrue(LightFilterParams.gamutFor(480) === LightFilterParams.GAMUT_NTSC_SMPTE_C)
        for (m in listOf(LightFilterParams.GAMUT_PAL_EBU, LightFilterParams.GAMUT_NTSC_SMPTE_C)) {
            for (row in 0..2) assertEquals("ligne $row", 1f, m[row] + m[row + 3] + m[row + 6], 0.005f)
        }
        // Vert EBU pur : légèrement hors sRGB (rouge négatif), comme attendu de primaires PAL
        assertEquals(-0.0440f, LightFilterParams.GAMUT_PAL_EBU[3], 1e-6f)
    }

    /** FEAT-044 A6 — repli sur le seul temps GPU, seuils, période périmée, extension absente. */
    /** FEAT-046 — essai Tab S3 du 2026-12-24 : 440 images et 181 dessins du curseur « Avant / Après », dont des lents. */
    @Test fun redrawnPicturesNeverCauseAFallback() {
        val g = RenderGovernor(ImageProfile.ANIME_90S, AspectMode.SMPTE)
        fun draw(newPicture: Boolean, ms: Double) { if (g.startDraw(newPicture)) g.record(ms, false) }
        for (i in 0 until 440) {
            val dragged = i in 100 until 281
            draw(true, if (dragged && i % 14 == 0) 40.0 else 6.0)               // image retenue par le dessin d'avant
            if (dragged) draw(false, 40.0)
        }
        val report = g.take()!!
        assertNull(report.fallbackMessage); assertEquals(ImageProfile.ANIME_90S, g.profile)
        assertEquals(259, report.frames); assertTrue(report.line, report.line.endsWith("redessinées=181"))
        // Un vrai retard, sans image redessinée, fait toujours baisser le profil
        for (i in 0 until 600) draw(true, if (i % 40 == 0) 40.0 else 6.0)
        assertNotNull(g.take()!!.fallbackMessage); assertEquals(ImageProfile.LIGHT, g.profile)
    }

    @Test fun feat044A6GpuGovernor() {
        fun gov() = RenderGovernor(ImageProfile.ANIME_90S, AspectMode.SMPTE).apply { gpuSupported = true }
        fun RenderGovernor.gpu(ms: Double) = recordGpu(epoch, mapOf(GpuPass.SOURCE to ms * 0.4, GpuPass.UPSCALE to ms * 0.4, GpuPass.SCREEN to ms * 0.2))

        // Temps de rendu bon, 3 % de mesures GPU au-delà du budget -> repli d'un cran, un seul message
        var g = gov()
        repeat(100) { g.record(8.0, false, threadCpuMs = 3.0) }
        repeat(97) { g.gpu(20.0) }; repeat(3) { g.gpu(40.0) }
        val old = g.epoch
        var r = g.take()!!
        assertEquals(0, r.late)
        assertTrue(r.fallbackMessage!!, r.fallbackMessage!!.contains("GPU") && r.fallbackMessage!!.contains("Léger"))
        assertEquals(ImageProfile.LIGHT, g.profile)
        assertTrue(r.line, r.line.contains(" gpu=20.0 ms (source 8.0 · 2× 8.0 · écran 4.0) cpu_gl=3.0 ms gpu_retard=3/100 (3.0 %)"))
        // Mesures tardives de l'ancien profil : ignorées
        assertFalse(g.recordGpu(old, mapOf(GpuPass.SCREEN to 50.0)))
        repeat(100) { g.record(8.0, false) }
        r = g.take()!!
        assertEquals(0, r.gpuFrames)
        assertTrue(r.line, r.line.contains(" gpu=aucune mesure"))
        assertNull(r.fallbackMessage)

        // 2 % exactement : pas de repli
        g = gov(); repeat(100) { g.record(8.0, false) }; repeat(98) { g.gpu(20.0) }; repeat(2) { g.gpu(40.0) }
        assertNull(g.take()!!.fallbackMessage)
        // 59 mesures toutes en retard : trop peu pour juger ; 60 : repli
        g = gov(); repeat(100) { g.record(8.0, false) }; repeat(59) { g.gpu(40.0) }
        assertNull(g.take()!!.fallbackMessage)
        repeat(100) { g.record(8.0, false) }; repeat(60) { g.gpu(40.0) }
        assertNotNull(g.take()!!.fallbackMessage)
        // Changement de profil et bascule sur erreur : nouvelle période
        g = gov(); var e = g.epoch
        g.setProfile(ImageProfile.LIGHT); assertFalse(g.recordGpu(e, mapOf(GpuPass.SCREEN to 1.0)))
        e = g.epoch; g.forceFallback("test", ImageProfile.PURIST); assertFalse(g.recordGpu(e, mapOf(GpuPass.SCREEN to 1.0)))

        // Extension absente : journal explicite, repli sur le temps de rendu comme avant
        g = RenderGovernor(ImageProfile.LIGHT, AspectMode.SMPTE)
        repeat(100) { g.record(40.0, false) }
        r = g.take()!!
        assertTrue(r.line, r.line.contains(" gpu=indisponible"))
        assertEquals(ImageProfile.PURIST, g.profile)
        // Images remplacées
        g = gov(); repeat(10) { g.recordReceived(replacedPrevious = it == 4) }; g.record(5.0, false)
        r = g.take()!!
        assertEquals(1 to 10, r.replaced to r.received)
        assertTrue(r.line, r.line.endsWith(" remplacées=1/10"))
    }

    /** FEAT-044 A6 — anneau de requêtes GPU : jamais bloquant, discontinuité et retard gérés. */
    @Test fun feat044A6GpuTimingsRing() {
        val ns = HashMap<Int, Long>(); val ready = HashSet<Int>(); var lost = false; var open = -1
        val t = GpuPassTimings(object : TimerQueries {
            override fun generate(count: Int) = IntArray(count) { it + 1 }
            override fun begin(id: Int) { assertEquals("une seule requête active", -1, open); open = id; ready -= id }
            override fun end() { ns[open] = 2_000_000L; open = -1 }
            override fun available(id: Int) = id in ready
            override fun resultNs(id: Int): Long { assertTrue("lecture avant résultat", id in ready); return ns.getValue(id) }
            override fun disjoint() = lost.also { lost = false }
        }, ring = 4)
        fun frame(tag: Int) {
            t.beginFrame()
            for (p in listOf(GpuPass.SOURCE, GpuPass.SCREEN)) { t.begin(p); t.end() }
            t.endFrame(tag)
        }
        frame(7)
        assertTrue("pas prêt : rien, sans attendre", t.poll().isEmpty())
        ready += ns.keys
        val f = t.poll().single()
        assertEquals(7, f.tag); assertEquals(4.0, f.totalMs, 1e-9); assertEquals(setOf(GpuPass.SOURCE, GpuPass.SCREEN), f.passMs.keys)
        frame(8); ready += ns.keys; lost = true
        assertTrue("discontinuité : mesures jetées", t.poll().isEmpty())
        assertTrue(t.poll().isEmpty())
        assertEquals(1, t.dropped)
        repeat(6) { frame(9) }   // résultats jamais prêts : les plus anciennes sont abandonnées
        assertEquals(3, t.dropped)
        t.beginFrame(); t.begin(GpuPass.DIRECT); t.abandonFrame()
        ready += ns.keys
        assertTrue(t.poll().all { it.tag == 9 })
    }

    /** FEAT-093 A2 — zone glScissor de la passe 2× : couvre tout l'écran (SMPTE / Brutes) avec ≥ 2 px de marge. */
    @Test fun feat093A2UpscaleScissorRect() {
        for ((sw, sh) in listOf(720 to 480, 720 to 576)) {
            for (smpte in listOf(true, false)) {
                val crop = LightSmpteCrop.sideFraction(smpte, sw, sh, 4f / 3f)
                val r = RenderGeometry.upscaleScissorRect(sw, sh, crop)
                val w2 = sw * 2; val h2 = sh * 2
                val m = RenderGeometry.screenMatrix(ImageProfile.ANIME_90S, crop)
                val uMinPx = m[12] * w2
                val uMaxPx = (m[0] + m[12]) * w2
                val vMinPx = m[13] * h2
                val vMaxPx = (m[5] + m[13]) * h2
                assertTrue("left=$r.left doit laisser ≥ 2 px avant $uMinPx", r.left <= uMinPx - 2f)
                assertTrue("right=${r.left + r.width} doit laisser ≥ 2 px après $uMaxPx", r.left + r.width >= uMaxPx + 2f)
                assertTrue("top=${r.top} doit laisser ≥ 2 px avant $vMinPx", r.top <= vMinPx - 2f)
                assertTrue("bottom=${r.top + r.height} doit laisser ≥ 2 px après $vMaxPx", r.top + r.height >= vMaxPx + 2f)
                assertTrue("borné à [0..w2]", r.left >= 0 && r.left + r.width <= w2)
                assertTrue("borné à [0..h2]", r.top >= 0 && r.top + r.height <= h2)
                assertTrue("économise bien des pixels 2×", r.width.toLong() * r.height < w2.toLong() * h2)
            }
        }
        assertEquals(LightSmpteCrop.Rect(0, 0, 0, 0), RenderGeometry.upscaleScissorRect(0, 480, 0f))
    }
}
