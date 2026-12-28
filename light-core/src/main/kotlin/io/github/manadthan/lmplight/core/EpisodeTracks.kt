package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.CatalogMerger
import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.catalog.EpisodeMapping
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.catalog.TrackRules

/** Un fichier FLAC du dossier Drive : identifiant, chemin sous le dossier choisi, taille. */
data class FlacFile(val key: String, val path: String, val size: Long) {
    val name: String get() = path.substringAfterLast('/')
}

/** FEAT-030b — une piste proposée pour l'épisode : réglages (catalogue ou nom de fichier) et fichier trouvé. */
data class EpisodeTrack(val track: ExternalAudioTrack, val file: FlacFile, val fromCatalog: Boolean,
    /** FEAT-056 : VF d'un film, avec silences au lieu de sauts d'image ([FlacTimeMap]). */
    val film: Boolean = false) {
    fun timeMap() = FlacTimeMap(track, silences = film)

    val id: String get() = track.id

    /** Nom court affiché (« VF », « JP TV »), sinon le libellé du catalogue. */
    val shortLabel: String get() = when (track.id) {
        "fr_vf" -> "VF"
        "jp_broadcast_tv" -> "JP TV"
        else -> track.label
    }
}

/**
 * FEAT-030b S1 / S2 / S7 / A4 — pistes FLAC d'un épisode : celles du catalogue dont le fichier est présent dans le
 * dossier (décalages calibrés), puis celles trouvées par leur nom (`DBZ_<ép>_*`, type d'après le chemin, décalage 0,
 * Q2) dont le type manque — même fusion que Plus ([TrackRules.mergeTracks]). Ordre : `default_track_preference`.
 */
object EpisodeTracks {
    /** [gt] (FEAT-052) : épisode de Dragon Ball GT, qui n'a que les fichiers `DBGT_…` ; DBZ ne les prend jamais. */
    fun forEpisode(episode: Int, mapping: EpisodeMapping?, files: List<FlacFile>, preference: List<String>, gt: Boolean = false,
                   /** FEAT-062 S3 : aucun FLAC cherché par son nom (décalage inconnu sur ce disque). */
                   catalogOnly: Boolean = false): List<EpisodeTrack> {
        val byName = files.groupBy { it.name.lowercase() }
        fun fileOf(audioFile: String) = fileOf(audioFile, files, byName)
        val catalog = mapping?.externalAudioTracks.orEmpty().filter { fileOf(it.audioFile) != null }
        val discovered = if (catalogOnly) emptyList() else files.filter {
            if (gt) GtBox.fileIsEpisode(it.name, episode) else TrackRules.matchesEpisode(it.name, episode) && !GtBox.ownsFile(it.name) && !FilmTracks.ownsFile(it.name)
        }.mapNotNull { f ->
            when (TrackRules.classifyTrack(f.path)) {
                "fr_vf" -> ExternalAudioTrack("fr_vf", "Français (VF FLAC)", "fr", f.path)
                "jp_broadcast_tv" -> ExternalAudioTrack("jp_broadcast_tv", "Japonais Broadcast TV (FLAC)", "ja", f.path)
                else -> null
            }
        }.distinctBy { it.id }
        val merged = TrackRules.mergeTracks(catalog, emptyList(), discovered)
        val catalogIds = catalog.map { it.id }.toSet()
        return merged.mapNotNull { t -> fileOf(t.audioFile)?.let { EpisodeTrack(t, it, t.id in catalogIds) } }
            .sortedBy { t -> preference.indexOf(t.id).let { if (it < 0) Int.MAX_VALUE else it } }
    }

    /** Pistes de l'épisode [ref] ; disque US (FEAT-062 S3) : seulement celles que le catalogue de ce `disc_id` règle. */
    fun forRef(ref: EpisodeRef, catalog: DvdCatalog, discId: String?, label: String?, volume: Int?, files: List<FlacFile>): List<EpisodeTrack> {
        val us = ref.us != null
        val mapping = LightCatalog.mapping(catalog, discId, label.takeIf { !us }, volume, ref.number)
        return forEpisode(ref.number, mapping, files, catalog.defaultTrackPreference, gt = ref.gt != null, catalogOnly = us)
    }

    /** Fichier du dossier nommé [audioFile] par un catalogue : même chemin, sinon même nom. */
    internal fun fileOf(audioFile: String, files: List<FlacFile>, byName: Map<String, List<FlacFile>> = files.groupBy { it.name.lowercase() }): FlacFile? {
        val wanted = audioFile.trim('/').lowercase()
        return files.firstOrNull { it.path.lowercase() == wanted || it.path.lowercase().endsWith("/$wanted") }
            ?: byName[wanted.substringAfterLast('/')]?.firstOrNull()
    }

    /** Piste jouée : le dernier choix du PE s'il est proposé (Q5, préférence globale), sinon la 1re de la liste. */
    fun choose(tracks: List<EpisodeTrack>, lastChoice: String?): EpisodeTrack? =
        tracks.firstOrNull { it.id == lastChoice } ?: tracks.firstOrNull()
}

/**
 * FEAT-030b Q2 — catalogues de Light : les `*.catalog.json` du dossier Drive (prioritaires) puis le catalogue embarqué
 * de Plus (`default_catalog.json`, Vol. 1 et 18), fusionnés par [CatalogMerger] comme Plus.
 */
object LightCatalog {
    const val EMBEDDED = "default_catalog.json"

    fun merge(drive: List<Pair<String, String>>, embedded: String?): CatalogMerger.MergeResult {
        val sources = drive.map { (name, json) -> CatalogMerger.CatalogSource(name, json, CatalogMerger.defaultLayoutForFileName(name)) } +
            listOfNotNull(embedded?.let { CatalogMerger.CatalogSource(EMBEDDED, it, DvdCatalog.LAYOUT_PONY_CANYON) })
        return CatalogMerger.merge(sources)
    }

    /** Épisode [episode] du disque (par `disc_id`, étiquette, puis n° de volume — piège `volume_id` du Vol. 18). */
    fun mapping(catalog: DvdCatalog, discId: String?, label: String?, volume: Int?, episode: Int): EpisodeMapping? {
        val disc = catalog.findDisc(discId, label) ?: catalog.findDiscByVolume(volume) ?: return null
        return disc.episodes.filter { it.episode == episode }.let { eps ->
            eps.firstOrNull { it.dvdTitle != io.github.manadthan.lmpplus.catalog.PonyCanyonLayout.PLAY_ALL_TITLE } ?: eps.firstOrNull()
        }
    }
}
