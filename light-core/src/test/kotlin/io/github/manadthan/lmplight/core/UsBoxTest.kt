package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** FEAT-062 A1-A7 — disques Dragon Box US : reconnaissance, leurres, épisodes, fichiers, accueil, disposition inattendue. */
class UsBoxTest {
    private val id = "c7950029fc10bea81fbbadb0469f76d1"
    private val store = MemStore()
    private val known = HashMap<String, KnownDisc>()
    private val chapters = EpisodeChapters(listOf(0L, 110_000L, 751_000L, 1_353_000L, 1_450_000L), 1_482_000L)
    private fun iso(name: String) = CloudIso(CloudObject(name, 7_000_000_000L, null), "$name.iso", null, null)
    private fun items(vararg names: String) = LightLibrary.build(names.map { iso(it) }) { known[it.key] }
    private fun arrange(vararg names: String) = SeriesShelf.arrange(items(*names), store)
    private val disc1 = UsBox.Disc(1, 1)

    // --- A1

    @Test fun a1Episodes() {
        val all = (1..7).flatMap { b -> (1..6).map { UsBox.Disc(b, it) } }
        assertEquals("291 épisodes, une seule fois, dans l'ordre", (1..291).toList(), all.flatMap { it.episodes })
        assertEquals((1..42).toList(), all.map { it.number })
        for ((d, e) in listOf(UsBox.Disc(3, 3) to 99..105, UsBox.Disc(4, 6) to 162..168, UsBox.Disc(5, 6) to 204..209,
            UsBox.Disc(6, 1) to 210..216, UsBox.Disc(6, 6) to 245..250, UsBox.Disc(7, 6) to 286..291)) assertEquals(e, d.episodes)
    }

    @Test fun a1Names() {
        for ((n, d) in listOf("DRAGON_BOX_S1_D1" to UsBox.Disc(1, 1), "Dragon Box S1 D1" to UsBox.Disc(1, 1), "dragon-box.s7-d06" to UsBox.Disc(7, 6),
            "DRAGON_BOX_S3_D6_c7950029" to UsBox.Disc(3, 6), "DRAGONBOX_S2D4" to UsBox.Disc(2, 4))) assertEquals(n, d, UsBox.find(n))
        for (n in listOf("DRAGON_BOX_S8_D1", "DRAGON_BOX_S1_D7", "DRAGON_BOX_S1_D10", "DRAGON_BOX", "DBZ_VOL_18", "DBGT_01", "DSSD10372",
            "Dragon Ball GT DVD Box 04", "SPIN_CITY_S1_D1", null)) assertNull(n, UsBox.find(n))
        assertNull(LightDisc.recognize(listOf("DRAGON_BOX_S1_D1"), 99))
        assertNull(LightLibrary.volumeOfName("DRAGON_BOX_S1_D1.iso"))
    }

    // --- A2, A3 : vraies tables du coffret 1, disque 1 (hors Git)

    @Test fun a2a3RealDisc() {
        val f = File(System.getenv("MEDIA_DIR") ?: "/home/user/lab-media", "us/DRAGON_BOX_S1_D1.entetes.iso")
        assumeTrue("en-têtes du disque US absents", f.isFile)
        FileByteSource(f).use { src ->
            val d = LightDisc.open(src, "quelconque.iso")
            assertEquals("Dragon Box S1 D1", d.label); assertEquals(id, d.discId)
            assertNull(d.volume); assertNull(d.gtDisc); assertNull(d.filmDisc); assertNull(d.usProblem)
            assertEquals(disc1, d.usDisc); assertFalse(d.known().plain)
            assertEquals("Dragon Box US, coffret 1, disque 1", d.shelfName)
            assertEquals(99, d.allTitles().size)
            val long = d.allTitles().filter { it.durationMs > UsBox.LONG_MS }.map { it.title }
            assertEquals(41, long.size); assertEquals(39, d.decoys.size); assertEquals(setOf(25, 26), long.toSet() - d.decoys)
            assertEquals("liste de secours sans leurre", listOf(4, 25, 26), d.genericTitles().map { it.title })
            assertEquals((1..7).toList(), d.episodes.map { it.number }); assertEquals(setOf(25), d.episodes.map { it.title }.toSet())
            val base = d.cells(d.episodes[0]).first().firstSector - 4368
            val starts = listOf(4368L, 513865L, 1018912L, 1527053L, 2028403L, 2534791L, 3041068L)
            val ends = listOf(511064L, 1016111L, 1524252L, 2025602L, 2531990L, 3038267L, 3543417L)
            d.episodes.forEachIndexed { i, e ->
                val cells = d.cells(e)
                assertEquals("générique, A, B, fin, aperçu", listOf(1, 2, 3, 4, 5), d.cellChapters(e))
                assertEquals(base + starts[i], cells.first().firstSector); assertEquals(base + ends[i], cells.last().lastSector)
                assertEquals(5, d.seekTables(e).size); assertEquals(5, d.cellRefs(e).size)
                val s = d.cellRefs(e).sumOf { (p, c) -> d.vts(11).pgcs[p - 1].cells[c - 1].durationMs } / 1000
                assertTrue("$s s", s in 1475..1490)
                assertEquals(listOf("en", "ja"), d.dvdAudioTracks(e).map { it.lang }); assertEquals(2, d.dvdSpuTracks(e).size)
            }
            // menu : titre 25 (5 chapitres par épisode), 26 (4), leurres et logos jamais
            assertEquals(3, d.usEpisodeAt(25, 11)?.number); assertEquals(3, d.usEpisodeAt(25, 14)?.number)
            assertEquals(3, d.usEpisodeAt(26, 9)?.number); assertEquals(1, d.usEpisodeAt(25, 0)?.number)
            for ((t, c) in listOf(1 to 1, 2 to 1, 14 to 1, 25 to 36, 25 to 99, 99 to 1)) assertNull("$t/$c", d.usEpisodeAt(t, c))
            println("FEAT-062 A2/A3 : ${d.shelfName}, ${d.decoys.size} leurres, " + d.episodes.joinToString { "${it.number}=T${it.title} ch.${it.chapters}" })
        }
    }

    // --- A4 : fichiers, catalogues, « vu »

    private fun flac(p: String) = FlacFile("k-$p", p, 100)
    private fun catalog(disc: String, ep: Int, offset: Int) = """{"schema_version":1,"discs":[{$disc,"title":"x","layout":"generic","episodes":[
        {"episode":$ep,"dvd_title":25,"external_audio_tracks":[{"id":"fr_vf","label":"VF","lang":"fr","audio_file":"DBZ_00${ep}_FR_x.flac","offset_ms":$offset}]}]}]}"""

    @Test fun a4Flacs() {
        val files = listOf("DBZ_001_FR_x.flac", "DBZ_003_FR_x.flac", "DBZ 003 - Ishikawa - R2J.flac").map(::flac)
        val embedded = File("../plus/src/main/assets/default_catalog.json").readText()
        fun tracks(n: Int, vararg cats: String) = EpisodeTracks.forRef(UsBox.refOf(UsBox.KEY_BASE + n),
            LightCatalog.merge(cats.mapIndexed { i, c -> "c$i.catalog.json" to c }, embedded).catalog, id, "Dragon Box S1 D1", null, files)
        for (n in 1..7) assertTrue("ép. $n sans catalogue du disque", tracks(n).isEmpty())
        val mine = catalog("\"disc_id\":\"$id\"", 3, -120)
        assertEquals(listOf("fr_vf" to -120L), tracks(3, mine).map { it.id to it.track.offsetMs.toLong() })
        assertTrue(tracks(1, mine).isEmpty())
        assertTrue("même étiquette, autre disque", tracks(3, catalog("\"disc_id\":\"abc\",\"volume_id\":\"Dragon Box S1 D1\"", 3, 5)).isEmpty())
        // volumes Pony Canyon inchangés : FLAC trouvés par leur nom
        assertEquals(2, EpisodeTracks.forRef(EpisodeRef(3, 5), LightCatalog.merge(emptyList(), null).catalog, "z", "DBZ_VOL_01", 1, files).size)
    }

    @Test fun a4SubtitlesAndSound() {
        val files = listOf("DBZ_003_FR.srt", "DBZ_1003_FR.srt", "DBGT_003_EN.srt", "DBZ_003_JA.srt").map { CloudFile("k-$it", it, 100, null) }
        assertEquals(mapOf("fr" to "DBZ_003_FR.srt", "ja" to "DBZ_003_JA.srt"),
            EpisodeSubtitles.forRef(UsBox.refOf(1003), "DRAGON_BOX_S1_D1.iso", files).mapValues { it.value.path })
        val dvd = listOf(DvdAudioTrack(0, 0x80, DvdAudioCodec.AC3, 6, "en"), DvdAudioTrack(1, 0x81, DvdAudioCodec.AC3, 1, "ja"))
        assertEquals("japonais au départ", FilmAudio(null, 1), FilmAudio.startDvd(dvd, null))
        assertEquals("anglais gardé (reprise, épisode suivant)", FilmAudio(null, 0), FilmAudio.startDvd(dvd, FilmAudio.idOf(dvd[0])))
        assertEquals("sans japonais", FilmAudio(null, 0), FilmAudio.startDvd(dvd.take(1), null))
        assertEquals("VF choisie avant, plus réglée", FilmAudio(null, 1), FilmAudio.startDvd(dvd, "fr_vf"))
    }

    @Test fun a4WatchedApart() {
        known["DRAGONBALL_Z_18"] = KnownDisc(18, "DBZ_VOL_18", "jp"); known["DRAGON_BOX_S3_D3"] = KnownDisc(null, "Dragon Box S3 D3", "us")
        WatchedStore(store, "jp").mark(103)
        fun p(n: String) = VolumeProgress.compute(items(n).single(), store)
        assertEquals(1, p("DRAGONBALL_Z_18").watchedCount); assertEquals(0, p("DRAGON_BOX_S3_D3").watchedCount)
        WatchedStore(store, "us").mark(UsBox.KEY_BASE + 104)
        assertEquals(1, p("DRAGONBALL_Z_18").watchedCount); assertEquals(VolumeProgress(1, 7, false), p("DRAGON_BOX_S3_D3"))
    }

    // --- A5 : accueil, suivi, recherche

    @Test fun a5Shelf() {
        val s = arrange("DRAGON_BOX_S3_D6", "DRAGON_BOX_S1_D2", "DRAGONBALL_Z_18", "DRAGON_BOX_S1_D1", "DSSD10372")
        val us = s.single { it.name == "Dragon Box US" }
        assertEquals(setOf("Dragon Box US", "Dragon Ball Z", MovieBox.SERIES), s.map { it.name }.toSet())
        assertEquals(listOf("Coffret 1, disque 1", "Coffret 1, disque 2", "Coffret 3, disque 6"), us.discs.map { it.label })
        assertEquals(listOf("ép. 1-7", "ép. 8-14", "ép. 120-126"), us.discs.map { it.detail })
        fun find(q: String) = SeriesShelf.search(s, q, LibraryFilter.ALL, { false }, { VolumeProgress.UNKNOWN }).map { it.second.isoKey }
        assertEquals(3, find("dragon box us").size); assertEquals(listOf("DRAGON_BOX_S3_D6"), find("us 122"))
        val folder = arrange("Coffrets US/DRAGON_BOX_S1_D1", "Coffrets US/DRAGON_BOX_S1_D2").single()
        assertEquals("Coffrets US", folder.name); assertEquals("Coffret 1, disque 1", folder.discs[0].label)
        SeriesStore(store).rename(us, "DBZ Funimation", DiscNaming.AUTO)
        assertEquals("DBZ Funimation", arrange("DRAGON_BOX_S7_D6").single().name)
    }

    @Test fun a5Progress() {
        known["DRAGON_BOX_S1_D1"] = KnownDisc(null, "Dragon Box S1 D1", id)
        val refs = UsBox.layout(disc1, listOf(title(25))).refs
        val watched = WatchedStore(store, id); val resumes = ResumeStore(store, id)
        fun progress() = VolumeProgress.compute(items("DRAGON_BOX_S1_D1").single(), store)
        assertEquals(VolumeProgress(0, 7, false), progress())
        watched.mark(refs[0].episode); resumes.save(refs[1].episode, 60_000, chapters, null)
        assertEquals(VolumeProgress(1, 7, true), progress())
        assertEquals("Épisode 2", ResumeShelf.build(items("DRAGON_BOX_S1_D1"), store).single().title)
        LightProgressBridge(store, "A").sync(object : io.github.manadthan.lmpplus.progress.ProgressRemote {
            var data: ByteArray? = null
            override fun read() = data
            override fun write(data: ByteArray) { this.data = data }
            override fun isWriteDenied(e: java.io.IOException) = false
        }, true, 1_000L)
        assertEquals("synchro sans effet", VolumeProgress(1, 7, true), progress())
        val rows = EpisodeRows.build(refs, { emptyList() }, emptyList(), resumes, watched, "x.iso")
        assertEquals(listOf("Épisode 1", "Épisode 2"), rows.take(2).map { it.title }); assertEquals("Vu", rows[0].status)
        assertEquals(2, (NextEpisode.after(refs[0], refs, true, null, null) as AfterEpisode.Next).ref.number)
        assertEquals(AfterEpisode.ToList, NextEpisode.after(refs[6], refs, true, null, null))
        assertEquals("Passer l'intro →", SkipSegmentRule.promptAt(5_000, chapters)?.label)
    }

    // --- A6 : dispositions inattendues (tables synthétiques)

    private var sector = 0L
    private fun cell(s: Double) = CellPlayback(0, 0, sector, sector + 9, sector + 10, (s * 1000).toLong()).also { sector += 100 }
    private fun episode(op: Double = 110.0, a: Double = 641.0, ed: Double = 97.0, next: Double? = 31.0) =
        listOf(List(8) { cell(0.69) } + cell(op), listOf(cell(a)), listOf(cell(602.0)), listOf(cell(ed))) + listOfNotNull(next?.let { listOf(cell(it)) })
    private fun title(n: Int, count: Int = 7, odd: () -> List<List<CellPlayback>> = { episode() }): UsBox.TitleCells {
        sector = 0
        return UsBox.TitleCells(n, (1..count).flatMap { if (it == 3) odd() else episode() } + listOf(listOf(cell(60.0)), listOf(cell(0.5))))
    }

    @Test fun a6Layout() {
        val good = title(25)
        val l = UsBox.layout(disc1, listOf(good))
        assertNull(l.problem); assertEquals((1..7).toList(), l.refs.map { it.number }); assertEquals(8, l.refs[2].skipCells); assertEquals(11..15, l.refs[2].chapters)
        // leurres : mêmes cellules, désordre ou répétition ; le n° du bon titre n'est pas supposé
        val swapped = UsBox.TitleCells(11, good.chapters.drop(5) + good.chapters.take(5))
        val twice = UsBox.TitleCells(12, good.chapters.take(5) + good.chapters)
        val short = title(40) { episode(next = null) }
        assertFalse(swapped.isComplete); assertFalse(twice.isComplete)
        assertEquals(60, UsBox.layout(disc1, listOf(swapped, twice, UsBox.TitleCells(60, good.chapters))).refs[0].title)
        fun bad(why: String, vararg t: UsBox.TitleCells, disc: UsBox.Disc = disc1) = UsBox.layout(disc, t.toList()).let {
            assertNotNull(why, it.problem); assertTrue(why, it.refs.isEmpty()); println("FEAT-062 A6 : $why → ${it.problem}") }
        bad("aperçu manquant", short)
        bad("générique faux", title(1) { episode(op = 60.0) }); bad("partie courte", title(1) { episode(a = 100.0) })
        bad("fin fausse", title(1) { episode(ed = 200.0) }); bad("épisode trop long", title(1) { episode(a = 1_500.0) })
        bad("épisode en moins", title(1, 6)); bad("épisode en trop", title(1, 7), disc = UsBox.Disc(5, 6))
        bad("aucun titre complet", swapped, twice); bad("aucun titre")
        assertNull("6 épisodes attendus", UsBox.layout(UsBox.Disc(5, 6), listOf(title(1, 6))).problem)
    }

    @Test fun a6PlainDisc() {
        known["DRAGON_BOX_S2_D1"] = KnownDisc.decode(KnownDisc(null, "Dragon Box S2 D1", "p", plain = true).encode())!!
        val item = items("DRAGON_BOX_S2_D1").single()
        assertTrue(item.generic); assertNull(item.us); assertEquals("DVD", item.subCaption)
    }

    // --- A7 : disque ouvert avant cette version

    @Test fun a7OldTitleResume() {
        known["DRAGON_BOX_S1_D1"] = KnownDisc(null, "Dragon Box S1 D1", id)
        val resumes = ResumeStore(store, id); val watched = WatchedStore(store, id)
        resumes.save(3, 600_000, chapters, null); watched.mark(3)
        LastPlayedStore(store).save(LastPlayed("DRAGON_BOX_S1_D1", "DRAGON_BOX_S1_D1.iso", null, id, 3, "Titre 3", 600_000, 1_477_000, null, 5))
        val item = items("DRAGON_BOX_S1_D1").single()
        assertEquals("reconnu sans rien effacer", 1..7, item.episodes)
        val refs = UsBox.layout(disc1, listOf(title(25))).refs
        assertTrue(refs.none { resumes.get(it.episode) != null || watched.isWatched(it.episode) })
        assertEquals(VolumeProgress(0, 7, false), VolumeProgress.compute(item, store))
        assertEquals("jamais un épisode", "Titre 3", ResumeShelf.build(listOf(item), store).single().title)
    }
}
