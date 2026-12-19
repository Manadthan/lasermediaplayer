package io.github.manadthan.lmpplus.stream

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** Préchargement au lancement d'un ISO du cloud : ~10 s d'ISO + FLAC, au plus 10 s ; marge de lecture anticipée. */
class LaunchPreloadTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `fin - ISO et FLAC prets apres le minimum, sinon au plus 10 s`() {
        val p = LaunchPreload()
        assertEquals(13, p.targetBlocks)
        assertNull("avant le minimum (FLAC pas encore demandé)", p.end(1_000, 13, flacPending = false))
        assertEquals(LaunchPreload.End.READY, p.end(3_000, 13, flacPending = false))
        assertNull("ISO incomplète", p.end(5_000, 12, flacPending = false))
        assertNull("FLAC en cours", p.end(5_000, 13, flacPending = true))
        assertEquals(LaunchPreload.End.TIMEOUT, p.end(10_000, 2, flacPending = true))
        assertEquals("préchargement au lancement : 10.0 s, ISO 2/13 Mio d'avance, FLAC en cours (délai de 10 s atteint)",
            p.line(LaunchPreload.End.TIMEOUT, 10_000, 2, true))
        assertEquals("préchargement au lancement : 3.4 s, ISO 13/13 Mio d'avance, FLAC prêt ou absent",
            p.line(LaunchPreload.End.READY, 3_400, 20, false))
    }

    @Test fun `fillAhead - demande les 13 Mio qui suivent la lecture de VLC, sans relire le cache`() {
        val mib = BLOCK.toLong()
        val src = FakeSource(200 * mib)
        CachedSource(src, minWindowBlocks = 16, maxWindowBlocks = 16).use { c ->
            assertEquals("aucune lecture encore", 0, c.fillAhead(13))
            c.read(50 * mib, 4096)                                   // VLC lit au bloc 50
            val deadline = System.currentTimeMillis() + 5_000
            while (c.fillAhead(13) < 13 && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertEquals(13, c.aheadBlocks(13))
            val asked = synchronized(src) { src.ranges.toList() }
            assertTrue("blocs 51..63 demandés", (51L..63L).all { b -> asked.any { (p, n) -> b * mib >= p && b * mib < p + n } })
            val before = asked.size
            assertEquals(13, c.fillAhead(13))                        // déjà là : aucune requête de plus
            assertEquals(before, synchronized(src) { src.ranges.size })
        }
    }

    @Test fun `marge - la lecture anticipee d'un ISO du cloud va jusqu'a 16 Mio`() {
        val mib = BLOCK.toLong()
        val src = FakeSource(200 * mib, delayMs = 5)
        CachedSource(src, maxWindowBlocks = CachedSource.CLOUD_MIN_WINDOW_BLOCKS,
            minWindowBlocks = CachedSource.CLOUD_MIN_WINDOW_BLOCKS).use { c ->
            for (b in 0L until 20) c.read(b * mib, BLOCK)            // lecture continue
            val deadline = System.currentTimeMillis() + 5_000
            while (c.aheadBlocks(16) < 8 && System.currentTimeMillis() < deadline) Thread.sleep(10)
            assertTrue("avance ≥ une demi-fenêtre de 16 : ${c.aheadBlocks(16)}", c.aheadBlocks(16) >= 8)
            assertTrue(c.statsJson().contains("\"window_cap\":16"))
        }
    }
}
