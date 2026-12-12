package io.github.manadthan.lmpplus.progress

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** FEAT-020a A2 — format du fichier de progression : aller-retour, taille, illisible, version inconnue. */
class ProgressCodecTest {
    private fun doc(n: Int) = ProgressDoc(devices = mapOf("rp6" to "RP6", "tab" to "Galaxy Tab S3"), discs = (1..n).associate { i ->
        ProgressKeys.dvd("%032x".format(i)) to DiscProgress(
            resume = mapOf("" to Stamped(ResumeData(3, 754_000L + i, 1_500_000, "MENUS", listOf(":demux=dvdnav")), 1_765_000_000_000 + i, "rp6")),
            bookmark = Stamped(BookmarkData(100 + i, 3, 754_000), 1_765_000_000_000, "tab"),
            watched = (1..6).associate { e -> (100 + e).toString() to WatchMark(e % 2 == 0, 1_765_000_000_000, "rp6") },
        )
    })

    private fun expectBad(bytes: ByteArray, version: Int? = null) {
        try { ProgressCodec.decode(bytes); fail("refus attendu") } catch (e: ProgressFormatException) {
            assertEquals(version, e.unsupportedVersion)
        }
    }

    @Test fun roundTripAndSize() {
        val d = doc(200)
        val bytes = ProgressCodec.encode(d)
        assertEquals(d, ProgressCodec.decode(bytes))
        assertTrue("${bytes.size} octets pour 200 disques", bytes.size < 200 * 1024)
        val text = bytes.toString(Charsets.UTF_8)
        assertTrue(text.startsWith("{\"version\":1"))
        assertFalse(text.contains("/storage/") || text.contains("content://"))   // aucun chemin local
        assertEquals(ProgressDoc.EMPTY, ProgressCodec.decode(ProgressCodec.encode(ProgressDoc.EMPTY)))
    }

    @Test fun unknownFieldsIgnored() {
        val d = ProgressCodec.decode("""{"version":1,"futur":true,"discs":{}}""".toByteArray())
        assertEquals(ProgressDoc.EMPTY, d)
    }

    @Test fun refusals() {
        expectBad("".toByteArray())
        expectBad("<html>Not Found</html>".toByteArray())
        expectBad("[1,2]".toByteArray())
        expectBad("""{"discs":{}}""".toByteArray())                                   // sans version
        expectBad("""{"version":2,"discs":{}}""".toByteArray(), version = 2)          // appli plus récente
        expectBad("""{"version":1,"discs":{"DVD_VIDEO|ab":{"resume":{"":{"at":"x"}}}}}""".toByteArray())
        expectBad(ProgressCodec.encode(doc(3)).copyOf(40))                           // tronqué
    }
}
