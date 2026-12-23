package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * FEAT-038 A1 — vérifie la palette sombre cinéma (contraste WCAG AA ≥ 4,5:1) et le formatage structuré des badges
 * de volume / épisode dans `light-core`.
 */
class LightThemeTest {

    @Test
    fun feat038A1PrimaryTextMeetsWcagAAOnAllSurfaces() {
        val surfaces = listOf(
            "BG" to LightPalette.BG,
            "BG_DEEP" to LightPalette.BG_DEEP,
            "SURFACE" to LightPalette.SURFACE,
            "SURFACE_ELEVATED" to LightPalette.SURFACE_ELEVATED,
        )
        for ((name, bg) in surfaces) {
            val ratio = ColorContrast.ratio(LightPalette.TEXT_PRIMARY, bg)
            assertTrue("TEXT_PRIMARY sur $name : contraste %.2f < 4.5".format(ratio), ratio >= 4.5)
        }
    }

    @Test
    fun feat038A1SecondaryTextAndAccentButtonMeetWcagAA() {
        val secBg = ColorContrast.ratio(LightPalette.TEXT_SECONDARY, LightPalette.BG)
        assertTrue("TEXT_SECONDARY sur BG : %.2f < 4.5".format(secBg), secBg >= 4.5)

        val secSurface = ColorContrast.ratio(LightPalette.TEXT_SECONDARY, LightPalette.SURFACE)
        assertTrue("TEXT_SECONDARY sur SURFACE : %.2f < 4.5".format(secSurface), secSurface >= 4.5)

        val accentBtn = ColorContrast.ratio(LightPalette.ACCENT_ON, LightPalette.ACCENT)
        assertTrue("ACCENT_ON sur ACCENT : %.2f < 4.5".format(accentBtn), accentBtn >= 4.5)

        val warningBg = ColorContrast.ratio(LightPalette.WARNING, LightPalette.BG)
        assertTrue("WARNING sur BG : %.2f < 4.5".format(warningBg), warningBg >= 4.5)

        val updateBtn = ColorContrast.ratio(LightPalette.TEXT_PRIMARY, LightPalette.UPDATE_BANNER)
        assertTrue("TEXT_PRIMARY sur UPDATE_BANNER : %.2f < 4.5".format(updateBtn), updateBtn >= 4.5)
    }

    @Test
    fun feat038A1EpisodeBadgesStructure() {
        val vf = EpisodeTrack(
            io.github.manadthan.lmpplus.catalog.ExternalAudioTrack("fr_vf", "VF", "fr", "vf.flac"),
            FlacFile("k1", "vf.flac", 1000L),
            fromCatalog = true,
        )
        val jp = EpisodeTrack(
            io.github.manadthan.lmpplus.catalog.ExternalAudioTrack("jp_broadcast_tv", "JP TV", "ja", "jp.flac"),
            FlacFile("k2", "jp.flac", 1000L),
            fromCatalog = true,
        )
        val subs = linkedMapOf(
            "fr" to io.github.manadthan.lmpplus.stream.CloudFile("s1", "DBZ_103_FR.srt", 100L, "e1"),
            "en" to io.github.manadthan.lmpplus.stream.CloudFile("s2", "DBZ_103_EN.srt", 100L, "e2"),
        )
        val row = EpisodeRow(
            ref = EpisodeRef(title = 3, episode = 103),
            title = "Épisode 103",
            tracks = listOf(vf, jp),
            subtitles = subs,
            resume = ResumePoint(episode = 103, positionMs = 754_000L, trackId = "fr_vf"),
            watched = false,
        )
        val badges = EpisodeBadges.forEpisode(row)
        assertEquals(
            listOf(
                UiBadge("Reprise 12:34", BadgeKind.RESUME),
                UiBadge("VF", BadgeKind.AUDIO),
                UiBadge("JP", BadgeKind.AUDIO),
                UiBadge("Audio DVD", BadgeKind.AUDIO),
                UiBadge("ST FR EN", BadgeKind.SUBTITLE),
            ),
            badges,
        )
    }

    @Test
    fun feat038A1EpisodeBadgesWatchedAndVolumeOverlay() {
        val vf = EpisodeTrack(
            io.github.manadthan.lmpplus.catalog.ExternalAudioTrack("fr_vf", "VF", "fr", "vf.flac"),
            FlacFile("k1", "vf.flac", 1000L),
            fromCatalog = true,
        )
        val row = EpisodeRow(
            ref = EpisodeRef(title = 4, episode = 104),
            title = "Épisode 104",
            tracks = listOf(vf),
            subtitles = emptyMap(),
            resume = null,
            watched = true,
        )
        val badges = EpisodeBadges.forEpisode(row)
        assertEquals(
            listOf(
                UiBadge("Vu", BadgeKind.WATCHED),
                UiBadge("VF", BadgeKind.AUDIO),
                UiBadge("Audio DVD", BadgeKind.AUDIO),
            ),
            badges,
        )

        assertEquals(UiBadge("✓", BadgeKind.OFFLINE), EpisodeBadges.forVolume(pinned = true, downloadingPercent = null, partialPercent = null))
        assertEquals(UiBadge("↓ 42 %", BadgeKind.DOWNLOADING), EpisodeBadges.forVolume(pinned = false, downloadingPercent = 42, partialPercent = null))
        assertEquals(UiBadge("⏳ 18 %", BadgeKind.PARTIAL), EpisodeBadges.forVolume(pinned = false, downloadingPercent = null, partialPercent = 18))
        assertEquals(null, EpisodeBadges.forVolume(pinned = false, downloadingPercent = null, partialPercent = null))
    }
}
