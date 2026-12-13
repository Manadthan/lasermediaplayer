package io.github.manadthan.lmpplus.storage

import android.util.Log
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

/** FEAT-022c A1 : format des lignes GlFilter recopiées dans dbz.log. */
class SessionLogFormatTest {
    private val date = Calendar.getInstance().apply { set(2026, Calendar.DECEMBER, 13, 21, 5, 9) }.time

    @Test fun infoLineKeepsMessageAndShortTag() {
        val msg = "Anime4K chaîne active=Restore+CNN x2 (demandée=Restore+CNN x2)"
        assertEquals("12-13 21:05:09 I [GlFilter] $msg", SessionLog.formatLine(date, Log.INFO, "LmpPlus/GlFilter", msg))
    }

    @Test fun levels() {
        assertTrue(SessionLog.formatLine(date, Log.WARN, "LmpPlus/GlFilter", "x").contains(" W [GlFilter] x"))
        assertTrue(SessionLog.formatLine(date, Log.ERROR, "LmpPlus/GlFilter", "x").contains(" E [GlFilter] x"))
        assertTrue(SessionLog.formatLine(date, Log.DEBUG, "GlFilter", "x").contains(" D [GlFilter] x"))
    }
}
