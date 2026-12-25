package io.github.pierrebog.lasermediaplayer.ext

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-024 — A1 : chaque réglage d'Avancé d'avant FEAT-024 est rangé dans exactement une catégorie. */
class AdvancedCategoriesTest {

    /** Libellés des 41 réglages d'Options › Avancé sur `dbz/main` 7fc7e99 (avant FEAT-024), dans leur ordre d'alors. */
    private val before = listOf(
        "Désentrelacement",
        "Décodage MPEG-2 logiciel",
        "Shader d'image GL",
        "Profil vidéo (DBZ)",
        "Profil vidéo (autres DVD)",
        "Personnalisé · Upscaling",
        "Personnalisé · Table 3D LUT",
        "Personnalisé · Gamut",
        "Personnalisé · Effet CRT 90s",
        "Filtre · Upscaling (FSR / Anime4K / Bicubic)",
        "Filtre · Anti-Ringing (Bicubic)",
        "Filtre · Netteté CAS / RCAS",
        "Filtre · Debanding spatial + dithering",
        "Filtre · Deblocking MPEG-2 (8×8)",
        "Filtre · Netteté Chroma 4:2:0",
        "Filtre · Table couleur 3D LUT",
        "Filtre · Conversion Gamut (SD → sRGB)",
        "Filtre · Recadrage Overscan (H/V)",
        "Filtre · Effets CRT",
        "Dossier des FLAC et sous-titres",
        "@string/cover_folder",
        "Dossier des ISO locaux (bibliothèque)",
        "Médias auxiliaires dans le cloud",
        "Dossier cloud (FLAC, sous-titres, jaquettes)",
        "Taille max du cache ISO cloud",
        "Vider le cache ISO cloud",
        "Taille max du cache FLAC / médias cloud",
        "Vider le cache FLAC / médias cloud",
        "Emplacement des téléchargements hors-ligne",
        "Téléchargements hors-ligne (ISO + FLAC)",
        "Nettoyer les téléchargements partiels",
        "Vérifier les mises à jour",
        "Synchroniser la progression",
        "Synchroniser maintenant",
        "Copier les DVD dans le cloud pendant la lecture",
        "Destination de la copie en fond",
        "Sous-dossier de copie des DVD",
        "Piste audio préférée",
        "Filtre de la position vidéo (synchro FLAC)",
        "Dernière lecture Avancé",
        "Exporter les journaux",
    )

    /** Réglages ajoutés depuis FEAT-024, chacun avec sa feature. */
    private val added = listOf(
        "Proportions exactes (SMPTE)",  // FEAT-027
        "Annonces avant le menu (ISO cloud)",
        "Dossier de copie des CD audio",
    )

    private fun AdvancedRow.key() = label ?: "@string/cover_folder"

    @Test fun `chaque réglage d'avant est dans exactement une catégorie`() {
        val after = AdvancedCategory.entries.flatMap { c -> c.rows.map { it.key() } }
        assertEquals("aucun réglage doublé", after.size, after.toSet().size)
        assertEquals("ni perdu ni ajouté hors ajouts recensés", (before + added).sorted(), after.sorted())
        assertEquals(44, after.size)
    }

    @Test fun `aucune catégorie vide et ordre des catégories`() {
        AdvancedCategory.entries.forEach { assertTrue("${it.title} vide", it.rows.isNotEmpty()) }
        assertEquals(listOf("Audio et sous-titres", "Vidéo", "Bibliothèque et cloud", "Stockage et hors-ligne",
                            "Application", "Débogage"), AdvancedCategory.entries.map { it.title })
    }

    @Test fun `répartition de la spec`() {
        assertEquals(2, AdvancedCategory.AUDIO.rows.size)
        assertEquals(20, AdvancedCategory.VIDEO.rows.size)  // + FEAT-027
        assertEquals(9, AdvancedCategory.LIBRARY.rows.size)  // + annonces avant le menu, dossier des CD
        assertEquals(7, AdvancedCategory.STORAGE.rows.size)
        assertEquals(3, AdvancedCategory.APP.rows.size)
        assertEquals(listOf(AdvancedRow.VIDEO_CLOCK_FILTER, AdvancedRow.LAST_SESSION, AdvancedRow.EXPORT_LOGS),
                     AdvancedCategory.DEBUG.rows)   // Q3 : filtre de position en Débogage
        assertEquals("Avancé › Vidéo", AdvancedCategory.VIDEO.pageTitle())
    }
}
