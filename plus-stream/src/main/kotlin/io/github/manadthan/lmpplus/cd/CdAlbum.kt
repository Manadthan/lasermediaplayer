package io.github.manadthan.lmpplus.cd

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * FEAT-060 — `album.json`, écrit en dernier dans le dossier d'un CD copié : ce que la lecture (FEAT-061, LMP Light) a besoin
 * de savoir. Un dossier sans ce fichier est une copie inachevée. [id] : [CdToc.id].
 */
@Serializable
data class CdAlbum(
    val format: Int = 1,
    val id: String,
    val artist: String? = null,
    val title: String? = null,
    val year: String? = null,
    val tracks: List<Track> = emptyList(),
) {
    /** [file] : nom du FLAC dans le même dossier ; [unreadable] : secteurs illisibles remplacés par du silence. */
    @Serializable
    data class Track(
        val number: Int,
        val title: String? = null,
        val artist: String? = null,
        val durationMs: Long = 0,
        val file: String = "",
        val sectors: Int = 0,
        val unreadable: Int = 0,
    )

    fun toJson(): String = JSON.encodeToString(serializer(), this)

    companion object {
        const val FILE = "album.json"
        const val COVER = "cover.jpg"
        const val MAX_BYTES = 1L * 1024 * 1024
        private val JSON = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = true }
        fun fromJson(s: String): CdAlbum = JSON.decodeFromString(serializer(), s)
    }
}

/** Ce que l'appli sait déjà du CD (MusicBrainz ou CD-Text) ; [tracks] : (titre, artiste) dans l'ordre des pistes audio. */
@Serializable
data class CdNames(
    val title: String? = null,
    val artist: String? = null,
    val year: String? = null,
    val tracks: List<TrackName> = emptyList(),
) {
    @Serializable
    data class TrackName(val title: String? = null, val artist: String? = null)

    /** Dossier du CD : `<Artiste> - <Album>`, ou `CD inconnu <identifiant court>` (S2). */
    fun folder(id: String): String {
        val t = title.clean()
        val a = artist.clean()
        return CdFiles.safe(when {
            t == null -> "CD inconnu ${shortId(id)}"
            a == null -> t
            else -> "$a - $t"
        })
    }

    /** `01 - <Titre>.flac` ; [index] : rang parmi les pistes audio, [number] : numéro sur le disque. */
    fun file(index: Int, number: Int): String =
        CdFiles.safe("%02d - %s".format(java.util.Locale.ROOT, number, tracks.getOrNull(index)?.title.clean() ?: "Piste $number")) + ".flac"

    companion object {
        fun shortId(id: String) = id.filter { it.isLetterOrDigit() }.take(8)
        private fun String?.clean() = this?.trim()?.takeIf { it.isNotEmpty() }
    }
}

/** Règles de noms et de dossiers des CD copiés, communes à LMP Plus et LMP Light. */
object CdFiles {
    /** Répertoire racine des CD dans le dossier de la bibliothèque. */
    const val ROOT = "CD"

    private val IN_CD = Regex("""(^|/)CD/[^/]+/""")

    /**
     * S8 — [path] est-il dans le dossier d'un CD copié (`CD/<Artiste> - <Album>/…`) ? Ses fichiers ne sont jamais la VF, les
     * sous-titres, la jaquette ou le catalogue d'un DVD : « 03 - Titre.flac » passerait pour l'épisode 3.
     */
    fun isInCd(path: String): Boolean = IN_CD.containsMatchIn(path)

    /** Nom accepté par Drive, Windows et Android. */
    fun safe(name: String): String =
        name.map { if (it < ' ' || it in "/\\:*?\"<>|") '_' else it }.joinToString("").take(MAX_NAME).trim(' ', '.').ifEmpty { "_" }

    private const val MAX_NAME = 120
}
