package io.github.manadthan.lmplight.core

import org.junit.Assert.*
import org.junit.Test

/** FEAT-103 — le filtre ne baisse que si des images manquent, et jamais si le PE l'interdit. Chiffres : Tab S3, 2026-12-29. */
class FallbackTest {
    private fun governor() = RenderGovernor(ImageProfile.ANIME4K, AspectMode.SMPTE).apply { gpuSupported = true }
    private fun RenderGovernor.play(images: Int, gpuMs: (Int) -> Double, missed: Int = 0, preparing: Boolean = false) {
        for (i in 0 until images) {
            recordReceived(replacedPrevious = i < missed, preparing = preparing)
            if (startDraw(true)) { record(13.0, false); recordGpu(epoch, mapOf(GpuPass.UPSCALE to gpuMs(i))) }
        }
    }

    /** A1 — les replis injustifiés de l'essai : GPU au-delà du budget, aucune image manquante, affichage régulier. */
    @Test fun slowTimesAloneNeverLowerTheFilter() {
        for ((late, irregular) in listOf(17 to 0.7, 44 to 0.0, 344 to 1.7)) {
            val g = governor(); g.play(598, { if (it < late) 38.0 else 31.0 })
            val r = g.take(irregularPct = irregular)!!
            assertTrue(r.line, r.gpuLatePct > 2.0); assertNull(r.fallbackMessage); assertEquals(Anime4kLevel.MEDIUM, g.level)
        }
        // Quelques images encore remplacées par le niveau d'avant
        val g = governor(); g.play(442, { if (it < 13) 38.0 else 31.0 }, missed = 3)
        assertNull(g.take(irregularPct = null)!!.fallbackMessage)
    }

    /** A2 — des images manquent, ou l'affichage est irrégulier : un cran de moins. */
    @Test fun missingPicturesLowerTheFilter() {
        var g = governor(); g.play(112, { 40.0 }, missed = 4)
        assertTrue(g.take()!!.fallbackMessage!!.contains("retour à Anime4K allégé")); assertEquals(Anime4kLevel.LIGHT, g.level)
        g = governor(); g.play(600, { 40.0 })
        assertNotNull(g.take(irregularPct = 19.0)!!.fallbackMessage)
        // Images manquantes sans lenteur du filtre (réseau, décodeur) : il n'y est pour rien
        g = governor(); g.play(600, { 12.0 }, missed = 60)
        assertNull(g.take(irregularPct = 19.0)!!.fallbackMessage)
    }

    /** A3 — préparation du filtre et curseur « Avant / Après » : images manquées comptées au journal, sans juger le filtre. */
    @Test fun preparationAndRedrawsDoNotJudgeTheFilter() {
        var g = governor(); g.play(100, { 38.0 }, missed = 24, preparing = true); g.play(500, { 38.0 })
        var r = g.take()!!
        assertEquals(24, r.replaced); assertNull(r.fallbackMessage)
        g = governor(); g.play(400, { 38.0 })
        repeat(100) { g.startDraw(false); g.recordReceived(replacedPrevious = true); g.startDraw(true) }
        r = g.take(irregularPct = 30.0)!!
        assertEquals(100, r.replaced); assertNull(r.fallbackMessage)
    }

    /** A4 — réglage sur « Non » : rien ne baisse, à aucune lenteur ; un shader refusé change toujours de filtre. */
    @Test fun theSettingForbidsEveryFallback() {
        for (profile in ImageProfile.entries) {
            val g = RenderGovernor(profile, AspectMode.SMPTE, strongGrain = true).apply { autoFallback = false; gpuSupported = true }
            repeat(3) {
                g.play(600, { 200.0 }, missed = 480)
                val r = g.take(fieldCostMs = 50.0, irregularPct = 90.0)!!
                assertNull(r.fallbackMessage); assertFalse(r.fieldChoiceOff)
            }
            assertEquals(profile, g.profile); assertEquals(Anime4kLevel.MEDIUM, g.level); assertTrue(g.strongGrain)
        }
        val g = governor().apply { autoFallback = false }
        assertNotNull(g.refuse("shader")); assertEquals(Anime4kLevel.LIGHT, g.level)
        // Remis sur « Oui » : juge de nouveau
        g.autoFallback = true; g.play(600, { 200.0 }, missed = 480)
        assertNotNull(g.take()!!.fallbackMessage)
    }

    /** Le seuil de diagnostic des Réglages déclenche toujours un repli, sans image manquante. */
    @Test fun diagnosticBudgetStillTriggers() {
        val g = RenderGovernor(ImageProfile.LIGHT, AspectMode.SMPTE, RenderGovernor.DIAGNOSTIC_LOW_BUDGET_MS)
        g.play(100, { 5.0 }); assertNotNull(g.take(irregularPct = 0.0)!!.fallbackMessage)
    }

    @Test fun settingDefaultsToOnAndIsKept() {
        val kept = HashMap<String, String>()
        val store = object : KeyValueStore {
            override fun get(key: String) = kept[key]
            override fun put(key: String, value: String) { kept[key] = value }
            override fun remove(key: String) { kept.remove(key) }
        }
        assertTrue(LightSettings(store).autoFallback)
        LightSettings(store).autoFallback = false
        assertFalse(LightSettings(store).autoFallback)
    }
}
