package io.github.manadthan.lmpplus.catalog

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * FEAT-021 A4 — le catalogue embarqué porte les décalages par passage mesurés au labo (`tools/vf_offsets.py`) pour le
 * Vol. 18 ; le moteur les applique tels quels (`effectiveOffsetMs`, inchangé) aux frontières des paliers.
 */
class VfSegmentOffsetsTest {
    private val catalog = Json { ignoreUnknownKeys = true; isLenient = true }
        .decodeFromString<DvdCatalog>(File("src/main/assets/default_catalog.json").readText())

    private fun track(episode: Int, id: String): ExternalAudioTrack =
        catalog.discs.flatMap { it.episodes }.first { it.episode == episode }
            .externalAudioTracks.first { it.id == id }

    @Test fun `ép 103 VF - générique, puis premier changement de palier`() {
        val vf = track(103, "fr_vf")
        val first = vf.segmentOffsets.first()
        assertEquals(-30L, vf.effectiveOffsetMs(0L))
        assertEquals(-30L, vf.effectiveOffsetMs(first.fromVideoMs - 1))
        assertEquals(first.offsetMs, vf.effectiveOffsetMs(first.fromVideoMs))
        assertEquals(first.offsetMs + 20L, vf.effectiveOffsetMs(first.fromVideoMs, userAdjustmentMs = 20L))
    }

    @Test fun `ép 103 JP TV - bascule au raccord de cellule du disque (fin du générique, 1 min 49 s 109)`() {
        val jp = track(103, "jp_broadcast_tv")
        assertEquals(-30L, jp.effectiveOffsetMs(109_108L))
        assertEquals(-164L, jp.effectiveOffsetMs(109_109L))
        assertEquals(-24L, jp.effectiveOffsetMs(1_448_781L))   // aperçu de l'épisode suivant (cellule 5)
    }

    @Test fun `Vol 18 - toutes les pistes recalées, paliers croissants et plausibles`() {
        for (ep in 103..108) for (id in listOf("fr_vf", "jp_broadcast_tv")) {
            val t = track(ep, id)
            assertTrue("$ep $id sans palier", t.segmentOffsets.isNotEmpty())
            val starts = t.segmentOffsets.map { it.fromVideoMs }
            assertEquals("$ep $id : paliers non triés", starts.sorted(), starts)
            assertTrue("$ep $id : décalage hors ±1 s", (t.segmentOffsets.map { it.offsetMs } + t.offsetMs).all { it in -1000L..1000L })
            assertTrue("$ep $id : palier au-delà du titre", starts.all { it in 1L..1_500_000L })
        }
    }
}
