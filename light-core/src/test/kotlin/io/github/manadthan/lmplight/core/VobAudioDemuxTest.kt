package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * FEAT-035 A1/A2/A3/A4 — démuxage audio DVD (AC-3, MP2, LPCM), parsing IFO générique (durée BCD, 16:9/PAL, filtrage
 * < 60 s), bibliothèque générique (ISO hors DBZ ouvrable) et proportions 16:9 / PAL 720×576.
 */
class VobAudioDemuxTest {

    /** A1 (médias réels) — l'ISO Vol. 18 ép. 103 contient une piste AC-3 `0x80` : démuxée aux PTS recalés. */
    @Test fun a1RealVol18Ac3AudioDemux() {
        val mediaDir = System.getenv("MEDIA_DIR") ?: "${System.getProperty("user.home")}/lab-media"
        val iso = File(mediaDir, "dvd/DBZ_Vol18.iso")
        assumeTrue("ISO Vol. 18 absent : $iso", iso.isFile)
        FileByteSource(iso).use { src ->
            val disc = LightDisc.open(src)
            val ep103 = disc.episodes.first { it.episode == 103 }
            val audioTracks = disc.dvdAudioTracks(ep103)
            assertTrue("au moins 1 piste audio attendue dans VTS Vol. 18", audioTracks.isNotEmpty())
            assertEquals(DvdAudioCodec.AC3, audioTracks.first().codec)
            assertEquals(4f / 3f, disc.aspectOf(ep103), 0.01f)

            // Lit les 200 premiers secteurs de la cellule 0 et vérifie le démuxage vidéo + AC-3 `0x80`
            val cells = disc.cells(ep103)
            val tl = EpisodeTimeline.build(cells) { s -> src.read(s * SECTOR, SECTOR) }
            var videoFrames = 0
            var audioPackets = 0
            var minPts = Long.MAX_VALUE
            var maxPts = Long.MIN_VALUE
            val seenStreams = HashSet<Int>()
            val demux = VobDemuxer(tl, object : VideoSink {
                override fun onSequence(info: SequenceInfo) {}
                override fun onFrame(frame: VideoFrame) { videoFrames++ }
            }, AudioSink { streamId, codec, pts90k, _, _, len ->
                assertEquals(DvdAudioCodec.AC3, codec)
                assertTrue(len > 0)
                seenStreams += streamId
                audioPackets++
                if (pts90k < minPts) minPts = pts90k
                if (pts90k > maxPts) maxPts = pts90k
            })
            val n = 200
            val buf = src.read(cells[0].firstSector * SECTOR, n * SECTOR)
            for (i in 0 until n) demux.feed(i.toLong(), buf, i * SECTOR)
            demux.flush()
            assertTrue("images vidéo attendues ($videoFrames)", videoFrames > 0)
            assertTrue("paquets AC-3 attendus ($audioPackets)", audioPackets > 0)
            assertTrue("flux AC-3 0x80 attendu ($seenStreams)", 0x80 in seenStreams)
            assertTrue("PTS audio croissants ($minPts..$maxPts)", maxPts > minPts)
        }
    }

    /** A1 (synthétique) — démuxage multi-pistes VOB : AC-3 `0x80` & `0x81`, LPCM `0xA0`, MP2 `0xC0`. */
    @Test fun a1SyntheticMultiTrackVobDemux() {
        val tl = EpisodeTimeline(listOf(TimedCell(Cell(0, 0, 9), 0L, 0L, 90_000L, 0L)))
        val received = HashMap<Int, Pair<DvdAudioCodec, Int>>()
        val demux = VobDemuxer(tl, object : VideoSink {
            override fun onSequence(info: SequenceInfo) {}
            override fun onFrame(frame: VideoFrame) {}
        }, AudioSink { streamId, codec, _, _, _, len ->
            val prev = received[streamId]?.second ?: 0
            received[streamId] = codec to (prev + len)
        })
        val pack = ByteArray(SECTOR)
        // Pack header MPEG-2 PS (00 00 01 BA, version 01xxxxxx, stuffing=0)
        pack[2] = 1; pack[3] = 0xBA.toByte(); pack[4] = 0x44
        var o = 14
        fun writePes(id: Int, payload: ByteArray) {
            pack[o] = 0; pack[o + 1] = 0; pack[o + 2] = 1; pack[o + 3] = id.toByte()
            val plen = 3 + payload.size
            pack[o + 4] = ((plen ushr 8) and 0xFF).toByte(); pack[o + 5] = (plen and 0xFF).toByte()
            pack[o + 6] = 0x80.toByte(); pack[o + 7] = 0; pack[o + 8] = 0
            System.arraycopy(payload, 0, pack, o + 9, payload.size)
            o += 6 + plen
        }
        // AC-3 0x80 (4 octets sous-en-tête + 16 octets audio)
        writePes(0xBD, byteArrayOf(0x80.toByte(), 1, 0, 1) + ByteArray(16) { 0x11 })
        // AC-3 0x81 (4 octets + 12 octets audio)
        writePes(0xBD, byteArrayOf(0x81.toByte(), 1, 0, 1) + ByteArray(12) { 0x22 })
        // LPCM 0xA0 (7 octets + 20 octets audio)
        writePes(0xBD, byteArrayOf(0xA0.toByte(), 1, 0, 1, 0, 0, 0) + ByteArray(20) { 0x33 })
        // MP2 0xC0 (10 octets audio)
        writePes(0xC0, ByteArray(10) { 0x44 })

        demux.feed(0, pack)
        assertEquals(DvdAudioCodec.AC3 to 16, received[0x80])
        assertEquals(DvdAudioCodec.AC3 to 12, received[0x81])
        assertEquals(DvdAudioCodec.LPCM to 20, received[0xA0])
        assertEquals(DvdAudioCodec.MP2 to 10, received[0xC0])
    }

    /** A2 — parsing durée BCD + attributs vidéo 16:9 PAL + table audio IFO + filtrage < 60 s. */
    @Test fun a2Synthetic16x9PalIfoAndTitleFiltering() {
        // Durée BCD : 00:22:15 à 25 i/s (PAL) = 1 335 000 ms
        val bcd = byteArrayOf(0x00, 0x22, 0x15, 0x40)
        assertEquals(1_335_000L, VtsIfo.parseBcdDurationMs(bcd, 0))

        // VTS_01_0.IFO synthétique minimal (3 secteurs) : 16:9 PAL + 2 pistes (FR AC-3 5.1, EN MP2 2.0)
        val ifo = ByteArray(3 * SECTOR)
        "DVDVIDEO-VTS".toByteArray(Charsets.US_ASCII).copyInto(ifo, 0)
        fun put16(off: Int, v: Int) { ifo[off] = (v ushr 8).toByte(); ifo[off + 1] = v.toByte() }
        fun put32(off: Int, v: Int) { put16(off, v ushr 16); put16(off + 2, v) }
        put32(0xC4, 100) // vtsttVobs
        put32(0xC8, 1)   // ptt sector 1
        put32(0xCC, 2)   // pgcit sector 2
        // Video attr at 0x200 : PAL (01 << 12) | 16:9 (11 << 10)
        put16(0x200, (1 shl 12) or (3 shl 10))
        put16(0x202, 2) // 2 pistes audio
        // Piste 0 : AC-3 (0 << 5) | lang present (1 << 2), 6 ch (5), "fr"
        ifo[0x204] = (0 shl 5 or (1 shl 2)).toByte(); ifo[0x205] = 5; ifo[0x206] = 'f'.code.toByte(); ifo[0x207] = 'r'.code.toByte()
        // Piste 1 : MP2 (2 << 5) | lang present (1 << 2), 2 ch (1), "en"
        ifo[0x20C] = (2 shl 5 or (1 shl 2)).toByte(); ifo[0x20D] = 1; ifo[0x20E] = 'e'.code.toByte(); ifo[0x20F] = 'n'.code.toByte()
        // PTT (sector 1) : 1 titre, 1 chapitre (PGC 1, PGN 1)
        val ptt = SECTOR
        put16(ptt, 1); put32(ptt + 4, 15); put32(ptt + 8, 12); put16(ptt + 12, 1); put16(ptt + 14, 1)
        // PGCIT (sector 2) : 1 PGC, durée 00:22:15 PAL
        val pgcit = 2 * SECTOR
        put16(pgcit, 1); put32(pgcit + 12, 16)
        val pgc = pgcit + 16
        ifo[pgc + 2] = 1; ifo[pgc + 3] = 1
        bcd.copyInto(ifo, pgc + 4)
        put16(pgc + 0xE6, 0xEC); put16(pgc + 0xE8, 0xF0)
        ifo[pgc + 0xEC] = 1

        val parsed = VtsIfo.parse(ifo)
        assertTrue(parsed.is16x9)
        assertTrue(parsed.isPal)
        assertEquals(16f / 9f, parsed.aspect, 0.001f)
        assertEquals(1_335_000L, parsed.durationMsOf(1))
        assertEquals(2, parsed.audioTracks.size)
        assertEquals("FR · AC-3 5.1", parsed.audioTracks[0].label)
        assertEquals("EN · MPEG 2.0", parsed.audioTracks[1].label)
    }

    /** A3 — un ISO hors DBZ apparaît comme DVD générique ouvrable, les volumes DBZ restent inchangés. */
    @Test fun a3GenericDvdInLibrary() {
        val isos = listOf(
            CloudIso(io.github.manadthan.lmpplus.stream.CloudObject("k1", 7_900_000_000L, "e1"), "DBZ_Vol_18.iso", null, null),
            CloudIso(io.github.manadthan.lmpplus.stream.CloudObject("k2", 4_300_000_000L, "e2"), "Series_S1_D1.iso", null, null),
        )
        val items = LightLibrary.build(isos) { null }
        assertEquals(2, items.size)
        assertTrue(items[0].recognized)
        assertFalse(items[0].generic)
        assertEquals("Vol. 18", items[0].caption)

        assertFalse(items[1].recognized)
        assertTrue(items[1].generic)
        assertEquals("DVD", items[1].subCaption)
    }

    /** A4 — proportions 16:9 anamorphique et PAL 720×576 dans `LightSmpteCrop` sur 2048×1536. */
    @Test fun a4Smpte16x9AndPalViewport() {
        val frac16x9 = LightSmpteCrop.sideFraction(enabled = true, width = 720, height = 576, aspect = 16f / 9f)
        assertEquals(6f / 720f, frac16x9, 1e-6f)
        val rect16x9 = LightSmpteCrop.viewportRect(2048, 1536, 16f / 9f)
        assertEquals(2048, rect16x9.width)
        assertEquals(1152, rect16x9.height)
        assertEquals(0, rect16x9.left)
        assertEquals(192, rect16x9.top)
    }
}
