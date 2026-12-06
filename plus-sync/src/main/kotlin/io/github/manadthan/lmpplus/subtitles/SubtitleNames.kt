package io.github.manadthan.lmpplus.subtitles

import io.github.manadthan.lmpplus.catalog.EpisodeMapping

/** Un fichier de sous-titres externe trouvé pour un épisode. [id] = chemin relatif dans le dossier choisi. */
data class ExternalSubtitle(val id: String, val label: String, val lang: String?, val fileName: String)

/**
 * Reconnaissance des sous-titres externes (Kotlin pur, testé en T0) : même règle de numéro d'épisode que les
 * FLAC (CatalogRepository.matchesEpisode), langue déduite des mots du chemin.
 */
object SubtitleNames {
    val EXTENSIONS = setOf("srt", "ass", "ssa", "vtt")

    fun isSubtitle(fileName: String): Boolean = fileName.substringAfterLast('.', "").lowercase() in EXTENSIONS

    /** "DBZ_103_FR.srt", "DBZ 103 - Fuji (vostfr).ass" : numéro isolé (pas 1103). */
    fun matchesEpisode(fileName: String, episodeNumber: Int): Boolean =
        Regex("""(?<![0-9A-Za-z])0*$episodeNumber(?![0-9])""").containsMatchIn(fileName.substringBeforeLast('.'))

    /** Code de langue d'après les mots du chemin, ou null. */
    fun languageOf(relativePath: String): String? {
        val tokens = relativePath.lowercase().substringBeforeLast('.').split(Regex("""[^a-z0-9]+""")).toSet()
        return when {
            tokens.any { it in setOf("fr", "fre", "fra", "french", "francais", "vostfr", "vf") } -> "fr"
            tokens.any { it in setOf("en", "eng", "english", "vosten") } -> "en"
            tokens.any { it in setOf("ja", "jp", "jpn", "japanese", "japonais") } -> "ja"
            else -> null
        }
    }

    fun labelOf(relativePath: String): String {
        val lang = when (languageOf(relativePath)) { "fr" -> "Français"; "en" -> "Anglais"; "ja" -> "Japonais"; else -> null }
        val name = relativePath.substringAfterLast('/')
        return if (lang != null) "$lang — $name" else name
    }

    fun subtitleOf(relativePath: String): ExternalSubtitle =
        ExternalSubtitle(relativePath, labelOf(relativePath), languageOf(relativePath), relativePath.substringAfterLast('/'))

    /** Sous-titre à reprendre au changement d'épisode : même langue que le précédent, sinon le premier. */
    fun pickLike(previous: ExternalSubtitle?, candidates: List<ExternalSubtitle>): ExternalSubtitle? {
        if (previous == null || candidates.isEmpty()) return null
        return candidates.firstOrNull { it.lang != null && it.lang == previous.lang } ?: candidates.first()
    }

    /**
     * Délai des sous-titres (ms) par rapport au temps du titre DVD : un fichier minuté pour l'épisode seul
     * commence à 0 ; en Play All l'épisode commence à [EpisodeMapping.titleStartMs] dans le titre.
     */
    fun delayMs(episode: EpisodeMapping, userOffsetMs: Long): Long = episode.titleStartMs + userOffsetMs
}
