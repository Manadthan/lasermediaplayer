package io.github.manadthan.lmplight.core

import org.junit.Assert.*
import org.junit.Test
import java.io.File

/** FEAT-102 (Anime4K dans l'appli) et FEAT-101 (grain fort) : chaînes, replis, réglages. */
class Anime4kNetsTest {
    private val folders = mapOf("restore_cnn" to "plus/src/main/assets/shaders", "k_cnn" to "plus/src/main/assets/shaders", "vl" to "light-web/shaders")
    private fun folder(n: Anime4kNet) = File("..", folders.entries.first { n.folder.endsWith(it.key) }.value + "/" + n.folder)

    /** A1 — chaque shader ne lit que l'image et des textures déjà écrites ; toutes servent ; 16 textures au plus à la fois. */
    @Test fun everyPassReadsWhatIsAlreadyWritten() {
        for (net in Anime4kNet.entries) {
            assertEquals(net.name, net.passes, folder(net).list()!!.size)
            assertEquals("la dernière passe écrit l'image", net.passes - 1, net.outputs.size)
            val used = HashSet<Int>()
            for (i in 0 until net.passes) {
                val inputs = net.inputs(File(folder(net), "pass$i.frag").readText())
                assertTrue("${net.name}/$i", inputs.isNotEmpty() && inputs.size <= 16)
                for ((name, rank) in inputs) assertTrue("${net.name}/$i lit $name", rank == Anime4kNet.MAIN || rank < i)
                used += inputs.map { it.second }
            }
            assertEquals(net.name, (0 until net.passes - 1).toSet(), used - Anime4kNet.MAIN)
        }
        assertEquals(listOf(7, 8, 17), Anime4kLevel.entries.map { it.layers })
    }

    private fun slow(g: RenderGovernor): RenderReport { repeat(100) { g.record(60.0, false) }; return g.take()!! }

    /** A2, FEAT-101 A4 — un cran à la fois, un message chacun, dans l'ordre. */
    @Test fun descendsStepByStep() {
        val g = RenderGovernor(ImageProfile.ANIME4K, AspectMode.SMPTE, level = Anime4kLevel.FULL, strongGrain = true)
        val full = slow(g)
        assertTrue(full.line, full.line.startsWith("Rendu bilan Anime4K complet ("))
        assertNull("« Complet » : choix forcé, gardé", full.fallbackMessage)
        g.setLevel(Anime4kLevel.MEDIUM)
        assertEquals("Profil Anime4K moyen trop lent (100.0 % de retard) : retour à Anime4K allégé.", slow(g).fallbackMessage)
        assertEquals(Anime4kLevel.LIGHT, g.level); assertEquals(ImageProfile.ANIME4K, g.profile)
        assertTrue(slow(g).fallbackMessage!!.endsWith("retour à Anime 90s grain fort."))
        assertTrue(g.strongGrain)
        assertTrue(slow(g).fallbackMessage!!.endsWith("retour à Anime 90s."))
        assertEquals(ImageProfile.ANIME_90S, g.profile); assertFalse(g.strongGrain)
        slow(g); assertEquals(ImageProfile.LIGHT, g.profile)
    }

    /** A3 — shader ou texture refusé : même descente, tout de suite. */
    @Test fun refusalGoesDownOneStep() {
        val g = RenderGovernor(ImageProfile.ANIME4K, AspectMode.SMPTE)
        assertEquals("Profil Anime4K moyen indisponible (shader) : bascule vers Anime4K allégé.", g.refuse("shader"))
        assertEquals("Profil Anime4K allégé indisponible (shader) : bascule vers Anime 90s.", g.refuse("shader"))
        assertNull(RenderGovernor(ImageProfile.PURIST, AspectMode.SMPTE).refuse("x"))
        assertEquals(ImageProfile.LIGHT, RenderPipelineChoice.resolve(ImageProfile.ANIME4K, lightOk = true, anime90sOk = false, fbo1xOk = true, fbo2xOk = true))
        assertEquals(ImageProfile.ANIME4K, RenderPipelineChoice.resolve(ImageProfile.ANIME4K, lightOk = true, anime90sOk = true, fbo1xOk = true, fbo2xOk = true))
    }

    /** Un réglage changé en pleine fenêtre : les mesures d'avant ne comptent pas. */
    @Test fun changingLevelOrGrainRestartsTheWindow() {
        val g = RenderGovernor(ImageProfile.ANIME4K, AspectMode.SMPTE)
        repeat(100) { g.record(60.0, false) }; g.setLevel(Anime4kLevel.LIGHT); assertNull(g.take())
        val epoch = g.epoch; g.setStrongGrain(true); assertNotEquals(epoch, g.epoch)
        g.setStrongGrain(true); assertEquals(epoch + 1, g.epoch)
    }

    @Test fun settingsDefaultsAndPersistence() {
        val kept = HashMap<String, String>()
        val store = object : KeyValueStore {
            override fun get(key: String) = kept[key]
            override fun put(key: String, value: String) { kept[key] = value }
            override fun remove(key: String) { kept.remove(key) }
        }
        val s = LightSettings(store)
        assertEquals(Anime4kLevel.MEDIUM, s.anime4kLevel); assertTrue(s.strongGrain)
        s.anime4kLevel = Anime4kLevel.FULL; s.strongGrain = false
        assertEquals(Anime4kLevel.FULL, LightSettings(store).anime4kLevel); assertFalse(LightSettings(store).strongGrain)
    }
}
