package io.github.manadthan.lmpplus.session

import io.github.manadthan.lmpplus.catalog.CatalogMerger
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import io.github.manadthan.lmpplus.subtitles.ExternalSubtitle
import java.io.File

/**
 * FEAT-014 — passerelle vers les médias auxiliaires du cloud (FLAC, sous-titres), implémentée par `app` (`plus-stream`).
 * Les opérations réseau sont appelées hors du fil principal ; [cachedFlac] est immédiat (0 requête réseau).
 */
interface CloudMediaBridge {
    /** Nom affichable de la source cloud active (ex. « Google Drive · Flac »), ou null si désactivée. */
    val label: String?
    /** Pistes FLAC trouvées dans le cloud pour [episode] (appelé sur fil IO). */
    fun discoverFlacs(episode: Int): List<ExternalAudioTrack>
    /** Fichier FLAC déjà présent dans le cache disque local (0 requête réseau), sinon null. */
    fun cachedFlac(audioFile: String): File?
    /** Télécharge le FLAC dans le cache disque local (bloquant, fil IO). */
    fun fetchFlac(audioFile: String): File
    /** Sous-titres trouvés dans le cloud pour [episode] (appelé sur fil IO). */
    fun discoverSubtitles(episode: Int): List<ExternalSubtitle>
    /** Télécharge un sous-titre (~30 Ko) dans le cache disque local (bloquant, fil IO). */
    fun fetchSubtitle(subtitle: ExternalSubtitle): File?
    /** Précharge les FLAC de [episodes] dans le cache disque (Q5) ; renvoie le nombre prêt. */
    fun preloadEpisodes(episodes: List<Int>, onProgress: (done: Int, total: Int) -> Unit): Int
    /** FEAT-011 — catalogues utilisateur (`*.catalog.json`) présents dans le cloud ou hors-ligne. */
    fun loadCatalogs(): List<CatalogMerger.CatalogSource> = emptyList()
}
