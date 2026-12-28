package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** FEAT-034 A1/A2/A3 — FileRangeFetcher sur Vol. 18 réel, reprise Range à 30 %, espace libre, pause auto et purge. */
class LightOfflineTest {

    /** A1 (médias réels) — FileRangeFetcher + EpisodeRangeFetcher sur Vol. 18 : 1re image ≤ 300 ms, 10 sauts médiane ≤ 100 ms. */
    @Test fun a1RealVol18FileRangeFetcherFastStartAndSeeks() {
        val mediaDir = System.getenv("MEDIA_DIR") ?: "${System.getProperty("user.home")}/lab-media"
        val iso = File(mediaDir, "dvd/DBZ_Vol18.iso")
        assumeTrue("ISO Vol. 18 absent : $iso", iso.isFile)

        FileByteSource(iso).use { src ->
            val disc = LightDisc.open(src)
            val ep103 = disc.episodes.first { it.episode == 103 }
            val cells = disc.cells(ep103)
            val tl = EpisodeTimeline.build(cells) { s -> src.read(s * SECTOR, SECTOR) }

            FileRangeFetcher(iso).use { fileFetcher ->
                val epFetcher = EpisodeRangeFetcher(tl, fileFetcher)
                val t0 = System.nanoTime()
                val headBuf = java.io.ByteArrayOutputStream()
                epFetcher.fetch(0L, 4L * SECTOR) { b, o, n -> headBuf.write(b, o, n) }
                val head = headBuf.toByteArray()
                val seq = EpisodeTimeline.probeSequence(tl, head)
                val startMs = (System.nanoTime() - t0) / 1_000_000L
                assertNotNull("en-tête de séquence MPEG-2 trouvé localement", seq)
                assertTrue("démarrage local ≤ 300 ms (mesuré ${startMs} ms)", startMs <= 300L)

                val seekMs = (1..10).map { i ->
                    val target90k = (tl.duration * i) / 12
                    val (sec, _) = tl.seekPoint(target90k)
                    val s0 = System.nanoTime()
                    var bytes = 0
                    epFetcher.fetch(sec * SECTOR, 128L * 1024) { _, _, n -> bytes += n }
                    assertTrue(bytes > 0)
                    (System.nanoTime() - s0) / 1_000_000L
                }.sorted()
                val median = seekMs[seekMs.size / 2]
                assertTrue("médiane 10 sauts locaux ≤ 100 ms (mesurée ${median} ms)", median <= 100L)
            }
        }
    }

    /** A2/A3 — téléchargement interrompu à 30 %, reprise sans relecture, pause auto, espace libre, purge partiels. */
    @Test fun a2DownloadResumeAutoPauseSpaceCheckAndPurge() {
        val root = Files.createTempDirectory("lmplight-offline-test").toFile()
        try {
            val store = LightOfflineStore(roots = { listOf(root) }, targetRoot = { root })
            val isoData = ByteArray(100_000) { (it * 31 and 0xFF).toByte() }
            val flacData = ByteArray(8_000) { (it * 17 and 0xFF).toByte() }
            val fetchedOffsets = ArrayList<Long>()
            val isoFetcher = RangeFetcher { off, len, sink ->
                fetchedOffsets += off
                val end = minOf(isoData.size.toLong(), off + len).toInt()
                val n = end - off.toInt()
                if (n > 0) sink(isoData, off.toInt(), n)
            }
            val flacFetcher = RangeFetcher { off, len, sink ->
                val end = minOf(flacData.size.toLong(), off + len).toInt()
                val n = end - off.toInt()
                if (n > 0) sink(flacData, off.toInt(), n)
            }

            // 1. Espace insuffisant refusé avant départ
            var spaceFailed = false
            try {
                store.download("k-space", "Vol. 18", "DBZ_Vol18.iso", isoData.size.toLong(), isoFetcher,
                    freeBytes = { 1024L }, chunkBytes = 10_000)
            } catch (_: InsufficientSpaceException) {
                spaceFailed = true
            }
            assertTrue("refus propre si espace libre insuffisant", spaceFailed)
            assertTrue(fetchedOffsets.isEmpty())

            // 2. Interruption à 30 % (30 000 octets)
            val downloaded = java.util.concurrent.atomic.AtomicLong(0)
            var cancelled = false
            try {
                store.download("k-vol18", "Vol. 18", "DBZ_Vol18.iso", isoData.size.toLong(), isoFetcher,
                    auxFiles = listOf("ep103.flac" to (flacData.size.toLong() to flacFetcher)),
                    freeBytes = { 10L * 1024 * 1024 * 1024 },
                    cancelled = { downloaded.get() >= 30_000L },
                    chunkBytes = 10_000,
                    onProgress = { done, _ -> downloaded.set(done) })
            } catch (_: DownloadCancelledException) {
                cancelled = true
            }
            assertTrue(cancelled)
            val partial = store.findPartial("k-vol18")
            assertNotNull("partiel détecté après annulation", partial)
            assertEquals(30_000L, partial!!.bytesDone)
            assertEquals(30, partial.percent)
            assertNull(store.findPinned("k-vol18"))

            // 3. Reprise depuis 30 000 (0 octet relu !) + pause auto simulée
            fetchedOffsets.clear()
            val paused = AtomicBoolean(true)
            Thread { Thread.sleep(100); paused.set(false) }.start()
            val pinned = store.download("k-vol18", "Vol. 18", "DBZ_Vol18.iso", isoData.size.toLong(), isoFetcher,
                auxFiles = listOf("ep103.flac" to (flacData.size.toLong() to flacFetcher)),
                freeBytes = { 10L * 1024 * 1024 * 1024 },
                paused = { paused.get() },
                chunkBytes = 10_000)
            assertEquals(30_000L, fetchedOffsets.first())
            assertTrue("aucun octet < 30 000 relu", fetchedOffsets.all { it >= 30_000L })
            assertArrayEquals(isoData, pinned.isoFile.readBytes())
            assertArrayEquals(flacData, File(pinned.mediaDir, "ep103.flac").readBytes())
            assertNull("partial.tsv supprimé après finalisation", store.findPartial("k-vol18"))
            assertNotNull("volume épinglé retrouvé hors-ligne (A3)", store.findPinned("k-vol18"))

            // 4. Purge partiels ne touche pas aux complets
            assertEquals(0, store.purgePartials())
            assertNotNull(store.findPinned("k-vol18"))
            assertTrue(store.deletePinned("k-vol18"))
            assertNull(store.findPinned("k-vol18"))
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun feat091TruncatedAuxFileFailsAndDoesNotFinalize() {
        val root = Files.createTempDirectory("lmp-light-offline-aux").toFile()
        try {
            val store = LightOfflineStore(roots = { listOf(root) }, targetRoot = { root })
            val isoData = ByteArray(16_384) { (it and 0xFF).toByte() }
            val isoFetcher = RangeFetcher { pos, len, sink ->
                val end = minOf(isoData.size.toLong(), pos + len).toInt()
                if (end > pos) sink(isoData, pos.toInt(), end - pos.toInt())
            }
            // FLAC annoncé à 4096 octets mais le serveur coupe après 1024 octets
            val truncatedAux = RangeFetcher { pos, _, sink ->
                if (pos == 0L) sink(ByteArray(1024) { 7 }, 0, 1024)
            }
            var threw = false
            try {
                store.download(
                    isoKey = "k-trunc",
                    title = "Vol. 1",
                    isoName = "DBZ_Vol01.iso",
                    totalBytes = isoData.size.toLong(),
                    fetcher = isoFetcher,
                    auxFiles = listOf("ep01.flac" to (4096L to truncatedAux)),
                    freeBytes = { 10L * 1024 * 1024 * 1024 },
                    chunkBytes = 8192,
                )
            } catch (_: java.io.IOException) {
                threw = true
            }
            assertTrue("un fichier auxiliaire tronqué doit lever IOException", threw)
            assertNull("le volume ne doit pas être finalisé si un auxiliaire est tronqué", store.findPinned("k-trunc"))
            val mediaDir = File(File(root, LightOfflineStore.dirId("k-trunc")), "media")
            assertFalse("aucun fichier auxiliaire final tronqué", File(mediaDir, "ep01.flac").exists())
            assertFalse("le .part temporaire est nettoyé", File(mediaDir, "ep01.flac.part").exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun feat091IsoResumeChecksVersionAndResetsOnChange() {
        val root = Files.createTempDirectory("lmp-light-offline-ver").toFile()
        try {
            val store = LightOfflineStore(roots = { listOf(root) }, targetRoot = { root })
            val isoV1 = ByteArray(30_000) { 0x11 }
            val isoV2 = ByteArray(30_000) { 0x22 }
            val offsets = ArrayList<Long>()
            fun fetcherFor(data: ByteArray) = RangeFetcher { pos, len, sink ->
                offsets += pos
                val end = minOf(data.size.toLong(), pos + len).toInt()
                if (end > pos) sink(data, pos.toInt(), end - pos.toInt())
            }

            // 1. Interruption à 10 000 octets sur version v1
            val done1 = java.util.concurrent.atomic.AtomicLong(0)
            try {
                store.download(
                    isoKey = "k-ver",
                    title = "Vol. 2",
                    isoName = "DBZ_Vol02.iso",
                    totalBytes = isoV1.size.toLong(),
                    fetcher = fetcherFor(isoV1),
                    freeBytes = { 10L * 1024 * 1024 * 1024 },
                    cancelled = { done1.get() >= 10_000L },
                    chunkBytes = 10_000,
                    version = "etag-v1",
                    onProgress = { d, _ -> done1.set(d) },
                )
            } catch (_: DownloadCancelledException) {
                // attendu
            }

            // 2. Reprise avec la même version v1 → reprend à 10 000 (interrompue à 20 000)
            offsets.clear()
            val done2 = java.util.concurrent.atomic.AtomicLong(0)
            try {
                store.download(
                    isoKey = "k-ver",
                    title = "Vol. 2",
                    isoName = "DBZ_Vol02.iso",
                    totalBytes = isoV1.size.toLong(),
                    fetcher = fetcherFor(isoV1),
                    freeBytes = { 10L * 1024 * 1024 * 1024 },
                    cancelled = { done2.get() >= 20_000L },
                    chunkBytes = 10_000,
                    version = "etag-v1",
                    onProgress = { d, _ -> done2.set(d) },
                )
            } catch (_: DownloadCancelledException) {
                // attendu
            }
            assertEquals("même etag : reprise à 10 000", 10_000L, offsets.first())

            // 3. Reprise avec une nouvelle version v2 → repart à 0 et ne mélange pas v1 + v2
            offsets.clear()
            val pinned = store.download(
                isoKey = "k-ver",
                title = "Vol. 2",
                isoName = "DBZ_Vol02.iso",
                totalBytes = isoV2.size.toLong(),
                fetcher = fetcherFor(isoV2),
                freeBytes = { 10L * 1024 * 1024 * 1024 },
                chunkBytes = 10_000,
                version = "etag-v2",
            )
            assertEquals("etag changé : redémarrage à 0", 0L, offsets.first())
            assertArrayEquals("contenu intégralement v2", isoV2, pinned.isoFile.readBytes())
            assertFalse("partial.version nettoyé", File(pinned.isoFile.parentFile, LightOfflineStore.PARTIAL_VERSION_FILE).exists())
        } finally {
            root.deleteRecursively()
        }
    }
}
