package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs

/**
 * FEAT-056 A1, A2, A3, A3b, A5, A6 — VF des films. Les vrais catalogues (dépôt privé du labo) sont lus dans
 * `$LMP_FILM_CATALOGS` et les vrais IFO dans `$LMP_FILM_DISCS` ; tests sautés sans eux. Le reste : noms inventés, même forme.
 */
class FilmTracksTest {
    private fun file(path: String) = FlacFile("k-$path", path, 1_000)

    private fun json(tracks: String, layout: String = "generic") = """{"schema_version":1,"layout":"$layout","discs":[{"disc_id":"AB12","volume_id":"FILMS_1",
        "layout":"$layout","title":"t","episodes":[{"episode":1004,"dvd_title":2,"external_audio_tracks":[$tracks]}]}]}"""
    private val vf = """{"id":"fr_vf","label":"VF","lang":"fr","audio_file":"Anime - Movie 04 - Titre (Synced).flac","offset_ms":-13697,
        "segment_offsets":[{"from_video_ms":20000,"offset_ms":-13650},{"from_video_ms":60000,"offset_ms":-15000}]}"""
    private fun catalog(vararg j: String) = LightCatalog.merge(j.mapIndexed { i, s -> "c$i.catalog.json" to s }, null).also { assertTrue(it.errors.toString(), it.errors.isEmpty()) }.catalog

    // --- A1 / S7 ---
    @Test fun a1ByDiscAndTitle() {
        val cat = catalog(json(vf))
        val movie = file("FLAC/Films/Anime - Movie 04 - Titre (Synced).flac")
        val files = listOf(file("FLAC/DBZ_002_FR.flac"), movie)
        for ((id, label) in listOf("ab12" to null, null to "films_1", "autre" to "FILMS_1")) {
            val t = FilmTracks.forTitle(cat, id, label, 2, files).single()
            assertEquals(movie, t.file); assertEquals("VF", t.shortLabel); assertTrue(t.film && t.fromCatalog)
        }
        assertTrue("bonus", FilmTracks.forTitle(cat, "AB12", null, 3, files).isEmpty())
        assertTrue("n° d'épisode du catalogue", FilmTracks.forTitle(cat, "AB12", null, 1004, files).isEmpty())
        assertTrue("autre disque", FilmTracks.forTitle(cat, "CD34", "FILMS_2", 2, files).isEmpty())
        assertTrue("sans catalogue", FilmTracks.forTitle(DvdCatalog(), "AB12", "FILMS_1", 2, files).isEmpty())
        val missing = ArrayList<String>()
        assertTrue("FLAC absent, jamais remplacé par un épisode", FilmTracks.forTitle(cat, "AB12", null, 2, files.take(1), missing::add).isEmpty())
        assertEquals(listOf("Anime - Movie 04 - Titre (Synced).flac"), missing)
    }

    // --- A2 / S6 ---
    @Test fun a2MovieFilesAreNoEpisode() {
        val movies = (1..13).map { file("F/Dragon Box/DBZ - Movie %02d - Titre (Synced VF).flac".format(it)) }
        val episodes = (1..13).map { file("F/DBZ_%03d_FR_dragon_box_synced.flac".format(it)) }
        for (n in 1..13) {
            assertTrue("ép. $n", EpisodeTracks.forEpisode(n, null, movies, emptyList()).isEmpty())
            assertEquals(episodes[n - 1], EpisodeTracks.forEpisode(n, null, movies + episodes, emptyList()).single().file)
            assertFalse(FilmTracks.ownsFile(episodes[n - 1].name))
        }
        assertFalse(FilmTracks.ownsFile("DBZ 104 - Ishikawa - R2J DVD video synced - Team.flac"))
    }

    // --- A3 / A3b : horloge avec silences ---
    private fun check(t: EpisodeTrack, durationMs: Long) {
        val map = t.timeMap()
        val off = { ms: Long -> t.track.effectiveOffsetMs(ms) }
        // hors silence : image ↔ FLAC du catalogue ; dans un silence : FLAC arrêté
        var v = 0L
        while (v < durationMs) {
            val clock = map.toFlacUs(v * 1000)
            val s = map.silences.firstOrNull { clock >= it.clockUs && clock < it.endUs }
            if (s != null) assertEquals(s.flacUs, map.fileUs(clock))
            // juste avant un silence, une image peut déjà y être si un petit palier avance : jamais ici
            else assertEquals("image $v ms", (v + off(v)).coerceAtLeast(0) * 1000, map.fileUs(clock))
            val nearStep = map.steps.any { (from, d) -> v in (from - abs(d) - 1)..(from + abs(d) + 1) }
            if (!nearStep) assertEquals("aller-retour $v ms", v, map.toVideoMs(map.flacMs(v)))
            v += 37
        }
        // le FLAC est lu une seule fois, dans l'ordre, sauf petits paliers : l'horloge fichier ne recule jamais
        var prev = -1L
        var c = 0L
        while (c < durationMs * 1000) { val f = map.fileUs(c); assertTrue(f >= prev); prev = f; c += 7_001 }
    }

    private fun shown(map: FlacTimeMap, durationMs: Long): List<Triple<Long, Long, Boolean>> {
        val out = ArrayList<Triple<Long, Long, Boolean>>()
        val s = FrameScheduler(map, FrameSkips())
        s.onDecision = { v, ts, show -> out += Triple(v, ts, show) }
        var t = 0L; var i = 0
        while (t < durationMs * 1000) { val d = if (i++ % 2 == 0) 50_050L else 33_367L; s.onFrame(t, d); t += d }
        s.flush()
        return out
    }

    /** Aucune image sautée ni prolongée hors des petits paliers (≤ 300 ms) ; [until] : fin de la fenêtre. */
    private fun checkFrames(map: FlacTimeMap, durationMs: Long) {
        val small = map.steps.filter { it.second >= -FlacTimeMap.SILENCE_MIN_MS }.map { it.first * 1000 }
        shown(map, durationMs).zipWithNext().forEach { (a, b) ->
            if (small.none { b.first in (it - 1)..(it + 500_000) }) {
                assertTrue("image ${b.first} µs sautée", b.third)
                assertEquals("durée à ${a.first}", b.first - a.first, b.second - a.second)
            }
        }
    }

    @Test fun a3LeadAndMiddleSilence() {
        val t = FilmTracks.forTitle(catalog(json(vf)), "AB12", null, 2, listOf(file("Anime - Movie 04 - Titre (Synced).flac"))).single()
        val map = t.timeMap()
        assertEquals(listOf(FlacTimeMap.Silence(0, 0, 13_697_000), FlacTimeMap.Silence(46_350_000, 60_047_000, 1_350_000)), map.silences)
        for (v in listOf(0L, 5_000L, 13_696L)) { assertEquals(v, map.flacMs(v)); assertEquals(0L, map.fileUs(v * 1000)) }
        check(t, 120_000); checkFrames(map, 120_000)
        assertEquals("durée affichée", 120_000L, map.toVideoMs(map.flacMs(120_000)))
        // épisodes : rien ne change, même avec les mêmes décalages
        val episode = FlacTimeMap(t.track)
        assertTrue(episode.silences.isEmpty()); assertEquals(0L, episode.flacMs(5_000)); assertEquals(5_000L, episode.fileUs(5_000))
    }

    @Test fun realCatalogs() {
        val dir = System.getenv("LMP_FILM_CATALOGS")?.let(::File)?.takeIf { it.isDirectory }
        assumeTrue("LMP_FILM_CATALOGS absent", dir != null)
        val sources = dir!!.listFiles { f -> f.name.matches(Regex("DSSD.*\\.catalog\\.json")) }!!.sortedBy { it.name }.map { it.name to it.readText() }
        assumeTrue("aucun catalogue de films", sources.isNotEmpty())
        val cat = catalog(*sources.map { it.second }.toTypedArray())
        val names = cat.discs.flatMap { it.episodes }.sortedBy { it.episode }.map { it.externalAudioTracks.single().audioFile }
        assertEquals(13, names.size)
        val files = names.map { file("FLAC/$it") }
        val discs = System.getenv("LMP_FILM_DISCS")?.let(::File)?.takeIf { it.isDirectory }
        val lines = ArrayList<String>()
        for (disc in cat.discs) {
            // A1 : disque ouvert depuis ses vrais IFO
            val iso = discs?.listFiles { f -> f.name.startsWith(disc.volumeId ?: "?") }?.firstOrNull()
            val opened = iso?.let { LightDisc.open(FileByteSource(it)) }
            if (opened != null) {
                assertEquals(disc.discId!!.lowercase(), opened.discId.lowercase())
                for (g in opened.allTitles()) assertEquals("${disc.volumeId} T${g.title}", disc.episodes.any { it.dvdTitle == g.title },
                    FilmTracks.forTitle(cat, opened.discId, opened.label, g.title, files).isNotEmpty())
            }
            for (e in disc.episodes) {
                val t = FilmTracks.forTitle(cat, disc.discId, disc.volumeId, e.dvdTitle, files).single()
                assertEquals(names[e.episode - 1001], t.file.name)
                val duration = opened?.allTitles()?.first { it.title == e.dvdTitle }?.durationMs ?: 3_000_000
                check(t, duration); checkFrames(t.timeMap(), duration)
                lines += "${e.episode - 1000}:" + t.timeMap().silences.joinToString("+") { "${it.lengthUs / 1000}" }.ifEmpty { "-" }
            }
        }
        // A3b : silences attendus, et aucun autre
        assertEquals("1:- 2:1416+1029+1098 3:734+452+578 4:13697 5:411 6:13980 7:11847 8:6841 9:- 10:- 11:- 12:- 13:-",
            lines.sortedBy { it.substringBefore(':').toInt() }.joinToString(" "))
        // A2 : vrais noms
        for (n in 1..13) assertTrue("ép. $n", EpisodeTracks.forEpisode(n, null, files, emptyList()).isEmpty())
        println("FEAT-056 : 13 films, IFO réels : ${discs != null}, silences (ms) ${lines.joinToString(" ")}")
    }

    // --- A5 / S2 / S4 / Q2 ---
    private fun dvd(id: Int, lang: String) = DvdAudioTrack(0, id, DvdAudioCodec.AC3, 2, lang)
    @Test fun a5StartTrack() {
        val t = EpisodeTrack(io.github.manadthan.lmpplus.catalog.ExternalAudioTrack("fr_vf", "VF", "fr", "a.flac"), file("a.flac"), true, film = true)
        val d = listOf(dvd(0x81, "en"), dvd(0x80, "ja"))
        fun start(resume: String?, pref: String?) = FilmAudio.start(listOf(t), d, resume?.let { ResumePoint(1, 60_000, it) }, pref)
        assertEquals(FilmAudio(t, 0), start(null, null))
        assertEquals(FilmAudio(t, 0), start(null, "fr_vf"))
        assertEquals(FilmAudio(null, 1), start(null, "jp_broadcast_tv"))
        assertEquals("reprise en japonais", FilmAudio(null, 1), start(FilmAudio.idOf(d[1]), "fr_vf"))
        assertEquals("reprise en VF", FilmAudio(t, 0), start("fr_vf", "jp_broadcast_tv"))
        assertEquals("piste du DVD disparue", FilmAudio(t, 0), start("dvd:9", null))
        assertNull(FilmAudio.start(emptyList(), d, null as String?, null).track)
    }

    // --- A6 / S5 ---
    @Test fun a6OfflineList() {
        val refs = listOf(1, 2, 3).map { EpisodeRef(it, it, generic = true) }
        val cat = catalog(json(vf))
        val flacs = listOf(file("F/Anime - Movie 04 - Titre (Synced).flac"), file("F/DBZ_004_FR.flac"))
        val srt = CloudFile("s", "F/FILMS_T02_FR.srt", 5, null)
        val c = CloudFile("c", "F/FILMS.catalog.json", 7, null)
        val list = OfflineFiles.list(refs, { FilmTracks.forTitle(cat, "AB12", null, it.title, flacs) }, { listOf(srt) }, listOf(c, c))
        assertEquals(listOf("FILMS_T02_FR.srt", "Anime - Movie 04 - Titre (Synced).flac", "FILMS.catalog.json"), list.map { it.name })
    }

    // --- S3 bis : bords des silences ---
    @Test fun edges() {
        val e = SilenceEdges(48_000, 1)
        val a = ShortArray(4096) { 10_000 }; val z = ShortArray(4096); val b = ShortArray(4096) { -8_000 }
        e.process(a); e.process(z); e.process(b)
        assertTrue(a.all { it.toInt() == 10_000 })
        val all = a + z + b
        assertTrue("saut max", all.toList().zipWithNext().maxOf { (x, y) -> abs(x - y) } <= 60)
        assertTrue(z.drop(240).all { it.toInt() == 0 }); assertTrue(b.drop(240).all { it.toInt() == -8_000 })
        // passages par zéro et courts zéros : inchangés
        val s = ShortArray(4096) { if (it % 7 < 3) 0 else (it % 100 - 50).toShort() }
        val copy = s.copyOf(); e.process(s); assertTrue(s contentEquals copy)
    }
}
