package io.github.manadthan.lmpplus.update

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-032 A1/A2 — sélection des releases `light-*` (variante debug vs release), tags `plus-*` et brouillons ignorés. */
class LightReleasesTest {
    private val sampleJson = """
        [
          {
            "tag_name": "plus-0.2.2-plus.290-abcdef1-debug",
            "draft": false,
            "html_url": "https://github.com/Manadthan/lasermediaplayer/releases/tag/plus-0.2.2-plus.290-abcdef1-debug",
            "assets": [
              {"name": "LaserMediaPlayerPlus-0.2.2-plus.290-abcdef1-debug.apk", "size": 39000000, "browser_download_url": "https://example.com/plus.apk"},
              {"name": "LaserMediaPlayerPlus-0.2.2-plus.290-abcdef1-debug.apk.sha256", "size": 120, "browser_download_url": "https://example.com/plus.apk.sha256"}
            ]
          },
          {
            "tag_name": "light-0.1.0-light.285-1234567-debug",
            "draft": true,
            "html_url": "https://github.com/Manadthan/lasermediaplayer/releases/tag/light-0.1.0-light.285-1234567-debug",
            "assets": [
              {"name": "LMPLight-0.1.0-light.285-1234567-debug.apk", "size": 13000000, "browser_download_url": "https://example.com/d285.apk"}
            ]
          },
          {
            "tag_name": "light-0.1.0-light.283-bba979e-debug",
            "draft": false,
            "html_url": "https://github.com/Manadthan/lasermediaplayer/releases/tag/light-0.1.0-light.283-bba979e-debug",
            "assets": [
              {"name": "LMPLight-0.1.0-light.283-bba979e-debug.apk", "size": 13315576, "browser_download_url": "https://example.com/light-283-debug.apk"},
              {"name": "LMPLight-0.1.0-light.283-bba979e-debug.apk.sha256", "size": 120, "browser_download_url": "https://example.com/light-283-debug.apk.sha256"},
              {"name": "LMPLight-0.1.0-light.283-bba979e.apk", "size": 1743690, "browser_download_url": "https://example.com/light-283.apk"},
              {"name": "LMPLight-0.1.0-light.283-bba979e.apk.sha256", "size": 114, "browser_download_url": "https://example.com/light-283.apk.sha256"}
            ]
          },
          {
            "tag_name": "light-0.1.0-light.281-5a794a2-debug",
            "draft": false,
            "html_url": "https://github.com/Manadthan/lasermediaplayer/releases/tag/light-0.1.0-light.281-5a794a2-debug",
            "assets": [
              {"name": "LMPLight-0.1.0-light.281-5a794a2-debug.apk", "size": 13315000, "browser_download_url": "https://example.com/light-281-debug.apk"},
              {"name": "LMPLight-0.1.0-light.281-5a794a2-debug.apk.sha256", "size": 120, "browser_download_url": "https://example.com/light-281-debug.apk.sha256"}
            ]
          }
        ]
    """.trimIndent()

    @Test fun lightBuildOfParsesLightTagsOnly() {
        assertEquals(283, PlusReleases.lightBuildOf("light-0.1.0-light.283-bba979e-debug"))
        assertEquals(283, PlusReleases.lightBuildOf("light-0.1.0-light.283-bba979e"))
        assertNull(PlusReleases.lightBuildOf("plus-0.2.2-plus.283-bba979e-debug"))
        assertNull(PlusReleases.lightBuildOf("libvlc-aar-2cc07e8"))
        // Plus inchangé
        assertEquals(283, PlusReleases.buildOf("plus-0.2.2-plus.283-bba979e-debug"))
        assertNull(PlusReleases.buildOf("light-0.1.0-light.283-bba979e-debug"))
    }

    @Test fun parseLightSelectsVariantAndIgnoresPlusAndDrafts() {
        val debugList = PlusReleases.parseLight(sampleJson, debug = true)
        assertEquals(listOf(283, 281), debugList.map { it.build })
        val newestDebug = PlusReleases.newest(debugList, installedBuild = 280)
        assertNotNull(newestDebug)
        assertEquals(283, newestDebug!!.build)
        assertEquals("LMPLight-0.1.0-light.283-bba979e-debug.apk", newestDebug.apkName)
        assertEquals("https://example.com/light-283-debug.apk.sha256", newestDebug.sha256Url)
        assertNull(PlusReleases.newest(debugList, installedBuild = 283))

        val releaseList = PlusReleases.parseLight(sampleJson, debug = false)
        assertEquals(listOf(283), releaseList.map { it.build })
        assertEquals("LMPLight-0.1.0-light.283-bba979e.apk", releaseList.first().apkName)
        assertEquals("https://example.com/light-283.apk.sha256", releaseList.first().sha256Url)
    }

    @Test fun plusParseUnaffectedByLightReleases() {
        val plusList = PlusReleases.parse(sampleJson)
        assertEquals(listOf(290), plusList.map { it.build })
        assertTrue(plusList.first().apkName.startsWith("LaserMediaPlayerPlus-"))
    }
}
