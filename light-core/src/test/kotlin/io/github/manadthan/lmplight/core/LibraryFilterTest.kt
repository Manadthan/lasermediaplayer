package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-042 A1 / A2 — recherche, filtres bibliothèque, suivi par volume et bascule Vu/Non vu. */
class LibraryFilterTest {
    private class MemStore : KeyValueStore {
        private val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    private fun iso(key: String, name: String) = CloudIso(CloudObject(key, 4_000_000_000L, "etag-$key"), name, null, null)

    private fun sampleItems(): List<LibraryItem> {
        val isos = listOf(
            iso("k1", "DBZ_Vol_01.iso"),
            iso("k18", "DBZ_Vol_18.iso"),
            iso("k42", "DBZ_Vol_42.iso"),
            iso("kdvd", "Film_Été_Special.iso"),
        )
        val known = mapOf(
            "k1" to KnownDisc(1, "DBZ_01", "DISC_01"),
            "k18" to KnownDisc(18, "DBZ_18", "DISC_18"),
            "kdvd" to KnownDisc(null, "SUMMER", "DISC_DVD"),
        )
        return LightLibrary.build(isos) { known[it.key] }
    }

    @Test
    fun feat042A1SearchByEpisodeVolumeTitleAndAccents() {
        val items = sampleItems()
        val pinned = setOf("k18")
        val noProg = { _: LibraryItem -> VolumeProgress.UNKNOWN }

        // Recherche par numéro d'épisode : 105 appartient à Vol. 18 (ép. 103-108)
        val byEp = LibrarySearch.filter(items, "105", LibraryFilter.ALL, { it.iso.key in pinned }, noProg)
        assertEquals(listOf(18), byEp.map { it.volume })

        // Recherche par volume avec préfixe
        val byVol = LibrarySearch.filter(items, "vol 42", LibraryFilter.ALL, { it.iso.key in pinned }, noProg)
        assertEquals(listOf(42), byVol.map { it.volume })

        // Recherche insensible à la casse et aux accents sur DVD générique
        val byAccent = LibrarySearch.filter(items, "ete", LibraryFilter.ALL, { it.iso.key in pinned }, noProg)
        assertEquals(listOf("kdvd"), byAccent.map { it.iso.key })

        // Recherche vide → tous
        assertEquals(4, LibrarySearch.filter(items, "   ", LibraryFilter.ALL, { it.iso.key in pinned }, noProg).size)

        // Recherche sans correspondance
        assertTrue(LibrarySearch.filter(items, "999", LibraryFilter.ALL, { it.iso.key in pinned }, noProg).isEmpty())
    }

    @Test
    fun feat042A1VolumeProgressFiltersCountsAndBadges() {
        val store = MemStore()
        val items = sampleItems()
        val vol1 = items.first { it.volume == 1 }
        val vol18 = items.first { it.volume == 18 }
        val vol42 = items.first { it.volume == 42 }
        val dvd = items.first { it.generic }

        // Vol. 1 : tous les 6 épisodes vus → terminé
        val w1 = WatchedStore(store, "DISC_01")
        for (ep in vol1.episodes) w1.mark(ep)

        // Vol. 18 : 2 épisodes vus + 1 reprise sur ép. 105 → en cours
        val w18 = WatchedStore(store, "DISC_18")
        w18.mark(103); w18.mark(104)
        val r18 = ResumeStore(store, "DISC_18")
        r18.save(105, 120_000L, EpisodeChapters(listOf(0L, 1_200_000L), 1_440_000L), "fr_vf")

        val p1 = VolumeProgress.compute(vol1, store)
        val p18 = VolumeProgress.compute(vol18, store)
        val p42 = VolumeProgress.compute(vol42, store)
        val pdvd = VolumeProgress.compute(dvd, store)

        assertTrue(p1.isComplete)
        assertFalse(p1.isInProgress)
        assertFalse(p1.isUnwatched)
        assertEquals(UiBadge("✓ 6/6", BadgeKind.WATCHED), EpisodeBadges.forVolumeProgress(p1))

        assertFalse(p18.isComplete)
        assertTrue(p18.isInProgress)
        assertTrue(p18.hasResume)
        assertEquals(2, p18.watchedCount)
        assertEquals(UiBadge("2/6", BadgeKind.RESUME), EpisodeBadges.forVolumeProgress(p18))

        // Vol. 42 jamais ouvert (known == null) → non vu, pas de badge
        assertTrue(p42.isUnwatched)
        assertNull(EpisodeBadges.forVolumeProgress(p42))

        // DVD générique sans reprise → non vu, pas de badge
        assertTrue(pdvd.isUnwatched)
        assertNull(EpisodeBadges.forVolumeProgress(pdvd))

        val pinned = setOf("k18")
        val progressOf = { it: LibraryItem -> VolumeProgress.compute(it, store) }
        val counts = LibrarySearch.counts(items, { it.iso.key in pinned }, progressOf)
        assertEquals(4, counts[LibraryFilter.ALL])
        assertEquals(1, counts[LibraryFilter.OFFLINE])
        assertEquals(1, counts[LibraryFilter.IN_PROGRESS])
        assertEquals(2, counts[LibraryFilter.UNWATCHED]) // Vol. 42 + DVD
        assertEquals(1, counts[LibraryFilter.GENERIC])

        // Combinaison filtre + recherche
        val res = LibrarySearch.filter(items, "105", LibraryFilter.IN_PROGRESS, { it.iso.key in pinned }, progressOf)
        assertEquals(listOf(18), res.map { it.volume })
    }

    @Test
    fun feat042A2WatchedStoreUnmarkToggleAndProgressSyncCompatibility() {
        val store = MemStore()
        val discId = "0123456789abcdef0123456789abcdef"
        val discKey = "DVD_VIDEO|$discId"
        val w = WatchedStore(store, discId)
        assertFalse(w.isWatched(103))

        assertTrue(w.toggle(103))
        assertTrue(w.isWatched(103))
        w.mark(104)

        val bridge = LightProgressBridge(store, "TabS3")
        val before = bridge.readLocalValues()[discKey]!!
        assertEquals(setOf(103, 104), before.watched)

        // Démarquer 103 → retiré du store et de LightProgressBridge
        assertFalse(w.toggle(103))
        assertFalse(w.isWatched(103))
        val after = bridge.readLocalValues()[discKey]!!
        assertEquals(setOf(104), after.watched)

        w.unmark(104)
        assertFalse(w.isWatched(104))
        assertNull(bridge.readLocalValues()[discKey])
    }
}
