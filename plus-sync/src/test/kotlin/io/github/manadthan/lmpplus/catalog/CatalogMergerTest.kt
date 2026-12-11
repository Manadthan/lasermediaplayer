package io.github.manadthan.lmpplus.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-011 — fusion multi-catalogues, priorité utilisateur, layout générique vs Pony Canyon, JSON invalide. */
class CatalogMergerTest {

    private val userFilmCatalog = """
        {
          "schema_version": 1,
          "discs": [
            {
              "disc_id": "aabbccddeeff00112233445566778899",
              "volume_id": "AKIRA_JP_R2",
              "title": "Akira (Édition Japonaise)",
              "episodes": [
                {
                  "episode": 1,
                  "dvd_title": 1,
                  "external_audio_tracks": [
                    { "id": "fr_vf", "label": "VF Laserdisc (FLAC)", "lang": "fr", "audio_file": "Akira_VF.flac", "offset_ms": 120 }
                  ]
                }
              ]
            }
          ]
        }
    """.trimIndent()

    private val builtInDbzCatalog = """
        {
          "schema_version": 1,
          "discs": [
            {
              "disc_id": "11111111111111111111111111111111",
              "volume_id": "DRAGONBALL_Z_18",
              "volume_number": 18,
              "title": "DBZ Vol. 18 (embarqué)",
              "episodes": []
            }
          ]
        }
    """.trimIndent()

    private val overrideDbzCatalog = """
        {
          "schema_version": 1,
          "discs": [
            {
              "disc_id": "11111111111111111111111111111111",
              "volume_id": "DRAGONBALL_Z_18",
              "volume_number": 18,
              "layout": "pony_canyon",
              "title": "DBZ Vol. 18 (utilisateur)",
              "episodes": []
            }
          ]
        }
    """.trimIndent()

    @Test fun `fusionne catalogue utilisateur générique et catalogue DBZ embarqué`() {
        val result = CatalogMerger.merge(
            listOf(
                CatalogMerger.CatalogSource("local:akira.catalog.json", userFilmCatalog, DvdCatalog.LAYOUT_GENERIC),
                CatalogMerger.CatalogSource("default_catalog.json", builtInDbzCatalog, DvdCatalog.LAYOUT_PONY_CANYON),
            ),
        )
        assertTrue(result.errors.isEmpty())
        assertEquals(2, result.loadedSources.size)
        val akira = result.catalog.findDisc("aabbccddeeff00112233445566778899", null)
        assertNotNull(akira)
        assertFalse("Un catalogue utilisateur est generic par défaut", akira!!.isPonyCanyon)
        assertNull(akira.volumeNumber)
        assertEquals("Akira_VF.flac", akira.resolveEpisode(1, 0L)?.externalAudioTracks?.first()?.audioFile)

        val dbz = result.catalog.findDisc(null, "DRAGONBALL_Z_18")
        assertNotNull(dbz)
        assertTrue("Le catalogue embarqué reste pony_canyon", dbz!!.isPonyCanyon)
        assertEquals(18, dbz.volumeNumber)
    }

    @Test fun `priorité au catalogue utilisateur en cas de doublon`() {
        val result = CatalogMerger.merge(
            listOf(
                CatalogMerger.CatalogSource("local:override.catalog.json", overrideDbzCatalog),
                CatalogMerger.CatalogSource("default_catalog.json", builtInDbzCatalog, DvdCatalog.LAYOUT_PONY_CANYON),
            ),
        )
        assertTrue(result.errors.isEmpty())
        assertEquals(1, result.catalog.discs.size)
        assertEquals("DBZ Vol. 18 (utilisateur)", result.catalog.discs.first().title)
        assertTrue(result.catalog.discs.first().isPonyCanyon)
    }

    @Test fun `catalogue invalide ou schéma inconnu ignoré sans bloquer les autres`() {
        val badSchema = """{ "schema_version": 99, "discs": [] }"""
        val result = CatalogMerger.merge(
            listOf(
                CatalogMerger.CatalogSource("local:broken.catalog.json", "{ not valid json"),
                CatalogMerger.CatalogSource("local:future.catalog.json", badSchema),
                CatalogMerger.CatalogSource("local:akira.catalog.json", userFilmCatalog),
            ),
        )
        assertEquals(2, result.errors.size)
        assertEquals(listOf("local:akira.catalog.json"), result.loadedSources)
        assertNotNull(result.catalog.findDisc(null, "AKIRA_JP_R2"))
    }

    @Test fun `noms de fichiers catalogue reconnus`() {
        assertTrue(CatalogMerger.isCatalogFileName("akira.catalog.json"))
        assertTrue(CatalogMerger.isCatalogFileName("SAINT_SEIYA.CATALOG.JSON"))
        assertTrue(CatalogMerger.isCatalogFileName("pony_canyon_catalog.json"))
        assertFalse(CatalogMerger.isCatalogFileName("notes.json"))
        assertEquals(DvdCatalog.LAYOUT_PONY_CANYON, CatalogMerger.defaultLayoutForFileName("pony_canyon_catalog.json"))
        assertEquals(DvdCatalog.LAYOUT_GENERIC, CatalogMerger.defaultLayoutForFileName("akira.catalog.json"))
    }
}
