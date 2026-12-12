package io.github.manadthan.lmpplus.catalog

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/**
 * Catalogue complet des 49 DVD japonais Dragon Ball Z (Pony Canyon)
 * et de leurs pistes audio FLAC externes associées (VF, JP Broadcast TV, etc.).
 */
@Serializable
data class DvdCatalog(
    @SerialName("schema_version") val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    @SerialName("default_track_preference")
    val defaultTrackPreference: List<String> = listOf("fr_vf", "jp_broadcast_tv", "dvd_original"),
    val layout: String? = null,
    val discs: List<DiscEntry> = emptyList(),
) {
    /**
     * Identifie le DVD inséré en priorité par DISC_ID_META, puis par label UDF volume_id.
     */
    fun findDisc(discId: String?, volumeId: String?): DiscEntry? {
        if (!discId.isNullOrBlank()) {
            discs.firstOrNull { it.discId.equals(discId, ignoreCase = true) }?.let { return it }
        }
        if (!volumeId.isNullOrBlank()) {
            discs.firstOrNull { it.volumeId.equals(volumeId, ignoreCase = true) }?.let { return it }
        }
        return null
    }

    fun findDiscByVolume(volumeNumber: Int?): DiscEntry? =
        volumeNumber?.let { n -> discs.firstOrNull { it.volumeNumber == n && it.isPonyCanyon } }

    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
        const val LAYOUT_PONY_CANYON = "pony_canyon"
        const val LAYOUT_GENERIC = "generic"
    }
}

/**
 * Structure réelle des DVD Pony Canyon DBZ (constatée via `lsdvd -c` sur le Vol. 18) :
 *  - Title 1 : Play All (6 épisodes avec OP/ED, 32 chapitres)
 *  - Title 2 : mode "Story/Marathon" (6 épisodes SANS OP/ED)
 *  - Titles 3..8 : les 6 épisodes individuels (Ch1 OP 1:49, Ch2 Partie A, Ch3 Partie B,
 *    Ch4 ED 1:36, Ch5 Jikai Yokoku 0:30.7, Ch6 cellule de fin 0.5 s)
 */
object PonyCanyonLayout {
    const val PLAY_ALL_TITLE = 1
    const val MARATHON_TITLE = 2
    const val FIRST_EPISODE_TITLE = 3
    const val EPISODES_PER_VOLUME = 6
    const val TOTAL_EPISODES = 291
    const val TOTAL_VOLUMES = 49
    /** Durée de l'opening "Cha-La Head-Cha-La" (chapitre 1 de chaque titre épisode). */
    const val OPENING_MS = 109_000L

    /**
     * Volumes de 5 épisodes (FEAT-021) : 6 épisodes par disque sauf les Vol. 23 (133-137), 24 (138-142) et 25 (143-147) ;
     * 291 épisodes en 49 volumes, Vol. 42 = 244-249 (kanzenshuu.com/home-video/jp/dbz/, PCBC-50781 à 50829).
     */
    val FIVE_EPISODE_VOLUMES = setOf(23, 24, 25)

    /** Nombre d'épisodes du volume (5 ou 6), 0 si le volume est hors 1..49. */
    fun episodesInVolume(volumeNumber: Int): Int = when (volumeNumber) {
        !in 1..TOTAL_VOLUMES -> 0
        in FIVE_EPISODE_VOLUMES -> EPISODES_PER_VOLUME - 1
        else -> EPISODES_PER_VOLUME
    }

    /** Premier épisode du volume (Vol. 18 -> 103, Vol. 26 -> 148, Vol. 42 -> 244). */
    fun firstEpisode(volumeNumber: Int): Int =
        (volumeNumber - 1) * EPISODES_PER_VOLUME + 1 - FIVE_EPISODE_VOLUMES.count { it < volumeNumber }

    /** Index 1..6 de l'épisode sur le disque, ou null pour Play All / Marathon / menus. */
    fun episodeIndexForTitle(dvdTitle: Int): Int? =
        (dvdTitle - FIRST_EPISODE_TITLE + 1).takeIf { it in 1..EPISODES_PER_VOLUME }

    /** Ex: Vol. 18, Title 3 -> épisode 103 ; Vol. 42, Title 3 -> épisode 244. */
    fun episodeNumber(volumeNumber: Int, dvdTitle: Int): Int? {
        if (volumeNumber !in 1..TOTAL_VOLUMES) return null
        val idx = episodeIndexForTitle(dvdTitle)?.takeIf { it <= episodesInVolume(volumeNumber) } ?: return null
        return (firstEpisode(volumeNumber) + idx - 1).takeIf { it in 1..TOTAL_EPISODES }
    }

    /** Chapitres d'un épisode dans Play All (OP, partie A, partie B, ED, aperçu). Mesuré sur le Vol. 18 : 32 chapitres = 6 × 5 + 2 de fin. */
    const val PLAY_ALL_CHAPTERS_PER_EPISODE = 5

    /**
     * Épisode joué dans le titre Play All (Title 1), déduit des chapitres du titre : l'épisode k (0..5) commence au
     * chapitre 5k. [chapterStartsMs] = début de chaque chapitre dans le titre (libVLC). Null si les chapitres ne
     * correspondent pas à la disposition Pony Canyon (moins de 6 × 5 chapitres) ou si le volume est inconnu.
     * L'épisode rendu a `dvdTitle = 1` et ses bornes dans le titre ([EpisodeMapping.titleStartMs] : la synchro
     * FLAC et les sous-titres s'en servent déjà), sans piste : à compléter par le catalogue ou le dossier.
     */
    fun playAllEpisode(volumeNumber: Int, chapterStartsMs: List<Long>, timeMs: Long): EpisodeMapping? {
        if (volumeNumber !in 1..TOTAL_VOLUMES) return null
        val n = episodesInVolume(volumeNumber)
        if (chapterStartsMs.size < n * PLAY_ALL_CHAPTERS_PER_EPISODE) return null
        val starts = (0 until n).map { chapterStartsMs[it * PLAY_ALL_CHAPTERS_PER_EPISODE] }
        if (starts.zipWithNext().any { (a, b) -> b <= a }) return null
        val k = starts.indexOfLast { timeMs >= it }.coerceAtLeast(0)
        val episode = firstEpisode(volumeNumber) + k
        if (episode !in 1..TOTAL_EPISODES) return null
        val end = chapterStartsMs.getOrNull((k + 1) * PLAY_ALL_CHAPTERS_PER_EPISODE)
            ?.takeIf { k + 1 < n }
        return EpisodeMapping(episode = episode, dvdTitle = PLAY_ALL_TITLE, titleStartMs = starts[k], titleEndMs = end)
    }

    private val trailingNumber = Regex("""(?<!\d)(\d{1,2})(?!.*\d)""")

    /** Extrait le n° de volume d'un label UDF / nom d'ISO ("DRAGON_BALL_Z_18", "Dragonball Z 18.iso"). */
    fun parseVolumeNumber(label: String?): Int? {
        if (label.isNullOrBlank()) return null
        val base = label.substringBeforeLast('.').takeIf { label.endsWith(".iso", true) } ?: label
        return trailingNumber.find(base)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in 1..TOTAL_VOLUMES }
    }
}

@Serializable
data class DiscEntry(
    @SerialName("disc_id") val discId: String? = null,
    @SerialName("volume_id") val volumeId: String? = null,
    @SerialName("volume_number") val volumeNumber: Int? = null,
    val title: String = "",
    val layout: String? = null,
    val episodes: List<EpisodeMapping> = emptyList(),
) {
    /**
     * Vrai si la disposition Pony Canyon (Play All sur titre 1, 6 épisodes sur titres 3..8) s'applique.
     * Quand [layout] est explicitement posé (par le JSON ou [CatalogMerger]), il fait foi ; sinon repli sur
     * la présence de [volumeNumber] pour compatibilité avec le décodage direct de `default_catalog.json`.
     */
    val isPonyCanyon: Boolean
        get() = when {
            layout != null -> layout.equals(DvdCatalog.LAYOUT_PONY_CANYON, ignoreCase = true)
            else -> volumeNumber != null
        }

    /**
     * Résout l'épisode en cours à partir du numéro de titre DVD (base 1) et du timestamp
     * courant (pour supporter aussi bien "1 titre = 1 épisode" que le mode "Play All").
     */
    fun resolveEpisode(dvdTitle: Int, timeMs: Long): EpisodeMapping? {
        val candidates = episodes.filter { it.dvdTitle == dvdTitle }
        if (candidates.isEmpty()) return null
        if (candidates.size == 1) return candidates.first()
        return candidates.firstOrNull { ep ->
            timeMs >= ep.titleStartMs && (ep.titleEndMs == null || timeMs < ep.titleEndMs)
        } ?: candidates.lastOrNull { timeMs >= it.titleStartMs }
    }
}

@Serializable
data class EpisodeMapping(
    val episode: Int,
    @SerialName("dvd_title") val dvdTitle: Int,
    @SerialName("title_start_ms") val titleStartMs: Long = 0L,
    @SerialName("title_end_ms") val titleEndMs: Long? = null,
    @SerialName("external_audio_tracks")
    val externalAudioTracks: List<ExternalAudioTrack> = emptyList(),
)

/**
 * Une piste audio FLAC externe sélectionnable (ex: VF Team Mirolo, JP Broadcast TV).
 */
@Serializable
data class ExternalAudioTrack(
    val id: String,
    val label: String,
    val lang: String,
    @SerialName("audio_file") val audioFile: String,
    @SerialName("offset_ms") val offsetMs: Long = 0L,
    @SerialName("rate_factor") val rateFactor: Double = 1.0,
    @SerialName("segment_offsets") val segmentOffsets: List<SegmentOffset> = emptyList(),
) {
    /**
     * Retourne l'offset effectif en millisecondes pour une position donnée dans l'épisode.
     * Prend en compte d'éventuelles corrections après un eyecatch / changement de segment.
     */
    fun effectiveOffsetMs(episodeLocalMs: Long, userAdjustmentMs: Long = 0L): Long {
        val segmentOverride = segmentOffsets
            .asSequence()
            .filter { episodeLocalMs >= it.fromVideoMs }
            .maxByOrNull { it.fromVideoMs }
            ?.offsetMs
        return (segmentOverride ?: offsetMs) + userAdjustmentMs
    }
}

@Serializable
data class SegmentOffset(
    @SerialName("from_video_ms") val fromVideoMs: Long,
    @SerialName("offset_ms") val offsetMs: Long,
)

/**
 * Représente la piste audio activement sélectionnée dans le lecteur.
 */
sealed interface ActiveAudioSelection {
    /** Piste audio originale du DVD (toujours forcée automatiquement dans les menus). */
    data object DvdOriginal : ActiveAudioSelection

    /** Une piste audio FLAC externe (VF, JP Broadcast TV, etc.). */
    data class ExternalFlac(val track: ExternalAudioTrack) : ActiveAudioSelection
}
