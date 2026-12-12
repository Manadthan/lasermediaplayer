package io.github.manadthan.lmpplus.progress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-020a A2 — datation des valeurs locales et fusion (dernier écrit gagnant, réunion des « déjà vu », effacements). */
class ProgressMergeTest {
    private val v18 = ProgressKeys.dvd("8a4f0c1e2b3d4c5e6f708192a3b4c5d6")
    private val v42 = ProgressKeys.dvd("0123456789abcdef0123456789abcdef")
    private fun resume(t: Long, title: Int = 3) = ResumeData(title, t, 1_500_000, "MENUS", listOf(":demux=dvdnav"))
    private fun bm(ep: Int, t: Long) = BookmarkData(ep, 3, t)
    private val min = 60_000L

    @Test fun keys() {
        assertEquals("DVD_VIDEO|8a4f0c1e2b3d4c5e6f708192a3b4c5d6", v18)
        assertTrue(ProgressKeys.isSynced(v18))
        assertFalse(ProgressKeys.isSynced("DVD_VIDEO|DBZ_VOL_18"))      // repli par étiquette : non synchronisé
        assertFalse(ProgressKeys.isSynced("CD_AUDIO|1+150+2000"))
        assertFalse(ProgressKeys.isSynced("DBZ_VOL_18"))                // marque-page enregistré sous l'étiquette
        assertFalse(ProgressKeys.isSynced("DVD_VIDEO|"))
    }

    @Test fun stampKeepsDatesOfUnchangedValuesAndDatesChanges() {
        val first = ProgressMerge.stamp(ProgressDoc.EMPTY,
            mapOf(v18 to DiscValues(mapOf("" to resume(754_000)), bm(104, 754_000), setOf(103))), 1000, "rp6", "RP6")
        val d = first.discs.getValue(v18)
        assertEquals(Stamped(resume(754_000), 1000, "rp6"), d.resume[""])
        assertEquals(WatchMark(true, 1000, "rp6"), d.watched["103"])
        assertEquals(mapOf("rp6" to "RP6"), first.devices)

        // rien de changé : mêmes dates (pas d'envoi inutile)
        val same = ProgressMerge.stamp(first,
            mapOf(v18 to DiscValues(mapOf("" to resume(754_000)), bm(104, 754_000), setOf(103))), 9000, "rp6")
        assertEquals(first.discs, same.discs)

        // position changée, épisode 104 vu, 103 retiré, disque 42 ajouté
        val next = ProgressMerge.stamp(first, mapOf(
            v18 to DiscValues(mapOf("" to resume(900_000)), bm(104, 900_000), setOf(104)),
            v42 to DiscValues(mapOf("v2" to resume(60_000, 5))),
        ), 5000, "rp6")
        val n = next.discs.getValue(v18)
        assertEquals(5000, n.resume.getValue("").at)
        assertEquals(WatchMark(false, 5000, "rp6"), n.watched["103"])
        assertEquals(WatchMark(true, 5000, "rp6"), n.watched["104"])
        assertEquals(Stamped(resume(60_000, 5), 5000, "rp6"), next.discs.getValue(v42).resume["v2"])
    }

    @Test fun stampDatesErasures() {
        val base = ProgressMerge.stamp(ProgressDoc.EMPTY,
            mapOf(v18 to DiscValues(mapOf("" to resume(754_000)), bm(104, 754_000))), 1000, "tab")
        // disque fini : point de reprise effacé (ResumeStore oublie le point en fin de disque), marque-page gardé
        val erased = ProgressMerge.stamp(base, mapOf(v18 to DiscValues(bookmark = bm(104, 754_000))), 2000, "tab")
        assertEquals(Stamped<ResumeData>(null, 2000, "tab"), erased.discs.getValue(v18).resume[""])
        assertSame(base.discs.getValue(v18).bookmark, erased.discs.getValue(v18).bookmark)
        // disque absent des préférences : tout effacé
        val gone = ProgressMerge.stamp(erased, emptyMap(), 3000, "tab")
        assertEquals(3000, gone.discs.getValue(v18).bookmark!!.at)
        assertNull(gone.discs.getValue(v18).bookmark!!.value)
        assertTrue(ProgressMerge.values(gone).isEmpty())
        // une clé d'étiquette n'entre jamais dans le fichier
        val label = ProgressMerge.stamp(ProgressDoc.EMPTY, mapOf("DVD_VIDEO|DBZ_VOL_18" to DiscValues(bookmark = bm(1, 1))), 1, "x")
        assertTrue(label.discs.isEmpty())
    }

    @Test fun lastWriteWinsPerDiscAndPerInformation() {
        // S1/S3 : RP6 arrête le Vol. 18 ép. 104 à 12:34 ; la Tab S3 avait une position plus ancienne mais un marque-page plus récent
        val rp6 = ProgressDoc(discs = mapOf(v18 to DiscProgress(
            resume = mapOf("" to Stamped(resume(754_000), 10 * min, "rp6")),
            bookmark = Stamped(bm(104, 754_000), 10 * min, "rp6"))))
        val tab = ProgressDoc(discs = mapOf(v18 to DiscProgress(
            resume = mapOf("" to Stamped(resume(100_000), 2 * min, "tab")),
            bookmark = Stamped(bm(105, 30_000), 20 * min, "tab"))))
        val m = ProgressMerge.merge(rp6, tab)
        assertEquals(resume(754_000), m.discs.getValue(v18).resume.getValue("").value)
        assertEquals(bm(105, 30_000), m.discs.getValue(v18).bookmark!!.value)
    }

    @Test fun watchedUnionAndDatedRemoval() {
        val a = ProgressDoc(discs = mapOf(v18 to DiscProgress(watched = mapOf(
            "103" to WatchMark(true, 1 * min, "rp6"), "104" to WatchMark(true, 1 * min, "rp6")))))
        val b = ProgressDoc(discs = mapOf(v18 to DiscProgress(watched = mapOf(
            "105" to WatchMark(true, 2 * min, "tab"),
            "104" to WatchMark(false, 3 * min, "tab"),      // « Marquer comme non vu » plus récent : retiré partout
            "103" to WatchMark(false, 0, "tab")))))          // retrait plus ancien que l'ajout : ignoré
        assertEquals(setOf(103, 105), ProgressMerge.values(ProgressMerge.merge(a, b)).getValue(v18).watched)
    }

    @Test fun newerErasureWinsAndOlderLoses() {
        val finished = ProgressDoc(discs = mapOf(v18 to DiscProgress(resume = mapOf("" to Stamped<ResumeData>(null, 5 * min, "tab")))))
        val stillPlaying = ProgressDoc(discs = mapOf(v18 to DiscProgress(resume = mapOf("" to Stamped(resume(1), 4 * min, "rp6")))))
        assertTrue(ProgressMerge.values(ProgressMerge.merge(finished, stillPlaying)).isEmpty())   // Q7
        val later = ProgressDoc(discs = mapOf(v18 to DiscProgress(resume = mapOf("" to Stamped(resume(2), 6 * min, "rp6")))))
        assertEquals(resume(2), ProgressMerge.values(ProgressMerge.merge(finished, later)).getValue(v18).resume[""])
    }

    @Test fun mergeIsCommutativeAssociativeIdempotentAndDeterministicOnTies() {
        val a = ProgressDoc(devices = mapOf("rp6" to "RP6"), discs = mapOf(
            v18 to DiscProgress(resume = mapOf("" to Stamped(resume(1), 7, "rp6")), watched = mapOf("1" to WatchMark(true, 7, "rp6")))))
        val b = ProgressDoc(devices = mapOf("tab" to "Galaxy Tab S3"), discs = mapOf(
            v18 to DiscProgress(resume = mapOf("" to Stamped(resume(2), 7, "tab")), watched = mapOf("1" to WatchMark(false, 7, "tab"))),
            v42 to DiscProgress(bookmark = Stamped(bm(160, 5), 3, "tab"))))
        val c = ProgressDoc(discs = mapOf(v42 to DiscProgress(bookmark = Stamped(bm(161, 9), 3, "tab"))))
        assertEquals(ProgressMerge.merge(a, b), ProgressMerge.merge(b, a))
        assertEquals(ProgressMerge.merge(ProgressMerge.merge(a, b), c), ProgressMerge.merge(a, ProgressMerge.merge(b, c)))
        assertEquals(ProgressMerge.merge(a, b), ProgressMerge.merge(ProgressMerge.merge(a, b), b))
        val m = ProgressMerge.merge(a, b)
        assertEquals("tab", m.discs.getValue(v18).resume.getValue("").device)    // même date : appareil le plus grand
        assertEquals(false, m.discs.getValue(v18).watched.getValue("1").watched) // même date : appareil le plus grand (tab)
        assertEquals(mapOf("rp6" to "RP6", "tab" to "Galaxy Tab S3"), m.devices)
    }

    @Test fun clocksWithinFiveMinutes() {
        // L'horloge de la tablette retarde de 4 min : un arrêt fait 6 min après celui du RP6 reste le plus récent.
        val skew = 4 * min
        val rp6 = ProgressDoc(discs = mapOf(v18 to DiscProgress(resume = mapOf("" to Stamped(resume(100), 100 * min, "rp6")))))
        val tab = ProgressDoc(discs = mapOf(v18 to DiscProgress(resume = mapOf("" to Stamped(resume(200), 106 * min - skew, "tab")))))
        assertEquals(resume(200), ProgressMerge.values(ProgressMerge.merge(rp6, tab)).getValue(v18).resume[""])
    }

    @Test fun unknownDiscsKeptAndValuesExposeOnlyLiveData() {
        val cloud = ProgressDoc(discs = mapOf(v42 to DiscProgress(resume = mapOf("" to Stamped(resume(9), 1, "pc")))))
        val local = ProgressMerge.stamp(ProgressDoc.EMPTY, mapOf(v18 to DiscValues(watched = setOf(103))), 2, "rp6")
        val v = ProgressMerge.values(ProgressMerge.merge(local, cloud))
        assertEquals(setOf(v18, v42), v.keys)
        assertEquals(setOf(103), v.getValue(v18).watched)
    }
}
