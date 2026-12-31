package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.cd.CdAlbum
import io.github.manadthan.lmpplus.cd.CdFiles
import io.github.manadthan.lmpplus.cd.CdNames
import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.stream.DriveException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.text.Normalizer
import java.util.Locale

/** FEAT-061 — une piste d'un CD copié ; [file] null : absente du dossier (S7, sautée). */
data class CdTrack(val number: Int, val title: String, val artist: String?, val durationMs: Long, val file: CloudFile?)

/** Images de la page d'un CD (S9), dans l'ordre d'affichage. */
enum class CdImage(val title: String, val names: List<String>) {
    FRONT("Pochette", listOf("front")),
    BACK("Dos de la pochette", listOf("back")),
    DISC("Image du disque", listOf("disc", "disk")),
}

/** FEAT-061 — dossier d'un CD terminé (il contient `album.json`) : [files] par nom, chemin [path] terminé par `/`. */
class CdFolder(val path: String, val json: CloudFile, val files: Map<String, CloudFile>, val addedMs: Long = 0) {
    val name: String get() = path.trimEnd('/').substringAfterLast('/')
}

/** FEAT-061 — un CD de la bibliothèque ; [readable] faux : `album.json` illisible ou pas encore reçu (S7). */
data class CdDisc(
    val folder: String,
    val id: String,
    val title: String,
    val artist: String?,
    val year: String?,
    val readable: Boolean,
    val tracks: List<CdTrack>,
    /** Fichiers à essayer dans l'ordre, par image : `front` puis `cover.jpg` pour la pochette. */
    val images: Map<CdImage, List<CloudFile>>,
    /** FEAT-066 : numéro dans un coffret, d'après `album.json` (FEAT-067) sinon la fin du nom du dossier (d'abord elle, s'il a été renommé : FEAT-104) ; titre propre du disque. */
    val discNumber: Int? = null,
    val discTitle: String? = null,
    /** FEAT-109 : arrivée d'`album.json` sur Drive ; 0 : inconnue. */
    val addedMs: Long = 0,
) {
    val durationMs: Long get() = tracks.sumOf { it.durationMs }
    val playable: Boolean get() = tracks.any { it.file != null }
}

/** FEAT-061 S1, S2, S7, S9 — les CD copiés par FEAT-060 (`CD/<Artiste> - <Album>/`) dans la liste déjà lue du dossier. */
object CdLibrary {
    /**
     * Un dossier sans `album.json` est une copie inachevée : ignoré. [chosen] : [listing] est le dossier des CD choisi par
     * l'utilisateur, soit « CD » lui-même (un sous-dossier par CD), soit un dossier qui contient « CD ».
     */
    fun folders(listing: FolderListing, chosen: Boolean = false): List<CdFolder> = listing.entries
        .map { if (chosen) it.copy(path = CdFiles.ROOT + "/" + it.path) else it }
        .filter { CdFiles.isInCd(it.path) }
        .groupBy { it.path.substringBeforeLast('/') + "/" }
        .filterKeys { IS_ALBUM.containsMatchIn(it) }
        .mapNotNull { (path, entries) ->
            val files = entries.associate { e -> e.path.substringAfterLast('/').let { it to CloudFile(e.id, e.path, e.size, e.etag) } }
            files[CdAlbum.FILE]?.let { json -> CdFolder(path, json, files, entries.first { it.id == json.key }.createdMs ?: 0) }
        }
        .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

    /** Le CD de [f] ; [json] null ou illisible : CD indisponible, nommé d'après son dossier. Ne lève jamais d'exception. */
    fun disc(f: CdFolder, json: String?): CdDisc {
        val album = json?.let { runCatching { CdAlbum.fromJson(it) }.getOrNull() }?.takeIf { it.tracks.isNotEmpty() }
        fun String?.clean() = this?.trim()?.takeIf { it.isNotEmpty() }
        val artist = album?.artist.clean()
        val written = field(json, "discNumber")?.toIntOrNull()?.takeIf { it > 0 }
        val name = album?.let { FolderName(f.name, it, written) }
        val numbered = CdShelf.numberOf(f.name)
        return CdDisc(
            folder = f.path,
            id = album?.id.clean() ?: f.path,
            title = name?.title ?: album?.title.clean() ?: f.name,
            artist = artist,
            year = album?.year.clean(),
            readable = album != null,
            tracks = album?.tracks.orEmpty().map { t ->
                CdTrack(t.number, t.title.clean() ?: "Piste ${t.number}", t.artist.clean()?.takeIf { it != artist }, t.durationMs,
                    f.files[t.file]?.takeIf { it.size > 0 })
            },
            images = CdImage.entries.associateWith { images(f, it) }.filterValues { it.isNotEmpty() },
            discNumber = if (name?.changed == true) numbered ?: written else written ?: numbered,
            discTitle = field(json, "discTitle").clean(),
            addedMs = f.addedMs,
        )
    }

    /**
     * FEAT-104 — nom [folder] d'un dossier de CD, comparé à celui que la copie lui a donné (`CdNames.folder`). [changed] : ce n'est plus
     * lui. [title] : le titre choisi par l'utilisateur ; null si seul un numéro de disque a changé, ou un caractère remplacé par la copie.
     */
    private class FolderName(folder: String, album: CdAlbum, number: Int?) {
        val changed: Boolean
        val title: String?

        init {
            val id = CdNames.shortId(album.id)
            val name = Normalizer.normalize(folder, Normalizer.Form.NFC).trim().replace('∕', '/')      // « / » : voir `DriveTree`
            fun safe(s: String) = CdFiles.safe(Normalizer.normalize(s, Normalizer.Form.NFC))
            fun bare(s: String) = s.removeSuffix(" ($id)")
            val plain = safe(CdNames(album.title, album.artist).folder(album.id))
            val numbered = safe(CdNames(album.title, album.artist, discNumber = number).folder(album.id))
            val given = listOf(plain, numbered).flatMap { listOf(it, safe("$it ($id)")) } + safe("CD inconnu $id")
            changed = safe(name) !in given
            // un nom coupé à 120 caractères l'est plus tôt avec un numéro
            val same = !changed || CdShelf.albumOf(bare(safe(name))).let { it == plain || (number != null && it == CdShelf.albumOf(numbered)) }
            val by = album.artist?.trim()?.takeIf { it.isNotEmpty() }?.let { safe("$it - x").dropLast(1) }
            val own = bare(name)
            val rest = if (by != null && safe(own.take(by.length) + "x").dropLast(1).equals(by, ignoreCase = true)) own.drop(by.length).trim() else own
            title = if (same) null else rest.ifEmpty { own }.ifEmpty { null }
        }
    }

    /** Champ simple facultatif d'`album.json` (FEAT-067), absent des CD copiés avant. */
    private fun field(json: String?, name: String): String? =
        json?.let { runCatching { Json.parseToJsonElement(it).jsonObject[name]?.jsonPrimitive?.contentOrNull }.getOrNull() }

    private fun images(f: CdFolder, kind: CdImage): List<CloudFile> {
        val found = f.files.entries.filter { (name, file) ->
            file.size in 1..BackCover.MAX_BYTES &&
                name.substringAfterLast('.', "").lowercase(Locale.ROOT) in CloudMediaCache.COVER_EXT &&
                name.substringBeforeLast('.').lowercase(Locale.ROOT) in kind.names
        }.sortedWith(compareBy({ kind.names.indexOf(it.key.substringBeforeLast('.').lowercase(Locale.ROOT)) }, { it.key })).map { it.value }
        val cover = if (kind == CdImage.FRONT) f.files[CdAlbum.COVER]?.takeIf { it.size in 1..BackCover.MAX_BYTES } else null
        return found + listOfNotNull(cover)
    }

    /** `…CD/<dossier>/` seulement : un sous-dossier d'un CD n'est pas un autre CD. */
    private val IS_ALBUM = Regex("""(^|/)CD/[^/]+/$""")
}

/**
 * FEAT-061 S3, S7 — file de lecture d'un CD : les pistes présentes, dans l'ordre. Les rangs de la file sont ceux de la
 * liste du lecteur ; [remove] suit une piste retirée en cours de lecture.
 */
class CdQueue(disc: CdDisc) {
    private val order = disc.tracks.indices.filterTo(ArrayList()) { disc.tracks[it].file != null }
    val size: Int get() = order.size

    /** Piste (rang dans le CD) au rang [pos] de la file. */
    fun trackAt(pos: Int): Int? = order.getOrNull(pos)

    /** Rang de la piste [track], ou de la première piste présente après elle ; null : plus rien à lire. */
    fun startAt(track: Int): Int? = order.indexOfFirst { it >= track }.takeIf { it >= 0 }

    fun next(pos: Int): Int? = (pos + 1).takeIf { it < order.size }

    /** « Précédent » : début de la piste après [RESTART_MS] (ou à la première piste), sinon piste d'avant. */
    fun previous(pos: Int, positionMs: Long): Int = if (positionMs > RESTART_MS || pos <= 0) pos else pos - 1

    /** Retire la piste illisible au rang [pos] ; rang de la suivante, ou null si c'était la dernière. */
    fun remove(pos: Int): Int? {
        if (pos in order.indices) order.removeAt(pos)
        return pos.takeIf { it < order.size }
    }

    companion object { const val RESTART_MS = 3_000L }
}

/** FEAT-061 S5 — où un CD a été quitté : piste (rang dans le CD) et position. */
data class CdResume(val track: Int, val positionMs: Long)

/** FEAT-061 S5 — un point de reprise par CD, sur cet appareil seulement ; gardé par n° de piste (le CD peut être recopié). */
class CdResumeStore(private val store: KeyValueStore) {
    private fun key(d: CdDisc) = "cd_resume|${d.id}"

    /** FEAT-109 : 3e champ, date de l'écoute ; absent des points gardés par une version plus ancienne. */
    fun save(d: CdDisc, track: Int, positionMs: Long, nowMs: Long = System.currentTimeMillis()) {
        val t = d.tracks.getOrNull(track) ?: return
        if (track == 0 && positionMs < MIN_MS) store.remove(key(d)) else store.put(key(d), "${t.number};${positionMs.coerceAtLeast(0)};$nowMs")
    }

    fun get(d: CdDisc): CdResume? {
        val p = store.get(key(d))?.split(';') ?: return null
        val number = p[0].toIntOrNull() ?: return null
        val track = d.tracks.indexOfFirst { it.number == number && it.file != null }.takeIf { it >= 0 } ?: return null
        val pos = p.getOrNull(1)?.toLongOrNull() ?: return null
        val length = d.tracks[track].durationMs
        return CdResume(track, if (length in 1..pos) 0 else pos)
    }

    /** Date du point de reprise ; 0 : aucun, ou date inconnue. */
    fun playedAt(d: CdDisc): Long = store.get(key(d))?.split(';')?.getOrNull(2)?.toLongOrNull() ?: 0

    /** CD écouté jusqu'au bout. */
    fun clear(d: CdDisc) = store.remove(key(d))

    companion object { const val MIN_MS = 5_000L }
}

/** FEAT-061 S6 — nouveaux essais pendant une coupure : au moins 30 s, même quand chaque essai échoue aussitôt. */
object CdRetry {
    /** Essais avant le message « Réessayer » (la musique déjà reçue continue pendant ce temps). */
    const val ATTEMPTS = 10

    /** Attente avant l'essai suivant, ou null : inutile d'insister. */
    fun delayMs(errorCount: Int, e: Throwable): Long? =
        if (isLost(e) || (e as? DriveException)?.kind == DriveException.Kind.AUTH) null else (errorCount.coerceAtLeast(1) * 1000L).coerceAtMost(5_000L)

    /** La piste n'est plus sur Drive : la sauter (S7), au lieu d'arrêter la musique. */
    fun isLost(e: Throwable): Boolean = (e as? DriveException)?.kind == DriveException.Kind.NOT_FOUND
}
