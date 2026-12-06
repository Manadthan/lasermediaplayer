package io.github.manadthan.lmpplus.stream

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.net.InetSocketAddress
import java.net.URI
import java.net.URLDecoder
import java.util.concurrent.atomic.AtomicInteger

/**
 * FEAT-006a1 — faux serveur S3 (style « chemin ») pour les tests : ListObjectsV2 paginé, GET entier ou par plage, URL
 * présignées. **Vérifie chaque signature** en la recalculant ([SigV4], même horloge) : un chemin ou une requête envoyés
 * autrement qu'ils ont été signés donnent 403 `SignatureDoesNotMatch`, comme S3.
 */
class FakeS3(
    val bucket: String = "test-bucket",
    val keyId: String = "AKIDTEST",
    private val secret: String = "secret/TEST+key",
    val region: String = "eu-central-003",
    private val clock: () -> Long = { NOW },
    private val pageSize: Int = 1000,
) : Closeable {
    class Obj(val size: Long, val etag: String, val read: (Long, Int) -> ByteArray)

    val objects = linkedMapOf<String, Obj>()
    /** Réponse forcée (code, code S3) pour toutes les requêtes. */
    @Volatile var force: Pair<Int, String>? = null
    /** `<Message>` des réponses d'erreur (B2 y précise le plafond dépassé). */
    @Volatile var errorMessage = "x"
    val lists = AtomicInteger()
    val gets = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
    val ranges = AtomicInteger()
    val failures = AtomicInteger()

    // FEAT-007b : envois multipart (parties en mémoire)
    class Upload(val key: String) { val parts = java.util.TreeMap<Int, ByteArray>() }
    val uploads = java.util.concurrent.ConcurrentHashMap<String, Upload>()
    val partPuts = AtomicInteger()
    val aborted = AtomicInteger()
    /** Coupe la connexion (sans réponse) à l'envoi de la partie n° donné si vrai : simule un réseau perdu. */
    @Volatile var cutPart: (Int) -> Boolean = { false }
    /** L'objet est assemblé mais la réponse à CompleteMultipartUpload se perd (FEAT-007b, banc A3). */
    @Volatile var cutComplete = false
    /** Le PUT d'un objet simple dont la clé finit ainsi est coupé (réseau perdu). */
    @Volatile var cutPutSuffix: String? = null
    private val nextUpload = AtomicInteger()

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        createContext("/") { ex -> runCatching { handle(ex) }.onFailure { ex.close() } }
        start()
    }
    val endpoint = "http://127.0.0.1:${server.address.port}"

    fun put(key: String, bytes: ByteArray, etag: String = "\"e-${bytes.size}\"") {
        objects[key] = Obj(bytes.size.toLong(), etag) { p, n -> bytes.copyOfRange(p.toInt(), (p + n).toInt()) }
    }

    fun putFile(key: String, file: File, etag: String) {
        val raf = RandomAccessFile(file, "r")
        objects[key] = Obj(file.length(), etag) { p, n ->
            synchronized(raf) { ByteArray(n).also { raf.seek(p); raf.readFully(it) } }
        }
    }

    fun config(prefix: String = "", secret: String = this.secret, bucket: String = this.bucket) =
        S3Config(endpoint, region, bucket, prefix, keyId, secret)

    fun getsOf(key: String) = gets[key]?.get() ?: 0

    private fun handle(ex: HttpExchange) {
        force?.let { (code, s3) -> return error(ex, code, s3) }
        val path = URI(ex.requestURI.rawPath).path                 // décodé une fois, comme S3
        val query = ex.requestURI.rawQuery?.split("&")?.filter { it.isNotEmpty() }?.map {
            val (k, v) = (it.split("=", limit = 2) + "").let { p -> p[0] to p[1] }
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }.orEmpty()
        val host = ex.requestHeaders.getFirst("Host")
        val presigned = query.any { it.first == "X-Amz-Signature" }
        // comme S3 : signature recalculée à la date de la requête (X-Amz-Date), refusée au-delà de 15 min d'écart avec
        // l'horloge du serveur ; recalculer à l'heure du serveur échouait quand la vérification passait à la seconde
        // suivante (CI chargée, PR n°14)
        val date = (if (presigned) query.firstOrNull { it.first == "X-Amz-Date" }?.second else ex.requestHeaders.getFirst("x-amz-date"))
            ?.let { runCatching { java.text.SimpleDateFormat("yyyyMMdd'T'HHmmss'Z'").apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.parse(it).time }.getOrNull() }
        if (date == null || kotlin.math.abs(date - clock()) > 15 * 60_000L) return error(ex, 403, "RequestTimeTooSkewed")
        val signer = SigV4(keyId, secret, region, clock = { date })
        val ok = if (presigned) {
            val expires = query.first { it.first == "X-Amz-Expires" }.second.toLong()
            val expected = signer.presign(host, path, expires).substringAfter("X-Amz-Signature=")
            query.first { it.first == "X-Amz-Signature" }.second == expected &&
                query.first { it.first == "X-Amz-Credential" }.second.startsWith("$keyId/")
        } else {
            val auth = ex.requestHeaders.getFirst("Authorization") ?: ""
            val hash = ex.requestHeaders.getFirst("x-amz-content-sha256") ?: SigV4.EMPTY_SHA256
            val signed = Regex("""SignedHeaders=([^,]+)""").find(auth)?.groupValues?.get(1)?.split(";").orEmpty()
            val extra = signed.filter { it !in setOf("host", "x-amz-date", "x-amz-content-sha256") }
                .associateWith { ex.requestHeaders.getFirst(it) ?: "" }
            val expected = signer.headers(ex.requestMethod, host, path, query, extra, hash)["Authorization"]
            auth.contains("Credential=$keyId/") && auth == expected
        }
        if (!ok) {
            val known = (ex.requestHeaders.getFirst("Authorization") ?: query.toString()).contains("Credential=$keyId/") ||
                query.any { it.first == "X-Amz-Credential" && it.second.startsWith("$keyId/") }
            return error(ex, 403, if (known) "SignatureDoesNotMatch" else "InvalidAccessKeyId")
        }
        val parts = path.removePrefix("/").split("/", limit = 2)
        if (parts[0] != bucket) return error(ex, 404, "NoSuchBucket")
        if (parts.size == 1 || parts[1].isEmpty()) return list(ex, query.toMap())
        val key = parts[1]
        val q = query.toMap()
        if (ex.requestMethod != "GET" || q.containsKey("uploadId")) return write(ex, key, q)
        val obj = objects[key] ?: return error(ex, 404, "NoSuchKey")
        val m = Regex("""bytes=(\d+)-(\d+)""").find(ex.requestHeaders.getFirst("Range") ?: "")
        if (m == null) {
            gets.getOrPut(key) { AtomicInteger() }.incrementAndGet()
            val body = obj.read(0, obj.size.toInt())
            ex.responseHeaders.add("ETag", obj.etag)
            ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
        } else {
            ranges.incrementAndGet()
            val a = m.groupValues[1].toLong(); val b = minOf(m.groupValues[2].toLong(), obj.size - 1)
            val body = obj.read(a, (b - a + 1).toInt())
            ex.responseHeaders.add("Content-Range", "bytes $a-$b/${obj.size}")
            ex.sendResponseHeaders(206, body.size.toLong()); ex.responseBody.use { it.write(body) }
        }
    }

    /** HEAD, PUT (objet ou partie), POST (début / fin d'envoi), DELETE (abandon), GET ?uploadId (parties). */
    private fun write(ex: HttpExchange, key: String, q: Map<String, String>) {
        val body = ex.requestBody.use { it.readBytes() }
        val hash = ex.requestHeaders.getFirst("x-amz-content-sha256")
        if (body.isNotEmpty() && hash != SigV4.hex(SigV4.sha256(body))) return error(ex, 400, "XAmzContentSHA256Mismatch")
        ex.requestHeaders.getFirst("Content-MD5")?.let { md5 ->
            if (md5 != S3Client.md5b64(body)) return error(ex, 400, "BadDigest")
        }
        val uploadId = q["uploadId"]
        when {
            ex.requestMethod == "HEAD" -> {
                val o = objects[key] ?: return error(ex, 404, "NoSuchKey")
                ex.responseHeaders.add("ETag", o.etag)
                ex.responseHeaders.add("Content-Length", o.size.toString())
                ex.sendResponseHeaders(200, -1); ex.close()
            }
            ex.requestMethod == "POST" && q.containsKey("uploads") -> {
                val id = "up-${nextUpload.incrementAndGet()}"
                uploads[id] = Upload(key)
                xml(ex, "<InitiateMultipartUploadResult><Bucket>$bucket</Bucket><Key>${esc(key)}</Key><UploadId>$id</UploadId></InitiateMultipartUploadResult>")
            }
            ex.requestMethod == "PUT" && uploadId != null -> {
                val up = uploads[uploadId]?.takeIf { it.key == key } ?: return error(ex, 404, "NoSuchUpload")
                val n = q["partNumber"]!!.toInt()
                if (cutPart(n)) { ex.close(); return }
                partPuts.incrementAndGet()
                synchronized(up) { up.parts[n] = body }
                ex.responseHeaders.add("ETag", "\"${md5hex(body)}\"")
                ex.sendResponseHeaders(200, -1); ex.close()
            }
            ex.requestMethod == "PUT" -> {
                if (cutPutSuffix?.let(key::endsWith) == true) { ex.close(); return }
                put(key, body, "\"${md5hex(body)}\"")
                ex.sendResponseHeaders(200, -1); ex.close()
            }
            ex.requestMethod == "GET" && uploadId != null -> {
                val up = uploads[uploadId]?.takeIf { it.key == key } ?: return error(ex, 404, "NoSuchUpload")
                val list = synchronized(up) { up.parts.entries.toList() }
                xml(ex, buildString {
                    append("<ListPartsResult><UploadId>$uploadId</UploadId><IsTruncated>false</IsTruncated>")
                    list.forEach { (n, b) -> append("<Part><PartNumber>$n</PartNumber><ETag>&quot;${md5hex(b)}&quot;</ETag><Size>${b.size}</Size></Part>") }
                    append("</ListPartsResult>")
                })
            }
            ex.requestMethod == "POST" && uploadId != null -> {
                val up = uploads.remove(uploadId)?.takeIf { it.key == key } ?: return error(ex, 404, "NoSuchUpload")
                val listed = Regex("""<PartNumber>(\d+)</PartNumber><ETag>"([0-9a-f]+)"</ETag>""").findAll(String(body)).map {
                    it.groupValues[1].toInt() to it.groupValues[2]
                }.toList()
                val all = java.io.ByteArrayOutputStream()
                for ((n, etag) in listed) {
                    val b = up.parts[n] ?: return error(ex, 400, "InvalidPart")
                    if (md5hex(b) != etag) return error(ex, 400, "InvalidPart")
                    all.write(b)
                }
                put(key, all.toByteArray(), "\"multi-${listed.size}\"")
                if (cutComplete) { ex.close(); return }
                xml(ex, "<CompleteMultipartUploadResult><Key>${esc(key)}</Key></CompleteMultipartUploadResult>")
            }
            ex.requestMethod == "DELETE" && uploadId != null -> {
                uploads.remove(uploadId)
                aborted.incrementAndGet()
                ex.sendResponseHeaders(204, -1); ex.close()
            }
            else -> error(ex, 405, "MethodNotAllowed")
        }
    }

    private fun xml(ex: HttpExchange, body: String) {
        val b = body.toByteArray()
        ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
    }

    private fun md5hex(b: ByteArray) = SigV4.hex(java.security.MessageDigest.getInstance("MD5").digest(b))

    private fun list(ex: HttpExchange, q: Map<String, String>) {
        lists.incrementAndGet()
        val prefix = q["prefix"] ?: ""
        val max = minOf(pageSize, q["max-keys"]?.toInt() ?: 1000)
        val all = objects.keys.filter { it.startsWith(prefix) }.sorted()
        val from = q["continuation-token"]?.let { all.indexOf(it.removePrefix("tok+/=")) } ?: 0
        val page = all.drop(from).take(max)
        val next = all.getOrNull(from + max)
        val xml = buildString {
            append("""<?xml version="1.0" encoding="UTF-8"?><ListBucketResult xmlns="http://s3.amazonaws.com/doc/2006-03-01/">""")
            append("<Name>$bucket</Name><KeyCount>${page.size}</KeyCount><IsTruncated>${next != null}</IsTruncated>")
            if (next != null) append("<NextContinuationToken>${esc("tok+/=$next")}</NextContinuationToken>")
            page.forEach { k ->
                val o = objects.getValue(k)
                append("<Contents><Key>${esc(k)}</Key><Size>${o.size}</Size><ETag>${esc(o.etag)}</ETag></Contents>")
            }
            append("</ListBucketResult>")
        }.toByteArray()
        ex.sendResponseHeaders(200, xml.size.toLong()); ex.responseBody.use { it.write(xml) }
    }

    private fun error(ex: HttpExchange, code: Int, s3: String) {
        failures.incrementAndGet()
        if (ex.requestMethod == "HEAD") { ex.sendResponseHeaders(code, -1); ex.close(); return }
        val xml = "<Error><Code>$s3</Code><Message>${esc(errorMessage)}</Message></Error>".toByteArray()
        ex.sendResponseHeaders(code, xml.size.toLong()); ex.responseBody.use { it.write(xml) }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    override fun close() = server.stop(0)

    companion object {
        /** 2013-05-24T00:00:00Z, date des exemples AWS. */
        const val NOW = 1369353600000L
    }
}
