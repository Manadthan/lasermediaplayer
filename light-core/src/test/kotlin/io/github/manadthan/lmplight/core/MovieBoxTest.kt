package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/** Noms des films du coffret « Dragon Box The Movies » sur la page du disque (retouche FEAT-047). */
class MovieBoxTest {
    private val min = 60_000L
    private fun title(n: Int, ms: Long) = GenericTitle(n, 5, ms, emptyList(), 16f / 9f, false)
    private val box1 = MovieBox.find("DSSD10371")!!

    /** Vrais en-têtes des 8 disques (hors Git) : chaque film nomme le bon titre, les bonus ont le nom relevé dans les menus (FEAT-107). */
    @Test fun realDiscs() {
        val dir = File(System.getenv("MEDIA_DIR") ?: "/home/user/lab-media", "films")
        assumeTrue("en-têtes des disques de films absents", File(dir, "DSSD10371.entetes.iso").isFile)
        val names = (1..8).flatMap { n ->
            FileByteSource(File(dir, "DSSD1037$n.entetes.iso")).use { src ->
                val d = LightDisc.open(src, "quelconque.iso")
                assertNull(d.filmProblem); assertFalse(d.known().plain); assertTrue(d.episodes.isEmpty())
                assertEquals("Dragon Ball, les films, disque $n", d.shelfName)
                val (films, rest) = d.allTitles().partition { it.title <= d.filmDisc!!.films.size }
                assertTrue(rest.isNotEmpty()); rest.forEach { assertEquals(DiscTitles.of(d.discId)!!.titles[it.title]?.full ?: "Titre ${it.title}", it.ref.fullLabel) }
                println("Films disque $n : " + films.joinToString { "T${it.title} ${it.ref.label} ${it.durationLabel}" })
                films.map { it.ref.label }
            }
        }
        assertEquals((1..8).flatMap { MovieBox.find("DSSD1037$it")!!.films }, names)
        assertEquals(17, names.size)
    }

    @Test fun unexpectedLayoutNamesNothing() {
        val good = listOf(title(1, 50 * min), title(2, 45 * min), title(3, 46 * min), title(4, min))
        assertNull(MovieBox.layoutProblem(box1, good))
        assertNotNull("film manquant", MovieBox.layoutProblem(box1, good.take(2)))
        assertNotNull("tout lire en premier", MovieBox.layoutProblem(box1, listOf(title(1, 141 * min)) + (2..4).map { title(it, 46 * min) }))
        assertNotNull("film court", MovieBox.layoutProblem(box1, good.map { if (it.title == 2) title(2, 10 * min) else it }))
    }

    /** « Reprendre » de l'accueil : le nom du film, même si une version plus ancienne avait gardé « Titre 2 ». */
    @Test fun resumeShelfShowsFilm() {
        val id = "3a52ca46f7b1b5b7a273acfa3c71fc9d"
        val iso = CloudIso(CloudObject("k1", 7_000_000_000L, null), "DSSD10371.iso", null, null)
        fun shelfTitle(key: Int, plain: Boolean): String {
            val store = MemStore()
            ResumeStore(store, id).save(key, 600_000, EpisodeChapters(listOf(0L, 300_000L, 900_000L, 1_500_000L), 2_686_000L), null)
            LastPlayedStore(store).save(LastPlayed("k1", "DSSD10371.iso", null, id, key, "Titre $key", 600_000, 2_686_000, null, 5))
            val items = LightLibrary.build(listOf(iso)) { KnownDisc(null, "DSSD10371", id, plain) }
            return ResumeShelf.build(items, store).single().title
        }
        assertEquals("Le Château du démon", shelfTitle(2, false))
        assertEquals("Résumé en images : La Légende de Shenron", shelfTitle(5, false))
        assertEquals("Titre 12", shelfTitle(12, false))
        assertEquals("Titre 2", shelfTitle(2, true))
    }
}
