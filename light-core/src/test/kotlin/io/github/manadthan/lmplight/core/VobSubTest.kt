package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * FEAT-037 A1/A2 — lecture table SPU + CLUT dans VTS_nn_0.IFO (synthétique + Vol. 18 réel),
 * décodage VOBSUB horodaté (`STA_DSP`/`STP_DSP` + sécurité 8 s) et effacement immédiat sur `reset()`.
 */
class VobSubTest {

    /** A1 — parsing IFO synthétique (pistes FR/EN + mapping 4:3/16:9 + palette CLUT 16 entrées) et contrôle Vol. 18 réel. */
    @Test fun a1IfoSpuTracksAndClutParsing() {
        val ifo = ByteArray(4096)
        "DVDVIDEO-VTS".toByteArray(Charsets.US_ASCII).copyInto(ifo, 0)
        // PTT au secteur 1 (offset 2048), PGCIT au secteur 1 + 256 (offset 2304 -> secteur 1 non, mettons PTT=1, PGCIT=1? non séparés)
        val buf = ByteArray(6144)
        "DVDVIDEO-VTS".toByteArray(Charsets.US_ASCII).copyInto(buf, 0)
        putBe32(buf, 0xC4, 100) // vtsttVobs
        putBe32(buf, 0xC8, 1)   // PTT à 2048
        putBe32(buf, 0xCC, 2)   // PGCIT à 4096
        // Vidéo 16:9 NTSC (bits 11..10 = 3)
        putBe16(buf, 0x200, 3 shl 10)
        // 2 pistes SPU à 0x254 : FR et EN
        putBe16(buf, 0x254, 2)
        // Piste 0 : lang present (b0 & 3 == 1), "fr"
        buf[0x256] = 1
        buf[0x256 + 2] = 'f'.code.toByte(); buf[0x256 + 3] = 'r'.code.toByte()
        // Piste 1 : lang present, "en"
        buf[0x256 + 6] = 1
        buf[0x256 + 6 + 2] = 'e'.code.toByte(); buf[0x256 + 6 + 3] = 'n'.code.toByte()

        // PTT (offset 2048) : 1 titre, 1 chapitre → PGC 1, PGN 1
        val ptt = 2048
        putBe16(buf, ptt, 1)
        putBe32(buf, ptt + 4, 15)
        putBe32(buf, ptt + 8, 12)
        putBe16(buf, ptt + 12, 1)
        putBe16(buf, ptt + 14, 1)

        // PGCIT (offset 4096) : 1 PGC à offset relatif 16
        val pgcit = 4096
        putBe16(buf, pgcit, 1)
        putBe32(buf, pgcit + 8 + 4, 16)
        val pgc = pgcit + 16
        buf[pgc + 2] = 1 // 1 programme
        buf[pgc + 3] = 1 // 1 cellule
        // SPU control map (pgc + 0x1C) : piste 0 → wide id 2 (0x22), piste 1 → wide id 3 (0x23)
        putBe32(buf, pgc + 0x1C + 0, (0x80000000L or (0L shl 24) or (2L shl 16)).toInt())
        putBe32(buf, pgc + 0x1C + 4, (0x80000000L or (1L shl 24) or (3L shl 16)).toInt())
        // CLUT (pgc + 0xA4) : entrée 1 = blanc YCbCr (0x00EB8080)
        putBe32(buf, pgc + 0xA4 + 4, 0x00EB8080)
        // progMap à pgc + 0x100, cellTab à pgc + 0x110
        putBe16(buf, pgc + 0xE6, 0x100)
        putBe16(buf, pgc + 0xE8, 0x110)
        buf[pgc + 0x100] = 1

        val vts = VtsIfo.parse(buf)
        assertEquals(2, vts.spuTracks.size)
        assertEquals("fr", vts.spuTracks[0].lang)
        assertEquals("FR (DVD)", vts.spuTracks[0].label)
        assertEquals(0x22, vts.spuTracks[0].streamId)
        assertEquals("en", vts.spuTracks[1].lang)
        assertEquals(0x23, vts.spuTracks[1].streamId)
        assertEquals(0x00EB8080, vts.clutOf(1)[1])

        // FEAT-083 A2 — 16:9 avec le sous-flux large n° 0 (Kai : 4:3 → 1, large → 0) : 0x20, pas 0x21
        val kai = buf.copyOf()
        putBe32(kai, pgc + 0x1C + 0, (0x80000000L or (1L shl 24)).toInt())
        assertEquals(0x20, VtsIfo.parse(kai).spuTracksOf(1)[0].streamId)
        // deux titres aux sous-flux différents : chacun les siens
        fun pgcOf(id: Int) = Pgc(emptyList(), emptyList(), spuStreamIds = IntArray(32) { id })
        val two = VtsIfo(0, listOf(listOf(Ptt(1, 1)), listOf(Ptt(2, 1))), listOf(pgcOf(0x20), pgcOf(0x25)), spuTracks = listOf(DvdSpuTrack(0, 0x20, "en")))
        assertEquals(listOf(0x20, 0x25), listOf(1, 2).map { two.spuTracksOf(it).single().streamId })

        // Contrôle non-régression sur Vol. 18 réel (si présent)
        val mediaDir = System.getenv("MEDIA_DIR") ?: "${System.getProperty("user.home")}/lab-media"
        val iso = File(mediaDir, "dvd/DBZ_Vol18.iso")
        if (iso.isFile) {
            FileByteSource(iso).use { src ->
                val disc = LightDisc.open(src)
                val clut = disc.spuClutOf(disc.episodes.first())
                assertEquals(16, clut.size)
            }
        }
    }

    /** A2 — décodage SPU horodaté (`STA_DSP` / `STP_DSP` + sécurité 8 s), tampon borné et effacement sur `reset()`. */
    @Test fun a2TimedVobSubCollectorAndSeekReset() {
        val clut = IntArray(16) { if (it == 1) 0x00EB8080 else 0x00108080 }
        // Paquet SPU synthétique 8x4 avec STA_DSP à date=0 et STP_DSP à date=180 (~2048 ms)
        val pkt = buildSyntheticSpuPacket(stopDate = 180)
        val collector = VobSubCollector(clut)
        // Envoi en 2 fragments (comme dans un VOB réel) à PTS = 900_000 (10 000 ms)
        collector.onSpu(0x20, 900_000L, pkt, 0, pkt.size / 2)
        assertEquals("paquet incomplet pas encore émis", 0, collector.buffer.size())
        collector.onSpu(0x20, 900_000L, pkt, pkt.size / 2, pkt.size - pkt.size / 2)
        assertEquals(1, collector.buffer.size())

        val active = collector.buffer.activeAt(10_500L, 0x20)
        assertNotNull("sous-titre actif à 10,5 s", active)
        assertEquals(8, active!!.image.width)
        assertEquals(4, active.image.height)
        assertTrue("durée ~2048 ms", active.endMs - active.startMs in 1900L..2200L)
        assertTrue("pixels non transparents présents", active.image.pixels.any { (it ushr 24) > 0 })
        assertNull("inactif sur autre sous-flux 0x21", collector.buffer.activeAt(10_500L, 0x21))
        assertNull("disparu après STP_DSP", collector.buffer.activeAt(13_000L, 0x20))

        // S6 : paquet sans STP_DSP → durée de sécurité 8 000 ms
        val noStop = buildSyntheticSpuPacket(stopDate = null)
        val decoded = DvdSpuDecoder.decode(noStop, clut)
        assertNotNull(decoded)
        assertEquals(SpuImage.DEFAULT_DURATION_MS, decoded!!.endDelayMs - decoded.startDelayMs)

        // S4 : reset() (saut / changement de piste) efface immédiatement
        collector.reset()
        assertEquals(0, collector.buffer.size())
        assertNull(collector.buffer.activeAt(10_500L, 0x20))
    }

    private fun buildSyntheticSpuPacket(stopDate: Int?): ByteArray {
        val out = ByteArrayOutputStream()
        // En-tête 4 octets réservé (rempli à la fin)
        out.write(ByteArray(4))
        val topOff = out.size()
        // 2 lignes paires (y=0, y=2) : code 0x01 (fin de ligne couleur 1) → 16 bits = 00 01 par ligne
        out.write(byteArrayOf(0x00, 0x01, 0x00, 0x01))
        val botOff = out.size()
        // 2 lignes impaires (y=1, y=3)
        out.write(byteArrayOf(0x00, 0x01, 0x00, 0x01))
        val ctrlOff = out.size()

        // Séquence 1 : date=0, SET_COLOR, SET_CONTR, SET_DAREA (0..7, 0..3), SET_DSPXA, STA_DSP, END
        val seq1Start = out.size()
        out.write(byteArrayOf(0x00, 0x00, 0x00, 0x00)) // date=0, nextSeq rempli ensuite
        out.write(byteArrayOf(0x03, 0x11, 0x10))       // SET_COLOR (c1=1, c0=0)
        out.write(byteArrayOf(0x04, 0xFF.toByte(), 0xF0.toByte())) // SET_CONTR (a1=15, a0=0)
        out.write(byteArrayOf(0x05, 0x00, 0x00, 0x07, 0x00, 0x00, 0x03)) // x=0..7, y=0..3
        out.write(byteArrayOf(0x06, 0x00, topOff.toByte(), 0x00, botOff.toByte()))
        out.write(byteArrayOf(0x01, 0xFF.toByte()))    // STA_DSP + END

        val seq2Start = out.size()
        if (stopDate != null) {
            out.write(byteArrayOf((stopDate ushr 8).toByte(), (stopDate and 0xFF).toByte(), (seq2Start ushr 8).toByte(), (seq2Start and 0xFF).toByte()))
            out.write(byteArrayOf(0x02, 0xFF.toByte())) // STP_DSP + END
        }

        val arr = out.toByteArray()
        putBe16(arr, 0, arr.size)
        putBe16(arr, 2, ctrlOff)
        val next1 = if (stopDate != null) seq2Start else seq1Start
        putBe16(arr, seq1Start + 2, next1)
        return arr
    }

    private fun putBe16(b: ByteArray, o: Int, v: Int) {
        b[o] = ((v ushr 8) and 0xFF).toByte()
        b[o + 1] = (v and 0xFF).toByte()
    }

    private fun putBe32(b: ByteArray, o: Int, v: Int) {
        b[o] = ((v ushr 24) and 0xFF).toByte()
        b[o + 1] = ((v ushr 16) and 0xFF).toByte()
        b[o + 2] = ((v ushr 8) and 0xFF).toByte()
        b[o + 3] = (v and 0xFF).toByte()
    }
}
