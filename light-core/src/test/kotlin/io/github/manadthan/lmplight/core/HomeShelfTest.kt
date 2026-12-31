package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-109 A1, A2, A3, A6 — grille, liste, filtres, tris et recherche de l'accueil (noms inventés, sauf les disques des tables publiques). */
class HomeShelfTest {
    private class MemStore : KeyValueStore {
        val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    private val store = MemStore()
    private val opened = HashMap<String, KnownDisc>()
    private val driveIds = HashMap<String, String>()
    private val pinned = HashSet<String>()
    private val states = HashMap<String, DiscState>()
    private val played = HashMap<String, Long>()
    private val added = HashMap<String, Long>()

    private fun cd(title: String, artist: String, number: Int? = null, addedMs: Long = 0) = CdDisc("CD/$artist - $title/", "$title$number", title, artist, "1999", true,
        listOf(CdTrack(1, "Un", null, 1_000, CloudFile("f", "f.flac", 1, null))), emptyMap(), discNumber = number, addedMs = addedMs)

    private fun home(isos: List<String>, cds: List<CdDisc> = emptyList()): HomeShelf {
        val items = LightLibrary.build(isos.map { CloudIso(CloudObject(it, 1, null), "$it.iso", null, null) }) { opened[it.key] }
        val series = BoxShelf.mark(SeriesShelf.arrange(items, store), store) { null }
        return HomeShelf(series, CdShelf.arrange(cds, store), HomeFacts(
            state = { states[it.isoKey] ?: DiscState(false, null) }, touched = { it.isoKey in states }, pinned = { it.isoKey in pinned },
            playedAt = { played[it.isoKey] ?: 0 }, addedAt = { added[it.isoKey] ?: 0 }, driveDiscId = { driveIds[it.isoKey] },
            cdStarted = { it.id in states }, cdPlayedAt = { played[it.id] ?: 0 }))
    }

    private val isos = listOf("DBZ/DBZ_VOL_18", "DBZ/DBZ_VOL_19", "MAIRIE_CITY_SEASON_1_DISC_1", "MAIRIE_CITY_SEASON_1_DISC_2", "MAIRIE_CITY_SEASON_1_DISC_3",
        "Boites/Trois/DRAGON_BOX_S3_D1", "Boites/Trois/DRAGON_BOX_S3_D3", "Films/DSSD10371", "Films/DSSD10372", "Été à la mer")
    private val cds = listOf(cd("Zelda, la légende", "Koji", addedMs = 50), cd("Chansons", "Émile", 1), cd("Chansons", "Émile", 2), cd("Airs", "Zoé", addedMs = 900))

    private fun HomeResult.titles() = (dvds + cds).map { it.title + " / " + it.subtitle }
    private fun HomeShelf.titles(f: HomeFilter = HomeFilter(), s: HomeSort = HomeSort.NAME, q: String = "") = show(f, s, q).titles()

    // --- A1

    @Test fun everyDiscIsInOneCase() {
        val h = home(isos, cds)
        val r = h.show(HomeFilter(), HomeSort.NAME)
        assertEquals(isos.sorted(), r.dvds.flatMap { c -> c.discs.map { it.isoKey } }.sorted())
        assertEquals(cds.size, r.cds.sumOf { it.discCount })
        assertTrue("pas d'épisodes sans recherche", r.episodes.isEmpty())
        assertEquals(listOf("Boites, Trois", "Dragon Ball Z, Vol. 18"), listOf(r.dvds[0], r.dvds.first { it.name == "Vol. 18" }).map { "${it.series.name.replace("DBZ", "Dragon Ball Z")}, ${it.name}" })
    }

    @Test fun vagueNamesShowTheirSeriesFirst() {
        val t = home(isos, cds).titles()
        assertTrue("$t", t.containsAll(listOf("DBZ / Vol. 18", "Mairie City / Saison 1", "Trois / Boites", "Été à la mer / DVD", "Chansons / Émile", "Airs / Zoé")))
        assertEquals("« Autres DVD » après les séries, les CD par titre", listOf("Été à la mer / DVD", "Airs / Zoé", "Chansons / Émile", "Zelda, la légende / Koji"), t.takeLast(4))
    }

    @Test fun statusesOfABox() {
        fun case() = home(isos).show(HomeFilter(), HomeSort.NAME).dvds.single { it.series.name == "Mairie City" }
        fun flags() = case().let { listOf(it.inProgress, it.unwatched, it.pinned) }
        val (a, b, c) = isos.slice(2..4)
        assertEquals(listOf(false, true, false), flags())
        states[a] = DiscState(true, null)
        assertEquals("un disque vu sur trois : en cours", listOf(true, false, false), flags())
        states[b] = DiscState(false, null)                       // un titre déjà vu d'un DVD quelconque : ni coche ni barre
        pinned += c
        assertEquals("un disque sur l'appareil suffit", listOf(true, false, true), flags())
        assertFalse("la flèche de la jaquette veut dire « tous »", case().state.offline)
        listOf(a, b, c).forEach { states[it] = DiscState(true, null) }
        assertEquals("tout vu : ni en cours ni non vu", listOf(false, false, true), flags())
    }

    @Test fun countsAreTheCasesShown() {
        states[isos[0]] = DiscState(false, 0.4f); states[isos[2]] = DiscState(true, null); states["Airs"] = DiscState(false, null); states["Airsnull"] = DiscState(false, null)
        pinned += isos[0]; pinned += isos[5]
        val h = home(isos, cds)
        for (q in listOf("", "z", "18", "chansons", "rien du tout")) for (k in HomeKind.entries) for (s in listOf(null) + HomeStatus.entries) {
            val f = HomeFilter(k, s)
            val r = h.show(f, HomeSort.NAME, q)
            assertEquals("$f « $q »", r.dvds.size + r.cds.size, h.count(f, q))
        }
        assertEquals(listOf("DBZ / Vol. 18", "Mairie City / Saison 1", "Airs / Zoé"), h.titles(HomeFilter(status = HomeStatus.IN_PROGRESS)))
        assertEquals(listOf("Airs / Zoé"), h.titles(HomeFilter(HomeKind.CD, HomeStatus.IN_PROGRESS)))
        assertEquals(listOf("Trois / Boites", "DBZ / Vol. 18"), h.titles(HomeFilter(status = HomeStatus.PINNED)))
        assertEquals("un CD n'est ni « non vu » ni « téléchargé »", 0, h.count(HomeFilter(HomeKind.CD, HomeStatus.UNWATCHED)) + h.count(HomeFilter(HomeKind.CD, HomeStatus.PINNED)))
    }

    @Test fun chipsCombineAndToggle() {
        val f = HomeFilter(HomeKind.DVD).toggle(HomeStatus.PINNED)
        assertEquals(HomeFilter(HomeKind.DVD, HomeStatus.PINNED), f)
        assertEquals(HomeFilter(HomeKind.DVD, HomeStatus.UNWATCHED), f.toggle(HomeStatus.UNWATCHED))
        assertEquals(HomeFilter(HomeKind.DVD), f.toggle(HomeStatus.PINNED))
        assertEquals("S12 : hors-ligne", HomeFilter(), f.offline())
        assertEquals(HomeFilter(status = HomeStatus.IN_PROGRESS), HomeFilter(HomeKind.CD, HomeStatus.IN_PROGRESS).offline())
        assertFalse(HomeFilter().active)
    }

    @Test fun sorts() {
        played[isos[4]] = 30; played[isos[1]] = 40; played["Chansons2"] = 5
        added[isos[9]] = 100; added[isos[6]] = 200; added[isos[5]] = 1
        val h = home(isos, cds)
        val name = h.titles()
        val byDate = h.titles(s = HomeSort.PLAYED)
        assertEquals(listOf("DBZ / Vol. 19", "Mairie City / Saison 1"), byDate.take(2))
        assertEquals("sans date : à la fin, par nom", name.filter { "CD" !in it && it !in byDate.take(2) }.take(3), byDate.drop(2).take(3))
        assertEquals(listOf("Chansons / Émile", "Airs / Zoé", "Zelda, la légende / Koji"), byDate.takeLast(3))
        val r = h.titles(s = HomeSort.ADDED)
        assertEquals("le disque le plus récent de la case", listOf("Trois / Boites", "Été à la mer / DVD"), r.take(2))
        assertEquals(listOf("Airs / Zoé", "Zelda, la légende / Koji", "Chansons / Émile"), r.takeLast(3))
        assertEquals(listOf(HomeSort.PLAYED, HomeSort.ADDED, HomeSort.NAME), HomeSort.entries.map { it.next() })
    }

    // --- A2

    private fun HomeShelf.episodes(q: String, f: HomeFilter = HomeFilter()) = show(f, HomeSort.NAME, q).episodes.map { "${it.title} | ${it.place} | ${it.disc.isoKey}" }

    @Test fun searchFindsEpisodesOnTheirDisc() {
        val h = home(isos, cds)
        // Vol. 18 : ép. 103-108 ; coffret 3, disque 3 : ép. 99-105
        assertEquals(listOf("Épisode 105 | Boites, Trois · Disque 3 | ${isos[6]}", "Épisode 105 | DBZ, Vol. 18 | ${isos[0]}"), h.episodes("105"))
        assertEquals("l'épisode est dit une fois, pas aussi en case", emptyList<String>(), h.titles(q = "105"))
        assertEquals(listOf("À la poursuite de Garlic | Films · Disque 2 | Films/DSSD10372"), h.episodes("garlic"))
        assertEquals(1, h.episodes("GARLIC films").size)
        assertEquals("le nom de la série seul ne sort pas ses épisodes", emptyList<String>(), h.episodes("dbz"))
        assertEquals(listOf("DBZ / Vol. 18"), h.titles(q = "dbz 18"))
        assertEquals(1, h.episodes("dbz 104").size)
    }

    @Test fun searchIgnoresCaseAccentsAndPunctuation() {
        val h = home(isos, cds)
        assertEquals(listOf("Été à la mer / DVD"), h.titles(q = "  ETE a la  "))
        assertEquals(listOf("Chansons / Émile"), h.titles(q = "emile"))
        assertEquals(listOf("Zelda, la légende / Koji"), h.titles(q = "zelda la legende"))
        assertEquals("un nombre est entier", emptyList<String>(), h.titles(q = "8"))
        assertEquals("début d'une référence", listOf("Films / DVD"), h.titles(q = "1037"))
        assertTrue(h.show(HomeFilter(), HomeSort.NAME, "xyzz").isEmpty)
        assertEquals(h.show(HomeFilter(), HomeSort.NAME), h.show(HomeFilter(), HomeSort.NAME, "  , "))
    }

    @Test fun filtersApplyToTheSearch() {
        states[isos[0]] = DiscState(false, 0.4f)
        val h = home(isos, cds)
        assertEquals(1, h.episodes("105", HomeFilter(status = HomeStatus.IN_PROGRESS)).size)
        assertEquals(emptyList<String>(), h.episodes("105", HomeFilter(HomeKind.CD)))
        assertEquals(emptyList<String>(), h.titles(HomeFilter(HomeKind.DVD), q = "zelda"))
    }

    // --- A3 : tables publiques de `disc-titles.json`

    private val sitcom = "MAIRIE_CITY_SEASON_1_DISC_1"
    private fun idOf(disc: String) = DiscTitles.discs.entries.single { it.value.disc == disc }.key

    @Test fun episodeNamesFromDriveThenFromTheOpenedDisc() {
        assertEquals("identifiant inconnu", emptyList<String>(), home(isos).episodes("pilot"))
        assertEquals("ses autres mots sont trouvés", listOf("Mairie City / Saison 1"), home(isos).titles(q = "mairie"))
        driveIds[sitcom] = idOf("Friends, saison 1, disque 1")
        assertEquals(listOf("Épisode 1 — The Pilot | Mairie City, Saison 1 · Disque 1 | $sitcom"), home(isos).episodes("pilot"))
        opened[sitcom] = KnownDisc(null, "X", idOf("Spin City, saison 1, disque 1"))
        assertEquals("le disque ouvert l'emporte ; la copie du titre n'est pas répétée",
            listOf("Épisode 1 — Pilot | Mairie City, Saison 1 · Disque 1 | $sitcom"), home(isos).episodes("pilot"))
        assertEquals("rien de gardé : ni reprise ni « Vu » ne dépendent de Drive", emptyMap<String, String>(), store.map)
    }

    @Test fun episodesThatShareATitleAreFoundOnce() {
        driveIds[isos[9]] = idOf("Saint Seiya, Sanctuaire, volume 1")
        val h = home(isos)
        assertEquals(listOf("Épisode 1 — La légende des héros renaît | Été à la mer | ${isos[9]}"), h.episodes("heros renait"))
        assertEquals("ni « Épisodes 1 à 6 » ni bonus", emptyList<String>(), h.episodes("générique") + h.episodes("menus"))
    }

    /** Un film vu n'est plus « Non vu » ; l'avancement partagé avec la page web ne change pas. */
    @Test fun aWatchedTitleOfAnyDvdIsTouched() {
        val film = LightLibrary.build(listOf(CloudIso(CloudObject("f", 1, null), "Film.iso", null, null))) { KnownDisc(null, "FILM", "c") }.single()
        assertFalse(VolumeProgress.compute(film, store).isTouched)
        WatchedStore(store, "c").mark(film.progressKeys.first())
        val p = VolumeProgress.compute(film, store)
        assertTrue(p.isTouched); assertEquals(0, p.watchedCount); assertTrue(p.isUnwatched)
        assertTrue(VolumeProgress(1, 6, false).isTouched); assertTrue(VolumeProgress(0, 0, true).isTouched)
    }

    // --- A6

    @Test fun viewAndSortAreKept() {
        val s = LightSettings(store)
        assertEquals(HomeView.GRID to HomeSort.NAME, s.homeView to s.homeSort)
        for (v in HomeView.entries) { s.homeView = v; assertEquals(v, LightSettings(store).homeView) }
        for (v in HomeSort.entries) { s.homeSort = v; assertEquals(v, LightSettings(store).homeSort) }
        store.put("home_view", "MOSAIC"); store.put("home_sort", "")
        assertEquals(HomeView.GRID to HomeSort.NAME, s.homeView to s.homeSort)
    }
}
