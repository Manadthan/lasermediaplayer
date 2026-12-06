package io.github.manadthan.lmpplus.session

import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.stream.DvdIndexer
import io.github.manadthan.lmpplus.stream.FileByteSource
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

/**
 * FEAT-006a1 A4 — le catalogue DBZ embarqué reconnaît un ISO du cloud d'après l'étiquette et le `discId` de son index
 * (`CloudPlayback.label` / `discId`, mis dans `DiscInfo`), comme le disque physique.
 */
class CatalogDiscMatchTest {
    private val catalog = Json { ignoreUnknownKeys = true; isLenient = true }
        .decodeFromString<DvdCatalog>(File("src/main/assets/default_catalog.json").readText())

    @Test fun `étiquette de l'ISO Vol 18 - repli sur le n° de volume`() {
        val m = CatalogDiscMatch.find(catalog, "DBZ_VOL_18", "0123456789abcdef0123456789abcdef")
        assertNotNull(m); assertEquals(18, m!!.volume); assertEquals(18, m.entry?.volumeNumber)
    }

    @Test fun `étiquette du disque physique - volume_id du catalogue`() {
        assertEquals(18, CatalogDiscMatch.find(catalog, "DRAGONBALL_Z_18", null)?.entry?.volumeNumber)
    }

    @Test fun `DVD qui n'est pas DBZ`() {
        assertNull(CatalogDiscMatch.find(catalog, "TEST_DVD_01", "00000000000000000000000000000000"))
        assertNull(CatalogDiscMatch.find(catalog, "DBZ_BONUS", null))            // évoque DBZ mais sans n° de volume
    }

    @Test fun `ISO de référence (médias) - index produit par le moteur, disque Vol 18 reconnu`() {
        val iso = System.getProperty("plus.stream.iso")?.let(::File)
        assumeTrue("pas d'ISO (-Pplus.stream.iso)", iso?.isFile == true)
        val index = FileByteSource(iso!!).use { DvdIndexer.index(it) }
        val m = CatalogDiscMatch.find(catalog, index.volumeId, index.discId)
        assertNotNull("étiquette ${index.volumeId} non reconnue", m)
        assertEquals(18, m!!.volume)
        assertEquals(18, m.entry?.volumeNumber)
    }
}
