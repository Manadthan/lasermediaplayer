package io.github.manadthan.dbzdvd.stream

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.net.URL

/**
 * FEAT-004 — les octets d'un ISO, d'où qu'ils viennent (fichier, S3 par URL présignée, Google Drive, faux réseau des
 * tests). Une lecture = une requête pour une source distante : l'indexeur les regroupe ([SectorReader]).
 */
interface ByteSource : Closeable {
    /** Taille totale en octets. */
    val size: Long

    /** Exactement [length] octets à partir de [position] (moins seulement en fin de source). */
    @Throws(IOException::class)
    fun read(position: Long, length: Int): ByteArray

    override fun close() {}
}

/** Un ISO local. */
class FileByteSource(file: File) : ByteSource {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long = raf.length()

    override fun read(position: Long, length: Int): ByteArray {
        val n = minOf(length.toLong(), size - position).coerceAtLeast(0).toInt()
        val out = ByteArray(n)
        raf.seek(position)
        raf.readFully(out)
        return out
    }

    override fun close() = raf.close()
}

/**
 * Un ISO servi en HTTP(S) par plages (`Range`) : URL présignée S3, CloudFront, API Google Drive (`alt=media`, avec
 * l'en-tête `Authorization` dans [headers]). Toute réponse autre que 206 avec la plage demandée est une erreur : un
 * service peut répondre 200 avec une page HTML (quota de Google Drive dépassé, FEAT-003).
 */
class HttpByteSource(
    private val url: String,
    private val headers: Map<String, String> = emptyMap(),
    private val timeoutMs: Int = 15_000,             // FEAT-005 Q8 : source muette → erreur en 15 s
    /** Taille déjà connue (index FEAT-004) : pas de requête pour la mesurer ; chaque réponse la vérifie. */
    private val knownSize: Long? = null,
) : ByteSource {
    override val size: Long by lazy { knownSize ?: fetch(0, 1).second }

    override fun read(position: Long, length: Int): ByteArray {
        if (length <= 0 || position >= size) return ByteArray(0)
        val n = minOf(length.toLong(), size - position).toInt()
        return fetch(position, n).first
    }

    private fun fetch(position: Long, length: Int): Pair<ByteArray, Long> {
        val c = URL(url).openConnection() as HttpURLConnection
        var ok = false
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = true
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            c.setRequestProperty("Range", "bytes=$position-${position + length - 1}")
            val code = c.responseCode
            val range = c.getHeaderField("Content-Range")
            if (code != 206 || range == null) throw IOException("HTTP $code sans plage (attendu 206) pour $position+$length")
            val m = Regex("""bytes (\d+)-(\d+)/(\d+)""").find(range) ?: throw IOException("Content-Range illisible : $range")
            val (start, _, total) = m.destructured
            if (start.toLong() != position) throw IOException("plage servie $range au lieu de $position")
            if (knownSize != null && total.toLong() != knownSize) throw IOException("taille ${total} ≠ $knownSize : ISO remplacé ?")
            val body = c.inputStream.use { it.readNBytes(length) }
            if (body.size != length) throw IOException("réponse tronquée : ${body.size}/$length octets")
            ok = true
            return body to total.toLong()
        } finally {
            // succès : la connexion retourne au pool keep-alive (FEAT-005 : une connexion TCP/TLS de moins par requête)
            if (!ok) c.disconnect()
        }
    }
}

/** Compte les requêtes et les octets lus (critère A4 : coût de l'indexation). */
class CountingByteSource(private val inner: ByteSource) : ByteSource by inner {
    var requests = 0
        private set
    var bytes = 0L
        private set

    override fun read(position: Long, length: Int): ByteArray {
        val b = inner.read(position, length)
        requests++
        bytes += b.size
        return b
    }
}
