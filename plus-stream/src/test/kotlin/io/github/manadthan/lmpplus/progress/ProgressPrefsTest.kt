package io.github.manadthan.lmpplus.progress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-020b — progression lue dans les préférences de l'appli et réécrite sans toucher au reste. */
class ProgressPrefsTest {
    private val id = "27c4b8bc89ac810d18442e8742b3ea7f"
    private val key = "DVD_VIDEO|$id"

    private class MapEditor(val map: MutableMap<String, Any?>) : ProgressPrefs.Editor {
        override fun putInt(key: String, value: Int) { map[key] = value }
        override fun putLong(key: String, value: Long) { map[key] = value }
        override fun putString(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
    }

    /** Préférences comme les écrivent `ResumeStore` et `EpisodeBookmarkStore` (Vol. 18, ép. 104 à 12:34). */
    private fun resumePrefs() = mutableMapOf<String, Any?>(
        "$key|title" to 3, "$key|time" to 754_000L, "$key|length" to 1_500_000L, "$key|mode" to "MENUS",
        "$key|options" to ":demux=dvdnav\n:prefetch-buffer-size=256",
        "$key|audio" to 2, "$key|sub" to 1,                                       // pistes : jamais touchées
        "BLURAY|abc|time" to 10L,                                                 // autre type : ignoré
        "DVD_VIDEO|DBZ_VOL_18|time" to 5L,                                       // repli par étiquette : ignoré
        "DVD_VIDEO|0f584fa2fa6f21f47a575cbcaf486a69|v2|time" to 60_000L, "DVD_VIDEO|0f584fa2fa6f21f47a575cbcaf486a69|v2|title" to 5,
    )
    private fun bookmarkPrefs() = mutableMapOf<String, Any?>(
        "$id|ep" to 104, "$id|title" to 3, "$id|time" to 754_000L, "$id|at" to 1L, "$id|watched" to "103,104",
        "DBZ_VOL_18|ep" to 104, "DBZ_VOL_18|time" to 754_000L, "DBZ_VOL_18|watched" to "103",   // étiquette : ignorée
        "$id|offset|104|2" to 40L,                                                // décalage FLAC : jamais touché
    )

    @Test fun readsResumeBookmarksAndWatched() {
        val v = ProgressPrefs.read(resumePrefs(), bookmarkPrefs())
        assertEquals(setOf(key, "DVD_VIDEO|0f584fa2fa6f21f47a575cbcaf486a69"), v.keys)
        val d = v.getValue(key)
        assertEquals(ResumeData(3, 754_000, 1_500_000, "MENUS", listOf(":demux=dvdnav", ":prefetch-buffer-size=256")), d.resume[""])
        assertEquals(BookmarkData(104, 3, 754_000), d.bookmark)
        assertEquals(setOf(103, 104), d.watched)
        assertEquals(ResumeData(5, 60_000, 0, "DIRECT"), v.getValue("DVD_VIDEO|0f584fa2fa6f21f47a575cbcaf486a69").resume["v2"])
    }

    @Test fun writeRoundTripsAndLeavesOtherValues() {
        val resume = resumePrefs(); val bms = bookmarkPrefs()
        val current = ProgressPrefs.read(resume, bms)
        val v42 = "DVD_VIDEO|0123456789abcdef0123456789abcdef"
        val target = current - "DVD_VIDEO|0f584fa2fa6f21f47a575cbcaf486a69" +
            (key to current.getValue(key).copy(resume = mapOf("" to ResumeData(4, 900_000, 1_400_000, "MENUS")), watched = setOf(103, 104, 105))) +
            (v42 to DiscValues(bookmark = BookmarkData(160, 2, 30_000), watched = setOf(159)))
        val n = ProgressPrefs.write(current, target, MapEditor(resume), MapEditor(bms), nowMs = 99)
        assertEquals(5, n)                        // reprise 18, déjà vu 18, reprise v2 effacée, marque-page 42, déjà vu 42
        assertEquals(target, ProgressPrefs.read(resume, bms))
        assertEquals(2, resume["$key|audio"]); assertEquals(1, resume["$key|sub"])
        assertEquals(10L, resume["BLURAY|abc|time"]); assertEquals(5L, resume["DVD_VIDEO|DBZ_VOL_18|time"])
        assertEquals("103", bms["DBZ_VOL_18|watched"]); assertEquals(40L, bms["$id|offset|104|2"])
        assertEquals(99L, bms["0123456789abcdef0123456789abcdef|at"])
        assertTrue(resume.keys.none { it.startsWith("DVD_VIDEO|0f584fa2fa6f21f47a575cbcaf486a69|v2|") })
        assertEquals(0, ProgressPrefs.write(target, target, MapEditor(resume), MapEditor(bms), 100))
    }

    @Test fun erasingBookmarkAndWatched() {
        val resume = resumePrefs(); val bms = bookmarkPrefs()
        val current = ProgressPrefs.read(resume, bms)
        ProgressPrefs.write(current, current - key, MapEditor(resume), MapEditor(bms), 1)
        assertTrue(resume.keys.none { it.startsWith("$key|") && !it.endsWith("|audio") && !it.endsWith("|sub") })
        assertTrue(bms.keys.none { it.startsWith("$id|") && !it.contains("offset") })
    }

    /** Bout en bout local : préférences → datation → fusion avec le cloud → préférences. */
    @Test fun prefsThroughEngine() {
        val resume = resumePrefs(); val bms = bookmarkPrefs()
        val local = ProgressMerge.stamp(ProgressDoc.EMPTY, ProgressPrefs.read(resume, bms), 1_000, "rp6")
        val v42 = "DVD_VIDEO|0123456789abcdef0123456789abcdef"
        val cloud = ProgressDoc(discs = mapOf(v42 to DiscProgress(watched = mapOf("159" to WatchMark(true, 500, "tab")))))
        val merged = ProgressMerge.merge(local, cloud)
        ProgressPrefs.write(ProgressPrefs.read(resume, bms), ProgressMerge.values(merged), MapEditor(resume), MapEditor(bms), 2_000)
        assertEquals("159", bms["0123456789abcdef0123456789abcdef|watched"])
        assertEquals(754_000L, resume["$key|time"])
    }

    /** FEAT-085 S6 — les reprises par épisode de LMP Light traversent Plus : ni effacées, ni redatées, ni écrites dans ses préférences. */
    @Test fun lightPointsAreLeftAlone() {
        val resume = resumePrefs(); val bms = bookmarkPrefs(); val point = Stamped(ResumeData(103, 60_000, 0, "fr_vf"), 500, "tab")
        val base = ProgressDoc(discs = mapOf(key to DiscProgress(resume = mapOf("ep103" to point, "" to Stamped(ResumeData(1, 5, 5, "DIRECT"), 500, "rp6")))))
        val doc = ProgressMerge.stamp(base, ProgressPrefs.keepForeign(base, emptyMap()), 1_000, "rp6").discs.getValue(key)
        assertEquals(point, doc.resume["ep103"]); assertEquals(Stamped<ResumeData>(null, 1_000, "rp6"), doc.resume[""])
        val current = ProgressPrefs.read(resume, bms)
        assertEquals(0, ProgressPrefs.write(current, ProgressPrefs.keepForeign(base, current), MapEditor(resume), MapEditor(bms), 1))
        assertTrue(resume.keys.none { "ep103" in it })
    }
}
