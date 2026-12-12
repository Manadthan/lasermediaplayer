package io.github.manadthan.lmpplus.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/** FEAT-017 A1 (choix de la release) et A2 (`.sha256`, vérification d'un fichier). */
class PlusReleasesTest {

    private fun fixture(): String =
        javaClass.getResource("/update/releases-2026-12-11.json")!!.readText()

    private fun rel(build: Int) = PlusRelease(
        "plus-0.2.2-plus.$build-abcdef0-debug", build, "", "a.apk", "https://x/a.apk", 10, "https://x/a.apk.sha256",
    )

    @Test fun buildNumberFromTag() {
        assertEquals(209, PlusReleases.buildOf("plus-0.2.2-plus.209-cc3b96b-debug"))
        assertEquals(181, PlusReleases.buildOf("plus-0.2.1-plus.181-7916034"))
        assertNull(PlusReleases.buildOf("libvlc-aar-2cc07e8-39160dd-d10103b-p851b48f"))
        assertNull(PlusReleases.buildOf("v0.2.2"))
        assertNull(PlusReleases.buildOf("plus-0.2.2-plus.x-cc3b96b-debug"))
        assertNull(PlusReleases.buildOf("plus-0.2.2-shallow"))
    }

    /** Vraie réponse de l'API du 2026-12-11 : pré-releases gardées, release de l'AAR libVLC ignorée. */
    @Test fun parsesRealApiAnswer() {
        val list = PlusReleases.parse(fixture())
        assertEquals(listOf(209, 181, 179, 177), list.map { it.build })
        val top = list.first()
        assertEquals("LaserMediaPlayerPlus-0.2.2-plus.209-cc3b96b-debug.apk", top.apkName)
        assertTrue(top.apkUrl.startsWith("https://github.com/Manadthan/lasermediaplayer/releases/download/"))
        assertEquals(top.apkUrl + ".sha256", top.sha256Url)
        assertEquals(39_939_031L, top.apkSize)
    }

    @Test fun newestAboveInstalled() {
        val list = PlusReleases.parse(fixture())
        assertEquals(209, PlusReleases.newest(list, 1)?.build)
        assertEquals(209, PlusReleases.newest(list, 181)?.build)
        assertNull(PlusReleases.newest(list, 209))          // S2 : à jour
        assertNull(PlusReleases.newest(list, 250))
        // S3 : plusieurs versions en retard → la plus haute, quel que soit l'ordre
        assertEquals(212, PlusReleases.newest(listOf(rel(210), rel(212), rel(211)), 209)?.build)
        assertNull(PlusReleases.newest(emptyList(), 0))
    }

    @Test fun draftsAndBrokenEntriesIgnored() {
        val body = """[
          {"tag_name":"plus-0.2.2-plus.300-aaaaaaa-debug","draft":true,"assets":[{"name":"a.apk","size":1,"browser_download_url":"https://x/a.apk"}]},
          {"tag_name":"plus-0.2.2-plus.301-aaaaaaa-debug","draft":false,"assets":[]},
          {"tag_name":"plus-0.2.2-plus.302-aaaaaaa-debug","assets":[{"name":"a.apk","size":1,"browser_download_url":"http://x/a.apk"}]},
          {"tag_name":"plus-0.2.2-plus.303-aaaaaaa-debug","assets":[{"name":"b.apk","size":5,"browser_download_url":"https://x/b.apk"}]},
          {"oops":1}, 3
        ]"""
        val list = PlusReleases.parse(body)
        assertEquals(listOf(303), list.map { it.build })
        assertNull(list.single().sha256Url)
        assertTrue(PlusReleases.parse("not json").isEmpty())
        assertTrue(PlusReleases.parse("{\"message\":\"API rate limit exceeded\"}").isEmpty())
    }

    @Test fun sha256FileFormats() {
        val hex = "2c71f8a90e1c0e4f0f6f87d6d2c6a8d1f5b3c1e7a9d8c7b6a5f4e3d2c1b0a998"
        assertEquals(hex, PlusReleases.parseSha256("$hex  LaserMediaPlayerPlus-x.apk\n", "LaserMediaPlayerPlus-x.apk"))
        assertEquals(hex, PlusReleases.parseSha256("$hex *LaserMediaPlayerPlus-x.apk", "LaserMediaPlayerPlus-x.apk"))
        assertEquals(hex, PlusReleases.parseSha256(hex.uppercase(), "a.apk"))           // majuscules, sans nom
        assertEquals(hex, PlusReleases.parseSha256("\n  $hex\n"))
        assertNull(PlusReleases.parseSha256("", "a.apk"))                               // vide
        assertNull(PlusReleases.parseSha256(hex.dropLast(1) + "  a.apk", "a.apk"))     // 63 caractères
        assertNull(PlusReleases.parseSha256("${hex}z  a.apk", "a.apk"))
        assertNull(PlusReleases.parseSha256("$hex  autre.apk", "a.apk"))              // autre fichier
        assertNull(PlusReleases.parseSha256("<html>Not Found</html>", "a.apk"))
    }

    @Test fun verifiesFile() {
        val f = Files.createTempFile("feat017", ".apk").toFile()
        try {
            f.writeText("abc")
            val abc = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
            assertEquals(abc, PlusReleases.sha256(f))
            assertTrue(PlusReleases.matches(f, abc.uppercase()))
            f.writeText("abd")
            assertFalse(PlusReleases.matches(f, abc))
        } finally {
            f.delete()
        }
    }
}
