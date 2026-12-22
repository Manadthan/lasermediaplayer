package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream

/** Flux MPEG-2 synthétiques : en-têtes réels, tranches factices (le démuxeur ne décode pas l'image). */
object SyntheticMpeg2 {
    class Pic(val type: Int, val tr: Int, val prog: Boolean, val tff: Boolean, val rff: Boolean, val pts: Long? = null,
              val struct: Int = 3)

    fun sequence(progressiveSequence: Boolean = false, frc: Int = 4): ByteArray {
        val o = ByteArrayOutputStream()
        // 720 × 480, aspect 4:3 (2), frame_rate_code
        o.write(byteArrayOf(0, 0, 1, 0xB3.toByte(), (720 shr 4).toByte(), (((720 and 0xF) shl 4) or (480 shr 8)).toByte(),
            (480 and 0xFF).toByte(), ((2 shl 4) or frc).toByte(), 0x11, 0x11, 0x11, 0x11))
        // extension de séquence : profil Main@Main, progressive_sequence, 4:2:0
        o.write(byteArrayOf(0, 0, 1, 0xB5.toByte(), 0x14, ((if (progressiveSequence) 0x08 else 0) or 0x02).toByte(), 0, 1, 0, 0))
        return o.toByteArray()
    }

    fun gop(): ByteArray = byteArrayOf(0, 0, 1, 0xB8.toByte(), 0, 8, 0, 0)

    fun picture(p: Pic): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(byteArrayOf(0, 0, 1, 0, (p.tr shr 2).toByte(), (((p.tr and 3) shl 6) or (p.type shl 3)).toByte(), 0xFF.toByte(), 0xF8.toByte()))
        val b3 = (if (p.tff) 0x80 else 0) or (if (p.rff) 0x02 else 0) or 0x40
        o.write(byteArrayOf(0, 0, 1, 0xB5.toByte(), 0x8F.toByte(), 0xFF.toByte(), (0xF0 or p.struct).toByte(), b3.toByte(),
            (if (p.prog) 0x80 else 0).toByte()))
        // deux tranches factices (sans motif 00 00 01)
        for (s in 1..2) { o.write(byteArrayOf(0, 0, 1, s.toByte())); o.write(ByteArray(300) { 0x55 }) }
        return o.toByteArray()
    }

    /** Un paquet PES vidéo (PTS facultatif) dans un pack MPEG-2 de 2048 octets (bourrage par paquet 0xBE). */
    fun pack(payload: ByteArray, pts: Long?): ByteArray {
        val b = ByteArray(SECTOR)
        val head = byteArrayOf(0, 0, 1, 0xBA.toByte(), 0x44, 0, 4, 0, 4, 1, 1, 0x89.toByte(), 0xC3.toByte(), 0xF8.toByte())
        System.arraycopy(head, 0, b, 0, 14)
        var o = 14
        val hdr = if (pts != null) 5 else 0
        val len = 3 + hdr + payload.size
        require(o + 6 + len + 6 <= SECTOR)
        b[o] = 0; b[o + 1] = 0; b[o + 2] = 1; b[o + 3] = 0xE0.toByte(); b[o + 4] = (len shr 8).toByte(); b[o + 5] = len.toByte()
        b[o + 6] = 0x81.toByte(); b[o + 7] = (if (pts != null) 0x80 else 0).toByte(); b[o + 8] = hdr.toByte()
        if (pts != null) {
            b[o + 9] = (0x21 or ((pts shr 29).toInt() and 0x0E)).toByte()
            b[o + 10] = (pts shr 22).toByte(); b[o + 11] = (((pts shr 14).toInt() and 0xFE) or 1).toByte()
            b[o + 12] = (pts shr 7).toByte(); b[o + 13] = (((pts shl 1).toInt() and 0xFE) or 1).toByte()
        }
        System.arraycopy(payload, 0, b, o + 9 + hdr, payload.size)
        o += 6 + len
        val pad = SECTOR - o - 6
        b[o] = 0; b[o + 1] = 0; b[o + 2] = 1; b[o + 3] = 0xBE.toByte(); b[o + 4] = (pad shr 8).toByte(); b[o + 5] = pad.toByte()
        return b
    }

    /** Un pack NAV (système + PCI avec vobu_s_ptm / vobu_e_ptm). */
    fun nav(sPtm: Long, ePtm: Long): ByteArray {
        val b = ByteArray(SECTOR)
        val head = byteArrayOf(0, 0, 1, 0xBA.toByte(), 0x44, 0, 4, 0, 4, 1, 1, 0x89.toByte(), 0xC3.toByte(), 0xF8.toByte())
        System.arraycopy(head, 0, b, 0, 14)
        // en-tête système (18 octets de données)
        b[14] = 0; b[15] = 0; b[16] = 1; b[17] = 0xBB.toByte(); b[18] = 0; b[19] = 18
        val pci = 14 + 6 + 18
        b[pci] = 0; b[pci + 1] = 0; b[pci + 2] = 1; b[pci + 3] = 0xBF.toByte(); b[pci + 4] = (980 shr 8).toByte(); b[pci + 5] = (980 and 0xFF).toByte()
        b[pci + 6] = 0
        fun be32(at: Int, v: Long) { for (i in 0..3) b[at + i] = (v shr (24 - 8 * i)).toByte() }
        be32(pci + 7 + 12, sPtm); be32(pci + 7 + 16, ePtm)
        return b
    }
}

class Mpeg2Test {
    private class Collect : VideoSink {
        val frames = ArrayList<VideoFrame>()
        val seqs = ArrayList<SequenceInfo>()
        override fun onSequence(info: SequenceInfo) { seqs += info }
        override fun onFrame(frame: VideoFrame) { frames += frame }
    }

    private fun parse(chunks: List<Pair<ByteArray, Long?>>, splitAt: Int = Int.MAX_VALUE): Collect {
        val c = Collect()
        val p = Mpeg2EsParser(c)
        for ((data, pts) in chunks) {
            // découpe arbitraire : un code de début peut tomber à cheval sur deux paquets
            var o = 0
            var first = true
            while (o < data.size) {
                val n = minOf(splitAt, data.size - o)
                p.feed(data, o, n, if (first) pts else null, 0)
                first = false; o += n
            }
        }
        p.flush()
        return c
    }

    private val i0 = 900_000L

    /** GOP ouvert typique d'un DVD : I(2) B(0) B(1) P(5) B(3) B(4), PTS sur l'image I seulement. */
    private fun gopChunks(tffAlternate: Boolean, prog: Boolean, rff: Boolean, base: Long = i0) = listOf(
        SyntheticMpeg2.sequence() + SyntheticMpeg2.gop() + SyntheticMpeg2.picture(SyntheticMpeg2.Pic(1, 2, prog, true, rff)) to base,
        SyntheticMpeg2.picture(SyntheticMpeg2.Pic(3, 0, prog, !tffAlternate, rff)) to null,
        SyntheticMpeg2.picture(SyntheticMpeg2.Pic(3, 1, prog, true, rff)) to null,
        SyntheticMpeg2.picture(SyntheticMpeg2.Pic(2, 5, prog, !tffAlternate, rff)) to null,
        SyntheticMpeg2.picture(SyntheticMpeg2.Pic(3, 3, prog, true, rff)) to null,
        SyntheticMpeg2.picture(SyntheticMpeg2.Pic(3, 4, prog, !tffAlternate, rff)) to null,
    )

    @Test fun interlacedStreamFlagsAndOrder() {
        // A2 : flux entrelacé synthétique → images entrelacées reconnues, top_field_first juste
        val c = parse(gopChunks(tffAlternate = true, prog = false, rff = false))
        assertEquals(6, c.frames.size)
        assertTrue(c.frames.none { it.progressiveFrame })
        assertEquals(listOf(true, false, true, false, true, false), c.frames.map { it.topFieldFirst })
        assertEquals(listOf(1, 3, 3, 2, 3, 3), c.frames.map { it.type })
        // ordre d'affichage par temporal_reference : B0 = I - 2 images, P5 = I + 3 images
        assertEquals(listOf(i0, i0 - 6006, i0 - 3003, i0 + 9009, i0 + 3003, i0 + 6006), c.frames.map { it.pts })
        assertEquals(listOf(false, true, true, true, true, true), c.frames.map { it.ptsInferred })
        assertEquals(1, c.seqs.size)
        assertEquals(720, c.seqs[0].width); assertEquals(480, c.seqs[0].height)
        assertEquals(4.0 / 3, c.seqs[0].displayAspect!!, 1e-9)
        assertFalse(c.seqs[0].progressiveSequence)
        // csd = en-tête de séquence + extension, sans le GOP
        assertEquals(22, c.seqs[0].csd.size)
        // l'image I porte l'en-tête de séquence et le GOP
        assertTrue(c.frames[0].data.size > c.frames[1].data.size)
    }

    @Test fun startCodesSplitAcrossPackets() {
        val whole = parse(gopChunks(true, false, false))
        val split = parse(gopChunks(true, false, false), splitAt = 7)
        assertEquals(whole.frames.map { it.pts }, split.frames.map { it.pts })
        assertEquals(whole.frames.map { it.data.size }, split.frames.map { it.data.size })
    }

    @Test fun softTelecineDurations() {
        // A2 : progressif + RFF une image sur deux = 23,976 i/s dans un flux 29,97 (télécinéma logiciel)
        val chunks = listOf(
            SyntheticMpeg2.sequence() + SyntheticMpeg2.gop() + SyntheticMpeg2.picture(SyntheticMpeg2.Pic(1, 0, true, true, true)) to i0,
            SyntheticMpeg2.picture(SyntheticMpeg2.Pic(2, 1, true, false, false)) to null,
            SyntheticMpeg2.picture(SyntheticMpeg2.Pic(2, 2, true, false, true)) to null,
            SyntheticMpeg2.picture(SyntheticMpeg2.Pic(2, 3, true, true, false)) to null,
            SyntheticMpeg2.gop() + SyntheticMpeg2.picture(SyntheticMpeg2.Pic(1, 0, true, true, true)) to null,
        )
        val c = parse(chunks)
        assertTrue(c.frames.all { it.progressiveFrame })
        assertEquals(listOf(4504.5, 3003.0, 4504.5, 3003.0, 4504.5), c.frames.map { it.duration })
        // 2e GOP sans PTS : à la suite du 1er (4 images = 15015 = 4 × 3753,75)
        assertEquals(i0 + 15015, c.frames[4].pts)
        assertEquals(listOf(i0, i0 + 4505, i0 + 7508, i0 + 12012), c.frames.take(4).map { it.pts })
    }

    /** FEAT-045 : deux images de champ, drapeau `top_field_first` toujours à 0 (norme) ; l'ordre vient de la 1re image de champ. */
    @Test fun fieldPicturesGiveTheirFieldOrder() {
        for (first in 1..2) {
            val c = Collect()
            val es = SyntheticMpeg2.sequence() + SyntheticMpeg2.gop() + (0..2).map { tr ->
                SyntheticMpeg2.picture(SyntheticMpeg2.Pic(if (tr == 0) 1 else 2, tr, false, false, false, struct = first)) +
                    SyntheticMpeg2.picture(SyntheticMpeg2.Pic(2, tr, false, false, false, struct = 3 - first))
            }.reduce { a, b -> a + b }
            Mpeg2EsParser(c).apply { feed(es, 0, es.size, 0, 0); flush() }
            assertEquals(3, c.frames.size)
            assertTrue("1re image de champ = $first", c.frames.all { it.topFieldFirst == (first == 1) })
        }
    }

    @Test fun fieldPicturesFormOneFrame() {
        val chunks = listOf(
            SyntheticMpeg2.sequence() + SyntheticMpeg2.gop() + SyntheticMpeg2.picture(SyntheticMpeg2.Pic(1, 0, false, true, false, struct = 1)) to i0,
            SyntheticMpeg2.picture(SyntheticMpeg2.Pic(2, 0, false, true, false, struct = 2)) to null,
            SyntheticMpeg2.picture(SyntheticMpeg2.Pic(2, 1, false, true, false, struct = 1)) to null,
            SyntheticMpeg2.picture(SyntheticMpeg2.Pic(2, 1, false, true, false, struct = 2)) to null,
        )
        val c = parse(chunks)
        assertEquals(2, c.frames.size)
        assertEquals(listOf(i0, i0 + 3003), c.frames.map { it.pts })
    }

    @Test fun waitsForSequenceHeader() {
        val c = parse(listOf(SyntheticMpeg2.picture(SyntheticMpeg2.Pic(3, 0, false, true, false)) to 1000L) + gopChunks(true, false, false))
        assertEquals(6, c.frames.size)
    }

    @Test fun demuxerRecalibratesCellsAndResyncs() {
        // deux cellules : la 2e repart à un PTS de VOB sans rapport (autre VOB) → recalée à la suite de la 1re
        fun cell(base: Long): List<ByteArray> = listOf(SyntheticMpeg2.nav(base - 6006, base + 12012)) +
            gopChunks(true, false, false, base).map { (d, p) -> SyntheticMpeg2.pack(d, p) }
        val sectors = cell(100_000) + cell(5_000_000)
        val cells = listOf(Cell(10, 10, 16), Cell(50, 50, 56))
        var t = 0L
        var v = 0L
        val tl = EpisodeTimeline(cells.mapIndexed { i, c ->
            val s = if (i == 0) 100_000L - 6006 else 5_000_000L - 6006
            TimedCell(c, s, s + 18018, t, v).also { t += 18018; v += c.sectors }
        })
        assertEquals(36036, tl.duration)
        assertEquals(1, tl.cellAt(7)); assertEquals(0, tl.cellAt(6))
        assertEquals(53L, tl.isoSector(10))
        assertEquals(listOf(10L to 7L, 50L to 7L), tl.runsFrom(0))
        val c = Collect()
        val d = VobDemuxer(tl, c)
        sectors.forEachIndexed { i, s -> d.feed(i.toLong(), s) }
        d.flush()
        assertEquals(12, c.frames.size)
        val shown = c.frames.sortedBy { it.pts }.map { it.pts }
        assertEquals((0 until 12).map { it * 3003L }, shown)
        assertEquals(0, d.badPacks)

        // saut : resync au milieu de la 1re cellule → rien avant le pack NAV suivant (début de la 2e cellule)
        val c2 = Collect()
        val d2 = VobDemuxer(tl, c2)
        d2.resync()
        for (i in 3 until sectors.size) d2.feed(i.toLong(), sectors[i])
        d2.flush()
        assertEquals((6 until 12).map { it * 3003L }, c2.frames.sortedBy { it.pts }.map { it.pts })
    }

    @Test fun navPtm() {
        assertEquals(1234L to 5678L, Nav.ptm(SyntheticMpeg2.nav(1234, 5678)))
        assertEquals(null, Nav.ptm(SyntheticMpeg2.pack(ByteArray(10), null)))
    }

    @Test fun seekPointInsideCells() {
        val tl = EpisodeTimeline(listOf(TimedCell(Cell(0, 90, 99), 0, 90_000, 0, 0), TimedCell(Cell(200, 290, 299), 0, 90_000, 90_000, 100)))
        assertEquals(0L to 0L, tl.seekPoint(0))
        // FEAT-050 : début de cellule à moins de 2,4 s de la position = point de départ (plus de prorata si près)
        assertEquals(100L to 90_000L, tl.seekPoint(135_000))
        assertEquals("après la fin : dernière cellule", 100L, tl.seekPoint(10_000_000).first)
    }
}
