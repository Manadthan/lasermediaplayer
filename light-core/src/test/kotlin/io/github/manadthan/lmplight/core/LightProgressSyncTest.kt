package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.progress.BookmarkData
import io.github.manadthan.lmpplus.progress.DiscValues
import io.github.manadthan.lmpplus.progress.ProgressCodec
import io.github.manadthan.lmpplus.progress.ProgressDoc
import io.github.manadthan.lmpplus.progress.ProgressKeys
import io.github.manadthan.lmpplus.progress.ProgressMerge
import io.github.manadthan.lmpplus.progress.ProgressRemote
import io.github.manadthan.lmpplus.progress.ProgressSync
import io.github.manadthan.lmpplus.progress.ProgressSyncRun
import io.github.manadthan.lmpplus.progress.ResumeData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/** FEAT-033 A1/A2/A3 — passerelle Light ↔ ProgressSync (compatible LMP Plus), fusion et gestion d'erreurs. */
class LightProgressSyncTest {
    private class MemStore : KeyValueStore {
        val map = LinkedHashMap<String, String>()
        override fun get(key: String): String? = map[key]
        override fun put(key: String, value: String) { map[key] = value }
        override fun remove(key: String) { map.remove(key) }
        override fun keys(): Set<String> = map.keys.toSet()
    }

    private class FakeRemote(var data: ByteArray? = null, var readErr: IOException? = null, var writeErr: IOException? = null, var denied: Boolean = false) : ProgressRemote {
        var writes = 0
        override fun read(): ByteArray? { readErr?.let { throw it }; return data }
        override fun write(data: ByteArray) { writeErr?.let { throw it }; this.data = data; writes++ }
        override fun isWriteDenied(e: IOException) = denied
    }

    private val discId = "a1b2c3d4e5f60718"
    private val chapters = EpisodeChapters(listOf(0L, 109_000L, 761_000L, 1_352_000L, 1_448_000L), 1_480_000L)

    @Test fun a1BidirectionalConversionWithPlusKeys() {
        val store = MemStore()
        val resumes = ResumeStore(store, discId)
        val watched = WatchedStore(store, discId)
        resumes.save(103, 754_000L, chapters, "fr_vf")
        watched.mark(104)

        val bridge = LightProgressBridge(store, "Tab S3")
        val local = bridge.readLocal()
        val discKey = ProgressKeys.dvd(discId)
        assertTrue(ProgressKeys.isSynced(discKey))
        val dv = local[discKey]!!
        assertEquals(DiscPoints(mapOf(103 to (754_000L to "fr_vf")), setOf(104)), dv)

        // Réinstallation sur un store vierge après synchro
        val remote = FakeRemote()
        val out1 = bridge.sync(remote, canWrite = true, nowMs = 1_000_000L)
        assertEquals(ProgressSync.Status.SENT, out1.status)
        val sent = ProgressCodec.decode(remote.data!!).discs[discKey]!!
        assertEquals(BookmarkData(103, 0, 754_000L), sent.bookmark?.value)
        assertEquals(ResumeData(103, 754_000L, 0L, "fr_vf"), sent.resume["ep103"]?.value)

        val store2 = MemStore()
        val bridge2 = LightProgressBridge(store2, "Tab S3 #2")
        val out2 = bridge2.sync(remote, canWrite = true, nowMs = 1_005_000L)
        assertEquals(ProgressSync.Status.SENT, out2.status) // nouveau device ajouté dans devices
        val r2 = ResumeStore(store2, discId).get(103)
        assertNotNull(r2)
        assertEquals(754_000L, r2!!.positionMs)
        assertEquals("fr_vf", r2.trackId)
        assertTrue(WatchedStore(store2, discId).isWatched(104))
    }

    @Test fun a2MergeWithPlusPreservesBothAndLatestWins() {
        val discKey = ProgressKeys.dvd(discId)
        // Plus a avancé ép. 105 (bookmark) et marqué ép. 103 vu à t=1000
        val plusDoc = ProgressMerge.stamp(
            ProgressDoc.EMPTY,
            mapOf(discKey to DiscValues(bookmark = BookmarkData(105, 5, 420_000L), watched = setOf(103))),
            now = 1_000L,
            device = "rp6",
            deviceName = "RP6",
        )
        val remote = FakeRemote(ProgressCodec.encode(plusDoc))

        // Light a avancé ép. 106 (reprise) et marqué ép. 104 vu à t=2000 (hors-ligne)
        val store = MemStore()
        ResumeStore(store, discId).save(106, 300_000L, chapters, "jp_broadcast_tv")
        WatchedStore(store, discId).mark(104)

        val bridge = LightProgressBridge(store, "Tab S3")
        val out = bridge.sync(remote, canWrite = true, nowMs = 2_000L)
        assertEquals(ProgressSync.Status.SENT, out.status)

        // Les deux épisodes vus (103 de Plus + 104 de Light) sont conservés
        val ws = WatchedStore(store, discId)
        assertTrue(ws.isWatched(103))
        assertTrue(ws.isWatched(104))
        // Le bookmark le plus récent (106 à t=2000) gagne
        val mergedDoc = ProgressCodec.decode(remote.data!!)
        assertEquals(106, mergedDoc.discs[discKey]?.bookmark?.value?.episode)
        assertEquals(300_000L, ResumeStore(store, discId).get(106)?.positionMs)
    }

    /** FEAT-085 S6 — Plus, comme `ProgressSyncHost` : ne connaît que le disque, la version de film et le marque-page. */
    private fun plus(remote: ProgressRemote, base: ProgressDoc, now: Long, resume: Map<String, ResumeData> = emptyMap(), bookmark: BookmarkData? = null, seen: Set<Int> = emptySet()) =
        ProgressSyncRun.run(base, mapOf(ProgressKeys.dvd(discId) to DiscValues(resume, bookmark, seen)), listOf(ProgressSyncRun.Source(remote, true, "drive")), now, "rp6", "RP6").merged!!

    @Test fun f085NeitherAppErasesTheOther() {
        val key = ProgressKeys.dvd(discId); val remote = FakeRemote(); val store = MemStore(); val film = ResumeData(1, 60_000L, 90_000L, "DIRECT")
        val base = plus(remote, ProgressDoc.EMPTY, 1_000L, mapOf("" to film, "v2" to film))
        ResumeStore(store, discId).save(103, 754_000L, chapters, "fr_vf"); ResumeStore(store, discId).save(104, 60_000L, chapters, "dvd:128")
        val light = LightProgressBridge(store, "Tab S3")
        assertEquals(ProgressSync.Status.SENT, light.sync(remote, true, 2_000L).status)
        assertEquals(ProgressSync.Status.UP_TO_DATE, light.sync(remote, true, 3_000L).status)
        val second = plus(remote, base, 4_000L, mapOf("" to film, "v2" to film)); val sent = remote.writes
        plus(remote, second, 5_000L, mapOf("" to film, "v2" to film), second.discs[key]!!.bookmark!!.value)
        assertEquals("rien de neuf, rien d'envoyé", sent, remote.writes)
        light.sync(remote, true, 6_000L)
        val d = ProgressCodec.decode(remote.data!!).discs[key]!!
        assertEquals(film, d.resume[""]?.value); assertEquals(film, d.resume["v2"]?.value)
        assertEquals(754_000L, ResumeStore(store, discId).get(103)?.positionMs); assertEquals("dvd:128", ResumeStore(store, discId).get(104)?.trackId)
    }

    @Test fun f085NewerPlusBookmarkAndWatchedWin() {
        val remote = FakeRemote(); val store = MemStore(); val points = ResumeStore(store, discId)
        points.save(103, 120_000L, chapters, "fr_vf"); points.save(105, 90_000L, chapters, "fr_vf")
        val light = LightProgressBridge(store, "Tab S3"); light.sync(remote, true, 1_000L)
        val base = plus(remote, ProgressDoc.EMPTY, 2_000L)
        val next = plus(remote, base, 3_000L, bookmark = BookmarkData(103, 5, 754_000L))
        light.sync(remote, true, 4_000L)
        assertEquals("avancé sur Plus", 754_000L, points.get(103)?.positionMs); assertEquals("fr_vf", points.get(103)?.trackId)
        plus(remote, next, 5_000L, bookmark = BookmarkData(103, 5, 1_460_000L), seen = setOf(103))
        light.sync(remote, true, 6_000L)
        assertNull("fini sur Plus : plus rien à reprendre", points.get(103)); assertTrue(WatchedStore(store, discId).isWatched(103))
        assertEquals("l'autre épisode reste", 90_000L, points.get(105)?.positionMs)
        assertEquals("le marque-page de Plus reste à Plus", 5, ProgressCodec.decode(remote.data!!).discs[ProgressKeys.dvd(discId)]!!.bookmark?.value?.dvdTitle)
    }

    @Test fun a3ErrorsPreserveLocalProgressWithoutThrowing() {
        val store = MemStore()
        ResumeStore(store, discId).save(103, 120_000L, chapters, "fr_vf")
        val bridge = LightProgressBridge(store, "Tab S3")

        // Erreur réseau lecture
        val rNet = FakeRemote(readErr = IOException("offline"))
        val oNet = bridge.sync(rNet, canWrite = true, nowMs = 1_000L)
        assertEquals(ProgressSync.Status.READ_FAILED, oNet.status)
        assertNull(oNet.merged)
        assertEquals(120_000L, ResumeStore(store, discId).get(103)?.positionMs)

        // 403 lecture seule
        val rRo = FakeRemote(writeErr = IOException("403"), denied = true)
        val oRo = bridge.sync(rRo, canWrite = true, nowMs = 2_000L)
        assertEquals(ProgressSync.Status.RECEIVED_ONLY, oRo.status)
        assertEquals(120_000L, ResumeStore(store, discId).get(103)?.positionMs)

        // Fichier cloud corrompu
        val rBad = FakeRemote(data = "not json".toByteArray())
        val oBad = bridge.sync(rBad, canWrite = true, nowMs = 3_000L)
        assertEquals(ProgressSync.Status.BAD_FILE, oBad.status)
        assertEquals(0, rBad.writes)
        assertEquals(120_000L, ResumeStore(store, discId).get(103)?.positionMs)

        // Réglages défaut
        val settings = LightSettings(store)
        assertFalse(settings.progressSyncEnabled)
        settings.progressSyncEnabled = true
        assertTrue(settings.progressSyncEnabled)
    }
}
