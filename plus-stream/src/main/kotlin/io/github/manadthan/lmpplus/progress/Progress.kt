package io.github.manadthan.lmpplus.progress

import kotlinx.serialization.Serializable

/*
 * FEAT-020a — fichier de progression partagé par les appareils (S3 ou Google Drive) : ce que l'appli mémorise déjà par
 * disque — point de reprise (`ResumeStore` amont), marque-page d'épisode et « déjà vu » (`EpisodeBookmarkStore` Plus) —
 * chaque information datée pour être fusionnée sans perte (dernier écrit gagnant, effacements datés).
 * Clé d'un disque : `DVD_VIDEO|<discId>` (= `DiscInfo.key` de LMP, même DVDDiscID pour le disque, ses ISO local, cloud et
 * hors-ligne). Aucun secret ni chemin local dans ce fichier.
 */

/** Un point de reprise (`ResumePoint` de LMP) : titre DVD, position, durée du titre, mode et options de lecture. */
@Serializable
data class ResumeData(
    val title: Int,
    val timeMs: Long,
    val lengthMs: Long,
    val mode: String,
    val options: List<String> = emptyList(),
)

/** Le marque-page d'épisode (`EpisodeBookmark` Plus), sans sa date (portée par [Stamped]). */
@Serializable
data class BookmarkData(val episode: Int, val dvdTitle: Int, val timeMs: Long)

/** Une valeur datée : [value] null = effacée à [at] (fin de disque, marque-page retiré). [device] : identifiant de l'appareil. */
@Serializable
data class Stamped<T>(val value: T? = null, val at: Long, val device: String)

/** « Déjà vu » d'un épisode, daté : [watched] faux = retiré (« Marquer comme non vu »). */
@Serializable
data class WatchMark(val watched: Boolean, val at: Long, val device: String)

/**
 * La progression d'un disque. [resume] par emplacement : `""` pour le disque, `"v<n>"` pour la version n d'un film
 * (`ResumeStore.pointKey`). [watched] par numéro d'épisode (clé texte pour le JSON).
 */
@Serializable
data class DiscProgress(
    val resume: Map<String, Stamped<ResumeData>> = emptyMap(),
    val bookmark: Stamped<BookmarkData>? = null,
    val watched: Map<String, WatchMark> = emptyMap(),
)

/** Le fichier de progression. [devices] : identifiant → nom d'appareil (diagnostic, Q6). */
@Serializable
data class ProgressDoc(
    val version: Int = VERSION,
    val devices: Map<String, String> = emptyMap(),
    val discs: Map<String, DiscProgress> = emptyMap(),
) {
    companion object {
        const val VERSION = 1
        val EMPTY = ProgressDoc()
    }
}

/** Ce qu'un appareil mémorise d'un disque, non daté : la forme lue dans ses préférences (FEAT-020b). */
data class DiscValues(
    val resume: Map<String, ResumeData> = emptyMap(),
    val bookmark: BookmarkData? = null,
    val watched: Set<Int> = emptySet(),
) {
    val isEmpty: Boolean get() = resume.isEmpty() && bookmark == null && watched.isEmpty()
}

/** Clés de disque synchronisées. */
object ProgressKeys {
    private const val DVD = "DVD_VIDEO|"   // "$kind|$discId", DiscKind.DVD_VIDEO

    /** `DVD_VIDEO|<discId>` : la clé de `DiscInfo.key` pour un DVD dont le DVDDiscID est connu. */
    fun dvd(discId: String): String = DVD + discId.trim()

    /** Seuls les DVD reconnus par leur `discId` sont synchronisés (pas les clés par étiquette, CD, disques de données). */
    fun isSynced(key: String): Boolean =
        key.startsWith(DVD) && key.length > DVD.length && key.substring(DVD.length).all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }
}
