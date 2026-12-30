package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** FEAT-107 — nom de l'épisode à la place de « Titre n ». */
class DiscTitlesTest {
    private fun disc(name: String) = DiscTitles.discs.values.single { it.disc == name }
    private fun idOf(name: String) = DiscTitles.discs.entries.single { it.value.disc == name }.key

    /** A1 — la table : 59 disques, aucun nom vide, aucun nom deux fois sur un disque, épisodes sans trou. */
    @Test fun table() {
        assertEquals(59, DiscTitles.discs.size)
        for ((id, d) in DiscTitles.discs) {
            assertTrue(id, Regex("[0-9a-f]{32}").matches(id)); assertTrue(d.disc, d.titles.isNotEmpty())
            val names = d.titles.values.map { it.full }
            assertTrue(d.disc, names.all { it.isNotBlank() && it == it.trim() })
            assertEquals(d.disc, emptyList<String>(), names.groupBy { it }.filter { it.value.size > 1 }.keys.toList())
        }
        fun numbers(series: String) = DiscTitles.discs.values.filter { it.disc.startsWith("$series, ") }.flatMap { d ->
            (d.titles.values + d.chapters[4].orEmpty().values).filter { "(copie)" !in it.label }
                .mapNotNull { Regex("^Épisodes? (\\d+)(?: et (\\d+))?$").find(it.label)?.groupValues }.flatMap { g -> listOf(g[1], g[2]).filter { it.isNotEmpty() }.map(String::toInt) }
        }.sorted()
        for ((series, last) in listOf("Friends, saison 1" to 24, "Cowboy Bebop" to 23, "Dragon Ball Z Kai" to 54, "Spin City, saison 1" to 24,
            "Spin City, saison 2" to 24, "Spin City, saison 3" to 26, "Spin City, saison 4" to 26, "Saint Seiya, Sanctuaire" to 73)) assertEquals(series, (1..last).toList(), numbers(series))
    }

    /** A1 — S1, S3, S6 : nom, copie, tout lire ; titre non relevé et disque inconnu : « Titre n ». */
    @Test fun names() {
        fun label(d: String, t: Int) = disc(d).titles[t]?.full
        assertEquals("Épisode 1 — The Pilot", label("Friends, saison 1, disque 1", 6))
        assertEquals("Épisodes 16 et 17 — The One With Two Parts", label("Friends, saison 1, disque 3", 4))
        assertEquals("Épisode 1 (copie) — Pilot", label("Spin City, saison 1, disque 1", 2))
        assertEquals("Épisodes 1 à 6 — à la suite", label("Dragon Ball Z Kai, disque 1", 5))
        assertEquals("Bande-annonce : Fusions", label("Dragon Ball, les films, disque 7", 3))
        assertNull("nommé par MovieBox", label("Dragon Ball, les films, disque 7", 1)); assertNull(label("Friends, saison 1, disque 1", 7))
        assertNull(DiscTitles.of(null)); assertNull(DiscTitles.of("0".repeat(32)))
        assertEquals("Titre 7", EpisodeRef(7, 7, generic = true).fullLabel)
        val named = EpisodeRef(6, 6, generic = true, name = "Épisode 1", detail = "The Pilot")
        assertEquals("Épisode 1", named.label); assertEquals("Épisode 1 — The Pilot", named.fullLabel)
        assertEquals("clé de reprise inchangée", 6, named.episode)
    }

    /** A3 — S2 : l'ordre des épisodes, les autres titres ensuite ; ailleurs, l'ordre du DVD. */
    @Test fun order() {
        assertEquals(listOf(6, 1, 2, 3, 4, 5, 7, 15), disc("Friends, saison 1, disque 1").sorted((1..7) + 15) { it })
        assertEquals((1..15).toList(), disc("Dragon Ball Z Kai, disque 1").sorted((1..15).toList()) { it })
    }

    /** A4 — S5 : « Reprendre » d'un disque ouvert avant cette version, sur cet appareil ou un autre ; la clé reste le n° de titre. */
    @Test fun resumeShelf() {
        val iso = CloudIso(CloudObject("k1", 7_000_000_000L, null), "FRIENDS.iso", null, null)
        fun shelf(id: String, key: Int, known: Boolean): LastPlayed {
            val store = MemStore()
            ResumeStore(store, id).save(key, 600_000, EpisodeChapters(listOf(0L), 1_462_000L), null)
            LastPlayedStore(store).save(LastPlayed("k1", "FRIENDS.iso", null, id, key, "Titre $key", 600_000, 1_462_000, null, 5))
            return ResumeShelf.build(LightLibrary.build(listOf(iso)) { if (known) KnownDisc(null, "FRIENDS_SEASON_1", id) else null }, store).single()
        }
        val friends = idOf("Friends, saison 1, disque 1")
        for (known in listOf(true, false)) shelf(friends, 6, known).let { assertEquals("Épisode 1", it.title); assertEquals(6, it.episode) }
        assertEquals("Titre 7", shelf(friends, 7, true).title)
        assertEquals("Titre 6", shelf("0".repeat(32), 6, true).title)
    }

    /** A2 — vrais IFO : chaque titre relevé existe, et chaque chapitre nommé commence où le menu du disque l'envoie. */
    @Test fun realDiscs() {
        val dir = File(System.getenv("MEDIA_DIR") ?: "/home/user/lab-media", "extraits")
        val isos = dir.listFiles().orEmpty().filter { it.extension == "iso" }.sortedBy { it.name }
        assumeTrue("extraits des disques absents", isos.isNotEmpty())
        var named = 0
        for (f in isos) FileByteSource(f).use { src ->
            val d = LightDisc.open(src, "quelconque.iso"); val n = DiscTitles.of(d.discId) ?: return@use
            named++
            val titles = d.allTitles()
            assertEquals(f.name, emptySet<Int>(), n.titles.keys - titles.map { it.title }.toSet())
            assertEquals(f.name, emptyList<String>(), d.genericTitles().filter { it.name == null }.map { it.ref.label })
            for ((t, starts) in n.chapters) {
                val ref = titles.single { it.title == t }.ref
                val chapters = d.cellChapters(ref); val cells = d.seekTables(ref).size
                assertEquals(cells, chapters.size)
                // rang dans la liste « Chapitres » du lecteur = n° de chapitre du DVD
                val ranks = chapters.filterIndexed { i, c -> i == 0 || c != chapters[i - 1] }
                assertEquals("${f.name} titre $t", (1..ranks.size).toList(), ranks)
                assertTrue(starts.keys.all { it in ranks })
                starts.forEach { (c, name) -> assertEquals(name.full, d.chapterName(ref, c)) }
                assertNull(d.chapterName(ref, starts.keys.first() + 1))
            }
        }
        println("Disques relevés : $named sur ${isos.size} extraits, tous leurs titres de plus d'une minute nommés")
        assertTrue("$named", named >= 28)
    }
}
