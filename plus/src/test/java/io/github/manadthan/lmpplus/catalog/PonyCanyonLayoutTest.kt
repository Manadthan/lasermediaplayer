package io.github.manadthan.lmpplus.catalog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PonyCanyonLayoutTest {
    @Test
    fun titlesThreeToEightMapToEpisodes() {
        assertEquals(103, PonyCanyonLayout.episodeNumber(18, 3))
        assertEquals(108, PonyCanyonLayout.episodeNumber(18, 8))
        assertEquals(1, PonyCanyonLayout.episodeNumber(1, 3))
        assertNull(PonyCanyonLayout.episodeNumber(18, 1)) // Play All
        assertNull(PonyCanyonLayout.episodeNumber(18, 2)) // Marathon
        assertNull(PonyCanyonLayout.episodeNumber(18, 9))
    }

    @Test
    fun parsesVolumeNumberFromLabels() {
        assertEquals(18, PonyCanyonLayout.parseVolumeNumber("DRAGON_BALL_Z_18"))
        assertEquals(18, PonyCanyonLayout.parseVolumeNumber("Dragonball Z 18.iso"))
        assertEquals(7, PonyCanyonLayout.parseVolumeNumber("DBZ_VOL07"))
        assertNull(PonyCanyonLayout.parseVolumeNumber("DBZ"))
        assertNull(PonyCanyonLayout.parseVolumeNumber("DBZ_103"))
    }

    @Test
    fun matchesRealFlacFileNames() {
        val fr = "DBZ_103_FR_dragon_box_synced_Team_Mirolo.flac"
        val jp = "DBZ 103 - Fuji - R2J DVD video synced - HKB.flac"
        assertTrue(CatalogRepository.matchesEpisode(fr, 103))
        assertTrue(CatalogRepository.matchesEpisode(jp, 103))
        assertFalse(CatalogRepository.matchesEpisode(jp, 2))
        assertFalse(CatalogRepository.matchesEpisode(fr, 10))
        assertTrue(CatalogRepository.matchesEpisode("DBZ_001_FR.flac", 1))
        assertEquals("fr_vf", CatalogRepository.classifyTrack("Team_Mirolo_French/$fr"))
        assertEquals("jp_broadcast_tv", CatalogRepository.classifyTrack(jp))
    }

    @Test
    fun classifiesJpTracksSyncedByTeamMirolo() {
        // Les pistes JP portent aussi « Team Mirolo » (équipe de synchro, comme la VF) : retour RP6 ép. 104, JP introuvable.
        for (jp in listOf(
            "DBZ 104 - Ishikawa - R2J DVD video synced - Team Mirolo.flac",
            "DBZ 105 - Tokai - R2J DVD video synced - Team Mirolo.flac",
            "DBZ 002 - Fuji + Drama Cassette - R2J DVD video synced - Team Mirolo.flac",
            "DBZ 100 - Tokai - Ishikawa - R2J DVD video synced - Team Mirolo.flac",
            "DBZ 125 - NBS + Fuji - R2J DVD video synced - Team Mirolo.flac",
            "DBZ 229 - Big Box CD - R2J DVD video synced - Team Mirolo.flac",
            "JP/DBZ_104_broadcast.flac",
        )) assertEquals(jp, "jp_broadcast_tv", CatalogRepository.classifyTrack(jp))
        for (fr in listOf("DBZ_104_FR_dragon_box_synced_Team_Mirolo.flac", "VF/DBZ_104.flac", "DBZ 104 dragon box.flac"))
            assertEquals(fr, "fr_vf", CatalogRepository.classifyTrack(fr))
        assertTrue(CatalogRepository.matchesEpisode("DBZ 104 - Ishikawa - R2J DVD video synced - Team Mirolo.flac", 104))
        assertFalse(CatalogRepository.matchesEpisode("DBZ 104 - Ishikawa - R2J DVD video synced - Team Mirolo.flac", 2))
    }
}
