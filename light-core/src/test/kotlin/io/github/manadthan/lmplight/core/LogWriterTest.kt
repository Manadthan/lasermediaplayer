package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-054 A4, A5 — le journal n'arrête pas l'appelant et ne perd rien. */
class LogWriterTest {
    @Test fun slowStorageDoesNotBlockTheCallerAndOrderIsKept() {
        val out = ArrayList<Int>()
        val w = LogWriter<Int> { Thread.sleep(200); out += it }
        var worst = 0L
        for (i in 0 until 50) { val t = System.nanoTime(); w.add(i); worst = maxOf(worst, System.nanoTime() - t); Thread.sleep(5) }
        assertTrue("appelant bloqué ${worst / 1_000_000} ms", worst < 100_000_000)
        assertTrue(w.flush())
        assertEquals((0 until 50).toList(), out)
    }

    @Test fun flushWaitsForWhatWasAddedBefore() {
        val out = ArrayList<String>()
        val w = LogWriter<String> { Thread.sleep(100); out += it }
        w.add("avant"); w.add("Plantage")
        assertTrue(w.flush())
        assertEquals(listOf("avant", "Plantage"), out)
        assertTrue("rien en attente", w.flush(0))
    }

    @Test fun aStuckStorageCannotHangTheCrashHandler() {
        val w = LogWriter<Int> { Thread.sleep(5_000) }
        w.add(1)
        val t = System.nanoTime()
        assertFalse(w.flush(200))
        assertTrue((System.nanoTime() - t) / 1_000_000 < 2_000)
    }

    @Test fun aWriteErrorDoesNotStopTheLog() {
        val out = ArrayList<Int>()
        val w = LogWriter<Int> { if (1 in it) error("disque plein"); out += it }
        w.add(1); assertTrue(w.flush()); w.add(2); assertTrue(w.flush())
        assertEquals(listOf(2), out)
    }
}
