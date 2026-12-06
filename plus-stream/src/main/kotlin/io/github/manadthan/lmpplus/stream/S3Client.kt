package io.github.manadthan.lmpplus.stream

import org.w3c.dom.Element
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

/**
 * FEAT-006a1 — une source compatible S3 (AWS S3, Backblaze B2…), lue avec une clé en lecture seule.
 *
 * @param endpoint point d'accès, ex. `https://s3.eu-central-003.backblazeb2.com` (style « chemin » : `/bucket/clé`).
 * @param region région de signature ; null : déduite du point d'accès ([effectiveRegion]).
 * @param prefix dossier des ISO dans le bucket (vide : tout le bucket), avec ou sans `/` final.
 */
data class S3Config(
    val endpoint: String,
    val region: String?,
    val bucket: String,
    val prefix: String,
    val keyId: String,
    val secret: String,
) {
    /** Région donnée, sinon `s3.<région>.backblazeb2.com` / `s3.<région>.amazonaws.com`, sinon `us-east-1`. */
    val effectiveRegion: String
        get() = region?.takeIf { it.isNotBlank() }?.trim()
            ?: REGION_IN_HOST.find(URL(endpoint.trim()).host)?.groupValues?.get(1)
            ?: "us-east-1"

    /** Le préfixe comme dossier : sans `/` initial, avec `/` final (vide : racine). */
    val folder: String
        get() = prefix.trim().trimStart('/').let { if (it.isEmpty() || it.endsWith("/")) it else "$it/" }

    /** Jamais la clé secrète, ni l'ID de clé en entier (journaux, messages d'erreur ; FEAT-006a2 S8). */
    override fun toString() = "S3Config(endpoint=$endpoint, region=$region, bucket=$bucket, prefix=$prefix, keyId=…${keyId.takeLast(4)})"

    private companion object {
        val REGION_IN_HOST = Regex("""^s3[.-]([a-z0-9-]+)\.(?:backblazeb2\.com|amazonaws\.com)$""")
    }
}

/** Un objet du bucket. [etag] sans guillemets. */
data class CloudObject(val key: String, val size: Long, val etag: String?)

/**
 * Un ISO de la source. [name] : la clé sans le préfixe (ex. `Vol18/DBZ_Vol18.iso`) ; [cover] : l'image posée à côté
 * (même dossier, même nom de base, `.jpg`/`.jpeg`/`.png`, FEAT-006a Q9) ; [index] : l'index `<nom>.idx` posé à côté.
 */
data class CloudIso(val obj: CloudObject, val name: String, val cover: CloudObject?, val index: CloudObject?) {
    val key get() = obj.key
    val size get() = obj.size
    val etag get() = obj.etag
}

/** Erreur de la source, par cause visible pour l'utilisateur (FEAT-006a S8). */
class S3Exception(val kind: Kind, val httpCode: Int? = null, val s3Code: String? = null, message: String, cause: Throwable? = null) :
    IOException(message, cause) {
    enum class Kind { CREDENTIALS, BUCKET_NOT_FOUND, NETWORK, OTHER }
}

/**
 * Client minimal : tester la source, lister ses ISO, lire un petit objet, présigner l'URL d'un ISO pour la lecture par
 * plages ([HttpByteSource]). Requêtes signées ([SigV4]), `HttpURLConnection` seulement (Android 6+). Aucun journal :
 * l'appelant journalise s'il veut, sans URL signée (elle vaut identifiant pendant sa durée de validité).
 */
class S3Client(
    val config: S3Config,
    private val timeoutMs: Int = 10_000,             // FEAT-006a1 S1 : « réseau » au-delà de 10 s
    clock: () -> Long = System::currentTimeMillis,
) {
    private val base = URL(config.endpoint.trim().trimEnd('/'))
    private val host = if (base.port == -1 || base.port == base.defaultPort) base.host else "${base.host}:${base.port}"
    private val signer = SigV4(config.keyId.trim(), config.secret.trim(), config.effectiveRegion, clock = clock)

    /** Teste la source (S1) : rien si elle répond, sinon [S3Exception]. */
    fun test() {
        listPage(maxKeys = 1, token = null)
    }

    /** Les ISO sous le préfixe, sous-dossiers compris, triés par nom (S2). */
    fun listIsos(): List<CloudIso> {
        val all = ArrayList<CloudObject>()
        var token: String? = null
        do {
            val page = listPage(maxKeys = 1000, token = token)
            all += page.objects
            token = page.next
        } while (token != null)
        return isosOf(all, config.folder)
    }

    /** Un objet entier (index `.idx`, jaquette), au plus [maxBytes] octets. */
    fun get(key: String, maxBytes: Long): ByteArray {
        val path = "/${config.bucket}/$key"
        return request(path, emptyList()) { c ->
            val len = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L   // contentLengthLong : API 24
            if (len > maxBytes) throw S3Exception(S3Exception.Kind.OTHER, 200, null, "objet trop gros : $len octets")
            c.inputStream.use { readUpTo(it, maxBytes.toInt() + 1) }.also {
                if (it.size > maxBytes) throw S3Exception(S3Exception.Kind.OTHER, 200, null, "objet trop gros")
            }
        }
    }

    /** URL présignée d'un objet, pour [HttpByteSource] (plages libres, aucun en-tête secret). */
    fun presignedUrl(key: String, expiresS: Long = SigV4.MAX_PRESIGN_S): String {
        val path = "/${config.bucket}/$key"
        return "${base.protocol}://$host${SigV4.encodePath(path)}?" + signer.presign(host, path, expiresS)
    }

    /**
     * La jaquette de [iso] dans [dir] (cache : un fichier par objet et par ETag), téléchargée au 1er appel ; null s'il
     * n'y en a pas. Au plus [MAX_COVER_BYTES].
     */
    fun fetchCover(iso: CloudIso, dir: File): File? {
        val cover = iso.cover ?: return null
        val id = SigV4.hex(SigV4.sha256("${config.bucket}/${cover.key}".toByteArray())).take(24)
        val ver = SigV4.hex(SigV4.sha256((cover.etag ?: cover.size.toString()).toByteArray())).take(12)
        val ext = cover.key.substringAfterLast('.').lowercase(Locale.ROOT)
        val file = File(dir, "$id-$ver.$ext")
        if (file.isFile && file.length() > 0) return file
        dir.mkdirs()
        dir.listFiles { f -> f.name.startsWith("$id-") }?.forEach { it.delete() }   // ancienne version de l'image
        val tmp = File(dir, "$id-$ver.tmp")
        tmp.writeBytes(get(cover.key, MAX_COVER_BYTES))
        if (!tmp.renameTo(file)) { tmp.delete(); throw IOException("jaquette non enregistrée") }
        return file
    }

    private class Page(val objects: List<CloudObject>, val next: String?)

    private fun listPage(maxKeys: Int, token: String?): Page {
        val q = buildList {
            add("list-type" to "2")
            add("max-keys" to maxKeys.toString())
            if (config.folder.isNotEmpty()) add("prefix" to config.folder)
            if (token != null) add("continuation-token" to token)
        }
        return request("/${config.bucket}", q) { c ->
            val root = parse(c.inputStream.use { it.readBytes() })
            val objects = root.children("Contents").mapNotNull { e ->
                val key = e.text("Key") ?: return@mapNotNull null
                CloudObject(key, e.text("Size")?.toLongOrNull() ?: 0, e.text("ETag")?.trim('"'))
            }
            val truncated = root.text("IsTruncated") == "true"
            Page(objects, root.text("NextContinuationToken")?.takeIf { truncated && it.isNotEmpty() })
        }
    }

    private fun <T> request(path: String, query: List<Pair<String, String>>, body: (HttpURLConnection) -> T): T {
        val qs = query.joinToString("&") { "${SigV4.encode(it.first)}=${SigV4.encode(it.second)}" }
        val url = URL("${base.protocol}://$host${SigV4.encodePath(path)}" + if (qs.isEmpty()) "" else "?$qs")
        val c = try { url.openConnection() as HttpURLConnection } catch (e: IOException) { throw network(e) }
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.instanceFollowRedirects = false
            signer.headers("GET", host, path, query).forEach { (k, v) -> c.setRequestProperty(k, v) }
            val code = try { c.responseCode } catch (e: IOException) { throw network(e) }
            if (code != 200) {
                val err = runCatching { c.errorStream?.use { it.readBytes() } }.getOrNull()
                val s3Code = err?.let { runCatching { parse(it).text("Code") }.getOrNull() }
                throw classify(code, s3Code)
            }
            return try { body(c) } catch (e: S3Exception) { throw e } catch (e: IOException) { throw network(e) }
        } finally {
            c.disconnect()
        }
    }

    companion object {
        const val MAX_COVER_BYTES = 5L * 1024 * 1024
        const val MAX_INDEX_BYTES = 4L * 1024 * 1024
        private val COVER_EXT = listOf("jpg", "jpeg", "png")

        /** Code HTTP + code S3 → cause visible (S1). */
        fun classify(code: Int, s3Code: String?): S3Exception {
            val kind = when {
                code == 404 || s3Code == "NoSuchBucket" -> S3Exception.Kind.BUCKET_NOT_FOUND
                code == 401 || code == 403 -> S3Exception.Kind.CREDENTIALS
                else -> S3Exception.Kind.OTHER
            }
            return S3Exception(kind, code, s3Code, "HTTP $code" + (s3Code?.let { " ($it)" } ?: ""))
        }

        private fun network(e: IOException) = S3Exception(S3Exception.Kind.NETWORK, null, null,
            when (e) {
                is UnknownHostException -> "hôte inconnu"
                is SocketTimeoutException -> "pas de réponse"
                else -> e.javaClass.simpleName
            }, e)

        /** Objets du bucket → ISO, avec jaquette et index voisins (S2), triés par nom. */
        fun isosOf(objects: List<CloudObject>, folder: String): List<CloudIso> {
            val byKey = objects.associateBy { it.key.lowercase(Locale.ROOT) }
            return objects.filter { it.key.lowercase(Locale.ROOT).endsWith(".iso") && it.key.startsWith(folder) }
                .map { o ->
                    val base = o.key.dropLast(4).lowercase(Locale.ROOT)
                    val cover = COVER_EXT.firstNotNullOfOrNull { byKey["$base.$it"] }?.takeIf { it.size in 1..MAX_COVER_BYTES }
                    val idx = byKey["$base.idx"]?.takeIf { it.size in 1..MAX_INDEX_BYTES }
                    CloudIso(o, o.key.removePrefix(folder), cover, idx)
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
        }

        private fun parse(xml: ByteArray): Element {
            val f = DocumentBuilderFactory.newInstance()
            f.isNamespaceAware = false
            f.isExpandEntityReferences = false
            runCatching { f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            return f.newDocumentBuilder().parse(xml.inputStream()).documentElement
        }

        private fun Element.children(tag: String): List<Element> {
            val out = ArrayList<Element>()
            val nodes = childNodes
            for (i in 0 until nodes.length) (nodes.item(i) as? Element)?.takeIf { it.tagName == tag }?.let { out += it }
            return out
        }

        private fun Element.text(tag: String): String? = children(tag).firstOrNull()?.textContent
    }
}
