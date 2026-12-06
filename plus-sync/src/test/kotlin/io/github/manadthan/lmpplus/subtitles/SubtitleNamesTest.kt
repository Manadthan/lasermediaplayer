package io.github.manadthan.lmpplus.subtitles

import io.github.manadthan.lmpplus.catalog.EpisodeMapping
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleNamesTest {
    @Test
    fun recognisesSubtitleFiles() {
        assertTrue(SubtitleNames.isSubtitle("DBZ_103_FR.srt"))
        assertTrue(SubtitleNames.isSubtitle("ep103.ASS"))
        assertTrue(SubtitleNames.isSubtitle("a.vtt"))
        assertFalse(SubtitleNames.isSubtitle("DBZ_103_FR.flac"))
        assertFalse(SubtitleNames.isSubtitle("srt"))
    }

    @Test
    fun matchesEpisodeNumberLikeFlacs() {
        assertTrue(SubtitleNames.matchesEpisode("DBZ_103_FR.srt", 103))
        assertTrue(SubtitleNames.matchesEpisode("DBZ 103 - Fuji (vostfr).ass", 103))
        assertTrue(SubtitleNames.matchesEpisode("DBZ_001.srt", 1))
        assertFalse(SubtitleNames.matchesEpisode("DBZ_1103.srt", 103))
        assertFalse(SubtitleNames.matchesEpisode("DBZ_103.srt", 10))
    }

    @Test
    fun languageFromPath() {
        assertEquals("fr", SubtitleNames.languageOf("vostfr/DBZ 103 - Fuji.ass"))
        assertEquals("fr", SubtitleNames.languageOf("DBZ_103_FR.srt"))
        assertEquals("en", SubtitleNames.languageOf("DBZ_103.eng.srt"))
        assertEquals("ja", SubtitleNames.languageOf("DBZ_103_jp.srt"))
        assertNull(SubtitleNames.languageOf("DBZ_103.srt"))
        assertEquals("Français — DBZ_103_FR.srt", SubtitleNames.labelOf("subs/DBZ_103_FR.srt"))
    }

    @Test
    fun keepsLanguageAcrossEpisodes() {
        val fr103 = SubtitleNames.subtitleOf("DBZ_103_FR.srt")
        val en104 = SubtitleNames.subtitleOf("DBZ_104_EN.srt")
        val fr104 = SubtitleNames.subtitleOf("DBZ_104_FR.srt")
        assertEquals(fr104, SubtitleNames.pickLike(fr103, listOf(en104, fr104)))
        assertEquals(en104, SubtitleNames.pickLike(fr103, listOf(en104)))
        assertNull(SubtitleNames.pickLike(null, listOf(en104)))
    }

    @Test
    fun delayFollowsEpisodeStartInTitle() {
        assertEquals(-300L, SubtitleNames.delayMs(EpisodeMapping(103, 3), -300L))
        assertEquals(1_476_000L + 200L, SubtitleNames.delayMs(EpisodeMapping(104, 1, titleStartMs = 1_476_000L), 200L))
    }
}
