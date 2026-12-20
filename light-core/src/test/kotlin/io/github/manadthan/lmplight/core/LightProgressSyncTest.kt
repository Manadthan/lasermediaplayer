package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.progress.BookmarkData
import io.github.manadthan.lmpplus.progress.DiscValues
import io.github.manadthan.lmpplus.progress.ProgressCodec
import io.github.manadthan.lmpplus.progress.ProgressDoc
import io.github.manadthan.lmpplus.progress.ProgressKeys
import io.github.manadthan.lmpplus.progress.ProgressMerge
import io.github.manadthan.lmpplus.progress.ProgressRemote
import io.github.manadthan.lmpplus.progress.ProgressSync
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
        val local = bridge.readLocalValues()
        val discKey = ProgressKeys.dvd(discId)
        assertTrue(ProgressKeys.isSynced(discKey))
        val dv = local[discKey]!!
        assertEquals(setOf(104), dv.watched)
        assertEquals(BookmarkData(103, 0, 754_000L), dv.bookmark)
        assertEquals(754_000L, dv.resume["ep103"]?.timeMs)
        assertEquals("fr_vf", dv.resume["ep103"]?.mode)

        // Réinstallation sur un store vierge après synchro
        val remote = FakeRemote()
        val out1 = bridge.sync(remote, canWrite = true, nowMs = 1_000_000L)
        assertEquals(ProgressSync.Status.SENT, out1.status)
        assertNotNull(remote.data)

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
