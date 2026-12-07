package io.github.manadthan.lmpplus.stream

import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import java.io.Closeable
import java.net.InetSocketAddress
import java.net.URLDecoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * FEAT-006b A1/A2 — un faux Google Drive API v3 : dossiers, fichiers, pagination (pages de [pageSize]), `alt=media` par
 * plages, jetons Bearer qui expirent ([expireTokens]) ou sont révoqués, réponse forcée ([force]).
 */
class FakeDrive(private val pageSize: Int = 2) : Closeable {
    class Node(val id: String, val name: String, val parent: String, val folder: Boolean, val bytes: ByteArray?, val google: Boolean = false)

    val nodes = linkedMapOf<String, Node>()
    private val nextId = AtomicInteger()
    /** Jetons acceptés. */
    val valid = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Réponse forcée (code, raison Google) pour toutes les requêtes. */
    @Volatile var force: Pair<Int, String>? = null
    /** URL et en-têtes reçus (A4 : jamais de jeton dans une URL). */
    val urls = CopyOnWriteArrayList<String>()
    val ranges = AtomicInteger()
    val unauthorized = AtomicInteger()

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        executor = java.util.concurrent.Executors.newCachedThreadPool()
        createContext("/") { ex -> runCatching { handle(ex) }.onFailure { ex.close() } }
        start()
    }
    val api = "http://127.0.0.1:${server.address.port}"

    fun folder(name: String, parent: String = "root"): String = add(name, parent, true, null)
    fun file(name: String, bytes: ByteArray, parent: String = "root"): String = add(name, parent, false, bytes)
    fun googleDoc(name: String, parent: String = "root"): String =
        "doc${nextId.incrementAndGet()}".also { nodes[it] = Node(it, name, parent, false, null, google = true) }

    private fun add(name: String, parent: String, folder: Boolean, bytes: ByteArray?): String {
        val id = "id_${nextId.incrementAndGet()}_" + "x".repeat(26)   // longueur d'un vrai identifiant Drive
        nodes[id] = Node(id, name, parent, folder, bytes)
        return id
    }

    fun expireTokens() = valid.clear()

    private fun handle(ex: HttpExchange) {
        urls += ex.requestURI.toString()
        force?.let { (code, reason) -> return error(ex, code, reason) }
        val auth = ex.requestHeaders.getFirst("Authorization") ?: ""
        if (!auth.startsWith("Bearer ") || auth.removePrefix("Bearer ") !in valid) {
            unauthorized.incrementAndGet(); return error(ex, 401, "authError")
        }
        val path = ex.requestURI.path
        val q = (ex.requestURI.rawQuery ?: "").split("&").filter { it.isNotEmpty() }.associate {
            val (k, v) = (it.split("=", limit = 2) + "").let { p -> p[0] to p[1] }
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }
        if (path == "/drive/v3/files") return list(ex, q)
        val id = path.removePrefix("/drive/v3/files/")
        val n = nodes[id] ?: if (id == "root") Node("root", "Mon Drive", "", true, null) else return error(ex, 404, "notFound")
        if (q["alt"] != "media") {
            return json(ex, """{"id":"${n.id}","mimeType":"${if (n.folder) DriveClient.FOLDER else "application/octet-stream"}"}""")
        }
        val bytes = n.bytes ?: return error(ex, 403, "fileNotDownloadable")
        val m = Regex("""bytes=(\d+)-(\d+)""").find(ex.requestHeaders.getFirst("Range") ?: "")
        if (m == null) {
            ex.sendResponseHeaders(200, bytes.size.toLong()); ex.responseBody.use { it.write(bytes) }
        } else {
            ranges.incrementAndGet()
            val a = m.groupValues[1].toInt(); val b = minOf(m.groupValues[2].toInt(), bytes.size - 1)
            ex.responseHeaders.add("Content-Range", "bytes $a-$b/${bytes.size}")
            ex.sendResponseHeaders(206, (b - a + 1).toLong()); ex.responseBody.use { it.write(bytes, a, b - a + 1) }
        }
    }

    private fun list(ex: HttpExchange, q: Map<String, String>) {
        val query = q["q"] ?: ""
        val parent = Regex("""'([^']+)' in parents""").find(query)?.groupValues?.get(1)
        val name = Regex("""name = '((?:[^'\\]|\\.)*)'""").find(query)?.groupValues?.get(1)?.replace("\\'", "'")?.replace("\\\\", "\\")
        val onlyFolders = query.contains("mimeType = '${DriveClient.FOLDER}'")
        val all = nodes.values.filter { it.parent == parent && (name == null || it.name == name) && (!onlyFolders || it.folder) }
        val start = q["pageToken"]?.toInt() ?: 0
        val page = all.drop(start).take(pageSize)
        val next = if (start + pageSize < all.size) "\"nextPageToken\":\"${start + pageSize}\"," else ""
        val files = page.joinToString(",") { n ->
            val mime = when { n.folder -> DriveClient.FOLDER; n.google -> "application/vnd.google-apps.document"; else -> "application/octet-stream" }
            val size = n.bytes?.let { ""","size":"${it.size}","md5Checksum":"md5-${it.size}"""" } ?: ""
            """{"id":"${n.id}","name":"${n.name}","mimeType":"$mime"$size,"modifiedTime":"2026-12-06T00:00:00.000Z"}"""
        }
        json(ex, """{$next"files":[$files]}""")
    }

    private fun json(ex: HttpExchange, body: String) {
        val b = body.toByteArray()
        ex.responseHeaders.add("Content-Type", "application/json")
        ex.sendResponseHeaders(200, b.size.toLong()); ex.responseBody.use { it.write(b) }
    }

    private fun error(ex: HttpExchange, code: Int, reason: String) {
        val b = """{"error":{"code":$code,"message":"x","errors":[{"domain":"global","reason":"$reason","message":"x"}]}}""".toByteArray()
        ex.sendResponseHeaders(code, b.size.toLong()); ex.responseBody.use { it.write(b) }
    }

    override fun close() = server.stop(0)

    /** Un compte Google de test : chaque renouvellement donne un nouveau jeton accepté ; [revoked] : accès retiré. */
    inner class Token : GoogleToken {
        @Volatile var revoked = false
        @Volatile private var current: String? = null
        val refreshes = AtomicInteger()

        override fun get(): String = current ?: issue()
        override fun refresh(): String { refreshes.incrementAndGet(); return issue() }

        private fun issue(): String {
            if (revoked) throw DriveException(DriveException.Kind.AUTH, null, null, "accès Google retiré")
            return "ya29.SECRET-${nextId.incrementAndGet()}".also { valid += it; current = it }
        }
    }
}
