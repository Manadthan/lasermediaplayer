package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-043 A1 — saut d'intro/générique, minuteur de sommeil, vitesses et touches média matérielles. */
class PlayerComfortTest {
    private val ponyCanyonChapters = EpisodeChapters(
        // Structure réelle Vol. 18 ép. 103 : OP=109 s, Partie A, Partie B, ED=96 s, Aperçu=31 s
        startsMs = listOf(0L, 109_109L, 761_427L, 1_352_684L, 1_448_780L),
        durationMs = 1_479_978L,
    )

    @Test
    fun feat043A1SkipSegmentRuleOpAndEdWindows() {
        // Avant le délai d'apparition (1,5 s) → masqué
        assertNull(SkipSegmentRule.promptAt(1_000L, ponyCanyonChapters))

        // Pendant l'OP → « Passer l'intro → » vers le début du chapitre 1
        val op = SkipSegmentRule.promptAt(15_000L, ponyCanyonChapters)
        assertEquals(SkipPrompt("Passer l'intro →", 109_109L), op)

        // Dans les 2 dernières secondes de l'OP → masqué
        assertNull(SkipSegmentRule.promptAt(108_000L, ponyCanyonChapters))

        // Pendant la Partie A / B → masqué
        assertNull(SkipSegmentRule.promptAt(300_000L, ponyCanyonChapters))
        assertNull(SkipSegmentRule.promptAt(900_000L, ponyCanyonChapters))

        // Pendant l'ED → « Passer le générique → » vers le début de l'aperçu
        val ed = SkipSegmentRule.promptAt(1_380_000L, ponyCanyonChapters)
        assertEquals(SkipPrompt("Passer le générique →", 1_448_780L), ed)

        // Pendant l'aperçu → masqué
        assertNull(SkipSegmentRule.promptAt(1_460_000L, ponyCanyonChapters))
    }

    @Test
    fun feat043A1SkipSegmentRuleNoFalsePositiveOnGenericOrAtypicalChapters() {
        val singleChapter = EpisodeChapters(listOf(0L), 3_600_000L)
        assertNull(SkipSegmentRule.promptAt(10_000L, singleChapter))

        // 5 chapitres mais chapitre 0 de 20 min (film DVD) et chapitre 3 de 10 s → aucun prompt
        val movieChapters = EpisodeChapters(
            startsMs = listOf(0L, 1_200_000L, 2_400_000L, 3_500_000L, 3_510_000L),
            durationMs = 3_600_000L,
        )
        assertNull(SkipSegmentRule.promptAt(30_000L, movieChapters))
        assertNull(SkipSegmentRule.promptAt(3_505_000L, movieChapters))
    }

    @Test
    fun feat043A1SleepTimerLifecycleAndEndOfEpisode() {
        val timer = SleepTimerState()
        assertFalse(timer.isActive)
        assertNull(timer.badgeLabel(1_000L))
        assertFalse(timer.isExpired(1_000L))

        // 15 min à t=10_000
        timer.set(SleepTimerOption.MIN_15, nowMs = 10_000L)
        assertTrue(timer.isActive)
        assertFalse(timer.isEndOfEpisode)
        assertEquals("⏱ 15 min", timer.badgeLabel(10_000L))
        assertEquals("⏱ 14 min", timer.badgeLabel(10_000L + 61_000L))
        assertFalse(timer.isExpired(10_000L + 15 * 60_000L - 1L))
        assertTrue(timer.isExpired(10_000L + 15 * 60_000L))

        // Fin de l'épisode
        timer.set(SleepTimerOption.END_OF_EPISODE, nowMs = 50_000L)
        assertTrue(timer.isActive)
        assertTrue(timer.isEndOfEpisode)
        assertFalse(timer.isExpired(9_999_999L))
        assertEquals("⏱ Fin ép.", timer.badgeLabel(50_000L))

        timer.clear()
        assertFalse(timer.isActive)
        assertNull(timer.badgeLabel(50_000L))
    }

    @Test
    fun feat043A1PlaybackSpeedAndMediaKeyMapping() {
        assertEquals(listOf(0.75f, 1.0f, 1.25f, 1.5f), PlaybackSpeed.values().map { it.factor })
        assertEquals(MediaKeyAction.PLAY_PAUSE, MediaKeyMapper.map(MediaKeyMapper.KEYCODE_MEDIA_PLAY_PAUSE))
        assertEquals(MediaKeyAction.PLAY_PAUSE, MediaKeyMapper.map(MediaKeyMapper.KEYCODE_HEADSETHOOK))
        assertEquals(MediaKeyAction.PLAY_PAUSE, MediaKeyMapper.map(MediaKeyMapper.KEYCODE_SPACE))
        assertEquals(MediaKeyAction.PLAY, MediaKeyMapper.map(MediaKeyMapper.KEYCODE_MEDIA_PLAY))
        assertEquals(MediaKeyAction.PAUSE, MediaKeyMapper.map(MediaKeyMapper.KEYCODE_MEDIA_PAUSE))
        assertEquals(MediaKeyAction.BACK_10, MediaKeyMapper.map(MediaKeyMapper.KEYCODE_MEDIA_REWIND))
        assertEquals(MediaKeyAction.FORWARD_10, MediaKeyMapper.map(MediaKeyMapper.KEYCODE_MEDIA_FAST_FORWARD))
        assertEquals(MediaKeyAction.PREV_CHAPTER, MediaKeyMapper.map(MediaKeyMapper.KEYCODE_MEDIA_PREVIOUS))
        assertEquals(MediaKeyAction.NEXT_CHAPTER, MediaKeyMapper.map(MediaKeyMapper.KEYCODE_MEDIA_NEXT))
        assertNull(MediaKeyMapper.map(4)) // KEYCODE_BACK non intercepté par MediaKeyMapper
    }
}
