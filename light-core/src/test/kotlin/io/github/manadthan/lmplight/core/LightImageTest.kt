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
        s.imageProfile = ImageProfile.LIGHT
        s.aspectMode = AspectMode.RAW
        s.shadersEnabled = false
        s.diagLowBudget = true
        val s2 = LightSettings(store)
        assertEquals(ImageProfile.LIGHT, s2.imageProfile)
        assertEquals(AspectMode.RAW, s2.aspectMode)
        assertFalse(s2.shadersEnabled)
        assertTrue(s2.diagLowBudget)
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
}
