package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.PonyCanyonLayout
import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.stream.S3Client
import java.io.File

/**
 * FEAT-030d — ce que l'appareil sait d'un ISO déjà ouvert : volume reconnu (ou null), étiquette, `discId` (jaquette par
 * étiquette / `discId`, FEAT-014). Gardé dans les préférences, clé = identifiant Drive de l'ISO.
 */
data class KnownDisc(val volume: Int?, val label: String, val discId: String?) {
    fun encode(): String = "${volume ?: ""}\u0001$label\u0001${discId ?: ""}"

    companion object {
        fun decode(s: String?): KnownDisc? {
            val p = s?.split('\u0001') ?: return null
            if (p.size != 3) return null
            return KnownDisc(p[0].toIntOrNull(), p[1], p[2].ifEmpty { null })
        }
    }
}

/** FEAT-030d / FEAT-035 — une case de la bibliothèque : volume DBZ reconnu ou DVD générique ouvrable. */
data class LibraryItem(val iso: CloudIso, val title: String, val volume: Int?, val reason: String?, val known: KnownDisc?) {
    val recognized: Boolean get() = volume != null
    /** FEAT-035 — ISO hors catalogue DBZ, ouvrable comme DVD générique (titres + audio du DVD). */
    val generic: Boolean get() = volume == null

    /** Épisodes du volume (Pony Canyon), vide si DVD générique. */
    val episodes: IntRange get() = volume?.let { v ->
        val first = PonyCanyonLayout.firstEpisode(v)
        first until first + PonyCanyonLayout.episodesInVolume(v)
    } ?: IntRange.EMPTY

    /** « Vol. 18 » / nom de l'ISO. */
    val caption: String get() = volume?.let { "Vol. $it" } ?: title

    /** « ép. 103-108 » ; DVD générique : « DVD ». */
    val subCaption: String get() = if (recognized) "ép. ${episodes.first}-${episodes.last}" else "DVD"

    /** « Vol. 18 — ép. 103 à 108 » (journal, accessibilité). */
    val label: String get() = if (recognized) "Vol. $volume — ép. ${episodes.first} à ${episodes.last}" else title
}

/**
 * FEAT-030d S1 / S7 / A1 — la bibliothèque : une case par ISO du dossier ; volume d'après le disque déjà ouvert sur
 * l'appareil ([KnownDisc], étiquette lue par [LightDisc]) sinon d'après le nom du fichier (« DBZ », « Dragon Ball » et un
 * numéro de volume, `PonyCanyonLayout.parseVolumeNumber`) — aucune lecture d'ISO pour afficher la grille. Triée par
 * numéro de volume (puis nom) ; les non reconnus à la fin, par nom, avec leur raison (FEAT-030 S8).
 */
object LightLibrary {
    private val DBZ = Regex("""(?i)(dbz|dragon[\s_.-]*ball)""")

    /** Volume d'après le nom de l'ISO (`DBZ_Vol_18.iso`, `Dragon Ball Z 18.iso`), ou null. */
    fun volumeOfName(name: String): Int? {
        val base = CloudLibrary.titleOf(name)
        if (!DBZ.containsMatchIn(base)) return null
        return PonyCanyonLayout.parseVolumeNumber(base)
    }

    fun build(isos: List<CloudIso>, known: (CloudIso) -> KnownDisc?): List<LibraryItem> {
        val items = isos.map { iso ->
            val title = CloudLibrary.titleOf(iso.name)
            val k = runCatching { known(iso) }.getOrNull()
            when {
                k != null && k.volume != null -> LibraryItem(iso, title, k.volume, null, k)
                k != null -> LibraryItem(iso, title, null,
                    "Étiquette du disque « ${k.label.ifEmpty { "vide" }} » absente des catalogues : pas un volume Dragon Ball Z Pony Canyon reconnu.", k)
                else -> when (val v = volumeOfName(iso.name)) {
                    null -> LibraryItem(iso, title, null,
                        "Nom sans « DBZ » ni numéro de volume : toucher « Ouvrir quand même » pour lire l'étiquette du disque.", null)
                    else -> LibraryItem(iso, title, v, null, null)
                }
            }
        }
        val (ok, ko) = items.partition { it.recognized }
        return ok.sortedWith(compareBy<LibraryItem>({ it.volume }).thenBy(String.CASE_INSENSITIVE_ORDER) { it.title }) +
            ko.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.title })
    }

    /**
     * FEAT-030d S1 — jaquette de [item] : l'image posée à côté de l'ISO, sinon une image du dossier au nom de l'ISO, puis
     * à l'étiquette ou au `discId` du disque déjà ouvert — ordre de Plus ([CloudLibrary.chooseCover]), recherche par
     * [CloudMediaCache.findCover] (FEAT-014) ; null : vignette sans image. Hors du fil principal (réseau).
     */
    fun cover(item: LibraryItem, cache: CloudMediaCache, images: List<CloudFile>? = null, subfolder: String = ""): File? {
        val c = CloudLibrary.chooseCover(
            CloudLibrary.Item(item.iso, item.title),
            item.known?.let { it.label to (it.discId ?: "") },
            beside = { iso -> iso.cover?.let { o -> cache.fetch(CloudFile(o.key, "cover.jpg", o.size, o.etag), S3Client.MAX_COVER_BYTES) } },
            // [images] (FEAT-030d correction 2) : images de la liste du dossier déjà lue — même règle que `findCover`
            // (`CloudMediaCache.matchCover`), sans relire le dossier
            folder = { label, discId ->
                if (images == null) cache.findCover(subfolder, label ?: "", discId?.ifEmpty { null })
                else CloudMediaCache.matchCover(images, label ?: "", discId?.ifEmpty { null })?.let { cache.fetch(it, S3Client.MAX_COVER_BYTES) }
            },
        )
        return c.image
    }
}
