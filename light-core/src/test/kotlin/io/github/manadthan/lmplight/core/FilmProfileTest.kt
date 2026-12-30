package io.github.manadthan.lmplight.core

import org.junit.Assert.*
import org.junit.Test

/** FEAT-106 — profil `Film / série` : place dans la liste, replis, réglage gardé. */
class FilmProfileTest {
    private fun governor(profile: ImageProfile = ImageProfile.FILM) = RenderGovernor(profile, AspectMode.SMPTE)
    private fun slow(g: RenderGovernor): RenderReport { repeat(100) { g.record(60.0, true) }; return g.take()!! }
    private fun resolve(film: Boolean = true, light: Boolean = true, fbo1x: Boolean = true, fbo2x: Boolean = true) =
        RenderPipelineChoice.resolve(ImageProfile.FILM, lightOk = light, anime90sOk = false, fbo1xOk = fbo1x, fbo2xOk = fbo2x, filmOk = film)

    /** S1 — rangée « Image » : entre `Léger` et `Anime 90s`. */
    @Test fun sitsBetweenLightAndAnime90s() {
        assertEquals(listOf("Puriste", "Léger", "Film / série", "Anime 90s", "Anime4K"), ImageProfile.entries.map { it.label })
        assertTrue(SplitCompare.isAllowed(ImageProfile.FILM))
    }

    /** A6 — trop lent : l'agrandissement d'abord, puis Léger, puis Puriste ; un message par cran. */
    @Test fun dropsTheUpscaleThenTheFilter() {
        val g = governor()
        val first = slow(g)
        assertTrue(first.line, first.line.startsWith("Rendu bilan Film / série (SMPTE"))
        assertEquals("Profil Film / série trop lent (100.0 % de retard) : retour à Film / série allégé.", first.fallbackMessage)
        assertEquals(ImageProfile.FILM, g.profile); assertFalse(g.fullFilm)
        val second = slow(g)
        assertTrue(second.line, second.line.startsWith("Rendu bilan Film / série allégé (SMPTE"))
        assertEquals("Profil Film / série allégé trop lent (100.0 % de retard) : retour à Léger.", second.fallbackMessage)
        assertTrue(slow(g).fallbackMessage!!.endsWith("retour à Puriste."))
        assertNull(slow(g).fallbackMessage)
    }

    /** `Anime 90s` descend toujours vers `Léger`, sans passer par `Film / série`. */
    @Test fun animeFiltersNeverFallBackToFilm() {
        assertEquals(ImageProfile.LIGHT, ImageProfile.ANIME_90S.stepDown())
        val g = governor(ImageProfile.ANIME4K); val seen = ArrayList<ImageProfile>()
        repeat(8) { slow(g); seen += g.profile }
        assertFalse(ImageProfile.FILM in seen); assertEquals(ImageProfile.PURIST, g.profile)
    }

    /** A6 — « Repli automatique : Non » garde le filtre entier ; un shader refusé change quand même de cran. */
    @Test fun theSettingKeepsTheWholeFilter() {
        val g = governor().apply { autoFallback = false }
        repeat(3) { assertNull(slow(g).fallbackMessage) }
        assertEquals(ImageProfile.FILM, g.profile); assertTrue(g.fullFilm)
        assertEquals("Profil Film / série indisponible (shader FSR) : bascule vers Film / série allégé.", g.refuse("shader FSR"))
        assertFalse(g.fullFilm)
    }

    /** A6 / S6 — netteté ou texture refusée : Léger, puis Puriste ; l'agrandissement refusé ne change pas le profil. */
    @Test fun refusedShaderOrTexture() {
        assertEquals(ImageProfile.FILM, resolve())
        assertEquals(ImageProfile.FILM, resolve(fbo2x = false))
        assertEquals(ImageProfile.LIGHT, resolve(film = false))
        assertEquals(ImageProfile.PURIST, resolve(light = false))
        assertEquals(ImageProfile.PURIST, resolve(fbo1x = false))
        val g = governor()
        assertEquals("Profil Film / série indisponible (shader Film / série) : bascule vers Léger.", g.forceFallback("shader Film / série", ImageProfile.LIGHT))
    }

    /** Choisir le filtre de nouveau réessaie l'agrandissement ; un autre filtre ne garde rien du cran baissé. */
    @Test fun choosingItAgainRetriesTheUpscale() {
        val g = governor(); slow(g); assertFalse(g.fullFilm)
        val epoch = g.epoch; repeat(100) { g.record(60.0, true) }
        g.setProfile(ImageProfile.FILM)
        assertTrue(g.fullFilm); assertNotEquals(epoch, g.epoch); assertNull("fenêtre reprise à zéro", g.take())
        val same = g.epoch; g.setProfile(ImageProfile.FILM); assertEquals(same, g.epoch)
        slow(g); g.setProfile(ImageProfile.LIGHT); g.setProfile(ImageProfile.FILM); assertTrue(g.fullFilm)
    }

    /** A7 — réglage gardé ; ceux enregistrés avant `Film / série` se relisent sans changement. */
    @Test fun settingIsKeptAndOldOnesStillRead() {
        val kept = HashMap<String, String>()
        val store = object : KeyValueStore {
            override fun get(key: String) = kept[key]
            override fun put(key: String, value: String) { kept[key] = value }
            override fun remove(key: String) { kept.remove(key) }
        }
        LightSettings(store).imageProfile = ImageProfile.FILM
        assertEquals(ImageProfile.FILM, LightSettings(store).imageProfile)
        val key = kept.entries.single { it.value == "FILM" }.key
        for ((old, profile) in mapOf("PURIST" to ImageProfile.PURIST, "LIGHT" to ImageProfile.LIGHT, "ANIME_90S" to ImageProfile.ANIME_90S, "ANIME4K" to ImageProfile.ANIME4K)) {
            kept[key] = old; assertEquals(profile, LightSettings(store).imageProfile)
        }
    }

    /** A5 — couleurs du disque : primaires NTSC à 480 lignes, PAL à 576, un gris reste gris (1/255). */
    @Test fun neutralGreyStaysNeutral() {
        for (lines in listOf(480, 576)) for (level in 0..255) {
            val linear = Math.pow(level / 255.0, 2.2); val m = LightFilterParams.gamutFor(lines)
            for (row in 0..2) {
                val out = Math.pow(((m[row] + m[row + 3] + m[row + 6]) * linear).coerceIn(0.0, 1.0), 1 / 2.2) * 255
                assertEquals("$lines lignes, gris $level", level.toDouble(), out, 1.0)
            }
        }
    }

    /** L'agrandissement n'est calculé que sur la zone montrée, avec la même marge que `Anime 90s`. */
    @Test fun upscaleCoversWhatTheScreenReads() {
        for (h in listOf(480, 576)) for (crop in listOf(0f, 6f / 720f)) {
            val z = RenderGeometry.upscaleScissorRect(720, h, crop, 4, ImageProfile.FILM)
            val wide = RenderGeometry.upscaleScissorRect(720, h, crop, 6, ImageProfile.FILM)
            val m = RenderGeometry.screenMatrix(ImageProfile.FILM, crop)
            assertTrue(z.left <= m[12] * 1440 - 1 && z.left + z.width >= (m[0] + m[12]) * 1440 + 1)
            assertTrue(z.top <= m[13] * 2 * h - 1 && z.top + z.height >= (m[5] + m[13]) * 2 * h + 1)
            assertTrue(wide.left < z.left && wide.top < z.top && wide.left + wide.width > z.left + z.width && wide.top + wide.height > z.top + z.height)
        }
    }
}
