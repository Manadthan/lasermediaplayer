package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.cd.CdAlbum
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-066 A1 à A5, A9 — coffrets de DVD et de CD (noms inventés, mêmes formes que la spec). */
class BoxSetsTest {
    private class MemStore : KeyValueStore {
        val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    private val store = MemStore()
    private val choices = BoxStore(store)
    private val known = HashMap<String, KnownDisc>()
    private fun md5(n: Int) = n.toString().padStart(32, 'a')

    /** [covers] : ISO -> image ; même nombre = même contenu. [names] : identifiant Drive -> nom, sinon le même. */
    private fun shelf(vararg ids: String, covers: Map<String, Int> = emptyMap(), names: Map<String, String> = emptyMap()): List<Series> {
        val isos = ids.map { CloudIso(CloudObject(it, 4_000_000_000L, null), "${names[it] ?: it}.iso", null, null) }
        val images = CoverIds(covers.map { (iso, n) -> CloudFile("img-$iso", "JAQUETTES/$iso.jpg", 10, md5(n)) })
        val all = SeriesShelf.arrange(LightLibrary.build(isos) { known[it.key] }, store)
        return BoxShelf.mark(all, store, images::of).also { assertOnce(ids.toList(), it) }
    }

    /** A3 : chaque disque une fois et une seule, quel que soit le cas. */
    private fun assertOnce(ids: List<String>, s: List<Series>) = assertEquals(ids.sorted(), s.flatMap { it.entries }.flatMap { e ->
        when (e) { is ShelfEntry.One -> listOf(e.disc); is ShelfEntry.Box -> e.box.discs }
    }.map { it.isoKey }.sorted())

    /** « Saison 1[1,2] » pour un coffret, le nom du disque sinon. */
    private fun List<Series>.shape() = flatMap { it.entries }.map { e ->
        when (e) { is ShelfEntry.One -> e.disc.label; is ShelfEntry.Box -> e.box.name + e.box.discs.map { it.box!!.number } }
    }

    private val movies = (1..8).map { "DSSD1037$it" }.toTypedArray()

    // --- A1, A9 : tableau de la spec

    @Test fun a1SeasonIsOneBoxEvenAloneInItsSeries() {
        val s = shelf("MAIRIE_CITY_SEASON_1_DISC_1", "MAIRIE_CITY_SEASON_1_DISC_2")
        assertEquals("une seule série, un seul coffret : une case", listOf("Saison 1[1, 2]"), s.shape())
        assertEquals("le compteur compte les disques", "2 disques", s.single().countLabel)
        assertEquals(listOf("Saison 1[1, 2]", "Saison 2[1, 2]"),
            shelf("SHOW_S1_D1", "SHOW_S1_D2", "SHOW_S2_D2", "SHOW_S2_D1", covers = mapOf("SHOW_S1_D1" to 1, "SHOW_S2_D1" to 2)).shape())
    }

    // --- FEAT-109 S9 : coffrets-dossiers dans l'ordre de leur numéro, pas de l'alphabet

    @Test fun feat109FolderBoxesFollowTheNumberOfTheirDiscs() {
        fun order(vararg ids: String) = shelf(*ids).single().entries.map { if (it is ShelfEntry.Box) it.box.name else (it as ShelfEntry.One).disc.item.title }
        fun box(name: String, n: Int) = arrayOf("Z/$name/DRAGON_BOX_S${n}_D1", "Z/$name/DRAGON_BOX_S${n}_D2")
        assertEquals(listOf("Box One", "Box Two", "Box Three", "Box Seven"), order(*box("Box One", 1), *box("Box Seven", 7), *box("Box Three", 3), *box("Box Two", 2)))
        // un disque sans numéro de coffret ne gêne pas ; un disque hors dossier reste à la fin
        assertEquals(listOf("Pégase", "Cygne", "SERIE_FILM"), order("S/Cygne/SERIE_C3D1", "S/Cygne/SERIE_VOL_12", "S/Pégase/SERIE_C1D1", "S/Pégase/SERIE_C1D2", "S/SERIE_FILM"))
        assertEquals("un coffret sans numéro : ordre des dossiers", listOf("Alpha", "Zoulou"), order("S/Zoulou/SERIE_S1_D1", "S/Zoulou/SERIE_S1_D2", "S/Alpha/Un", "S/Alpha/Deux"))
        assertEquals("deux fois le même numéro : ordre des dossiers", listOf("Alpha", "Zoulou"), order("S/Zoulou/SERIE_S1_D1", "S/Zoulou/SERIE_S1_D2", "S/Alpha/SERIE_S1_D3", "S/Alpha/SERIE_S1_D4"))
    }

    // --- « C1D1 » : coffret 1, disque 1

    @Test fun kaiDiscsAreOneBoxAndNeverDbzVolumes() {
        val nine = (1..9).map { "DBZ_KAI_C1D$it" }
        for (folder in listOf("", "Dragon Ball Z Kai/")) for (opened in listOf(false, true)) {
            val ids = nine.map { folder + it }.toTypedArray()
            known.clear()
            // étiquette gardée par une version qui y lisait le Vol. n
            if (opened) ids.forEachIndexed { i, id -> known[id] = KnownDisc(i + 1, "DBZ_Kai_C1D${i + 1}", "id$i") }
            for (covers in listOf(emptyMap(), mapOf(nine[0] to 1))) {
                val s = shelf(*ids, covers = covers)
                assertEquals("$folder $opened $covers", listOf("Coffret 1[1, 2, 3, 4, 5, 6, 7, 8, 9]"), s.shape())
                assertTrue(s.single().discs.all { it.item.volume == null && it.item.generic })
            }
        }
    }

    @Test fun boxAndDiscNumbersInOtherForms() {
        assertEquals(listOf("Coffret 1[1, 2]", "Coffret 2[1, 2]"),
            shelf("SERIE_C2D2", "SERIE_C1D1", "SERIE_C2D1", "SERIE_C1D2").shape())
        assertEquals(listOf("Coffret 1[1, 2]"), shelf("Ma Série Coffret 1 Disque 1", "Ma Série Coffret 1 Disque 2").shape())
        assertEquals("Coffret 1, disque 2", shelf("SERIE_C1_D2", "SERIE_C1_D1").single().discs[1].label)
        assertNull("sans disque : un numéro, pas un coffret", DiscName.parse("SERIE_COFFRET_2").box)
        assertEquals("Serie Coffret" to 2, DiscName.parse("SERIE_COFFRET_2").let { it.prefix to it.number })
        assertNull("« ABC1D1 » n'est pas un coffret", DiscName.parse("ABC1D1").box)
    }

    @Test fun kaiIsNotReadAsAVolumeOnTheDisc() {
        assertNull(LightDisc.recognize(listOf("DBZ_Kai_C1D3"), 11))
        assertNull(LightLibrary.volumeOfName("DBZKai 03.iso"))
        assertEquals(18, LightDisc.recognize(listOf("DBZ_VOL_18"), 11))
        assertEquals("« Kaio » n'est pas Kai", 18, LightLibrary.volumeOfName("DBZ Kaio 18.iso"))
    }

    @Test fun kaiProgressGoesBackToDvdTitlesOnce() {
        fun open(iso: String, v: Int, id: String) = store.put("disc|$iso", KnownDisc(v, if (iso == "z") "DBZ_VOL_0$v" else "DBZ_Kai_C1D$v", id).encode())
        open("a", 1, "ida"); open("c", 3, "idc"); open("z", 3, "idz")
        for (e in 1..6) store.put("resume|DVD_VIDEO|ida|$e", "${e}0000;t$e")
        store.put("watched|DVD_VIDEO|idc|17", "1"); store.put("resume|DVD_VIDEO|idc|16", "600000;x"); store.put("last_resume|DVD_VIDEO|idc", "16")
        store.put("resume|DVD_VIDEO|idz|16", "700000;")
        val plays = LastPlayedStore(store)
        plays.save(LastPlayed("c", "DBZ_KAI_C1D3.iso", 3, "idc", 16, "Épisode 16", 600_000L, 1_300_000L, "x", 5L))
        KaiProgress.convert(store)
        val once = store.map.toMap()
        KaiProgress.convert(store)
        assertEquals("une seule fois", once, store.map)
        assertEquals((3..8).map { "${it - 2}0000;t${it - 2}" }, (1..8).mapNotNull { store.get("resume|DVD_VIDEO|ida|$it") })
        assertEquals("600000;x", store.get("resume|DVD_VIDEO|idc|6"))
        assertNull(store.get("resume|DVD_VIDEO|idc|16"))
        assertTrue(WatchedStore(store, "idc").isWatched(7) && !WatchedStore(store, "idc").isWatched(17))
        assertEquals("6", store.get("last_resume|DVD_VIDEO|idc"))
        val last = plays.get("c")!!
        assertEquals(listOf(null, 6, "Titre 6", 5L), listOf(last.volume, last.episode, last.title, last.updatedAtMs))
        assertEquals(last, plays.get())
        assertEquals("un vrai volume DBZ ne change pas", "700000;", store.get("resume|DVD_VIDEO|idz|16"))
        assertEquals(3, KnownDisc.decode(store.get("disc|z"))!!.volume)
    }

    @Test fun a1MovieBoxWithTheSameCopiedCover() {
        assertEquals(listOf("Dragon Ball, les films[1, 2, 3, 4, 5, 6, 7, 8]"), shelf(*movies, covers = movies.associateWith { 1 }).shape())
        assertEquals("six copies et deux sans image", 1, shelf(*movies, covers = movies.take(6).associateWith { 1 }).shape().size)
    }

    @Test fun a1DragonBoxUsAndGt() {
        assertEquals(listOf("Coffret 1[1, 2]", "Coffret 3, disque 3"), shelf("DRAGON_BOX_S1_D1", "DRAGON_BOX_S1_D2", "DRAGON_BOX_S3_D3").shape())
        val gt = (1..12).map { "DBGT_%02d".format(it) }.toTypedArray()
        assertEquals(1, shelf(*gt, covers = gt.associateWith { 1 }).shape().size)
    }

    @Test fun a1DbzVolumesAndOthersNeverGrouped() {
        assertEquals(listOf("Vol. 18", "Vol. 21"), shelf("DRAGONBALL_Z_18", "DRAGONBALL_Z_21", covers = mapOf("DRAGONBALL_Z_18" to 1, "DRAGONBALL_Z_21" to 1)).shape())
        assertEquals(listOf("Grand Film", "Petit Film"), shelf("Grand Film", "Petit Film", covers = mapOf("Grand Film" to 1, "Petit Film" to 1)).shape())
    }

    @Test fun a1TwoDifferentImagesStaySeparate() {
        val ids = arrayOf("SHOW_DISC_1", "SHOW_DISC_2", "SHOW_DISC_3")
        assertEquals(3, shelf(*ids, covers = mapOf("SHOW_DISC_1" to 1, "SHOW_DISC_2" to 2)).shape().size)
        assertEquals(1, shelf(*ids, covers = mapOf("SHOW_DISC_1" to 1, "SHOW_DISC_2" to 1)).shape().size)
    }

    @Test fun a1VolumesAndFilmsWithoutAnyCoverStaySeparate() {
        assertEquals(2, shelf("SHOW_VOL_1", "SHOW_VOL_2").shape().size)
        assertEquals(2, shelf("Creature 1", "Creature 2").shape().size)
        assertEquals("une même jaquette les réunit", 1, shelf("SHOW_VOL_1", "SHOW_VOL_2", covers = mapOf("SHOW_VOL_1" to 1, "SHOW_VOL_2" to 1)).shape().size)
    }

    @Test fun a1CoverFoundLikeTheDisplayedOne() {
        known["x"] = KnownDisc(null, "ETIQUETTE_X", "abcd")
        fun of(name: String, etag: String?, beside: CloudObject? = null) = CoverIds(listOf(CloudFile("k", name, 1, etag))).of(
            LightLibrary.build(listOf(CloudIso(CloudObject("x", 1, null), "Mon Film.iso", beside, null))) { known[it.key] }.single())
        assertEquals(md5(1), of("J/mon_film.JPG", md5(1)))
        assertEquals(md5(1), of("J/ABCD.png", md5(1)))
        assertEquals(md5(1), of("etiquette x.png", md5(1)))
        assertEquals("sans MD5, le fichier compte pour une image à part", "k", of("mon film.jpg", "2026-01-01T00:00:00Z"))
        assertEquals(md5(2), of("autre.jpg", md5(1), CloudObject("c", 1, md5(2))))
        assertNull(of("autre.jpg", md5(1)))
    }

    // --- A3 : S5, S8

    @Test fun a3SameNumberTwiceStaysVisible() {
        val names = mapOf("a" to "SHOW_DISC_1", "b" to "Copie/SHOW_DISC_1", "c" to "SHOW_DISC_2", "d" to "SHOW_DISC_3")
        shelf("a", "b", "c", "d", names = names)
        val same = mapOf("a" to "Show/SHOW_DISC_1", "b" to "Show/SHOW_DISC_01", "c" to "Show/SHOW_DISC_2", "d" to "Show/SHOW_DISC_3")
        assertEquals("les deux « disque 1 » restent en cases", 3, shelf("a", "b", "c", "d", names = same).shape().size)
    }

    @Test fun a3OfflineLeavesOneDiscWithItsNumber() {
        val s = shelf(*movies).only { it.isoKey == "DSSD10373" }
        val one = s.single().entries.single() as ShelfEntry.One
        assertEquals(3, one.disc.box!!.number)
        assertEquals(1, shelf(*movies).only { it.isoKey <= "DSSD10372" }.shape().size)
    }

    @Test fun boxCoverComesFromTheSameBoxFirst() {
        val s = shelf("SHOW_S1_D1", "SHOW_S1_D2", "SHOW_S2_D1", "SHOW_S2_D2").single()
        assertEquals(listOf("SHOW_S2_D1", "SHOW_S2_D2", "SHOW_S1_D1", "SHOW_S1_D2"), SeriesShelf.coverCandidates(s, s.discs[2]).map { it.isoKey })
    }

    // --- A4

    @Test fun a4BoxState() {
        val seen = DiscState(true, null); val none = DiscState(false, null)
        assertEquals(BoxState(none, false), BoxState.of(listOf(none, none), listOf(true, false)))
        assertEquals(BoxState(seen, true), BoxState.of(listOf(seen, seen), listOf(true, true)))
        assertEquals(DiscState(false, 0.5f), BoxState.of(listOf(seen, none), listOf(false, false)).disc)
        assertEquals(DiscState(false, 0.25f), BoxState.of(listOf(DiscState(false, 0.5f), none), listOf(false, false)).disc)
        assertEquals("commencé : barre visible", 0.05f, BoxState.of(listOf(DiscState(false, 0.05f), none, none), listOf(false)).disc.fraction)
    }

    // --- A5 : choix de l'utilisateur

    @Test fun a5SeparateThenBackSurvivesRename() {
        val ids = arrayOf("a", "b", "c")
        val names = mapOf("a" to "SHOW_DISC_1", "b" to "SHOW_DISC_2", "c" to "SHOW_DISC_3")
        choices.separate(listOf("c"))
        assertEquals(listOf("Show[1, 2]", "Disque 3"), shelf(*ids, names = names).shape())
        choices.separate(listOf("a", "b"))
        assertEquals(3, shelf(*ids, names = names).shape().size)
        assertEquals(3, shelf(*ids, names = names + ("a" to "SHOW_DISC_4")).shape().size)
        choices.clear(ids.toList())
        assertEquals(listOf("Show[1, 2, 3]"), shelf(*ids, names = names).shape())
        assertTrue(store.map.isEmpty())
    }

    @Test fun a5GroupByHand() {
        val names = mapOf("a" to "Films/Alpha", "b" to "Films/Beta", "c" to "Films/Gamma")
        choices.pair("b", 2, "a", 1)
        assertEquals(listOf("Films[1, 2]", "Gamma"), shelf("a", "b", "c", names = names).shape())
        val box = shelf("a", "b", "c", names = names).single().discs.first { it.isoKey == "a" }.box!!
        choices.join("c", box.key, BoxStore.suggest(null, listOf(1, 2)))
        assertEquals(listOf("Films[1, 2, 3]"), shelf("a", "b", "c", names = names).shape())
        val renamed = names + ("a" to "Films/Omega")
        assertEquals(listOf(3), shelf("a", "b", "c", names = renamed).flatMap { it.entries }.map { (it as ShelfEntry.Box).box.discs.size })
        // un volume DBZ peut l'être à la main
        choices.pair("DRAGONBALL_Z_21", 21, "DRAGONBALL_Z_18", 18)
        assertEquals(listOf("Dragon Ball Z[18, 21]"), shelf("DRAGONBALL_Z_18", "DRAGONBALL_Z_21").shape())
    }

    @Test fun a5AddToAnAutomaticBoxAndNewDiscsStillJoin() {
        val names = mapOf("a" to "S/SHOW_DISC_1", "b" to "S/SHOW_DISC_2", "x" to "S/Bonus", "n" to "S/SHOW_DISC_4")
        val key = shelf("a", "b", "x", names = names).single().discs.first { it.box != null }.box!!.key
        choices.join("x", key, 3)
        assertEquals(1, shelf("a", "b", "x", names = names).shape().size)
        val all = shelf("a", "b", "x", "n", names = names).single().entries.single() as ShelfEntry.Box
        assertEquals(listOf("a", "b", "x", "n"), all.box.discs.map { it.isoKey })
        choices.join("x", key, 1)
        assertEquals("le choix de l'utilisateur garde son numéro", listOf("x", "b", "n"),
            shelf("a", "b", "x", "n", names = names).single().entries.filterIsInstance<ShelfEntry.Box>().single().box.discs.map { it.isoKey })
    }

    @Test fun a5SuggestedNumberAndBadStoredValue() {
        assertEquals(4, BoxStore.suggest(4, listOf(1, 2)))
        assertEquals(3, BoxStore.suggest(2, listOf(1, 2)))
        assertEquals(1, BoxStore.suggest(null, emptyList()))
        for (bad in listOf("", "x", "2", "2;", ";k")) { store.put("box_disc|a", bad); assertNull(bad, choices.get("a")) }
    }

    // --- FEAT-087 : série/coffret/ sur Drive

    private val gt = listOf("01", "02", "03", "04", "05", "06", "07", "08", "09", "10", "11", "SP").map { "ISO/Dragon Box (Japan)/Dragon Box GT/DBGT_$it" }
    private val films = movies.map { "ISO/Dragon Box (Japan)/Dragon Box The Movies/$it" }

    @Test fun f087TwoLevelsNameSeriesAndBox() {
        val s = shelf(*(gt + films).toTypedArray())
        assertEquals("Dragon Box (Japan)", s.single().name)
        assertEquals(listOf("Dragon Box GT${(1..12).toList()}", "Dragon Box The Movies${(1..8).toList()}"), s.shape())
        assertEquals("mêmes numéros, chacun son coffret", listOf("Disque 1", "Disque 1"), s.single().discs.filter { it.box!!.number == 1 }.map { it.label })
        // des images toutes différentes n'y changent rien ; « Automatique » et les autres noms repartent à 1 par coffret
        assertEquals(2, shelf(*(gt + films).toTypedArray(), covers = (gt + films).withIndex().associate { it.value to it.index }).shape().size)
        SeriesStore(store).rename(s.single(), "Dragon Box (Japan)", DiscNaming.VOLUME)
        assertEquals(listOf("Volume 1", "Volume 1"), shelf(*(gt + films).toTypedArray()).single().discs.filter { it.box!!.number == 1 }.map { it.label })
    }

    @Test fun f087SeasonsVolumesAndUnnumberedDiscs() {
        val us = arrayOf("NA/Dragon Box 1/DRAGON_BOX_S1_D1", "NA/Dragon Box 1/DRAGON_BOX_S1_D2", "NA/Dragon Box 2/DRAGON_BOX_S2_D1", "NA/Dragon Box 2/DRAGON_BOX_S2_D2")
        assertEquals(listOf("Dragon Box 1[1, 2]", "Dragon Box 2[1, 2]"), shelf(*us).shape())
        assertEquals(listOf("Disque 1", "Disque 2", "Disque 1", "Disque 2"), shelf(*us).single().discs.map { it.label })
        assertEquals("un disque sans numéro prend la suite, deux saisons aussi", listOf("Tout[1, 2, 3, 4, 5]"),
            shelf("S/Tout/SHOW_S1_D1", "S/Tout/SHOW_S1_D2", "S/Tout/SHOW_S2_D1", "S/Tout/SHOW_S2_D2", "S/Tout/Bonus").shape())
        assertEquals("volumes DBZ : le dossier décide", listOf("Lot[18, 21]"), shelf("Z/Lot/DBZ_VOL_18", "Z/Lot/DBZ_VOL_21").shape())
    }

    @Test fun f087OneLevelLoneDiscAndLooseDiscs() {
        assertEquals("un seul niveau : comme avant", listOf("Saison 1[1, 2]"), shelf("ISO/Show/SHOW_S1_D1", "ISO/Show/SHOW_S1_D2").shape())
        assertEquals("coffret d'un disque : une case ; disques hors coffret après", listOf("DBGT 01", "DSSD10371", "Bonus"),
            shelf("J/GT/DBGT_01", "J/Films/DSSD10371", "J/Bonus").shape().sortedBy { listOf("DBGT 01", "DSSD10371", "Bonus").indexOf(it) })
        assertEquals("3e niveau : dans le coffret", listOf("GT[1, 2]"), shelf("DVD/ISO/J/GT/DBGT_01", "DVD/ISO/J/GT/Suite/DBGT_02").shape())
        assertEquals("au-dessus de DVD et ISO : ignoré", "Show", shelf("Média/DVD/ISO/Show/SHOW_S1_D1").single().name)
    }

    @Test fun f087LoneDiscJoinsItsBox() {
        assertEquals(listOf("Dragon Box GT[1, 2]", "Films[1, 2]"),
            shelf("DBGT_02", "J/Dragon Box GT/DBGT_01", "J/Films/DSSD10371", "J/Films/DSSD10372").shape())
        val us = arrayOf("NA/Un/DRAGON_BOX_S1_D1", "NA/Un/DRAGON_BOX_S1_D2", "NA/Deux/DRAGON_BOX_S2_D1")
        assertEquals("FEAT-109 S9 : par numéro", listOf("Un[1, 2, 3]", "Deux[1, 5]"), shelf(*us, "DRAGON_BOX_S1_D3", "DRAGON_BOX_S2_D5").shape())
        val s = shelf(*us, "DRAGON_BOX_S3_D1")
        assertEquals("coffret sans dossier : dans la série, à part", "NA", s.single().name)
        assertNull(s.single().discs.first { it.isoKey == "DRAGON_BOX_S3_D1" }.box)
    }

    @Test fun f087ChoicesByHandWin() {
        val ids = arrayOf("J/GT/DBGT_01", "J/GT/DBGT_02", "J/GT/DBGT_03", "J/Films/DSSD10371", "J/Films/DSSD10372")
        choices.separate(listOf(ids[0]))
        assertEquals(listOf("Films[1, 2]", "DBGT 01", "GT[2, 3]").toSet(), shelf(*ids).shape().toSet())
        choices.clear(ids.toList())
        SeriesStore(store).move(ids[0], "Ailleurs")
        assertEquals(setOf("J", "Ailleurs"), shelf(*ids).map { it.name }.toSet())
        assertNull(shelf(*ids).single { it.name == "Ailleurs" }.discs.single().box)
        SeriesStore(store).move(ids[0], null)
        SeriesStore(store).rename(shelf(*ids).single(), "Japon", DiscNaming.AUTO)
        assertEquals("série renommée : coffrets gardés", listOf("Japon"), shelf(*ids).map { it.name })
        assertEquals(listOf("Films[1, 2]", "GT[1, 2, 3]"), shelf(*ids).shape())
    }

    // --- A2 : CD

    private fun cd(folder: String, title: String = "Album", artist: String? = "Artiste", id: String = folder, extra: String = ""): CdDisc {
        val dir = "CD/$folder"
        val json = CdAlbum(id = id, artist = artist, title = title, tracks = listOf(CdAlbum.Track(1, "T", null, 1000, "01 - T.flac"))).toJson()
        val l = FolderListing(listOf(DriveEntry("t$folder", "$dir/01 - T.flac", 1, null), DriveEntry("j$folder", "$dir/album.json", 1, null)))
        return CdLibrary.disc(CdLibrary.folders(l).single(), if (extra.isEmpty()) json else json.trimEnd().dropLast(1) + ",$extra}")
    }

    private fun cds(vararg d: CdDisc) = CdShelf.arrange(d.toList(), store).also { e ->
        assertEquals("A3 : chaque CD une fois", d.map { it.folder }.sorted(),
            e.flatMap { if (it is CdEntry.Box) it.discs.map { x -> x.cd.folder } else listOf((it as CdEntry.One).cd.folder) }.sorted())
    }.map { e -> if (e is CdEntry.Box) e.title + e.discs.map { it.number } else (e as CdEntry.One).cd.title }

    @Test fun a2NumberFromTheFolderName() {
        for ((name, n) in mapOf("A - B (Disque 2)" to 2, "A - B (CD 2)" to 2, "A - B Disc 2" to 2, "A - B [CD02]" to 2, "A - B (Disque 2) (a1b2c3d4)" to 2,
            "A - B" to null, "A - B (a1b2c3d4)" to null, "CD inconnu 12345678" to null, "A - Abcd 2" to null, "A - B (Disque 0)" to null))
            assertEquals(name, n, CdShelf.numberOf(name))
    }

    @Test fun a2CdBoxes() {
        assertEquals(listOf("Album[1, 2]", "Autre"), cds(cd("Artiste - Album (Disque 2)"), cd("Artiste - Autre", "Autre"), cd("Artiste - Album (Disque 1)")))
        assertEquals("sans numéro : deux éditions", listOf("Album", "Album"), cds(cd("Artiste - Album"), cd("Artiste - Album (a1b2c3d4)", id = "a1b2c3d4e5")))
        assertEquals("autre artiste", 2, cds(cd("Artiste - Album (Disque 1)"), cd("X - Album (Disque 2)", artist = "X")).size)
        assertEquals("titre et numéro ensemble", listOf("Album[1, 2]"), cds(cd("Artiste - Album (Disc 1) (Disque 1)", "Album (Disc 1)", extra = """"discNumber":1"""), cd("Artiste - ALBUM (disc 2) (Disque 2)", "ALBUM (disc 2)", extra = """"discNumber":2""")))
        assertEquals("même numéro : séparés", 2, cds(cd("Artiste - Album (Disque 1)"), cd("Artiste - Album (CD 1)")).size)
    }

    @Test fun a2NumberOfAlbumJsonFirst() {
        val d = cd("Artiste - Album (Disque 2)", extra = """"discNumber":2,"discCount":2,"discTitle":"Le concert"""")
        assertEquals(2, d.discNumber); assertEquals("Le concert", d.discTitle)
        assertEquals("Disque 2 · Le concert", BoxCd(2, d).label)
        assertTrue(d.playable)
        val old = cd("Artiste - Album")
        assertNull(old.discNumber); assertNull(old.discTitle); assertTrue(old.playable)
        for (bad in listOf("\"discNumber\":\"x\"", "\"discNumber\":null", "\"discNumber\":[1]", "\"discNumber\":0")) {
            val b = cd("Artiste - Album", extra = bad)
            assertNull(bad, b.discNumber); assertTrue(bad, b.playable)
        }
    }

    @Test fun a2UnreadableCdStaysVisible() {
        val f = CdLibrary.folders(FolderListing(listOf(DriveEntry("j", "CD/Artiste - Album (Disque 2)/album.json", 1, null)))).single()
        val bad = CdLibrary.disc(f, null)
        assertFalse(bad.readable)
        assertEquals(2, cds(cd("Artiste - Album (Disque 1)"), bad).size)
    }

    @Test fun `FEAT-104 S1 - deux dossiers renommes pareil, une case`() {
        val red = cd("Divers - Le jeu 3DS_Wii U (Disque 1)", "Le jeu : musiques choisies", "Divers", extra = """"discNumber":1,"discCount":2,"discTitle":"RED"""")
        val blue = cd("Divers - Le jeu 3DS_Wii U (Disque 2)", "Le jeu / la suite : sélection", "Divers", extra = """"discNumber":2,"discCount":2,"discTitle":"BLUE"""")
        assertEquals(listOf("Le jeu 3DS_Wii U[1, 2]"), cds(blue, red))
        assertEquals("Disque 2 · BLUE", (CdShelf.arrange(listOf(red, blue), store).single() as CdEntry.Box).discs[1].label)
        assertEquals("numéros échangés par leurs dossiers", listOf(9, 2), listOf(
            cd("Artiste - Album (Disque 9)", extra = """"discNumber":2""").discNumber, cd("Artiste - Neuf", extra = """"discNumber":2""").discNumber))
    }

    @Test fun a5CdByHand() {
        val s = BoxStore(store, BoxStore.CDS)
        s.pair("two", 2, "one", 1)
        assertEquals(listOf("Album[1, 2]"), cds(cd("Artiste - Album", id = "one"), cd("Artiste - Autre", "Autre", id = "two")))
        s.separate(listOf("one", "two"))
        assertEquals(2, cds(cd("Artiste - Album (Disque 1)", id = "one"), cd("Artiste - Album (Disque 2)", id = "two")).size)
    }
}
