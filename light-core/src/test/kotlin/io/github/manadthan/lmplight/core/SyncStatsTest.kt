package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-030b S9 — ligne `Synchro bilan` (écart image / son) et ligne de saut. */
class SyncStatsTest {
    @Test fun window() {
        val s = SyncStats()
        assertNull(s.take())
        for (i in 1..100) s.record(if (i % 2 == 0) i * 100L else -i * 100L)
        val w = s.take()!!
        assertEquals(100, w.frames)
        assertEquals(5.0, w.medianMs, 0.11)
        assertEquals(9.5, w.p95Ms, 0.11)
        assertEquals(10.0, w.maxMs, 0.001)
        assertNull(s.take())
        val line = w.line(25.0, "fr_vf", -140)
        assertTrue(line, line.startsWith("Synchro bilan 25.0 s écart_med=5.0 ms écart_p95=9.5 ms écart_max=10.0 ms"))
        assertTrue(line, line.endsWith("images=100 piste=fr_vf palier=-140 ms"))
        assertEquals("Saut +10 s 1:00 → 1:10 terminé en 820 ms", JumpLog.line(JumpKind.FORWARD10, 60_000, 70_000, 820))
    }
}
