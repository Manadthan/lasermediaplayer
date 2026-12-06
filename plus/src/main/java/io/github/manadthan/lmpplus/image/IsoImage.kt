package io.github.manadthan.lmpplus.image

import java.io.IOException
import java.io.InputStream

/**
 * FEAT-001 — une image ISO de DVD choisie depuis l'accueil (Laser Media Player Plus) : est-ce bien une image
 * lisible ? Logique pure (testée sur JVM) ; la lecture elle-même est celle de « Ouvrir avec » (`DiscImage`).
 *
 * Le type MIME d'un `.iso` varie selon les appareils (`application/x-iso9660-image`, `application/x-cd-image`,
 * `application/octet-stream`…) : on juge sur l'extension, puis sur le descripteur de volume du secteur 16,
 * présent dans toute image ISO 9660 (`CD001`) ou UDF (`BEA01`, début de la séquence de reconnaissance).
 */
object IsoImage {

    /** Secteur 16 (2048 octets par secteur) : premier descripteur de volume. */
    const val DESCRIPTOR_OFFSET = 16L * 2048

    /** Type (1 octet) + identifiant (5 octets). */
    const val HEADER_SIZE = 6

    private val IDENTIFIERS = listOf("CD001", "BEA01")

    sealed interface Choice<out R> {
        /** Lire : la demande produite par le chemin de « Ouvrir avec ». */
        data class Play<R>(val request: R) : Choice<R>
        /** « Ce fichier n'est pas une image ISO de DVD lisible. » */
        data object NotAnImage : Choice<Nothing>
    }

    /** Un nom `xxx.iso` (casse indifférente). */
    fun hasIsoName(name: String?): Boolean =
        name != null && name.length > 4 && name.endsWith(".iso", ignoreCase = true)

    /** Les [HEADER_SIZE] octets du descripteur de volume, ou null si le fichier est trop court ou illisible. */
    fun readHeader(input: InputStream): ByteArray? = try {
        var toSkip = DESCRIPTOR_OFFSET
        while (toSkip > 0) {
            val skipped = input.skip(toSkip)
            if (skipped > 0) toSkip -= skipped
            else if (input.read() >= 0) toSkip--   // skip() peut rendre 0 sans être à la fin
            else return null
        }
        val header = ByteArray(HEADER_SIZE)
        var read = 0
        while (read < HEADER_SIZE) {
            val n = input.read(header, read, HEADER_SIZE - read)
            if (n < 0) return null
            read += n
        }
        header
    } catch (e: IOException) {
        null
    }

    fun hasVolumeDescriptor(header: ByteArray?): Boolean =
        header != null && header.size >= HEADER_SIZE &&
            String(header, 1, 5, Charsets.US_ASCII) in IDENTIFIERS

    /**
     * Lire ou refuser le fichier [name] d'en-tête [header] ; [request] (appelée seulement si le fichier est une
     * image) produit la demande de lecture, ou null si elle est impossible.
     */
    fun <R : Any> decide(name: String?, header: ByteArray?, request: () -> R?): Choice<R> {
        if (!hasIsoName(name) || !hasVolumeDescriptor(header)) return Choice.NotAnImage
        return request()?.let { Choice.Play(it) } ?: Choice.NotAnImage
    }
}
