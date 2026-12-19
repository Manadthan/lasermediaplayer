package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** FEAT-030a S3 — reconnaissance du volume d'après l'étiquette (catalogue Pony Canyon de plus-sync). */
class LightDiscTest {
    @Test fun recognize() {
        assertEquals(18, LightDisc.recognize(listOf("DBZ_VOL_18"), 8))
        assertEquals(21, LightDisc.recognize(listOf("DRAGON_BALL_Z_21"), 8))
        assertEquals(42, LightDisc.recognize(listOf("UNKNOWN", "DRAGONBALL_Z_42"), 8))
        // Vol. 23 : 5 épisodes → 7 titres suffisent
        assertEquals(23, LightDisc.recognize(listOf("DBZ_VOL_23"), 7))
        assertNull(LightDisc.recognize(listOf("DBZ_VOL_18"), 7))            // titres manquants
        assertNull(LightDisc.recognize(listOf("SOME_MOVIE_18"), 8))         // pas DBZ
        assertNull(LightDisc.recognize(listOf("DBZ_VOL_60"), 8))            // hors des 49 volumes
        assertNull(LightDisc.recognize(emptyList(), 8))
    }

    @Test fun ptt() {
        val pgc = Pgc(listOf(
            CellPlayback(0, 0, 0, 10, 19), CellPlayback(1, 1, 20, 30, 39), CellPlayback(3, 1, 40, 50, 59), CellPlayback(0, 0, 60, 70, 79),
        ), listOf(1, 2, 4))
        val v = VtsIfo(0, listOf(listOf(Ptt(1, 1), Ptt(1, 2), Ptt(1, 3))), listOf(pgc))
        assertEquals(2..3, pgc.programCells(2))
        // la cellule 3 (angle 2 du bloc) est sautée
        assertEquals(listOf(1 to 1, 1 to 2, 1 to 4), v.cellRefsOf(1))
        assertEquals(listOf(1 to 2), v.cellRefsOf(1, 2..2))
        assertEquals(listOf(20L), v.cellsOf(1, 2..2).map { it.firstSector })
    }
}
