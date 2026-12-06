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
    val lists = AtomicInteger()
    val gets = java.util.concurrent.ConcurrentHashMap<String, AtomicInteger>()
    val ranges = AtomicInteger()
    val failures = AtomicInteger()

    private val signer = SigV4(keyId, secret, region, clock = clock)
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
        val ok = if (presigned) {
            val expires = query.first { it.first == "X-Amz-Expires" }.second.toLong()
            val expected = signer.presign(host, path, expires).substringAfter("X-Amz-Signature=")
            query.first { it.first == "X-Amz-Signature" }.second == expected &&
                query.first { it.first == "X-Amz-Credential" }.second.startsWith("$keyId/")
        } else {
            val auth = ex.requestHeaders.getFirst("Authorization") ?: ""
            val expected = signer.headers("GET", host, path, query)["Authorization"]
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
        val xml = "<Error><Code>$s3</Code><Message>x</Message></Error>".toByteArray()
        ex.sendResponseHeaders(code, xml.size.toLong()); ex.responseBody.use { it.write(xml) }
    }

    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    override fun close() = server.stop(0)

    companion object {
        /** 2013-05-24T00:00:00Z, date des exemples AWS. */
        const val NOW = 1369353600000L
    }
}
