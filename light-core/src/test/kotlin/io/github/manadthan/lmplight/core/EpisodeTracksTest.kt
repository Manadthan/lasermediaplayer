package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.EpisodeMapping
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.catalog.TrackRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-030b A4 — pistes de l'épisode : catalogue seul, nom seul, les deux, aucune ; ordre ; préférence ; = Plus. */
class EpisodeTracksTest {
    private val pref = listOf("fr_vf", "jp_broadcast_tv", "dvd_original")
    private val vfCat = ExternalAudioTrack("fr_vf", "Français (VF FLAC)", "fr", "DBZ_103_FR_dragon_box_synced_Team_Mirolo.flac", offsetMs = -30)
    private val jpCat = ExternalAudioTrack("jp_broadcast_tv", "Japonais Broadcast TV (FLAC)", "ja", "DBZ 103 - Fuji - R2J DVD video synced - HKB.flac", offsetMs = -30)
    private val mapping = EpisodeMapping(103, 3, externalAudioTracks = listOf(jpCat, vfCat))
    private val vfFile = FlacFile("id-vf", "VF/DBZ_103_FR_dragon_box_synced_Team_Mirolo.flac", 73_000_000)
    private val jpFile = FlacFile("id-jp", "JP/DBZ 103 - Fuji - R2J DVD video synced - HKB.flac", 80_000_000)
    private val other = listOf(FlacFile("x1", "VF/DBZ_1103_FR.flac", 1), FlacFile("x2", "VF/DBZ_104_FR.flac", 1),
        FlacFile("x3", "JP/DBZ 10 - R2J.flac", 1))

    @Test fun catalogOnly() {
        // fichiers renommés : le catalogue ne trouve que la VF, la recherche par nom rien de plus
        val t = EpisodeTracks.forEpisode(103, mapping, listOf(vfFile) + other, pref)
        assertEquals(listOf("fr_vf"), t.map { it.id })
        assertEquals(-30L, t[0].track.offsetMs)
        assertTrue(t[0].fromCatalog)
    }

    @Test fun nameOnly() {
        val t = EpisodeTracks.forEpisode(103, null, other + listOf(jpFile, vfFile), pref)
        assertEquals(listOf("fr_vf", "jp_broadcast_tv"), t.map { it.id })
        assertEquals(0L, t[0].track.offsetMs)                       // Q2 : décalage 0, signalé au journal
        assertFalse(t[0].fromCatalog)
        assertEquals(jpFile, t[1].file)
        assertFalse("DBZ_1103 n'est pas l'ép. 103", t.any { it.file.path.contains("1103") })
    }

    @Test fun both() {
        // catalogue VF seul (Vol. 21 / 42) + JP trouvée par son nom
        val t = EpisodeTracks.forEpisode(103, mapping.copy(externalAudioTracks = listOf(vfCat)), listOf(vfFile, jpFile), pref)
        assertEquals(listOf("fr_vf", "jp_broadcast_tv"), t.map { it.id })
        assertTrue(t[0].fromCatalog); assertFalse(t[1].fromCatalog)
        // catalogue complet : les réglages du catalogue l'emportent sur la découverte
        val full = EpisodeTracks.forEpisode(103, mapping, listOf(jpFile, vfFile), pref)
        assertEquals(listOf("fr_vf", "jp_broadcast_tv"), full.map { it.id })
        assertTrue(full.all { it.fromCatalog })
        assertEquals("JP TV", full[1].shortLabel)
    }

    @Test fun none() {
        assertTrue(EpisodeTracks.forEpisode(103, mapping, other, pref).isEmpty())
        assertNull(EpisodeTracks.choose(emptyList(), "fr_vf"))
    }

    @Test fun preferenceAndChoice() {
        val t = EpisodeTracks.forEpisode(103, mapping, listOf(jpFile, vfFile), pref)
        assertEquals("fr_vf", EpisodeTracks.choose(t, null)!!.id)               // S1 : 1re de default_track_preference
        assertEquals("jp_broadcast_tv", EpisodeTracks.choose(t, "jp_broadcast_tv")!!.id)  // S2 : dernier choix (Q5)
        assertEquals("fr_vf", EpisodeTracks.choose(t, "dvd_original")!!.id)
        val jpFirst = EpisodeTracks.forEpisode(103, mapping, listOf(jpFile, vfFile), listOf("jp_broadcast_tv", "fr_vf"))
        assertEquals("jp_broadcast_tv", jpFirst.first().id)
        // une seule piste présente → seule proposée
        assertEquals(listOf("jp_broadcast_tv"), EpisodeTracks.forEpisode(103, mapping, listOf(jpFile), pref).map { it.id })
    }

    @Test fun sameAsPlusMerge() {
        val discovered = listOf(ExternalAudioTrack("fr_vf", "x", "fr", vfFile.path), ExternalAudioTrack("jp_broadcast_tv", "y", "ja", jpFile.path))
        for (cat in listOf(emptyList(), listOf(vfCat), listOf(jpCat, vfCat))) {
            val m = mapping.copy(externalAudioTracks = cat)
            val light = EpisodeTracks.forEpisode(103, m, listOf(vfFile, jpFile), pref).map { it.id }.toSet()
            val plus = TrackRules.mergeTracks(cat, emptyList(), discovered).map { it.id }.toSet()
            assertEquals(plus, light)
            // catalogue d'abord, réglages du catalogue gardés
            for (c in cat) assertEquals(c, EpisodeTracks.forEpisode(103, m, listOf(vfFile, jpFile), pref).first { it.id == c.id }.track)
        }
    }
}
