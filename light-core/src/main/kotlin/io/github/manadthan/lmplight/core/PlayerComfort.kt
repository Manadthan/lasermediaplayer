package io.github.manadthan.lmplight.core

/** FEAT-043 S4 — vitesses de lecture proposées dans le HUD (horloge FLAC maître Media3). */
enum class PlaybackSpeed(val factor: Float, val label: String) {
    SLOW(0.75f, "0,75×"),
    NORMAL(1.0f, "1×"),
    FAST_125(1.25f, "1,25×"),
    FAST_150(1.5f, "1,5×"),
}

/** FEAT-043 S3 — options du minuteur de sommeil dans le HUD lecteur. */
enum class SleepTimerOption(val minutes: Int?, val label: String) {
    OFF(null, "Désactivé"),
    MIN_15(15, "15 min"),
    MIN_30(30, "30 min"),
    MIN_45(45, "45 min"),
    MIN_60(60, "60 min"),
    END_OF_EPISODE(0, "Fin de l'épisode"),
}

/**
 * FEAT-043 S3 / A1 — machine d'état pure du minuteur de sommeil (horloge monotone `nowMs` injectée).
 * - Pour les durées fixes (`15`..`60` min) : `deadlineMs = nowMs + minutes * 60_000L`.
 * - Pour `END_OF_EPISODE` : `isEndOfEpisode = true`, pas d'échéance horaire ; l'enchaînement auto est inhibé en fin d'épisode.
 */
class SleepTimerState {
    var option: SleepTimerOption = SleepTimerOption.OFF
        private set
    var deadlineMs: Long? = null
        private set

    val isActive: Boolean get() = option != SleepTimerOption.OFF
    val isEndOfEpisode: Boolean get() = option == SleepTimerOption.END_OF_EPISODE

    fun set(opt: SleepTimerOption, nowMs: Long) {
        option = opt
        deadlineMs = when {
            opt == SleepTimerOption.OFF || opt == SleepTimerOption.END_OF_EPISODE -> null
            else -> nowMs + (opt.minutes ?: 0) * 60_000L
        }
    }

    fun clear() {
        option = SleepTimerOption.OFF
        deadlineMs = null
    }

    fun remainingMs(nowMs: Long): Long? {
        val d = deadlineMs ?: return null
        return (d - nowMs).coerceAtLeast(0L)
    }

    fun isExpired(nowMs: Long): Boolean {
        val d = deadlineMs ?: return false
        return nowMs >= d
    }

    /** Étiquette compacte pour le bouton HUD (ex. « ⏱ 14 min » ou « ⏱ Fin ép. »), ou null si inactif. */
    fun badgeLabel(nowMs: Long): String? = when (option) {
        SleepTimerOption.OFF -> null
        SleepTimerOption.END_OF_EPISODE -> "⏱ Fin ép."
        else -> {
            val rem = remainingMs(nowMs) ?: return null
            val mins = ((rem + 59_999L) / 60_000L).coerceAtLeast(1L)
            "⏱ $mins min"
        }
    }
}

/** FEAT-043 S2 — proposition contextuelle de saut d'intro (OP) ou de générique de fin (ED). */
data class SkipPrompt(val label: String, val targetMs: Long)

/**
 * FEAT-043 S2 / S5 / A1 — règle déterministe basée uniquement sur les chapitres DVD (`EpisodeChapters`, 5 chapitres
 * Pony Canyon : OP, Partie A, Partie B, ED, Aperçu). Zéro heuristique audio/vidéo :
 * - Chapitre 0 (OP) si durée dans `[45 s, 160 s]` et position dans `[start + 1,5 s, next - 2 s)` → « Passer l'intro → »
 * - Chapitre 3 (ED) si durée dans `[45 s, 160 s]` et position dans `[start + 1,5 s, next - 2 s)` → « Passer le générique → »
 */
object SkipSegmentRule {
    const val MIN_SEGMENT_MS = 45_000L
    const val MAX_SEGMENT_MS = 160_000L
    const val LEAD_IN_MS = 1_500L
    const val LEAD_OUT_MS = 2_000L

    fun promptAt(positionMs: Long, chapters: EpisodeChapters): SkipPrompt? {
        val starts = chapters.startsMs
        if (starts.size < EpisodeChapters.COUNT) return null
        val opStart = starts[0]
        val opEnd = starts[1]
        val opDur = opEnd - opStart
        if (opDur in MIN_SEGMENT_MS..MAX_SEGMENT_MS &&
            positionMs >= opStart + LEAD_IN_MS && positionMs < opEnd - LEAD_OUT_MS
        ) {
            return SkipPrompt("Passer l'intro →", opEnd)
        }
        val edStart = starts[3]
        val edEnd = starts[4]
        val edDur = edEnd - edStart
        if (edDur in MIN_SEGMENT_MS..MAX_SEGMENT_MS &&
            positionMs >= edStart + LEAD_IN_MS && positionMs < edEnd - LEAD_OUT_MS
        ) {
            return SkipPrompt("Passer le générique →", edEnd)
        }
        return null
    }
}

/** FEAT-043 S1 — actions issues des touches média matérielles (casque Bluetooth, télécommande, clavier). */
enum class MediaKeyAction { PLAY_PAUSE, PLAY, PAUSE, BACK_10, FORWARD_10, PREV_CHAPTER, NEXT_CHAPTER }

/**
 * FEAT-043 S1 / A1 — correspondance pure entre `android.view.KeyEvent.KEYCODE_*` et [MediaKeyAction]
 * (valeurs numériques standard de l'API Android, testables sans Android).
 */
object MediaKeyMapper {
    const val KEYCODE_DPAD_LEFT = 21
    const val KEYCODE_DPAD_RIGHT = 22
    const val KEYCODE_SPACE = 62
    const val KEYCODE_HEADSETHOOK = 79
    const val KEYCODE_MEDIA_PLAY_PAUSE = 85
    const val KEYCODE_MEDIA_NEXT = 87
    const val KEYCODE_MEDIA_PREVIOUS = 88
    const val KEYCODE_MEDIA_REWIND = 89
    const val KEYCODE_MEDIA_FAST_FORWARD = 90
    const val KEYCODE_MEDIA_PLAY = 126
    const val KEYCODE_MEDIA_PAUSE = 127

    fun map(keyCode: Int): MediaKeyAction? = when (keyCode) {
        KEYCODE_MEDIA_PLAY_PAUSE, KEYCODE_HEADSETHOOK, KEYCODE_SPACE -> MediaKeyAction.PLAY_PAUSE
        KEYCODE_MEDIA_PLAY -> MediaKeyAction.PLAY
        KEYCODE_MEDIA_PAUSE -> MediaKeyAction.PAUSE
        KEYCODE_MEDIA_REWIND, KEYCODE_DPAD_LEFT -> MediaKeyAction.BACK_10
        KEYCODE_MEDIA_FAST_FORWARD, KEYCODE_DPAD_RIGHT -> MediaKeyAction.FORWARD_10
        KEYCODE_MEDIA_PREVIOUS -> MediaKeyAction.PREV_CHAPTER
        KEYCODE_MEDIA_NEXT -> MediaKeyAction.NEXT_CHAPTER
        else -> null
    }
}
