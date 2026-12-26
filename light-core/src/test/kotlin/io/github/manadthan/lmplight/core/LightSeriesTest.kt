package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-047 A1-A5 — rangement par série (noms de fichiers inventés, mêmes formes que la spec). */
class LightSeriesTest {
    private class MemStore : KeyValueStore {
        val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    private val store = MemStore()
    private val known = HashMap<String, KnownDisc>()
    private fun iso(name: String, key: String = name) = CloudIso(CloudObject(key, 4_000_000_000L, null), "$name.iso", null, null)
    private fun arrange(isos: List<CloudIso>) = SeriesShelf.arrange(LightLibrary.build(isos) { known[it.key] }, store)
    private fun arrange(vararg names: String) = arrange(names.map { iso(it) })
    private fun List<Series>.shape() = associate { s -> s.name to s.discs.map { it.label } }

    private val collection = arrayOf(
        "DRAGONBALL_Z_18", "DRAGONBALL_Z_21", "DRAGONBALL_Z_42",
        "MAIRIE_CITY_SEASON_1_DISC_1", "MAIRIE_CITY_SEASON_1_DISC_2", "CHEVALIERS_SANCTUAIRE_VOL_1",
        "XRTD20371", "XRTD20372", "XRTD20373", "XRTD20374", "Grand Film",
    )

    // --- A1 : règles, priorité, formes de noms

    @Test fun a1NamesOfTheSpec() {
        val s = arrange(*collection)
        assertEquals(mapOf(
            "Chevaliers Sanctuaire" to listOf("Vol. 1"),
            "Dragon Ball Z" to listOf("Vol. 18", "Vol. 21", "Vol. 42"),
            "Mairie City" to listOf("Saison 1, disque 1", "Saison 1, disque 2"),
            "XRTD" to listOf("Disque 1", "Disque 2", "Disque 3", "Disque 4"),
            "Autres DVD" to listOf("Grand Film"),
        ), s.shape())
        assertEquals("chaque ISO une seule fois", collection.toSet(), s.flatMap { it.discs }.map { it.isoKey }.toSet())
        assertEquals(collection.size, s.sumOf { it.discs.size })
        assertEquals("ép. 103-108", s.first { it.name == "Dragon Ball Z" }.discs[0].detail)
        assertEquals("XRTD20371", s.first { it.name == "XRTD" }.discs[0].detail)
    }

    @Test fun a1PriorityChoiceThenFolderThenName() {
        val isos = listOf(iso("Coffret/MAIRIE_CITY_DISC_1", "a"), iso("Coffret/Bonus", "b"), iso("MAIRIE_CITY_DISC_2", "c"))
        SeriesStore(store).move("b", "À revoir")
        assertEquals("FEAT-084 : le disque isolé rejoint le dossier de sa série",
            mapOf("À revoir" to listOf("Bonus"), "Coffret" to listOf("Disque 1", "Disque 2")), arrange(isos).shape())
    }

    // --- FEAT-084 : un disque copié à côté des dossiers de série

    @Test fun f084LoneDiscJoinsItsSeriesFolder() {
        val s = arrange("CHEVALIERS_DE_BRONZE_SANCTUAIRE_VOL_7", "CHEVALIERS_DE_BRONZE_HADES_VOL_1", "DRAGON_BOX_S1_D5",
            "ISO/Collector/CHEVALIERS_DE_BRONZE_SANCTUAIRE_VOL_1", "ISO/Collector/Bonus", "ISO/Coffrets Z/DRAGON_BOX_S1_D1").shape()
        assertEquals(setOf("Collector", "Coffrets Z"), s.keys)
        assertEquals(listOf("Coffret 1, disque 1", "Coffret 1, disque 5"), s.getValue("Coffrets Z"))
    }

    @Test fun f084NotWhenAmbiguousMixedOrChosen() {
        // deux dossiers possibles ; dossier où tout est mélangé
        assertEquals(setOf("GT", "Autre GT", "Dragon Ball GT"), arrange("DBGT_03", "GT/DBGT_01", "Autre GT/DBGT_02").map { it.name }.toSet())
        assertEquals(setOf("Mélange", "Dragon Ball Z"), arrange("DRAGONBALL_Z_18", "Mélange/DBZ_VOL_19", "Mélange/MAIRIE_CITY_DISC_1").map { it.name }.toSet())
        // rangé à la main, ou série automatique renommée : le choix gagne
        SeriesStore(store).move("MAIRIE_CITY_DISC_2", "À part")
        assertEquals(setOf("Coffret", "À part"), arrange("MAIRIE_CITY_DISC_2", "Coffret/MAIRIE_CITY_DISC_1").map { it.name }.toSet())
        store.map.clear()
        SeriesStore(store).run { rename(arrange("MAIRIE_CITY_DISC_2").single(), "Mairie", DiscNaming.AUTO) }
        store.map.keys.removeAll { it.startsWith("series_disc|") }
        assertEquals(setOf("Coffret", "Mairie"), arrange("MAIRIE_CITY_DISC_2", "Coffret/MAIRIE_CITY_DISC_1").map { it.name }.toSet())
    }

    @Test fun f084RenamedFolderKeepsNewDiscs() {
        SeriesStore(store).rename(arrange("Coffret/MAIRIE_CITY_DISC_1").single(), "Mairie", DiscNaming.AUTO)
        assertEquals(mapOf("Mairie" to listOf("Disque 1", "Disque 2")), arrange("MAIRIE_CITY_DISC_2", "Coffret/MAIRIE_CITY_DISC_1").shape())
    }

    @Test fun a1PlainFolderNamesAreNotSeries() {
        val s = arrange("ISO/DRAGONBALL_Z_18", "DVD/ISO/MAIRIE_CITY_VOL_1", "Dragon Ball Z/DRAGONBALL_Z_21")
        assertEquals("le dossier du même nom rejoint la série",
            mapOf("Dragon Ball Z" to listOf("Vol. 18", "Vol. 21"), "Mairie City" to listOf("Vol. 1")), s.shape())
    }

    @Test fun a1OtherFormsYearsAndLoneNumbers() {
        assertEquals(DiscName("Ma Série S01D02", "Ma Série", season = 1, disc = 2), DiscName.parse("Ma Série S01D02"))
        assertEquals(DiscName("Ma Serie - Saison 2 (Disque 3)", "Ma Serie", season = 2, disc = 3),
            DiscName.parse("Ma Serie - Saison 2 (Disque 3)"))
        assertNull("une année n'est pas un numéro", DiscName.parse("Planete 1979").number)
        assertEquals(mapOf("Autres DVD" to listOf("Disc 1", "Guerrier 2", "Planete 1979", "Planete 1986")),
            arrange("Planete 1986", "Planete 1979", "Guerrier 2", "DISC_1").shape())
    }

    // --- A2 : ordre

    @Test fun a2DiscsInNumericOrder() {
        val s = arrange("SHOW_SEASON_2_DISC_1", "SHOW_SEASON_1_DISC_10", "SHOW_SEASON_1_DISC_2")
        assertEquals(listOf("Saison 1, disque 2", "Saison 1, disque 10", "Saison 2, disque 1"), s.single().discs.map { it.label })
        assertEquals(listOf("Disque 2", "Disque 10"), arrange("Film 10", "Film 2").single().discs.map { it.label })
        assertTrue(SeriesShelf.natural("disque 10", "disque 2") > 0)
    }

    @Test fun a2LastPlayedSeriesFirstOthersLast() {
        assertEquals(listOf("Chevaliers Sanctuaire", "Dragon Ball Z", "Mairie City", "XRTD", "Autres DVD"), arrange(*collection).map { it.name })
        val last = LastPlayedStore(store)
        last.save(played("Grand Film", 1, 900L))
        last.save(played("XRTD20372", 1, 500L))
        last.save(played("MAIRIE_CITY_SEASON_1_DISC_1", 5, 700L))
        val order = listOf("Mairie City", "XRTD", "Chevaliers Sanctuaire", "Dragon Ball Z", "Autres DVD")
        assertEquals(order, arrange(*collection).map { it.name })
        last.clear("MAIRIE_CITY_SEASON_1_DISC_1")
        assertEquals("un épisode fini garde la date de lecture", order, arrange(*collection).map { it.name })
    }

    // --- A3 : choix de l'utilisateur

    @Test fun a3RenamedSeriesKeepsItsNameAndNewDiscsJoin() {
        val choices = SeriesStore(store)
        val key = choices.rename(arrange(*collection).first { it.name == "XRTD" }, "Mes films, le coffret", DiscNaming.AUTO)
        fun films(vararg n: String) = arrange(*n).first { it.key == key }
        assertEquals("Mes films, le coffret", films(*collection).name)
        assertEquals(listOf("Disque 1", "Disque 2", "Disque 3", "Disque 4"), films(*collection).discs.map { it.label })
        assertEquals("un nouveau disque rejoint", 5, films(*collection, "XRTD20378").discs.size)
        assertEquals("Disque 8", films(*collection, "XRTD20378").discs.last().label)
        assertEquals("même seul", "Disque 1", films("XRTD20371").discs.single().label)

        // fichier renommé sur Drive : l'identifiant ne change pas
        val renamedFile = collection.drop(6).take(1).map { iso("Autre nom", it) } + iso("XRTD20372")
        assertEquals(listOf(key), arrange(renamedFile).map { it.key })

        // 2e renommage : les disques à venir suivent encore
        val key2 = choices.rename(films(*collection), "Les films", DiscNaming.VOLUME)
        val again = arrange(*collection, "XRTD20378").first { it.key == key2 }
        assertEquals(listOf("Volume 1", "Volume 2", "Volume 3", "Volume 4", "Volume 8"), again.discs.map { it.label })

        choices.reset(again)
        assertEquals(listOf("Disque 1", "Disque 2", "Disque 3", "Disque 4"), arrange(*collection).first { it.name == "XRTD" }.discs.map { it.label })
        assertTrue("plus aucun choix gardé", store.map.keys.none { it.startsWith("series_") })
    }

    @Test fun a3MoveDiscAndMergeSeries() {
        val choices = SeriesStore(store)
        choices.move("XRTD20373", "Favoris")
        var s = arrange(*collection)
        assertEquals(listOf("Disque 1", "Disque 2", "Disque 4"), s.first { it.name == "XRTD" }.discs.map { it.label })
        assertEquals(listOf("Disque 3"), s.first { it.name == "Favoris" }.discs.map { it.label })
        // renommer « Favoris » ne doit pas emporter le reste du groupe XRTD
        choices.rename(s.first { it.name == "Favoris" }, "Préférés", DiscNaming.AUTO)
        s = arrange(*collection)
        assertEquals(3, s.first { it.name == "XRTD" }.discs.size)
        assertEquals(1, s.first { it.name == "Préférés" }.discs.size)
        choices.move("XRTD20373", null)
        assertEquals(4, arrange(*collection).first { it.name == "XRTD" }.discs.size)
        // même nom (casse et accents ignorés) : une seule série, noms de disques distincts
        choices.rename(arrange(*collection).first { it.name == "Chevaliers Sanctuaire" }, "mairie city", DiscNaming.AUTO)
        assertEquals(listOf("Chevaliers Sanctuaire, vol. 1", "Saison 1, disque 1", "Saison 1, disque 2"),
            arrange(*collection).first { it.key == "mairie city" }.discs.map { it.label })
    }

    @Test fun a3NeverTwiceTheSameLabelAndFileNaming() {
        val s = arrange("Films/Alpha", "Films/BETA_DISC_1", "Films/GAMMA_DISC_1").single()
        assertEquals(listOf("Alpha", "Beta, disque 1", "Gamma, disque 1"), s.discs.map { it.label })
        SeriesStore(store).rename(s, s.name, DiscNaming.FILE)
        assertEquals(listOf("Alpha", "BETA_DISC_1", "GAMMA_DISC_1"),
            arrange("Films/Alpha", "Films/BETA_DISC_1", "Films/GAMMA_DISC_1").single().discs.map { it.label })
    }

    // --- A4 : jaquette commune, état, reprise, recherche

    @Test fun a4SharedCoverExceptInOthers() {
        val s = arrange(*collection, "Petit Film")
        val movies = s.first { it.name == "XRTD" }
        assertEquals(listOf("XRTD20372", "XRTD20371", "XRTD20373", "XRTD20374"), SeriesShelf.coverCandidates(movies, movies.discs[1]).map { it.isoKey })
        val others = s.first { it.isOther }
        assertEquals(listOf("Petit Film"), SeriesShelf.coverCandidates(others, others.discs.last()).map { it.isoKey })
    }

    private fun played(isoKey: String, ep: Int, at: Long, pos: Long = 600_000L) =
        LastPlayed(isoKey, "$isoKey.iso", null, "id-$isoKey", ep, "Titre $ep", pos, 1_200_000L, null, at)

    private fun resume(isoKey: String, ep: Int, pos: Long) = store.put("resume|DVD_VIDEO|id-$isoKey|$ep", "$pos;")

    @Test fun a4ResumeShelfAcrossSeries() {
        for (k in collection) known[k] = KnownDisc(LightLibrary.volumeOfName(k), k, "id-$k")
        val items = LightLibrary.build(collection.map { iso(it) }) { known[it.key] }
        assertTrue(ResumeShelf.build(items, store).isEmpty())
        val last = LastPlayedStore(store)
        last.save(played("XRTD20372", 1, 500L)); resume("XRTD20372", 1, 610_000L)
        last.save(played("MAIRIE_CITY_SEASON_1_DISC_1", 5, 700L)); resume("MAIRIE_CITY_SEASON_1_DISC_1", 5, 600_000L)
        resume("DRAGONBALL_Z_18", 105, 60_000L)                                  // avant FEAT-047 : sans historique
        last.save(played("Grand Film", 1, 900L))                                 // reprise effacée (vu sur Plus) : absent
        val r = ResumeShelf.build(items, store)
        assertEquals(listOf("MAIRIE_CITY_SEASON_1_DISC_1", "XRTD20372", "DRAGONBALL_Z_18"), r.map { it.isoKey })
        assertEquals("le point de reprise fait foi", 610_000L, r[1].positionMs)
        assertEquals("Épisode 105", r[2].title)
        assertEquals(0f, r[2].progressFraction, 0f)
    }

    @Test fun a4DiscStates() {
        known["Grand Film"] = KnownDisc(null, "G", "id-Grand Film")
        val item = LightLibrary.build(listOf(iso("Grand Film"))) { known[it.key] }.single()
        fun state() = DiscState.of(VolumeProgress.compute(item, store), LastPlayedStore(store).get(item.iso.key))
        assertEquals(DiscState(false, null), state())
        resume("Grand Film", 42, 600_000L)
        assertEquals("reprise sans durée connue", DiscState(false, 0.05f), state())
        LastPlayedStore(store).save(played("Grand Film", 42, 1L))
        assertEquals(DiscState(false, 0.5f), state())
        assertFalse("jamais de coche hors DBZ", state().seen)
        assertEquals(DiscState(false, 2.5f / 6f), DiscState.of(VolumeProgress(2, 6, true), played("x", 1, 1L)))
        assertEquals(DiscState(true, null), DiscState.of(VolumeProgress(6, 6, false), null))
    }

    @Test fun a4SearchBySeriesLabelAndEpisode() {
        SeriesStore(store).rename(arrange(*collection).first { it.name == "XRTD" }, "Épopée", DiscNaming.AUTO)
        val s = arrange(*collection)
        fun find(q: String) = SeriesShelf.search(s, q, LibraryFilter.ALL, { false }, { VolumeProgress.UNKNOWN }).map { it.second.isoKey }
        assertEquals(listOf("CHEVALIERS_SANCTUAIRE_VOL_1"), find("chevaliers"))
        assertEquals(listOf("DRAGONBALL_Z_18"), find("105"))
        assertEquals(listOf("XRTD20373"), find("epopee disque 3").filter { it.endsWith("3") })
        assertEquals(4, find("epopee").size)
        assertTrue(find("inconnu").isEmpty())
        assertEquals(listOf("DRAGONBALL_Z_21"), SeriesShelf.search(s, "", LibraryFilter.OFFLINE,
            { it.iso.key == "DRAGONBALL_Z_21" }, { VolumeProgress.UNKNOWN }).map { it.second.isoKey })
    }

    // --- A5 : un film Dragon Ball n'est pas un volume de la série

    @Test fun a5MovieIsNotAVolume() {
        SeriesStore(store).move("Dragon Ball film 3", "Les films")
        val movie = arrange("Dragon Ball film 3", "DRAGONBALL_Z_18").first { it.name == "Les films" }.discs.single()
        assertNull(movie.item.volume)
        assertTrue(movie.item.episodes.isEmpty())
        assertEquals("Dragon Ball film 3", movie.label)
        assertNull("par dossier aussi", arrange("Les films/Dragon Ball film 4").single().discs.single().item.volume)
        // un vrai volume déplacé reste un volume
        SeriesStore(store).move("DRAGONBALL_Z_18", "Favoris")
        assertEquals("Vol. 18", arrange("DRAGONBALL_Z_18").single().discs.single().label)
    }

    // --- coffret des films (références du commerce)

    @Test fun movieBoxDiscsNamedWithTheirFilms() {
        assertEquals(17, (1..8).sumOf { MovieBox.find("DSTD-1037$it")!!.films.size })
        assertNull(MovieBox.find("DSSD10379")); assertNull(MovieBox.find("DSSD103710")); assertNull(MovieBox.find(null))
        val s = arrange("DSSD10378", "DSSD10372", "DRAGONBALL_Z_18")
        assertEquals(mapOf("Dragon Ball Z" to listOf("Vol. 18"), "Dragon Ball, les films" to listOf("Disque 2", "Disque 8")), s.shape())
        assertEquals("À la poursuite de Garlic · Le Robot des glaces · Le Combat fratricide", s.first().discs[0].detail)
        fun find(q: String) = SeriesShelf.search(s, q, LibraryFilter.ALL, { false }, { VolumeProgress.UNKNOWN }).map { it.second.isoKey }
        assertEquals(listOf("DSSD10372"), find("garlic"))
        assertEquals(listOf("DSSD10378"), find("ruban rouge"))
        // fichier renommé mais étiquette du disque connue ; série renommée : les disques suivants suivent
        known["x"] = KnownDisc(null, "DSSD10375", "id-x")
        assertEquals("Disque 5", arrange(listOf(iso("Broly", "x"))).single().discs.single().label)
        SeriesStore(store).rename(s.first(), "Les films", DiscNaming.AUTO)
        assertEquals(mapOf("Les films" to listOf("Disque 1", "Disque 2")), arrange("DSSD10371", "DSSD10372").shape())
    }

    // --- S9 hors-ligne, aperçu des noms

    @Test fun offlineKeepsSeriesAndNames() {
        val s = arrange(*collection).only { it.isoKey == "XRTD20373" }.single()
        assertEquals("XRTD", s.name)
        assertEquals("un seul disque hors-ligne garde son rang", "Disque 3", s.discs.single().label)
    }

    @Test fun previewChangesNothing() {
        val items = LightLibrary.build(collection.map { iso(it) }) { known[it.key] }
        val s = SeriesShelf.arrange(items, store).first { it.name == "Mairie City" }
        assertEquals(listOf("Volume 1", "Volume 2"), SeriesShelf.preview(items, store, s, DiscNaming.VOLUME))
        assertEquals(listOf("MAIRIE_CITY_SEASON_1_DISC_1", "MAIRIE_CITY_SEASON_1_DISC_2"), SeriesShelf.preview(items, store, s, DiscNaming.FILE))
        assertTrue(store.map.isEmpty())
    }
}
