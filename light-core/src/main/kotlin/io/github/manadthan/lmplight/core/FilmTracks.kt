package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.stream.CloudFile

/**
 * FEAT-056 S1 / S6 / S7 — pistes FLAC d'un film : celles que le catalogue du disque (disposition `generic`) donne pour ce
 * n° de titre, si leur fichier est dans le dossier. Jamais de recherche par nom : « Movie 04 » n'est pas l'épisode 4.
 */
object FilmTracks {
    /** « … DBZ - Movie 04 - … » : fichier d'un film, à ne proposer à aucun épisode. */
    private val FILE = Regex("""(?<![0-9A-Za-z])(movie|film)[ _.-]*\d""", RegexOption.IGNORE_CASE)
    fun ownsFile(name: String): Boolean = FILE.containsMatchIn(name.substringAfterLast('/'))

    /** [missing] reçoit le nom de chaque FLAC cité par le catalogue mais absent du dossier. */
    fun forTitle(catalog: DvdCatalog, discId: String?, label: String?, title: Int, files: List<FlacFile>,
                 missing: (String) -> Unit = {}): List<EpisodeTrack> {
        val disc = catalog.findDisc(discId, label)?.takeIf { !it.isPonyCanyon } ?: return emptyList()
        val mapping = disc.episodes.firstOrNull { it.dvdTitle == title } ?: return emptyList()
        val preference = catalog.defaultTrackPreference
        return mapping.externalAudioTracks.mapNotNull { t ->
            val file = EpisodeTracks.fileOf(t.audioFile, files)
            if (file == null) { missing(t.audioFile.substringAfterLast('/')); null } else EpisodeTrack(t, file, fromCatalog = true, film = true)
        }.sortedBy { t -> preference.indexOf(t.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }
}

/**
 * FEAT-056 S2 / S4 / Q2 — son d'un film : une piste FLAC ou une piste du DVD. Le choix d'une piste du DVD est gardé dans le
 * point de reprise du film (`dvd:<flux>`), pas dans la préférence des épisodes.
 */
data class FilmAudio(val track: EpisodeTrack?, val dvdIndex: Int) {
    companion object {
        private const val DVD = "dvd:"
        fun idOf(dvd: DvdAudioTrack): String = DVD + dvd.streamId

        /** Au départ : la piste de la reprise ; sinon la préférence des épisodes (JP → japonais du DVD), sinon la VF. */
        fun start(tracks: List<EpisodeTrack>, dvd: List<DvdAudioTrack>, resume: ResumePoint?, preference: String?): FilmAudio {
            val saved = resume?.trackId
            tracks.firstOrNull { it.id == saved }?.let { return FilmAudio(it, 0) }
            dvd.indexOfFirst { idOf(it) == saved }.takeIf { it >= 0 }?.let { return FilmAudio(null, it) }
            tracks.firstOrNull { it.id == preference }?.let { return FilmAudio(it, 0) }
            if (preference == "jp_broadcast_tv") dvd.indexOfFirst { it.lang.equals("ja", ignoreCase = true) }
                .takeIf { it >= 0 }?.let { return FilmAudio(null, it) }
            return FilmAudio(tracks.firstOrNull(), 0)
        }
    }
}

/** Un fichier à télécharger avec l'ISO (FEAT-034). */
data class OfflineFile(val key: String, val name: String, val size: Long)

/** FEAT-034 / FEAT-049 / FEAT-056 S5 — FLAC et sous-titres de chaque épisode ou titre, puis catalogues, sans doublon. */
object OfflineFiles {
    fun list(refs: List<EpisodeRef>, tracksOf: (EpisodeRef) -> List<EpisodeTrack>, subtitlesOf: (EpisodeRef) -> Collection<CloudFile>,
             catalogs: List<CloudFile>): List<OfflineFile> {
        val out = LinkedHashMap<String, OfflineFile>()
        fun add(key: String, path: String, size: Long) { out.getOrPut(key) { OfflineFile(key, path.substringAfterLast('/'), size) } }
        for (ref in refs) {
            for (t in tracksOf(ref)) add(t.file.key, t.file.name, t.file.size)
            for (s in subtitlesOf(ref)) add(s.key, s.path, s.size)
        }
        for (c in catalogs) add(c.key, c.path, c.size)
        return out.values.toList()
    }
}
