package io.github.manadthan.lmplight

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * FEAT-038 A2 — vérifie que les ressources du thème sombre cinéma (`Theme.LmpLight`, manifest, icônes vectorielles
 * du HUD) sont bien présentes dans le module `light` sans aucun bitmap PNG ajouté.
 */
class LightThemeResourcesTest {

    private fun lightResDir(): File {
        val direct = File("src/main/res")
        return if (direct.isDirectory) direct else File("light/src/main/res")
    }

    private fun manifestFile(): File {
        val direct = File("src/main/AndroidManifest.xml")
        return if (direct.isFile) direct else File("light/src/main/AndroidManifest.xml")
    }

    @Test
    fun feat038A2ManifestAndStylesDeclareCinemaTheme() {
        val manifest = manifestFile().readText()
        assertTrue("AndroidManifest doit utiliser @style/Theme.LmpLight", manifest.contains("@style/Theme.LmpLight"))

        val styles = File(lightResDir(), "values/styles.xml")
        assertTrue("values/styles.xml manquant", styles.isFile)
        val xml = styles.readText()
        assertTrue("Theme.LmpLight manquant dans styles.xml", xml.contains("name=\"Theme.LmpLight\""))
        assertTrue("windowBackground bleu nuit #FF11161F manquant", xml.contains("#FF11161F"))
        assertTrue("colorAccent ambre-or #FFF2A33A manquant", xml.contains("#FFF2A33A"))
    }

    @Test
    fun feat038A2HudVectorIconsPresentAndNoPngAdded() {
        val drawableDir = File(lightResDir(), "drawable")
        val expected = listOf(
            "ic_hud_play.xml",
            "ic_hud_pause.xml",
            "ic_hud_replay_10.xml",
            "ic_hud_forward_10.xml",
            "ic_hud_skip_prev.xml",
            "ic_hud_skip_next.xml",
            "ic_hud_audio.xml",
            "ic_hud_subtitles.xml",
            "ic_hud_menu.xml",
            "ic_hud_back.xml",
            "ic_hud_settings.xml",
            "ic_hud_refresh.xml",
            "ic_hud_offline.xml",
            "ic_home_search.xml",
            "ic_home_check.xml",
        )
        for (name in expected) {
            val f = File(drawableDir, name)
            assertTrue("Icône vectorielle manquante : $name", f.isFile)
            assertTrue("$name doit être un VectorDrawable", f.readText().contains("<vector"))
        }
        val pngs = lightResDir().walkTopDown().filter { it.isFile && it.extension.equals("png", ignoreCase = true) }.toList()
        assertTrue("Aucun PNG attendu dans light/src/main/res : $pngs", pngs.isEmpty())
    }
}
