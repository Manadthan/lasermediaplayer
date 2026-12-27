package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-030b A5 — points de reprise : clé `DVD_VIDEO|<discId>`, seuils, affichage, piste mémorisée. */
class ResumeStoreTest {
    private class Mem : KeyValueStore {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
    }

    private val chapters = EpisodeChapters(listOf(0, 109_109, 712_000, 1_352_685, 1_448_781), 1_479_979)

    @Test fun saveReadClear() {
        val kv = Mem()
        val s = ResumeStore(kv, "0123456789abcdef0123456789abcdef")
        assertEquals("DVD_VIDEO|0123456789abcdef0123456789abcdef", s.discKey)
        assertNull(s.get(103))
        val p = s.save(103, 754_000, chapters, "jp_broadcast_tv")!!
        assertEquals("Reprise 12:34", p.label)
        assertEquals(ResumePoint(103, 754_000, "jp_broadcast_tv"), s.get(103))
        assertTrue(kv.m.keys.single().contains("DVD_VIDEO|0123456789abcdef0123456789abcdef"))
        // autre disque, autre épisode : séparés
        assertNull(ResumeStore(kv, "ffff").get(103))
        assertNull(s.get(104))
        // < 10 s : pas de point de reprise (efface l'ancien)
        assertNull(s.save(103, 9_999, chapters, "fr_vf"))
        assertNull(s.get(103))
        s.save(103, 10_000, chapters, null)
        assertEquals(ResumePoint(103, 10_000, null), s.get(103))
        // à partir du début de l'aperçu : regardé, effacé
        assertNull(s.save(103, 1_448_781, chapters, "fr_vf"))
        assertNull(s.get(103))
        assertNotNullSave(s)
    }

    private fun assertNotNullSave(s: ResumeStore) {
        assertEquals(1_448_780L, s.save(103, 1_448_780, chapters, "fr_vf")!!.positionMs)
        s.clear(103); assertNull(s.get(103))
    }

    @Test fun periodicAndLabels() {
        assertFalse(ResumeStore.due(19_999, 10_000))
        assertTrue(ResumeStore.due(20_000, 10_000))
        assertFalse(ResumeStore.keeps(5_000, chapters))
        assertTrue(ResumeStore.keeps(600_000, chapters))
        assertEquals("Reprise 1:05", ResumePoint(1, 65_400, null).label)
        assertEquals("1:02:03", Jumps.clock(3_723_000))
        assertEquals(1_448_781L, chapters.previewStartMs)
    }

    /** FEAT-083 A3 — film de 12 chapitres : reprise gardée après le 5e, « Vu » à 95 % ; 5 chapitres ou épisode : inchangé. */
    @Test fun feat083FilmKeepsItsResumePoint() {
        val starts = List(12) { it * 400_000L }; val film = EpisodeChapters(starts, 4_800_000L, generic = true)
        assertEquals(4_560_000L, film.previewStartMs)
        assertTrue(ResumeStore.keeps(1_600_000L, film)); assertTrue(ResumeStore.keeps(4_559_999L, film)); assertFalse(ResumeStore.keeps(4_560_000L, film))
        assertEquals(1_600_000L, EpisodeChapters(starts, 4_800_000L).previewStartMs)
        assertEquals(1_600_000L, EpisodeChapters(starts.take(5), 2_000_000L, generic = true).previewStartMs)
    }
}
