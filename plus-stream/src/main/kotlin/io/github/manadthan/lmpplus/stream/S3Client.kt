package io.github.manadthan.lmpplus.stream

import io.github.manadthan.lmpplus.cd.CdFiles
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
    /** FEAT-007b : 2e clé, lecture + écriture, pour copier un disque dans la source (null : copie impossible). */
    val writeKeyId: String? = null,
    val writeSecret: String? = null,
) {
    /** La même source avec la clé d'écriture ; null s'il n'y en a pas. */
    fun forWriting(): S3Config? =
        if (writeKeyId.isNullOrBlank() || writeSecret.isNullOrBlank()) null
        else copy(keyId = writeKeyId, secret = writeSecret, writeKeyId = null, writeSecret = null)

    /** Région donnée, sinon `s3.<région>.backblazeb2.com` / `s3.<région>.amazonaws.com`, sinon `us-east-1`. */
    val effectiveRegion: String
        get() = region?.takeIf { it.isNotBlank() }?.trim()
            ?: REGION_IN_HOST.find(URL(endpoint.trim()).host)?.groupValues?.get(1)
            ?: "us-east-1"

    /** Le préfixe comme dossier : sans `/` initial, avec `/` final (vide : racine). */
    val folder: String
        get() = prefix.trim().trimStart('/').let { if (it.isEmpty() || it.endsWith("/")) it else "$it/" }

    /** Jamais la clé secrète, ni l'ID de clé en entier (journaux, messages d'erreur ; FEAT-006a2 S8). */
    override fun toString() = "S3Config(endpoint=$endpoint, region=$region, bucket=$bucket, prefix=$prefix, keyId=…${keyId.takeLast(4)}, write=${writeKeyId != null})"

    private companion object {
        val REGION_IN_HOST = Regex("""^s3[.-]([a-z0-9-]+)\.(?:backblazeb2\.com|amazonaws\.com)$""")
    }
}

/**
 * FEAT-006b — un stockage d'ISO lu par le moteur ([CloudOpener]) : S3 ([S3Client]) ou Google Drive ([DriveClient]).
 * Les objets y sont désignés par leur [CloudObject.key] (clé S3, identifiant de fichier Drive).
 */
interface RemoteStore {
    /** Identifie le stockage (bucket, compte) : avec la clé, nomme l'index local d'un ISO. */
    val storeId: String
    /** Les octets de [iso] par plages. */
    fun rangeSource(iso: CloudIso): HttpByteSource
    /** Un petit objet entier (index `.idx`, jaquette) d'au plus [maxBytes] octets. */
    fun get(key: String, maxBytes: Long): ByteArray

    /**
     * FEAT-014 — liste les fichiers sous [subfolder] (vide = racine de la source) dont l'extension en minuscules est
     * dans [extensions]. [CloudFile.path] est relatif à [subfolder].
     */
    fun listFiles(subfolder: String = "", extensions: Set<String>): List<CloudFile> = emptyList()

    /** FEAT-014 — télécharge [file] en flux dans [dest] (sans tout charger en RAM) ; borne [maxBytes]. */
    fun downloadTo(file: CloudFile, dest: File, maxBytes: Long = Long.MAX_VALUE) {
        val bytes = get(file.key, minOf(maxBytes, Int.MAX_VALUE.toLong()))
        dest.parentFile?.mkdirs()
        dest.writeBytes(bytes)
    }

    /** Préfixe des noms de jaquettes en cache (le bucket pour S3, inchangé depuis FEAT-006a2). */
    val coverScope: String get() = storeId

    /**
     * La jaquette de [iso] dans [dir] (cache : un fichier par objet et par ETag), téléchargée au 1er appel ; null s'il
     * n'y en a pas. Au plus [S3Client.MAX_COVER_BYTES].
     */
    fun fetchCover(iso: CloudIso, dir: File): File? {
        val cover = iso.cover ?: return null
        val id = SigV4.hex(SigV4.sha256("$coverScope/${cover.key}".toByteArray())).take(24)
        val ver = SigV4.hex(SigV4.sha256((cover.etag ?: cover.size.toString()).toByteArray())).take(12)
        // S3 : extension de la clé ; Drive (clé = identifiant) : celle du nom, dans le chemin de l'ISO voisin
        val ext = cover.key.substringAfterLast('.', "img").lowercase(Locale.ROOT).takeIf { it.length in 2..4 } ?: "img"
        val file = File(dir, "$id-$ver.$ext")
        if (file.isFile && file.length() > 0) return file
        dir.mkdirs()
        dir.listFiles { f -> f.name.startsWith("$id-") }?.forEach { it.delete() }   // ancienne version de l'image
        val tmp = File(dir, "$id-$ver.tmp")
        tmp.writeBytes(get(cover.key, S3Client.MAX_COVER_BYTES))
        if (!tmp.renameTo(file)) { tmp.delete(); throw IOException("jaquette non enregistrée") }
        return file
    }
}

/** FEAT-014 — un fichier auxiliaire du cloud (FLAC, sous-titre, jaquette) : [key] pour le lire, [path] relatif au dossier. */
data class CloudFile(val key: String, val path: String, val size: Long, val etag: String?)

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
    /** [CAP_EXCEEDED] : plafond du compte atteint (B2 « Caps & Alerts » : téléchargement ou transactions). */
    enum class Kind { CREDENTIALS, BUCKET_NOT_FOUND, NETWORK, OTHER, CAP_EXCEEDED }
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
) : RemoteStore {
    /** Même valeur qu'avant FEAT-006b : les index locaux déjà construits restent valables. */
    override val storeId: String get() = "${config.endpoint}|${config.bucket}"

    override fun rangeSource(iso: CloudIso): HttpByteSource = HttpByteSource(presignedUrl(iso.key), knownSize = iso.size)

    private val base = URL(config.endpoint.trim().trimEnd('/'))
    private val host = if (base.port == -1 || base.port == base.defaultPort) base.host else "${base.host}:${base.port}"
    private val signer = SigV4(config.keyId.trim(), config.secret.trim(), config.effectiveRegion, clock = clock)

    /** Teste la source (S1) : rien si elle répond, sinon [S3Exception]. */
    fun test() {
        listPage(maxKeys = 1, token = null)
    }

    /** Les ISO sous le préfixe, sous-dossiers compris, triés par nom (S2). */
    fun listIsos(): List<CloudIso> {
        val all = listObjects(config.folder)
        return isosOf(all, config.folder)
    }

    /** FEAT-014 — fichiers sous [subfolder] (relatif à [config.folder]) correspondant aux [extensions]. */
    override fun listFiles(subfolder: String, extensions: Set<String>): List<CloudFile> {
        val sub = subfolder.trim().trimStart('/').let { if (it.isEmpty() || it.endsWith("/")) it else "$it/" }
        val prefix = config.folder + sub
        val lower = extensions.map { it.lowercase(Locale.ROOT) }.toSet()
        return listObjects(prefix).mapNotNull { o ->
            if (o.size <= 0) return@mapNotNull null
            val ext = o.key.substringAfterLast('.', "").lowercase(Locale.ROOT)
            if (ext !in lower) return@mapNotNull null
            val path = o.key.removePrefix(prefix)
            if (CdFiles.isInCd(path)) return@mapNotNull null                 // FEAT-060 S8
            CloudFile(o.key, path, o.size, o.etag)
        }.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.path })
    }

    /** FEAT-014 — télécharge [file] en flux dans [dest] (tampon 64 Kio, lecture longue). */
    override fun downloadTo(file: CloudFile, dest: File, maxBytes: Long) {
        val path = "/${config.bucket}/${file.key}"
        send("GET", path, emptyList(), null, emptyMap(), setOf(200), longWait = true) { c ->
            val len = c.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            if (len > maxBytes) throw S3Exception(S3Exception.Kind.OTHER, 200, null, "objet trop gros : $len octets")
            dest.parentFile?.mkdirs()
            val buf = ByteArray(64 * 1024)
            var total = 0L
            c.inputStream.use { input ->
                dest.outputStream().use { out ->
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > maxBytes) throw S3Exception(S3Exception.Kind.OTHER, 200, null, "objet trop gros")
                        out.write(buf, 0, n)
                    }
                }
            }
        }
    }

    private fun listObjects(prefix: String): List<CloudObject> {
        val all = ArrayList<CloudObject>()
        var token: String? = null
        do {
            val page = listPage(maxKeys = 1000, token = token, prefix = prefix)
            all += page.objects
            token = page.next
        } while (token != null)
        return all
    }

    /** Un objet entier (index `.idx`, jaquette), au plus [maxBytes] octets. */
    override fun get(key: String, maxBytes: Long): ByteArray {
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

    override val coverScope: String get() = config.bucket

    private class Page(val objects: List<CloudObject>, val next: String?)

    private fun listPage(maxKeys: Int, token: String?, prefix: String = config.folder): Page {
        val q = buildList {
            add("list-type" to "2")
            add("max-keys" to maxKeys.toString())
            if (prefix.isNotEmpty()) add("prefix" to prefix)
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

    private fun <T> request(path: String, query: List<Pair<String, String>>, body: (HttpURLConnection) -> T): T =
        send("GET", path, query, null, emptyMap(), setOf(200), body = body)

    /**
     * Requête signée [method] avec un corps facultatif ([payload], dont l'empreinte SHA-256 est signée) ; [ok] : codes
     * HTTP de succès. Les erreurs deviennent des [S3Exception] (cause visible).
     */
    private fun <T> send(
        method: String,
        path: String,
        query: List<Pair<String, String>>,
        payload: ByteArray?,
        extra: Map<String, String>,
        ok: Set<Int>,
        longWait: Boolean = false,
        body: (HttpURLConnection) -> T,
    ): T {
        val qs = query.joinToString("&") { "${SigV4.encode(it.first)}=${SigV4.encode(it.second)}" }
        val url = URL("${base.protocol}://$host${SigV4.encodePath(path)}" + if (qs.isEmpty()) "" else "?$qs")
        val c = try { url.openConnection() as HttpURLConnection } catch (e: IOException) { throw network(e) }
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = if (longWait || payload != null && payload.size > 1_000_000) maxOf(timeoutMs, UPLOAD_TIMEOUT_MS) else timeoutMs
            c.instanceFollowRedirects = false
            c.requestMethod = method
            val hash = payload?.let { SigV4.hex(SigV4.sha256(it)) } ?: SigV4.EMPTY_SHA256
            signer.headers(method, host, path, query, extra, hash).forEach { (k, v) -> c.setRequestProperty(k, v) }
            extra.forEach { (k, v) -> c.setRequestProperty(k, v) }
            if (payload != null) {
                c.doOutput = true
                c.setFixedLengthStreamingMode(payload.size)
                try { c.outputStream.use { it.write(payload) } } catch (e: IOException) { throw network(e) }
            }
            val code = try { c.responseCode } catch (e: IOException) { throw network(e) }
            if (code !in ok) {
                val err = runCatching { c.errorStream?.use { it.readBytes() } }.getOrNull()
                val s3Code = err?.let { runCatching { parse(it).let { r -> codeOf(r.text("Code"), r.text("Message")) } }.getOrNull() }
                throw classify(code, s3Code)
            }
            return try { body(c) } catch (e: S3Exception) { throw e } catch (e: IOException) { throw network(e) }
        } finally {
            c.disconnect()
        }
    }

    // --- écriture (FEAT-007b : copie d'un disque vers la source ; demande une clé avec droit d'écriture) -----------

    /** Une partie envoyée d'un envoi multipart. [etag] sans guillemets. */
    data class Part(val number: Int, val etag: String, val size: Long)

    /** L'objet [key] s'il existe (HEAD), sinon null. */
    fun head(key: String): CloudObject? = try {
        send("HEAD", "/${config.bucket}/$key", emptyList(), null, emptyMap(), setOf(200)) { c ->
            CloudObject(key, c.getHeaderField("Content-Length")?.toLongOrNull() ?: 0, c.getHeaderField("ETag")?.trim('"'))
        }
    } catch (e: S3Exception) {
        if (e.httpCode == 404) null else throw e
    }

    /** Envoie un petit objet en une fois (index `.idx`). */
    fun put(key: String, data: ByteArray, contentType: String = "application/octet-stream") {
        send("PUT", "/${config.bucket}/$key", emptyList(), data,
            mapOf("Content-Type" to contentType, "Content-MD5" to md5b64(data)), setOf(200)) { }
    }

    /** Commence un envoi multipart de [key] ; renvoie son identifiant. */
    fun createMultipart(key: String): String =
        send("POST", "/${config.bucket}/$key", listOf("uploads" to ""), null, emptyMap(), setOf(200)) { c ->
            parse(c.inputStream.use { it.readBytes() }).text("UploadId")
                ?: throw S3Exception(S3Exception.Kind.OTHER, 200, null, "UploadId absent")
        }

    /** Envoie la partie [number] (1-10000) ; contenu contrôlé par le serveur (`Content-MD5`). Renvoie son ETag. */
    fun uploadPart(key: String, uploadId: String, number: Int, data: ByteArray): String =
        send("PUT", "/${config.bucket}/$key", listOf("partNumber" to number.toString(), "uploadId" to uploadId), data,
            mapOf("Content-MD5" to md5b64(data)), setOf(200)) { c ->
            c.getHeaderField("ETag")?.trim('"') ?: throw S3Exception(S3Exception.Kind.OTHER, 200, null, "ETag absent")
        }

    /** Parties déjà reçues d'un envoi en cours (reprise), triées ; null si l'envoi n'existe plus. */
    fun listParts(key: String, uploadId: String): List<Part>? {
        val out = ArrayList<Part>()
        var marker: String? = null
        try {
            do {
                val q = buildList {
                    add("uploadId" to uploadId)
                    if (marker != null) add("part-number-marker" to marker!!)
                }
                marker = send("GET", "/${config.bucket}/$key", q, null, emptyMap(), setOf(200)) { c ->
                    val root = parse(c.inputStream.use { it.readBytes() })
                    root.children("Part").forEach { p ->
                        out += Part(p.text("PartNumber")!!.toInt(), p.text("ETag")!!.trim('"'), p.text("Size")?.toLongOrNull() ?: 0)
                    }
                    if (root.text("IsTruncated") == "true") root.text("NextPartNumberMarker") else null
                }
            } while (marker != null)
        } catch (e: S3Exception) {
            if (e.httpCode == 404) return null else throw e
        }
        return out.sortedBy { it.number }
    }

    /** Termine l'envoi : l'objet [key] devient visible. */
    fun completeMultipart(key: String, uploadId: String, parts: List<Part>) {
        val xml = buildString {
            append("<CompleteMultipartUpload>")
            parts.sortedBy { it.number }.forEach { append("<Part><PartNumber>${it.number}</PartNumber><ETag>\"${it.etag}\"</ETag></Part>") }
            append("</CompleteMultipartUpload>")
        }.toByteArray()
        send("POST", "/${config.bucket}/$key", listOf("uploadId" to uploadId), xml,
            // l'assemblage d'un objet de plusieurs Go peut durer : attente longue (banc A3 : > 10 s)
            mapOf("Content-Type" to "application/xml"), setOf(200), longWait = true) { c ->
            // S3 peut répondre 200 avec une erreur dans le corps
            val root = parse(c.inputStream.use { it.readBytes() })
            if (root.tagName == "Error") throw S3Exception(S3Exception.Kind.OTHER, 200, root.text("Code"), "envoi non terminé")
        }
    }

    /** Abandonne l'envoi : les parties reçues sont effacées, rien n'est visible. */
    fun abortMultipart(key: String, uploadId: String) {
        try {
            send("DELETE", "/${config.bucket}/$key", listOf("uploadId" to uploadId), null, emptyMap(), setOf(204, 200)) { }
        } catch (e: S3Exception) {
            if (e.httpCode != 404) throw e
        }
    }

    companion object {
        const val MAX_COVER_BYTES = 5L * 1024 * 1024
        const val MAX_INDEX_BYTES = 4L * 1024 * 1024
        /** Délai de lecture de la réponse à l'envoi d'une partie (64 Mo en montant lent). */
        const val UPLOAD_TIMEOUT_MS = 300_000

        /** `Content-MD5` : MD5 du contenu en Base64 (le serveur refuse un contenu altéré). */
        fun md5b64(data: ByteArray): String = Base64Compat.encode(java.security.MessageDigest.getInstance("MD5").digest(data))
        private val COVER_EXT = listOf("jpg", "jpeg", "png")

        /** Codes S3 d'un stockage plein (FEAT-007b S5) ; B2 répond `AccessDenied` « storage cap exceeded ». */
        val NO_SPACE_CODES = setOf("StorageCapExceeded", "QuotaExceeded", "InsufficientStorage", "XMinioStorageFull")

        /**
         * Plafonds de B2 dépassés en lecture (« Caps & Alerts » du compte) : B2 refuse alors toute lecture par 403, ce que
         * l'appli affichait comme une erreur inconnue (retour RP6, APK 139).
         */
        val CAP_CODES = setOf("DownloadCapExceeded", "TransactionCapExceeded")

        /**
         * Code S3 précisé par le message : B2 répond `AccessDenied` (API S3) ou `download_cap_exceeded`… (API native)
         * avec « storage cap exceeded », « download bandwidth or transaction (Class B) cap exceeded », « transaction cap
         * exceeded ».
         */
        internal fun codeOf(code: String?, message: String?): String? {
            val capped = message?.contains("cap exceeded", ignoreCase = true) == true || code?.endsWith("_cap_exceeded") == true
            if (!capped || (code != "AccessDenied" && code?.endsWith("_cap_exceeded") != true)) return code
            val text = "$code $message"
            return when {
                text.contains("storage", ignoreCase = true) -> "StorageCapExceeded"
                text.contains("download", ignoreCase = true) -> "DownloadCapExceeded"
                else -> "TransactionCapExceeded"
            }
        }

        /** Code d'une réponse d'erreur : XML S3 (`<Code>`, `<Message>`) ou JSON (`"code"`, `"message"`, B2 natif). */
        internal fun errorCodeOf(body: ByteArray?): String? {
            val text = body?.toString(Charsets.UTF_8) ?: return null
            fun xml(tag: String) = Regex("<$tag>([^<]*)</$tag>").find(text)?.groupValues?.get(1)
            fun json(name: String) = Regex("\"$name\"\\s*:\\s*\"([^\"]*)\"").find(text)?.groupValues?.get(1)
            val code = xml("Code") ?: json("code") ?: return null
            return codeOf(code, xml("Message") ?: json("message"))
        }

        /** Refus d'une lecture par plage (URL présignée) : comme [classify], mais un objet absent n'est pas un bucket absent. */
        fun readFailure(code: Int, s3Code: String?): S3Exception =
            if (code == 404 && s3Code != "NoSuchBucket") S3Exception(S3Exception.Kind.OTHER, code, s3Code ?: "NoSuchKey", "HTTP 404 (${s3Code ?: "NoSuchKey"})")
            else classify(code, s3Code)

        /** Code HTTP + code S3 → cause visible (S1). */
        fun classify(code: Int, s3Code: String?): S3Exception {
            val kind = when {
                s3Code in CAP_CODES -> S3Exception.Kind.CAP_EXCEEDED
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
