package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.progress.ProgressKeys
import io.github.manadthan.lmpplus.stream.CloudFile

/** FEAT-030d S6 — taille des sous-titres : hauteur d'une ligne en fraction de la hauteur de l'image 4:3. */
enum class SubtitleSize(val label: String, val ofFrameHeight: Float) {
    SMALL("Petite", 0.045f), MEDIUM("Moyenne", 0.058f), LARGE("Grande", 0.075f)
}

/**
 * FEAT-030d S6 / A5 — réglages de LMP Light (préférences de l'appareil). Clés de FEAT-030a / 030b gardées
 * (`track_pref`, `folder_id`, `folder_path`). Défauts : piste = celle du catalogue (`default_track_preference`),
 * sous-titres Aucun (Q6), taille moyenne, enchaînement automatique (Q5), dossier des FLAC = dossier des ISO, dossier des
 * sous-titres = dossier des FLAC (FEAT-057).
 */
class LightSettings(private val store: KeyValueStore) {
    /** Piste préférée (`fr_vf`, `jp_broadcast_tv`) ; null : ordre du catalogue. Le dernier choix devient la préférence. */
    var trackPref: String?
        get() = store.get(TRACK)?.ifEmpty { null }
        set(v) { if (v == null) store.remove(TRACK) else store.put(TRACK, v) }

    /** Sous-titres par défaut (`fr`, `en`, `ja`) ; null : Aucun (Q6, le dernier choix devient la préférence). */
    var subtitleLang: String?
        get() = store.get(SUBTITLES)?.takeIf { it in EpisodeSubtitles.LANGS }
        set(v) { store.put(SUBTITLES, v ?: NONE) }

    var subtitleSize: SubtitleSize
        get() = store.get(SIZE)?.let { s -> SubtitleSize.values().firstOrNull { it.name == s } } ?: SubtitleSize.MEDIUM
        set(v) { store.put(SIZE, v.name) }

    /** FEAT-109 S1, S6 — vue et tri de l'accueil, gardés d'un lancement à l'autre. */
    var homeView: HomeView
        get() = store.get(HOME_VIEW)?.let { s -> HomeView.entries.firstOrNull { it.name == s } } ?: HomeView.GRID
        set(v) { store.put(HOME_VIEW, v.name) }

    var homeSort: HomeSort
        get() = store.get(HOME_SORT)?.let { s -> HomeSort.entries.firstOrNull { it.name == s } } ?: HomeSort.NAME
        set(v) { store.put(HOME_SORT, v.name) }

    var autoplay: Boolean
        get() = store.get(AUTOPLAY) != "0"
        set(v) { store.put(AUTOPLAY, if (v) "1" else "0") }

    /** FEAT-030e Q5 — profil d'image : Puriste par défaut, ou Léger. */
    var imageProfile: ImageProfile
        get() = store.get(IMAGE_PROFILE)?.let { s -> ImageProfile.values().firstOrNull { it.name == s } } ?: ImageProfile.PURIST
        set(v) { store.put(IMAGE_PROFILE, v.name) }

    /** FEAT-102 — niveau d'Anime4K : moyen par défaut. */
    var anime4kLevel: Anime4kLevel
        get() = store.get(ANIME4K_LEVEL)?.let { s -> Anime4kLevel.entries.firstOrNull { it.name == s } } ?: Anime4kLevel.MEDIUM
        set(v) { store.put(ANIME4K_LEVEL, v.name) }

    /** FEAT-101 — grain d'Anime 90s : fort par défaut. */
    var strongGrain: Boolean
        get() = store.get(STRONG_GRAIN) != "0"
        set(v) { store.put(STRONG_GRAIN, if (v) "1" else "0") }

    /** FEAT-103 — passer à un filtre plus léger quand des images manquent ; vrai par défaut. */
    var autoFallback: Boolean
        get() = store.get(AUTO_FALLBACK) != "0"
        set(v) { store.put(AUTO_FALLBACK, if (v) "1" else "0") }

    /** FEAT-030e Q1 — proportions : SMPTE par défaut, ou Brutes. */
    var aspectMode: AspectMode
        get() = store.get(ASPECT_MODE)?.let { s -> AspectMode.values().firstOrNull { it.name == s } } ?: AspectMode.SMPTE
        set(v) { store.put(ASPECT_MODE, v.name) }

    /** FEAT-030e — shaders GPU (SMPTE, désentrelacement auto, profil Léger) ; false = rendu direct sur SurfaceView. */
    var shadersEnabled: Boolean
        get() = store.get(SHADERS_ENABLED) != "0"
        set(v) { store.put(SHADERS_ENABLED, if (v) "1" else "0") }

    /** FEAT-032 Q2 — vérifier automatiquement les mises à jour au démarrage (vrai par défaut). */
    var autoCheckUpdates: Boolean
        get() = store.get(AUTO_CHECK_UPDATES) != "0"
        set(v) { store.put(AUTO_CHECK_UPDATES, if (v) "1" else "0") }

    /** FEAT-033 Q2 — synchroniser la progression avec LMP Plus via Google Drive (désactivé par défaut). */
    var progressSyncEnabled: Boolean
        get() = store.get(PROGRESS_SYNC) == "1"
        set(v) { store.put(PROGRESS_SYNC, if (v) "1" else "0") }

    /** FEAT-033 — dernier état lisible de la synchro progression (ex. « Dernière synchro 14:22 »). */
    var progressLastSync: String?
        get() = store.get(PROGRESS_STATUS)?.ifEmpty { null }
        set(v) { if (v == null) store.remove(PROGRESS_STATUS) else store.put(PROGRESS_STATUS, v) }

    /** FEAT-034 Q1 — destination hors-ligne : 0 = stockage interne, 1 = carte microSD (si présente). */
    var offlineStorageIndex: Int
        get() = store.get(OFFLINE_STORAGE)?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        set(v) { store.put(OFFLINE_STORAGE, v.coerceAtLeast(0).toString()) }

    /** FEAT-030e A8 — option de diagnostic : seuil bas (0,5 ms) pour vérifier le retour automatique Léger → Puriste. */
    var diagLowBudget: Boolean
        get() = store.get(DIAG_LOW_BUDGET) == "1"
        set(v) { store.put(DIAG_LOW_BUDGET, if (v) "1" else "0") }

    /** FEAT-045b Q1 — diagnostic : chaque image calée sur l'écran (défaut), ou affichée dès que prête, pour comparer. */
    var pacedDisplay: Boolean
        get() = store.get(DIAG_PACED) != "0"
        set(v) { store.put(DIAG_PACED, if (v) "1" else "0") }

    /** Dossier des FLAC et des catalogues (et des sous-titres sans [subtitleFolder]) ; null : celui des ISO. */
    var flacFolder: DriveFolder?
        get() = folder(FLAC_ID, FLAC_NAME)
        set(v) = putFolder(FLAC_ID, FLAC_NAME, v)

    /** FEAT-057 — dossier des sous-titres, le seul où ils sont cherchés ; null : celui des FLAC. */
    var subtitleFolder: DriveFolder?
        get() = folder(SUBTITLE_ID, SUBTITLE_NAME)
        set(v) = putFolder(SUBTITLE_ID, SUBTITLE_NAME, v)

    /** Dossier des CD audio, le seul où ils sont cherchés ; null : `CD/` dans le dossier des ISO. */
    var cdFolder: DriveFolder?
        get() = folder(CD_ID, CD_NAME)
        set(v) = putFolder(CD_ID, CD_NAME, v)

    /** Dossier où chercher les FLAC, [isoFolderId] étant celui des ISO. */
    fun flacFolderId(isoFolderId: String): String = flacFolder?.id ?: isoFolderId
    /** FEAT-057 — dossier où chercher les sous-titres : le leur, sinon celui des FLAC, sinon celui des ISO. */
    fun subtitleFolderId(isoFolderId: String): String = subtitleFolder?.id ?: flacFolderId(isoFolderId)

    private fun folder(idKey: String, nameKey: String): DriveFolder? {
        val id = store.get(idKey)?.ifEmpty { null } ?: return null
        return DriveFolder(id, store.get(nameKey) ?: id)
    }

    private fun putFolder(idKey: String, nameKey: String, v: DriveFolder?) {
        if (v == null) { store.remove(idKey); store.remove(nameKey) }
        else { store.put(idKey, v.id); store.put(nameKey, v.name) }
    }

    /** Piste jouée au début d'un épisode : celle du point de reprise, sinon la préférence, sinon la 1re (FEAT-030b). */
    fun startTrack(tracks: List<EpisodeTrack>, resume: ResumePoint?): EpisodeTrack? =
        tracks.firstOrNull { it.id == resume?.trackId } ?: EpisodeTracks.choose(tracks, trackPref)

    /** Sous-titres au début d'un épisode : la langue préférée si l'épisode l'a, sinon aucun. */
    fun startSubtitle(available: Map<String, CloudFile>): String? = subtitleLang?.takeIf { it in available }

    companion object {
        const val TRACK = "track_pref"
        const val SUBTITLES = "subtitle_lang"
        const val SIZE = "subtitle_size"
        const val AUTOPLAY = "autoplay"
        const val HOME_VIEW = "home_view"
        const val HOME_SORT = "home_sort"
        const val IMAGE_PROFILE = "image_profile"
        const val ANIME4K_LEVEL = "anime4k_level"
        const val STRONG_GRAIN = "strong_grain"
        const val AUTO_FALLBACK = "auto_fallback"
        const val ASPECT_MODE = "aspect_mode"
        const val SHADERS_ENABLED = "shaders_enabled"
        const val DIAG_PACED = "diag_paced_display"
        const val AUTO_CHECK_UPDATES = "auto_check_updates"
        const val PROGRESS_SYNC = "progress_sync"
        const val PROGRESS_STATUS = "progress_status"
        const val OFFLINE_STORAGE = "offline_storage"
        const val DIAG_LOW_BUDGET = "diag_low_budget"
        const val FLAC_ID = "flac_folder_id"
        const val FLAC_NAME = "flac_folder_name"
        const val SUBTITLE_ID = "subtitle_folder_id"
        const val SUBTITLE_NAME = "subtitle_folder_name"
        const val CD_ID = "cd_folder_id"
        const val CD_NAME = "cd_folder_name"
        private const val NONE = "none"
    }
}

/**
 * FEAT-030d S2 — « Vu » : épisode regardé jusqu'au début de l'aperçu (FEAT-030b Q6), mémorisé par disque
 * (clé `DVD_VIDEO|<discId>` comme les points de reprise) ; pas de « Marquer comme non vu » (hors périmètre).
 */
class WatchedStore(private val store: KeyValueStore, discId: String) {
    private val discKey = ProgressKeys.dvd(discId)
    private fun key(episode: Int) = "watched|$discKey|$episode"

    fun isWatched(episode: Int): Boolean = store.get(key(episode)) == "1"
    fun mark(episode: Int) = store.put(key(episode), "1")
    /** FEAT-042 S4 — retire le statut « Vu » (supprime la clé, compatible avec LightProgressBridge). */
    fun unmark(episode: Int) = store.remove(key(episode))
    /** FEAT-042 S4 — bascule le statut « Vu » et renvoie le nouvel état. */
    fun toggle(episode: Int): Boolean {
        val next = !isWatched(episode)
        if (next) mark(episode) else unmark(episode)
        return next
    }

    /** Marque l'épisode si [positionMs] (axe vidéo) a atteint l'aperçu ; renvoie vrai si l'épisode est « vu ». */
    fun update(episode: Int, positionMs: Long, chapters: EpisodeChapters): Boolean {
        if (positionMs >= chapters.previewStartMs) mark(episode)
        return isWatched(episode)
    }
}

/** FEAT-030d S2 / A2 — une ligne de la liste des épisodes. */
data class EpisodeRow(
    val ref: EpisodeRef,
    val title: String,
    val tracks: List<EpisodeTrack>,
    val subtitles: Map<String, CloudFile>,
    val resume: ResumePoint?,
    val watched: Boolean,
) {
    /** « Reprise m:ss », sinon « Vu », sinon null. */
    val status: String? get() = resume?.label ?: if (watched) "Vu" else null

    /** « VF · JP · ST FR EN JA » ; sans piste : « aucune piste FLAC ». */
    val media: String get() {
        val t = tracks.map { short(it.id) ?: it.shortLabel }.ifEmpty { listOf("aucune piste FLAC") }
        val st = if (subtitles.isEmpty()) emptyList() else listOf("ST " + subtitles.keys.joinToString(" ") { EpisodeSubtitles.label(it) })
        return (t + st).joinToString(" · ")
    }

    val text: String get() = title + (status?.let { "   —   $it" } ?: "") + "\n" + media

    companion object {
        fun short(id: String): String? = when (id) { "fr_vf" -> "VF"; "jp_broadcast_tv" -> "JP"; else -> null }
    }
}

/** FEAT-030d S2 / Q7 — lignes de la liste : titre « Épisode N » (le catalogue n'a pas de titres d'épisode), FEAT-052 : titre traduit pour GT. */
object EpisodeRows {
    fun build(
        episodes: List<EpisodeRef>,
        tracksOf: (EpisodeRef) -> List<EpisodeTrack>,
        files: List<CloudFile>,
        resumes: ResumeStore?,
        watched: WatchedStore?,
        isoName: String = "",
    ): List<EpisodeRow> = episodes.map { e ->
        EpisodeRow(e, e.fullLabel, tracksOf(e), EpisodeSubtitles.forRef(e, isoName, files), resumes?.get(e.episode),
            watched?.isWatched(e.episode) == true)
    }
}

/** FEAT-030d S5 / A4 — ce qui suit la fin d'un épisode. */
sealed interface AfterEpisode {
    /** Carte « Épisode N dans 5 s » puis [ref] au début, même piste, mêmes sous-titres (s'il les a). */
    data class Next(val ref: EpisodeRef, val trackId: String?, val subtitleLang: String?) : AfterEpisode
    /** Retour à la liste des épisodes (fin du volume, enchaînement désactivé, « Annuler »). */
    data object ToList : AfterEpisode
}

object NextEpisode {
    const val COUNTDOWN_S = 5

    fun after(current: EpisodeRef, episodes: List<EpisodeRef>, autoplay: Boolean, trackId: String?, subtitleLang: String?): AfterEpisode {
        if (!autoplay) return AfterEpisode.ToList
        val i = episodes.indexOfFirst { it.episode == current.episode }
        val next = episodes.getOrNull(i + 1)?.takeIf { i >= 0 } ?: return AfterEpisode.ToList
        return AfterEpisode.Next(next, trackId, subtitleLang)
    }

    /** Piste de l'épisode enchaîné : la même (même id) si elle est proposée, sinon la règle des réglages. */
    fun track(tracks: List<EpisodeTrack>, next: AfterEpisode.Next, settings: LightSettings): EpisodeTrack? =
        tracks.firstOrNull { it.id == next.trackId } ?: settings.startTrack(tracks, null)

    /** Sous-titres de l'épisode enchaîné : la même langue s'il l'a, sinon aucun. */
    fun subtitle(available: Map<String, CloudFile>, next: AfterEpisode.Next): String? = next.subtitleLang?.takeIf { it in available }
}
