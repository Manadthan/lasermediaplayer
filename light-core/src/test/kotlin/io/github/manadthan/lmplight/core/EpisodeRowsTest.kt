package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.EpisodeMapping
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.stream.CloudFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Table en mémoire (préférences de l'appareil). */
class MemStore : KeyValueStore {
    val m = HashMap<String, String>()
    override fun get(key: String) = m[key]
    override fun put(key: String, value: String) { m[key] = value }
    override fun remove(key: String) { m.remove(key) }
}

/** FEAT-030d A2 — liste des épisodes du Vol. 18 : 103-108, pistes, sous-titres disponibles, « Reprise », « Vu ». */
class EpisodeRowsTest {
    private val pref = listOf("fr_vf", "jp_broadcast_tv")
    private val episodes = (0 until 6).map { EpisodeRef(103 + it, 3 + it) }
    private val chapters = EpisodeChapters(listOf(0, 109_109, 712_000, 1_352_685, 1_448_781), 1_479_979)
    private val flacs = (103..108).flatMap { e ->
        listOf(FlacFile("vf$e", "FLAC/VF/DBZ_${e}_FR.flac", 70_000_000)) + if (e <= 105) listOf(FlacFile("jp$e", "FLAC/JP/DBZ $e - Fuji - R2J.flac", 80_000_000)) else emptyList()
    }.filter { it.path != "FLAC/VF/DBZ_108_FR.flac" }
    private val subs = listOf("FLAC/DBZ_103_FR.srt", "FLAC/SUBTITLE/DBZ_103_EN.srt", "FLAC/SUBTITLE/DBZ_103_JA.srt",
        "FLAC/DBZ_1103_FR.srt", "FLAC/SUBTITLE/DBZ_104_JA.srt").map { CloudFile("k-$it", it, 100, null) }
    private val mapping103 = EpisodeMapping(103, 3, externalAudioTracks = listOf(
        ExternalAudioTrack("fr_vf", "Français (VF FLAC)", "fr", "DBZ_103_FR.flac", offsetMs = -30)))

    private fun tracksOf(e: EpisodeRef) = EpisodeTracks.forEpisode(e.episode, if (e.episode == 103) mapping103 else null, flacs, pref)

    @Test fun volume18Rows() {
        val kv = MemStore()
        val disc = "18181818181818181818181818181818"
        val resumes = ResumeStore(kv, disc)
        val watched = WatchedStore(kv, disc)
        resumes.save(104, 192_000, chapters, "jp_broadcast_tv")
        watched.update(103, 1_450_000, chapters)                  // regardé jusqu'à l'aperçu
        watched.update(105, 1_400_000, chapters)                  // pas encore l'aperçu
        val rows = EpisodeRows.build(episodes, ::tracksOf, subs, resumes, watched)
        assertEquals((103..108).toList(), rows.map { it.ref.episode })
        assertEquals("Épisode 103   —   Vu\nVF · JP · ST FR EN JA", rows[0].text)
        assertEquals("Épisode 104   —   Reprise 3:12\nVF · JP · ST JA", rows[1].text)
        assertEquals("Épisode 105\nVF · JP", rows[2].text)
        assertEquals("Épisode 106\nVF", rows[3].text)
        assertEquals("Épisode 108\naucune piste FLAC", rows[5].text)
        assertTrue(rows[0].tracks.first().fromCatalog)
        assertEquals("FLAC/DBZ_103_FR.srt", rows[0].subtitles["fr"]!!.path)
        assertFalse("DBZ_1103_FR n'est pas l'ép. 103", rows.any { r -> r.subtitles.values.any { "1103" in it.path } })
        assertNull(rows[2].status)
        assertFalse(watched.isWatched(105))
        // « Vu » et reprise propres au disque
        assertFalse(WatchedStore(kv, "autre").isWatched(103))
    }

    @Test fun watchedWhileResumeCleared() {
        // à l'aperçu, FEAT-030b efface le point de reprise ; « Vu » le remplace
        val kv = MemStore()
        val r = ResumeStore(kv, "d")
        val w = WatchedStore(kv, "d")
        r.save(103, 600_000, chapters, null)
        r.save(103, 1_449_000, chapters, null)
        w.update(103, 1_449_000, chapters)
        val row = EpisodeRows.build(episodes.take(1), ::tracksOf, emptyList(), r, w).single()
        assertEquals("Vu", row.status)
    }
}

/** FEAT-030d A4 — enchaînement : 103 → 104 (même piste, mêmes sous-titres) ; fin du 108 → liste ; « non » → liste. */
class NextEpisodeTest {
    private val episodes = (0 until 6).map { EpisodeRef(103 + it, 3 + it) }
    private fun t(id: String, ep: Int) = EpisodeTrack(ExternalAudioTrack(id, id, "x", "DBZ_$ep.flac"), FlacFile("$id$ep", "DBZ_${ep}_$id.flac", 1), false)
    private fun subs(vararg langs: String) = langs.associateWith { CloudFile("k$it", "DBZ_104_$it.srt", 1, null) }

    @Test fun chain() {
        val settings = LightSettings(MemStore())
        val next = NextEpisode.after(episodes[0], episodes, settings.autoplay, "jp_broadcast_tv", "fr")
        assertEquals(AfterEpisode.Next(episodes[1], "jp_broadcast_tv", "fr"), next)
        next as AfterEpisode.Next
        assertEquals("jp_broadcast_tv", NextEpisode.track(listOf(t("fr_vf", 104), t("jp_broadcast_tv", 104)), next, settings)!!.id)
        assertEquals("fr", NextEpisode.subtitle(subs("fr", "en"), next))
        // l'épisode suivant n'a pas la piste / la langue : règle des réglages, pas de sous-titres
        settings.trackPref = "fr_vf"
        assertEquals("fr_vf", NextEpisode.track(listOf(t("fr_vf", 104)), next, settings)!!.id)
        assertNull(NextEpisode.subtitle(subs("en"), next))
    }

    @Test fun endOfVolumeCancelDisabled() {
        assertEquals(AfterEpisode.ToList, NextEpisode.after(episodes[5], episodes, true, "fr_vf", null))   // fin du 108
        assertEquals(AfterEpisode.ToList, NextEpisode.after(episodes[0], episodes, false, "fr_vf", null))  // réglage « non »
        assertEquals(AfterEpisode.ToList, NextEpisode.after(EpisodeRef(1, 3), episodes, true, null, null))
        assertEquals(5, NextEpisode.COUNTDOWN_S)
        // « Annuler » sur la carte : l'appli revient à la liste (pas d'état gardé) — même décision que ToList
    }
}

/** FEAT-030d A5 — réglages : défauts, persistance, effet sur la piste et les sous-titres du prochain épisode. */
class LightSettingsTest {
    private fun t(id: String) = EpisodeTrack(ExternalAudioTrack(id, id, "x", "a.flac"), FlacFile(id, "$id.flac", 1), false)
    private val both = listOf(t("fr_vf"), t("jp_broadcast_tv"))
    private val allSubs = listOf("fr", "en", "ja").associateWith { CloudFile("k$it", "DBZ_103_$it.srt", 1, null) }

    @Test fun defaults() {
        val s = LightSettings(MemStore())
        assertNull(s.trackPref)
        assertNull(s.subtitleLang)                                   // Q6 : Aucun
        assertEquals(SubtitleSize.MEDIUM, s.subtitleSize)
        assertTrue(s.autoplay)                                       // Q5
        assertNull(s.flacFolder)                                     // = dossier des ISO
        assertEquals("fr_vf", s.startTrack(both, null)!!.id)         // ordre du catalogue
        assertNull(s.startSubtitle(allSubs))
    }

    /** FEAT-057 A1 — sous-titres : leur dossier, sinon celui des FLAC, sinon celui des ISO ; gardé au redémarrage. */
    @Test fun subtitleFolder() {
        val kv = MemStore()
        fun ids() = LightSettings(kv).let { it.flacFolderId("iso") to it.subtitleFolderId("iso") }
        assertNull(LightSettings(kv).subtitleFolder)
        assertEquals("iso" to "iso", ids())
        LightSettings(kv).flacFolder = DriveFolder("flac", "FLAC")
        assertEquals("réglage d'avant FEAT-057 inchangé", "flac" to "flac", ids())
        LightSettings(kv).subtitleFolder = DriveFolder("sub", "SUBTITLE")
        assertEquals("flac" to "sub", ids())
        assertEquals(DriveFolder("sub", "SUBTITLE"), LightSettings(kv).subtitleFolder)
        LightSettings(kv).flacFolder = null
        assertEquals("iso" to "sub", ids())
        LightSettings(kv).subtitleFolder = null
        assertEquals("iso" to "iso", ids())
    }

    /** Dossier des CD : gardé au redémarrage, sans effet sur les autres dossiers. */
    @Test fun cdFolder() {
        val kv = MemStore()
        assertNull(LightSettings(kv).cdFolder)
        LightSettings(kv).cdFolder = DriveFolder("cd", "CD")
        assertEquals(DriveFolder("cd", "CD"), LightSettings(kv).cdFolder)
        assertEquals("iso" to "iso", LightSettings(kv).let { it.flacFolderId("iso") to it.subtitleFolderId("iso") })
        LightSettings(kv).cdFolder = null
        assertNull(LightSettings(kv).cdFolder)
    }

    @Test fun persistenceAndEffect() {
        val kv = MemStore()
        LightSettings(kv).apply {
            trackPref = "jp_broadcast_tv"; subtitleLang = "ja"; subtitleSize = SubtitleSize.LARGE; autoplay = false
            flacFolder = DriveFolder("id-flac", "FLAC")
        }
        val s = LightSettings(kv)                                    // « redémarrage »
        assertEquals("jp_broadcast_tv", s.trackPref)
        assertEquals("ja", s.subtitleLang)
        assertEquals(SubtitleSize.LARGE, s.subtitleSize)
        assertFalse(s.autoplay)
        assertEquals(DriveFolder("id-flac", "FLAC"), s.flacFolder)
        assertEquals("jp_broadcast_tv", s.startTrack(both, null)!!.id)
        assertEquals("fr_vf", s.startTrack(both, ResumePoint(103, 60_000, "fr_vf"))!!.id)   // la reprise garde sa piste
        assertEquals("ja", s.startSubtitle(allSubs))
        assertNull(s.startSubtitle(allSubs - "ja"))
        // « Aucun » choisi : mémorisé comme tel
        s.subtitleLang = null
        assertNull(LightSettings(kv).subtitleLang)
        s.flacFolder = null
        assertNull(LightSettings(kv).flacFolder)
        // clé de FEAT-030b gardée
        assertEquals("jp_broadcast_tv", kv.m["track_pref"])
    }
}
