package io.github.manadthan.lmplight.core

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * FEAT-038 — palette sombre cinéma de LMP Light (assortie à `ic_light.xml` : bleu nuit + ambre-or).
 * Couleurs ARGB pures (sans dépendance Android) afin de vérifier le contraste WCAG AA en test JVM.
 */
object LightPalette {
    const val BG: Int = 0xFF11161F.toInt()
    const val BG_DEEP: Int = 0xFF0B0E14.toInt()
    const val SURFACE: Int = 0xFF1B2330.toInt()
    const val SURFACE_ELEVATED: Int = 0xFF242E3E.toInt()
    const val BORDER: Int = 0xFF2E3B4E.toInt()

    const val ACCENT: Int = 0xFFF2A33A.toInt()
    const val ACCENT_ON: Int = 0xFF11161F.toInt()
    const val ACCENT_SOFT: Int = 0x29F2A33A

    const val TEXT_PRIMARY: Int = 0xFFEEF2F7.toInt()
    const val TEXT_SECONDARY: Int = 0xFF9AA6B8.toInt()

    const val SUCCESS: Int = 0xFF34C77B.toInt()
    const val SUCCESS_SOFT: Int = 0x2634C77B
    const val WARNING: Int = 0xFFFFB26B.toInt()
    const val WATCHED: Int = 0xFF8FA3BA.toInt()
    const val WATCHED_SOFT: Int = 0x248FA3BA
    const val SUBTITLE_BADGE: Int = 0xFF7EC8E3.toInt()
    const val SUBTITLE_SOFT: Int = 0x247EC8E3

    const val UPDATE_BANNER: Int = 0xFF1B5583.toInt()
    const val HUD_GRADIENT_EDGE: Int = 0xD90B0E14.toInt()
    const val HUD_PILL_BG: Int = 0xCC1B2330.toInt()
    const val HUD_SCRIM: Int = 0xCC0B0E14.toInt()
    const val RIPPLE_LIGHT: Int = 0x33FFFFFF
    const val RIPPLE_DARK: Int = 0x3311161F
}

/** Calcul de luminance relative et ratio de contraste WCAG 2.1 sur des couleurs ARGB 8 bits. */
object ColorContrast {
    private fun linearize(channel8: Int): Double {
        val c = channel8 / 255.0
        return if (c <= 0.03928) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
    }

    fun relativeLuminance(argb: Int): Double {
        val r = linearize((argb ushr 16) and 0xFF)
        val g = linearize((argb ushr 8) and 0xFF)
        val b = linearize(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    fun ratio(fgArgb: Int, bgArgb: Int): Double {
        val l1 = relativeLuminance(fgArgb)
        val l2 = relativeLuminance(bgArgb)
        return (max(l1, l2) + 0.05) / (min(l1, l2) + 0.05)
    }
}

enum class BadgeKind { RESUME, WATCHED, AUDIO, SUBTITLE, OFFLINE, DOWNLOADING, PARTIAL }

data class UiBadge(val label: String, val kind: BadgeKind)

/** FEAT-038 S2 / S3 — transforme l'état d'un épisode ou d'un volume en badges compacts pour l'UI cinéma. */
object EpisodeBadges {
    fun forEpisode(row: EpisodeRow): List<UiBadge> {
        val out = ArrayList<UiBadge>(6)
        when {
            row.resume != null -> out += UiBadge(row.resume.label, BadgeKind.RESUME)
            row.watched -> out += UiBadge("Vu", BadgeKind.WATCHED)
        }
        if (row.tracks.isEmpty()) {
            out += UiBadge("Audio DVD", BadgeKind.AUDIO)
        } else {
            row.tracks.forEach { t ->
                out += UiBadge(EpisodeRow.short(t.id) ?: t.shortLabel, BadgeKind.AUDIO)
            }
        }
        if (row.subtitles.isNotEmpty()) {
            val langs = row.subtitles.keys.joinToString(" ") { EpisodeSubtitles.label(it) }
            out += UiBadge("ST $langs", BadgeKind.SUBTITLE)
        }
        return out
    }

    fun forVolume(pinned: Boolean, downloadingPercent: Int?, partialPercent: Int?): UiBadge? = when {
        pinned -> UiBadge("✓", BadgeKind.OFFLINE)
        downloadingPercent != null -> UiBadge("↓ $downloadingPercent %", BadgeKind.DOWNLOADING)
        partialPercent != null -> UiBadge("⏳ $partialPercent %", BadgeKind.PARTIAL)
        else -> null
    }

    /** FEAT-042 S3 — badge d'avancement discret sur la jaquette (`3/6` ou `✓ 6/6`), null si 0/6 sans reprise ou inconnu. */
    fun forVolumeProgress(progress: VolumeProgress): UiBadge? = when {
        progress.isComplete -> UiBadge("✓ ${progress.watchedCount}/${progress.totalCount}", BadgeKind.WATCHED)
        progress.totalCount > 0 && (progress.watchedCount > 0 || progress.hasResume) ->
            UiBadge("${progress.watchedCount}/${progress.totalCount}", if (progress.hasResume) BadgeKind.RESUME else BadgeKind.AUDIO)
        else -> null
    }
}
