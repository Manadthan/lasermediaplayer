package io.github.manadthan.lmpplus.stream

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.HttpURLConnection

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

    /**
     * FEAT-005 — comme [read], mais livre les octets au fil de leur arrivée, par morceaux de [piece] octets (le dernier
     * peut être court) : [sink] reçoit le décalage du morceau dans la plage et ses octets. Par défaut, après [read].
     */
    @Throws(IOException::class)
    fun readPieces(position: Long, length: Int, piece: Int, sink: (offset: Int, data: ByteArray) -> Unit) {
        val all = read(position, length)
        if (all.size != length) throw IOException("réponse courte : ${all.size}/$length octets")
        var o = 0
        while (o < all.size) { val n = minOf(piece, all.size - o); sink(o, all.copyOfRange(o, o + n)); o += n }
    }

    override fun close() {}
}

/** Un ISO local ; plusieurs fils peuvent lire à la fois (position de lecture partagée : une lecture après l'autre). */
class FileByteSource(file: File) : ByteSource {
    private val raf = RandomAccessFile(file, "r")
    override val size: Long = raf.length()

    @Synchronized override fun read(position: Long, length: Int): ByteArray {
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
    /**
     * FEAT-006b — en-tête `Authorization` (Google Drive) : demandé à chaque requête ; sur 401, renouvelé une fois puis la
     * requête refaite (A2 : le jeton expire sans couper la lecture). Jamais dans l'URL ni dans un message.
     */
    private val auth: Authorizer? = null,
    /** Réponse d'erreur (code HTTP, corps) → exception typée ; par défaut, celle d'une source S3. */
    private val failure: (Int, ByteArray?) -> IOException = { code, body -> S3Client.readFailure(code, S3Client.errorCodeOf(body)) },
    /** FEAT-030d (Light) : délai de connexion ; défaut = [timeoutMs] (comportement d'origine). */
    private val connectTimeoutMs: Int = timeoutMs,
) : ByteSource {
    /** FEAT-006b — fournit l'en-tête d'autorisation d'une source à jeton (Google). */
    interface Authorizer {
        /** Valeur de l'en-tête `Authorization` (ex. `Bearer …`). */
        fun header(): String
        /** Le jeton a été refusé (401) : en obtenir un neuf, ou lever l'erreur « reconnecter le compte ». */
        fun refresh()
    }

    override val size: Long by lazy { knownSize ?: fetch(0, 1).second }

    override fun read(position: Long, length: Int): ByteArray {
        if (length <= 0 || position >= size) return ByteArray(0)
        val n = minOf(length.toLong(), size - position).toInt()
        return fetch(position, n).first
    }

    /** Le corps de la réponse est lu morceau par morceau : un bloc sert dès qu'il est arrivé, sans attendre la fin. */
    override fun readPieces(position: Long, length: Int, piece: Int, sink: (offset: Int, data: ByteArray) -> Unit) {
        if (length <= 0) return
        if (position + length > size) throw IOException("plage $position+$length hors de l'ISO")
        fetch(position, length, piece, sink)
    }

    private fun fetch(
        position: Long, length: Int, piece: Int = length, sink: ((Int, ByteArray) -> Unit)? = null,
    ): Pair<ByteArray, Long> = try {
        fetchOnce(position, length, piece, sink)
    } catch (e: Unauthorized) {
        auth!!.refresh()                                 // FEAT-006b A2 : jeton expiré → renouvelé, requête refaite
        try { fetchOnce(position, length, piece, sink) } catch (e2: Unauthorized) { throw e2.error }
    }

    /** 401 d'une source à jeton : à renouveler (une fois) avant d'abandonner. */
    private class Unauthorized(val error: IOException) : IOException(error.message)

    private fun fetchOnce(
        position: Long, length: Int, piece: Int, sink: ((Int, ByteArray) -> Unit)?,
    ): Pair<ByteArray, Long> {
        if (closed) throw IOException("source fermée")
        val c = HttpRoute.open(url)
        synchronized(open) { open += c }
        var ok = false
        try {
            c.connectTimeout = connectTimeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = true
            headers.forEach { (k, v) -> c.setRequestProperty(k, v) }
            auth?.let { c.setRequestProperty("Authorization", it.header()) }
            c.setRequestProperty("Range", "bytes=$position-${position + length - 1}")
            val code = c.responseCode
            val range = c.getHeaderField("Content-Range")
            if (code >= 400) {
                // refus du stockage (plafond B2 atteint, signature, objet absent) : sa cause, pas une erreur anonyme
                val err = runCatching { c.errorStream?.use { readUpTo(it, 8192) } }.getOrNull()
                val e = failure(code, err)
                throw if (code == 401 && auth != null) Unauthorized(e) else e
            }
            if (code != 206 || range == null) throw IOException("HTTP $code sans plage (attendu 206) pour $position+$length")
            val m = Regex("""bytes (\d+)-(\d+)/(\d+)""").find(range) ?: throw IOException("Content-Range illisible : $range")
            val (start, _, total) = m.destructured
            if (start.toLong() != position) throw IOException("plage servie $range au lieu de $position")
            if (knownSize != null && total.toLong() != knownSize) throw IOException("taille ${total} ≠ $knownSize : ISO remplacé ?")
            var body = ByteArray(0)
            c.inputStream.use { input ->
                if (sink == null) {
                    body = readUpTo(input, length)
                    if (body.size != length) throw IOException("réponse tronquée : ${body.size}/$length octets")
                } else {
                    var o = 0
                    while (o < length) {
                        val want = minOf(piece, length - o)
                        val part = readUpTo(input, want)
                        if (part.size != want) throw IOException("réponse tronquée : ${o + part.size}/$length octets")
                        sink(o, part)
                        o += want
                    }
                }
            }
            ok = true
            return body to total.toLong()
        } finally {
            // succès : la connexion retourne au pool keep-alive (FEAT-005 : une connexion TCP/TLS de moins par requête)
            synchronized(open) { open -= c }
            if (!ok) c.disconnect()
        }
    }

    @Volatile private var closed = false
    private val open = HashSet<HttpURLConnection>()

    /** FEAT-005b S3 : coupe les requêtes en cours (lecture abandonnée) ; plus aucune requête ensuite. */
    override fun close() {
        closed = true
        val all = synchronized(open) { open.toList().also { open.clear() } }
        all.forEach { runCatching { it.disconnect() } }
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

/**
 * Jusqu'à [n] octets de [input], moins seulement à la fin du flux : `InputStream.readNBytes` sans l'API Android 33
 * (FEAT-006a1, Android 6+).
 */
internal fun readUpTo(input: java.io.InputStream, n: Int): ByteArray {
    val buf = ByteArray(n)
    var o = 0
    while (o < n) {
        val r = input.read(buf, o, n - o)
        if (r < 0) break
        o += r
    }
    return if (o == n) buf else buf.copyOf(o)
}
