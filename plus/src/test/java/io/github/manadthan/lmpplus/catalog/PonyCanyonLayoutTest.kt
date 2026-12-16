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
    fun `FEAT-021 - volumes de 5 épisodes (23-25) décalent la suite - Vol 42 = 244-249`() {
        assertEquals(121, PonyCanyonLayout.episodeNumber(21, 3))
        assertEquals(133, PonyCanyonLayout.episodeNumber(23, 3))
        assertEquals(137, PonyCanyonLayout.episodeNumber(23, 7))
        assertNull(PonyCanyonLayout.episodeNumber(23, 8))           // pas de 6e épisode
        assertEquals(143, PonyCanyonLayout.episodeNumber(25, 3))
        assertEquals(148, PonyCanyonLayout.episodeNumber(26, 3))
        assertEquals(244, PonyCanyonLayout.episodeNumber(42, 3))
        assertEquals(249, PonyCanyonLayout.episodeNumber(42, 8))
        assertEquals(291, PonyCanyonLayout.episodeNumber(49, 8))
        assertEquals(291, (1..49).sumOf { PonyCanyonLayout.episodesInVolume(it) })
    }

    @Test
    fun `FEAT-021 - Play All du Vol 42 commence à l'ép 244, Vol 24 compte 5 épisodes`() {
        val chapters = (0 until 32).map { it * 60_000L }
        assertEquals(244, PonyCanyonLayout.playAllEpisode(42, chapters, 0L)!!.episode)
        assertEquals(249, PonyCanyonLayout.playAllEpisode(42, chapters, 1_600_000L)!!.episode)
        val five = (0 until 27).map { it * 60_000L }
        val last = PonyCanyonLayout.playAllEpisode(24, five, 1_500_000L)!!
        assertEquals(142, last.episode)
        assertNull(last.titleEndMs)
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
    fun catalogWithOnlyVfKeepsDiscoveredJpTrack() {
        // Retour Tab S3, Vol. 42 ép. 246 : catalogue = VF seule, JP TV présente sur le Drive → les deux pistes proposées.
        val vfCat = ExternalAudioTrack("fr_vf", "Français (VF FLAC)", "fr", "DBZ_246_FR_dragon_box_synced_Team_Mirolo.flac", -20L)
        val vfCloud = ExternalAudioTrack("fr_vf", "Français (VF FLAC · cloud)", "fr", "VF/DBZ_246_FR_dragon_box_synced_Team_Mirolo.flac", -55L)
        val jpCloud = ExternalAudioTrack("jp_broadcast_tv", "Japonais Broadcast TV (FLAC · cloud)", "ja",
            "JP/DBZ 246 - Fuji - R2J DVD video synced - Team Mirolo.flac", -180L)
        val merged = CatalogRepository.mergeTracks(listOf(vfCat), emptyList(), listOf(vfCloud, jpCloud))
        assertEquals(listOf("fr_vf", "jp_broadcast_tv"), merged.map { it.id })
        assertEquals(vfCat, merged[0]) // la piste du catalogue (décalage calibré) l'emporte
        // Local avant cloud ; sans catalogue, découverte seule (comportement d'avant).
        val jpLocal = jpCloud.copy(label = "Japonais Broadcast TV (FLAC)", audioFile = "DBZ 246 - Fuji - R2J DVD video synced - Team Mirolo.flac")
        assertEquals(jpLocal, CatalogRepository.mergeTracks(listOf(vfCat), listOf(jpLocal), listOf(jpCloud))[1])
        assertEquals(listOf(vfCloud, jpCloud), CatalogRepository.mergeTracks(emptyList(), emptyList(), listOf(vfCloud, jpCloud)))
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
