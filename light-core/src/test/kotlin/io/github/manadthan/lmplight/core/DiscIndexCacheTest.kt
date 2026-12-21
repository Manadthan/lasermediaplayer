package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.ByteSource
import io.github.manadthan.lmpplus.stream.FileByteSource
import io.github.manadthan.lmpplus.stream.FsEntry
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * FEAT-040 A1 / A2 — tests du cache disque IFO/NAV (`DiscIndexCache`) :
 * - parité exacte (cellules, durées à 0,0 ms, chapitres, pistes audio/SPU, CLUT, SequenceInfo) sur le vrai ISO Vol. 18
 *   avec 0 octet lu sur le réseau à la 2e ouverture ;
 * - invalidation sur changement d'`etag` ou de taille (S2) ;
 * - purge LRU bornée (S4) ;
 * - tolérance fichier corrompu / tronqué / version incompatible (S5).
 */
class DiscIndexCacheTest {

    @get:Rule val tmp = TemporaryFolder()

    private class ZeroReadByteSource(override val size: Long) : ByteSource {
        var reads = 0
        override fun read(position: Long, length: Int): ByteArray {
            reads++
            throw AssertionError("Aucune lecture réseau attendue depuis le cache (pos=$position, len=$length)")
        }
        override fun close() {}
    }

    @Test
    fun feat040A1SyntheticRoundtripInvalidationLruAndCorrupt() {
        val dir = tmp.newFolder("disc-index")
        val cache = DiscIndexCache(dir, maxBytes = 4096)

        val disc = CachedDisc(
            isoKey = "drive-iso-18",
            etag = "etag-v1",
            size = 7_937_382_400L,
            files = linkedMapOf("VIDEO_TS.IFO" to FsEntry("VIDEO_TS.IFO", 270L, 12288L)),
            isoLabel = "DRAGONBALL_Z_18",
            udfLabel = "DBZ_VOL_18",
            discId = "abc123def456",
            ifos = linkedMapOf("VIDEO_TS.IFO" to ByteArray(512) { (it and 0xFF).toByte() }),
        )
        cache.saveDisc(disc)
        val got = cache.loadDisc("drive-iso-18", "etag-v1", 7_937_382_400L)
        assertNotNull(got)
        assertEquals(disc.discId, got!!.discId)
        assertEquals(disc.udfLabel, got.udfLabel)
        assertArrayEquals(disc.ifos["VIDEO_TS.IFO"], got.ifos["VIDEO_TS.IFO"])

        // S2 : invalidation sur changement d'etag
        assertNull(cache.loadDisc("drive-iso-18", "etag-v2", 7_937_382_400L))

        // Timeline + SequenceInfo roundtrip
        val ref = EpisodeRef(episode = 103, title = 3)
        val tl = EpisodeTimeline(listOf(
            TimedCell(Cell(1000L, 1900L, 1999L), 90_000L, 990_000L, 0L, 0L),
            TimedCell(Cell(2000L, 2900L, 2999L), 90_000L, 540_000L, 900_000L, 1000L),
        ))
        val seq = SequenceInfo(720, 480, 2, 4, true, byteArrayOf(0, 0, 1, 0xB3.toByte(), 0x2D, 0x01))
        cache.saveTimeline("drive-iso-18", "etag-v1", 7_937_382_400L, ref, tl, seq)
        val loadedEp = cache.loadTimeline("drive-iso-18", "etag-v1", 7_937_382_400L, ref)
        assertNotNull(loadedEp)
        assertEquals(tl.duration, loadedEp!!.timeline.duration)
        assertEquals(tl.cells, loadedEp.timeline.cells)
        val loadedSeq = loadedEp.sequence!!
        assertEquals(seq.width, loadedSeq.width)
        assertEquals(seq.height, loadedSeq.height)
        assertArrayEquals(seq.csd, loadedSeq.csd)

        // S5 : fichier corrompu → supprimé proprement, renvoie null
        val idxFile = dir.listFiles()!!.first { it.name.endsWith(".idx") }
        idxFile.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        assertNull(cache.loadTimeline("drive-iso-18", "etag-v1", 7_937_382_400L, ref))
        assertTrue(!idxFile.exists())

        // S4 : purge LRU bornée ≤ maxBytes
        for (i in 1..10) {
            val d = disc.copy(isoKey = "iso-$i", ifos = linkedMapOf("VIDEO_TS.IFO" to ByteArray(900) { i.toByte() }))
            cache.saveDisc(d)
            Thread.sleep(5)
        }
        assertTrue("taille cache ${cache.totalBytes()} > 4096", cache.totalBytes() <= 4096L)
        assertTrue(cache.clear() > 0)
        assertEquals(0L, cache.totalBytes())
    }

    @Test
    fun feat040A1A2RealVol18ParityAndZeroNetworkReads() {
        val isoPath = System.getProperty("light.iso")?.takeIf { it.isNotBlank() }
        val isoFile = isoPath?.let(::File)?.takeIf { it.isFile }
        assumeTrue("ISO de référence absent (-Dlight.iso)", isoFile != null)

        val dir = tmp.newFolder("vol18-cache")
        val cache = DiscIndexCache(dir)
        val ep103 = EpisodeRef(episode = 103, title = 3)

        // 1re ouverture : lecture fraîche depuis l'ISO
        val (freshDisc, freshCells, freshChapters, freshAudio, freshSpu, freshClut, freshAspect, freshTl, freshSeq) =
            FileByteSource(isoFile!!).use { src ->
                val d = LightDisc.open(src)
                val cells = d.cells(ep103)
                val chaps = d.cellChapters(ep103)
                val audio = d.dvdAudioTracks(ep103)
                val spu = d.dvdSpuTracks(ep103)
                val clut = d.spuClutOf(ep103)
                val aspect = d.aspectOf(ep103)
                val tl = EpisodeTimeline.build(cells, parallel = 1) { sec ->
                    src.read(sec * SECTOR, SECTOR)
                }
                val head = src.read(cells.first().firstSector * SECTOR, 16 * SECTOR)
                val seq = EpisodeTimeline.probeSequence(tl, head)

                cache.saveDisc(d.toCachedDisc("vol18", "etag-vol18", isoFile.length()))
                cache.saveTimeline("vol18", "etag-vol18", isoFile.length(), ep103, tl, seq)
                Tuple9(d, cells, chaps, audio, spu, clut, aspect, tl, seq)
            }

        // 2e ouverture : source réseau qui échoue au moindre octet lu → 0 requête réseau prouvé (A1 + A2)
        val zeroNet = ZeroReadByteSource(isoFile.length())
        val cachedDisc = cache.loadDisc("vol18", "etag-vol18", isoFile.length())!!
        val d2 = LightDisc.fromCache(cachedDisc, zeroNet)
        val ep2 = cache.loadTimeline("vol18", "etag-vol18", isoFile.length(), ep103)!!

        assertEquals(0, zeroNet.reads)
        assertEquals(freshDisc.label, d2.label)
        assertEquals(freshDisc.volume, d2.volume)
        assertEquals(freshDisc.discId, d2.discId)
        assertEquals(freshDisc.titleCount, d2.titleCount)
        assertEquals(freshCells, d2.cells(ep103))
        assertEquals(freshChapters, d2.cellChapters(ep103))
        assertEquals(freshAudio, d2.dvdAudioTracks(ep103))
        assertEquals(freshSpu, d2.dvdSpuTracks(ep103))
        assertArrayEquals(freshClut, d2.spuClutOf(ep103))
        assertEquals(freshAspect, d2.aspectOf(ep103), 0.0001f)
        assertEquals(freshTl.duration, ep2.timeline.duration)
        assertEquals(EpisodeChapters.of(freshTl, freshChapters).startsMs, EpisodeChapters.of(ep2.timeline, d2.cellChapters(ep103)).startsMs)
        assertEquals(freshSeq?.width, ep2.sequence?.width)
        assertEquals(freshSeq?.height, ep2.sequence?.height)
        assertEquals(0, zeroNet.reads)
    }

    private data class Tuple9<A, B, C, D, E, F, G, H, I>(
        val a: A, val b: B, val c: C, val d: D, val e: E, val f: F, val g: G, val h: H, val i: I
    )
}
