package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.progress.ProgressRemote
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.IOException

/** FEAT-052 A1-A6 — disques Dragon Ball GT : reconnaissance, fichiers, accueil, disposition inattendue, progression. */
class GtBoxTest {
    private class MemStore : KeyValueStore {
        val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    private class Remote(var data: ByteArray? = null) : ProgressRemote {
        override fun read(): ByteArray? = data
        override fun write(data: ByteArray) { this.data = data }
        override fun isWriteDenied(e: IOException) = false
    }

    private val store = MemStore()
    private val known = HashMap<String, KnownDisc>()
    private val chapters = EpisodeChapters(listOf(0L, 108_000L, 713_000L, 1_349_000L, 1_446_000L), 1_477_000L)
    private fun iso(name: String) = CloudIso(CloudObject(name, 7_000_000_000L, null), "$name.iso", null, null)
    private fun items(vararg names: String) = LightLibrary.build(names.map { iso(it) }) { known[it.key] }
    private fun arrange(vararg names: String) = SeriesShelf.arrange(items(*names), store)
    private fun title(n: Int, chapters: Int = 6, ms: Long = 1_477_000L) = GenericTitle(n, chapters, ms, emptyList(), 4f / 3f, false)

    // --- A1

    @Test fun a1EpisodesAndTitles() {
        val refs = (1..12).flatMap { d -> GtBox.refs(d).map { d to it } }
        assertEquals("64 épisodes, une seule fois, dans l'ordre", (1..64).toList(), refs.map { it.second.number })
        val spec = listOf(1..6, 7..12, 13..18, 19..24, 25..30, 31..36, 37..42, 43..48, 49..54, 55..59, 60..64)
        assertEquals(spec, (1..11).map { GtBox.episodes(it) })
        assertTrue(GtBox.refs(12).isEmpty())
        assertEquals(listOf(3, 4, 5, 6, 7, 8), GtBox.refs(4).map { it.title })
        assertEquals(listOf(3, 4, 5, 6, 7), GtBox.refs(11).map { it.title })
        assertEquals(64, (1..64).mapNotNull(GtBox::titleOf).toSet().size)
        assertNull(GtBox.titleOf(0)); assertNull(GtBox.titleOf(65))
        val five = GtBox.refs(1)[4]
        assertEquals("Épisode 5", five.label)
        assertEquals("Épisode 5 — " + GtBox.titleOf(5), five.fullLabel)
        assertEquals("Épisode 5", EpisodeRef(5, 7).fullLabel)       // DBZ : pas de titre
    }

    /** FEAT-084 S7 — `DBGT_SP` : disque 12, dans le coffret, avec l'image nommée `DBGT_12-disc`. */
    @Test fun f084SpecialDiscIsTwelve() {
        val store = object : KeyValueStore { override fun get(key: String): String? = null; override fun put(key: String, value: String) = Unit; override fun remove(key: String) = Unit; override fun keys() = emptySet<String>() }
        val box = BoxShelf.mark(arrange("DBGT_SP", "DBGT_11", "DBGT_01"), store) { null }.single()
        assertEquals(listOf("Disque 1", "Disque 11", "Disque 12 — bonus"), box.discs.map { it.label })
        assertEquals("téléfilm et bonus", box.discs.last().detail)
        assertEquals(listOf(1, 11, 12), box.discs.map { it.box?.number })
        val images = listOf(CloudFile("a", "GT/DBGT_12-disc.png", 5, null), CloudFile("b", "GT/DBGT_01-disc.png", 5, null))
        assertEquals("a", BackCover.find(images, "GT/DBGT_SP.iso", "", null, BoxImage.DISK)?.key)
        assertEquals("a", BackCover.find(images, "DBGT_12.iso", "", null, BoxImage.DISK)?.key)
    }

    @Test fun a1Names() {
        for ((name, disc) in listOf("DBGT_01" to 1, "dbgt-7" to 7, "DBGT12" to 12, "DRAGON_BALL_GT_02" to 2, "Dragon Ball GT 02" to 2,
            "Dragonball GT - Vol. 10" to 10, "DRAGON.BALL.GT.DISC.03" to 3, "Dragon Ball GT DVD Box 04" to 4,
            "DBGT_SP" to 12, "dbgt special" to 12, "Dragon Ball GT DVD Box SP" to 12)) assertEquals(name, disc, GtBox.discOf(name))
        for (name in listOf("DBGT", "DBGT_00", "DBGT_13", "DBGT_123", "DBZ_VOL_01", "DRAGON_BALL_Z_1", "XDBGT_01", "DBGT_SPIN", "DBGT_SP2", "Dragon Ball GTX 1", "GT_01", null))
            assertNull(name, GtBox.discOf(name))
        // jamais un volume DBZ, même sans n° de disque valable
        for (l in listOf("DRAGON_BALL_GT_02", "Dragon Ball GT 18", "DBGT_01")) {
            assertNull(l, LightDisc.recognize(listOf(l), 8)); assertNull(l, LightLibrary.volumeOfName("$l.iso"))
        }
    }

    // --- A2 : vrais en-têtes du disque 1 (hors Git)

    @Test fun a2RealDisc() {
        val f = File(System.getenv("MEDIA_DIR") ?: "${System.getProperty("user.home")}/lab-media", "gt/DBGT_01.entetes.iso")
            .let { if (it.isFile) it else File("/home/user/lab-media/gt/DBGT_01.entetes.iso") }
        assumeTrue("en-têtes du disque GT 1 absents", f.isFile)
        FileByteSource(f).use { src ->
            val d = LightDisc.open(src, "quelconque.iso")
            assertEquals("DBGT_01", d.label)
            assertNull(d.volume); assertNull(d.gtProblem); assertEquals(1, d.gtDisc)
            assertEquals("Dragon Ball GT, disque 1", d.shelfName)
            assertEquals((1..6).toList(), d.episodes.map { it.number })
            assertEquals((3..8).toList(), d.episodes.map { it.title })
            val t = d.allTitles().associateBy { it.title }
            for (e in d.episodes) {
                assertEquals("24 min 37", 1477, (t.getValue(e.title).durationMs / 1000).toInt())
                assertEquals("OP, A, B, ED, aperçu (fin comprise)", listOf(1, 2, 3, 4, 5, 5), d.cellChapters(e))
                assertEquals(6, d.cells(e).size)
                assertTrue(d.dvdAudioTracks(e).any { it.codec.supported })
            }
            assertEquals("35359fbea54053b7f4b7468b3bdd8e1f", d.discId)
            assertFalse(d.known().plain)
            println("FEAT-052 A2 : ${d.shelfName}, ${d.episodes.size} épisodes, " + d.episodes.joinToString { "${it.number}=T${it.title}" })
        }
    }

    // --- A3 : fichiers de DBZ et de GT mélangés

    private fun sub(p: String) = CloudFile("k-$p", p, 100, null)
    private fun flac(p: String) = FlacFile("k-$p", p, 100)

    @Test fun a3Subtitles() {
        val files = listOf("DBZ_005_FR.srt", "DBZ_005_EN.srt", "S/DBGT_005_FR.srt", "S/DBGT_01_T07_FR.srt", "S/DBGT_01_T07_JA.srt",
            "S/DBGT_01_T03_EN.srt", "DBGT_050_EN.srt", "DBGT_02_T07_EN.srt").map(::sub)
        val five = GtBox.refs(1)[4]
        assertEquals("l'épisode avant le titre, langue par langue", mapOf("fr" to "S/DBGT_005_FR.srt", "ja" to "S/DBGT_01_T07_JA.srt"),
            EpisodeSubtitles.forRef(five, "GT/DBGT_01.iso", files).mapValues { it.value.path })
        assertEquals(listOf("en"), EpisodeSubtitles.forRef(GtBox.refs(1)[0], "DBGT_01.iso", files).keys.toList())
        assertEquals(mapOf("fr" to "DBZ_005_FR.srt", "en" to "DBZ_005_EN.srt"),
            EpisodeSubtitles.forRef(EpisodeRef(5, 7), "DBZ_01.iso", files).mapValues { it.value.path })
        assertTrue(EpisodeSubtitles.forEpisode(50, files).isEmpty())
        for (e in 1..64) assertTrue("DBZ $e", EpisodeSubtitles.forEpisode(e, files).values.none { "DBGT" in it.path })
    }

    @Test fun a3Flacs() {
        val files = listOf("DBZ_005_FR_dragon_box.flac", "DBZ 005 - Ishikawa - R2J.flac", "GT/DBGT_005_FR_v2.flac", "Dragon Ball GT 012 - R2J.flac",
            "DBGT_02_T05_FR.flac").map(::flac)
        val pref = listOf("fr_vf", "jp_broadcast_tv")
        fun gt(e: Int) = EpisodeTracks.forEpisode(e, null, files, pref, gt = true).map { it.file.name }
        fun dbz(e: Int) = EpisodeTracks.forEpisode(e, null, files, pref).map { it.file.name }
        assertEquals(listOf(files[2].name), gt(5))
        assertEquals(listOf(files[3].name), gt(12))
        assertEquals("« v2 » et « 02 » du disque ne sont pas l'épisode 2", emptyList<String>(), gt(2))
        assertEquals(listOf(files[0].name, files[1].name), dbz(5))
        for (e in listOf(1, 2, 12)) assertEquals(emptyList<String>(), dbz(e))
    }

    @Test fun a3DbzCatalogNeverApplies() {
        val json = File("../plus/src/main/assets/default_catalog.json").readText()
        val catalog: DvdCatalog = LightCatalog.merge(emptyList(), json).catalog
        assertNotNull(LightCatalog.mapping(catalog, null, null, 1, 1))
        for (e in GtBox.refs(1)) assertNull(LightCatalog.mapping(catalog, "35359fbea54053b7f4b7468b3bdd8e1f", "DBGT_01", null, e.number))
    }

    // --- A4 : accueil, suivi, recherche

    @Test fun a4Shelf() {
        val s = arrange("DBGT_12", "DBGT_02", "DRAGONBALL_Z_18", "DBGT_01", "Dragon Ball GT 10")
        assertEquals(listOf("Dragon Ball GT", "Dragon Ball Z"), s.map { it.name })
        assertEquals(listOf("Disque 1", "Disque 2", "Disque 10", "Disque 12 — bonus"), s[0].discs.map { it.label })
        assertEquals(listOf("ép. 1-6", "ép. 7-12", "ép. 55-59", "téléfilm et bonus"), s[0].discs.map { it.detail })
        assertEquals(listOf("Vol. 18"), s[1].discs.map { it.label })
        assertEquals("un seul disque suffit", listOf("Dragon Ball GT"), arrange("DBGT_03").map { it.name })
        val folder = arrange("Coffret GT/DBGT_01", "Coffret GT/DBGT_02").single()
        assertEquals("Coffret GT" to listOf("Disque 1", "Disque 2"), folder.name to folder.discs.map { it.label })
        SeriesStore(store).rename(folder, "GT", DiscNaming.AUTO)
        assertEquals("GT", arrange("Coffret GT/DBGT_01", "Coffret GT/DBGT_02", "Coffret GT/DBGT_03").single().name)
    }

    @Test fun a4Search() {
        val names = (1..12).map { "DBGT_%02d".format(it) }.toTypedArray() + arrayOf("DRAGONBALL_Z_07", "DRAGONBALL_Z_40")
        val series = arrange(*names)
        fun find(q: String) = SeriesShelf.search(series, q, LibraryFilter.ALL, { false }, { VolumeProgress.UNKNOWN }).map { it.second.isoKey }
        assertEquals(12, find("gt").size)
        assertEquals(listOf("DBGT_07"), find("gt 40"))
    }

    @Test fun a4Progress() {
        known["DBGT_01"] = KnownDisc(null, "DBGT_01", "35359fbea54053b7f4b7468b3bdd8e1f")
        val refs = GtBox.refs(1)
        val watched = WatchedStore(store, "35359fbea54053b7f4b7468b3bdd8e1f"); val resumes = ResumeStore(store, "35359fbea54053b7f4b7468b3bdd8e1f")
        fun progress() = VolumeProgress.compute(items("DBGT_01").single(), store)
        assertTrue(progress().isUnwatched); assertEquals(6, progress().totalCount)
        watched.mark(refs[0].episode); resumes.save(refs[1].episode, 60_000, chapters, null)
        assertEquals(VolumeProgress(1, 6, true), progress())
        refs.forEach { watched.mark(it.episode) }
        assertTrue(progress().isComplete)
        val rows = EpisodeRows.build(refs, { emptyList() }, emptyList(), resumes, watched, "DBGT_01.iso")
        assertEquals("Épisode 2 — " + GtBox.titleOf(2), rows[1].title)
        assertEquals("Reprise 1:00", rows[1].status); assertEquals("Vu", rows[5].status)
        assertEquals(2, (NextEpisode.after(refs[0], refs, true, null, null) as AfterEpisode.Next).ref.number)
        assertEquals(AfterEpisode.ToList, NextEpisode.after(refs[5], refs, true, null, null))
    }

    /** FEAT-058 — un épisode qui a une VF garde le japonais du DVD : au choix, à la reprise, à l'épisode suivant, en préférence. */
    @Test fun dvdAudioBesideFlac() {
        val files = listOf(FlacFile("k", "FLAC/GT/DBGT_013_FR_dragon_box_synced_ADN.flac", 1))
        val vf = EpisodeTracks.forEpisode(13, null, files, emptyList(), gt = true)
        assertEquals(listOf("fr_vf"), vf.map { it.id })
        val dvd = listOf(DvdAudioTrack(0, 0x80, DvdAudioCodec.AC3, 2, "ja"))
        val ja = FilmAudio(null, 0)
        val id = FilmAudio.idOf(dvd[0])
        assertEquals("premier lancement", FilmAudio(vf[0], 0), FilmAudio.start(vf, dvd, null as String?, null))
        assertEquals("reprise ou épisode enchaîné", ja, FilmAudio.start(vf, dvd, id, "fr_vf"))
        assertEquals("préférence son du DVD", ja, FilmAudio.start(vf, dvd, null as String?, FilmAudio.PREF_DVD))
        assertEquals("préférence JP sans FLAC JP", ja, FilmAudio.start(vf, dvd, null as String?, "jp_broadcast_tv"))
        assertEquals("reprise en VF", FilmAudio(vf[0], 0), FilmAudio.start(vf, dvd, "fr_vf", FilmAudio.PREF_DVD))
        assertEquals("disque sans son lisible", FilmAudio(vf[0], 0), FilmAudio.start(vf, emptyList(), id, FilmAudio.PREF_DVD))
    }

    // --- A5 : disposition inattendue

    @Test fun a5Layout() {
        val good = listOf(title(1, 32, 8_877_000), title(2, 13, 7_456_000)) + (3..8).map { title(it) }
        assertNull(GtBox.layoutProblem(1, good))
        assertNull(GtBox.layoutProblem(10, good.dropLast(1)))
        assertNotNull("titre manquant", GtBox.layoutProblem(1, good.dropLast(1)))
        assertNotNull("titre en trop", GtBox.layoutProblem(10, good))
        assertNotNull("chapitres", GtBox.layoutProblem(1, good.dropLast(1) + title(8, chapters = 5)))
        // FEAT-083 A1 — disque 11 réel : l'épisode 64 (titre 7) a 5 chapitres, les autres 6
        val last = good.dropLast(2) + title(7, chapters = 5, ms = 1_448_500)
        assertNull("disque 11", GtBox.layoutProblem(11, last))
        assertNotNull("5 chapitres ailleurs qu'à l'épisode 64", GtBox.layoutProblem(10, last))
        assertNotNull("durée", GtBox.layoutProblem(1, good.dropLast(1) + title(8, ms = 600_000)))
        assertNotNull("vide", GtBox.layoutProblem(1, emptyList()))
        // l'accueil s'en souvient : un DVD quelconque, sans épisodes annoncés
        known["DBGT_02"] = KnownDisc.decode(KnownDisc(null, "DBGT_02", "gt2", plain = true).encode())!!
        val item = items("DBGT_02").single()
        assertTrue(item.generic); assertNull(item.gt); assertEquals("DVD", item.subCaption)
        assertEquals("format inchangé pour les autres disques", "18\u0001DBZ_VOL_18\u0001abc", KnownDisc(18, "DBZ_VOL_18", "abc").encode())
    }

    // --- A6 : disque lu avant cette version (reprise du titre 7)

    @Test fun a6OldResumeStaysOnItsEpisode() {
        known["DBGT_01"] = KnownDisc(null, "DBGT_01", "35359fbea54053b7f4b7468b3bdd8e1f")
        val old = title(7).ref
        ResumeStore(store, "35359fbea54053b7f4b7468b3bdd8e1f").save(old.episode, 600_000, chapters, null)
        LastPlayedStore(store).save(LastPlayed("DBGT_01", "DBGT_01.iso", null, "35359fbea54053b7f4b7468b3bdd8e1f", old.episode, old.label, 600_000, 1_477_000, null, 5))
        fun check(s: KeyValueStore) {
            val resumes = ResumeStore(s, "35359fbea54053b7f4b7468b3bdd8e1f")
            assertEquals(listOf(5), GtBox.refs(1).filter { resumes.get(it.episode) != null }.map { it.number })
            val r = ResumeShelf.build(items("DBGT_01"), s).single()
            assertEquals("Épisode 5", r.title); assertEquals(600_000, r.positionMs); assertEquals(7, r.episode)
        }
        check(store)
        val remote = Remote()
        repeat(3) { LightProgressBridge(store, "A").sync(remote, true, 1_000L + it); check(store) }
        // autre appareil, jamais ouvert, qui reçoit la progression
        val other = MemStore()
        repeat(2) { LightProgressBridge(other, "B").sync(remote, true, 9_000L + it); check(other) }
    }
}
