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
    class Node(val id: String, val name: String, val parent: String, val folder: Boolean, var bytes: ByteArray?, val google: Boolean = false,
               var properties: Map<String, String> = emptyMap())

    class UploadSession(
        val id: String,
        val folderId: String,
        val name: String,
        val totalBytes: Long,
        val existingFileId: String?,
        val properties: Map<String, String> = emptyMap(),
        val data: ByteArray = ByteArray(totalBytes.toInt()),
        var received: Int = 0,
        var completedNode: Node? = null,
    )

    val nodes = linkedMapOf<String, Node>()
    val sessions = java.util.concurrent.ConcurrentHashMap<String, UploadSession>()
    private val nextId = AtomicInteger()
    /** Jetons acceptés. */
    val valid = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    /** Réponse forcée (code, raison Google) pour toutes les requêtes. */
    @Volatile var force: Pair<Int, String>? = null
    /** Coupe la connexion sur le n-ième PUT de bloc (1-indexed) pour simuler une coupure réseau. */
    @Volatile var cutChunk: (Int) -> Boolean = { false }
    /** Octets du bloc coupé que le serveur garde quand même. */
    @Volatile var cutKeeps: Int = 0
    /** Panne : connexion fermée sans réponse, pour toutes les requêtes. */
    @Volatile var down: Boolean = false
    /** Finalise le dernier bloc côté serveur mais ferme la connexion avant de répondre. */
    @Volatile var cutFinalResponse: Boolean = false
    /** Coupe l'initiation d'envoi si le nom se termine par ce suffixe (ex. `.idx`). */
    @Volatile var cutUploadSuffix: String? = null
    /** URL et en-têtes reçus (A4 : jamais de jeton dans une URL). */
    val urls = CopyOnWriteArrayList<String>()
    val ranges = AtomicInteger()
    val unauthorized = AtomicInteger()
    val chunkPuts = AtomicInteger()
    val aborted = AtomicInteger()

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
        if (down) { ex.close(); return }
        urls += ex.requestURI.toString()
        force?.let { (code, reason) -> ex.requestBody.use { it.readBytes() }; return error(ex, code, reason) }
        val auth = ex.requestHeaders.getFirst("Authorization") ?: ""
        if (!auth.startsWith("Bearer ") || auth.removePrefix("Bearer ") !in valid) {
            unauthorized.incrementAndGet(); return error(ex, 401, "authError")
        }
        val path = ex.requestURI.path
        val q = (ex.requestURI.rawQuery ?: "").split("&").filter { it.isNotEmpty() }.associate {
            val (k, v) = (it.split("=", limit = 2) + "").let { p -> p[0] to p[1] }
            URLDecoder.decode(k, "UTF-8") to URLDecoder.decode(v, "UTF-8")
        }
        if (path.startsWith("/upload/drive/v3/files")) return startUpload(ex, path, q)
        if (path.startsWith("/upload/session/")) return handleSession(ex, path.removePrefix("/upload/session/"))
        if (path == "/drive/v3/files" && ex.requestMethod == "POST") return createFolder(ex)
        if (path == "/drive/v3/files") return list(ex, q)
        val id = path.removePrefix("/drive/v3/files/")
        if (ex.requestMethod == "DELETE") {
            fun drop(n: String) { nodes.values.filter { it.parent == n }.map { it.id }.forEach(::drop); nodes.remove(n) }
            if (id !in nodes) return error(ex, 404, "notFound")
            drop(id); deleted += id
            ex.sendResponseHeaders(204, -1); ex.close(); return
        }
        val n = nodes[id] ?: if (id == "root") Node("root", "Mon Drive", "", true, null) else return error(ex, 404, "notFound")
        if (q["alt"] != "media") {
            return json(ex, """{"id":"${n.id}","name":"${n.name}","mimeType":"${if (n.folder) DriveClient.FOLDER else "application/octet-stream"}"}""")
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

    /** Fichiers effacés (DELETE). */
    val deleted = CopyOnWriteArrayList<String>()

    private fun properties(body: String): Map<String, String> =
        Regex(""""properties":\{([^}]*)}""").find(body)?.groupValues?.get(1)?.let { p ->
            Regex(""""([^"]+)":"([^"]*)"""").findAll(p).associate { it.groupValues[1] to it.groupValues[2] }
        }.orEmpty()

    private fun createFolder(ex: HttpExchange) {
        val body = ex.requestBody.use { it.readBytes() }.toString(Charsets.UTF_8)
        val o = kotlinx.serialization.json.Json.parseToJsonElement(body) as kotlinx.serialization.json.JsonObject
        fun str(e: kotlinx.serialization.json.JsonElement?) = (e as kotlinx.serialization.json.JsonPrimitive).content
        val parent = str((o["parents"] as kotlinx.serialization.json.JsonArray).single())
        json(ex, """{"id":"${folder(str(o["name"]), parent)}"}""")
    }

    private fun startUpload(ex: HttpExchange, path: String, q: Map<String, String>) {
        if (q["uploadType"] != "resumable") return error(ex, 400, "invalidUploadType")
        val body = ex.requestBody.use { it.readBytes() }.toString(Charsets.UTF_8)
        val name = Regex(""""name"\s*:\s*"((?:[^"\\]|\\.)*)"""").find(body)?.groupValues?.get(1)
            ?.replace("\\\"", "\"")?.replace("\\\\", "\\") ?: return error(ex, 400, "missingName")
        val suffix = cutUploadSuffix
        if (suffix != null && name.endsWith(suffix)) { ex.close(); return }
        val total = ex.requestHeaders.getFirst("X-Upload-Content-Length")?.toLongOrNull() ?: return error(ex, 400, "missingLength")
        val existingId = path.removePrefix("/upload/drive/v3/files").removePrefix("/").ifEmpty { null }
        val folderId = if (existingId != null) {
            nodes[existingId]?.parent ?: return error(ex, 404, "notFound")
        } else {
            Regex(""""parents"\s*:\s*\[\s*"([^"]+)"\s*]""").find(body)?.groupValues?.get(1) ?: "root"
        }
        val sid = "sess_${nextId.incrementAndGet()}"
        sessions[sid] = UploadSession(sid, folderId, name, total, existingId, properties(body))
        ex.responseHeaders.add("Location", "$api/upload/session/$sid")
        ex.sendResponseHeaders(200, -1)
        ex.close()
    }

    private fun handleSession(ex: HttpExchange, sid: String) {
        val s = sessions[sid] ?: return error(ex, 404, "notFound")
        if (ex.requestMethod == "DELETE") {
            sessions.remove(sid)
            aborted.incrementAndGet()
            ex.sendResponseHeaders(499, -1)
            ex.close()
            return
        }
        val range = ex.requestHeaders.getFirst("Content-Range") ?: ""
        if (range.startsWith("bytes */")) {
            ex.requestBody.use { it.readBytes() }
            s.completedNode?.let { return json(ex, nodeJson(it)) }
            if (s.received > 0) ex.responseHeaders.add("Range", "bytes=0-${s.received - 1}")
            ex.sendResponseHeaders(308, -1)
            ex.close()
            return
        }
        val m = Regex("""bytes (\d+)-(\d+)/(\d+)""").find(range) ?: return error(ex, 400, "badRange")
        val start = m.groupValues[1].toInt()
        val end = m.groupValues[2].toInt()
        val total = m.groupValues[3].toInt()
        val body = ex.requestBody.use { it.readBytes() }
        val n = chunkPuts.incrementAndGet()
        if (cutChunk(n)) {
            val k = minOf(cutKeeps, body.size)
            System.arraycopy(body, 0, s.data, start, k)
            s.received = maxOf(s.received, start + k)
            ex.close(); return
        }
        if (body.size != end - start + 1 || total != s.totalBytes.toInt()) return error(ex, 400, "badLength")
        System.arraycopy(body, 0, s.data, start, body.size)
        if (end + 1 > s.received) s.received = end + 1
        if (s.received >= total) {
            val node = if (s.existingFileId != null) {
                nodes.getValue(s.existingFileId).apply { bytes = s.data.copyOf(); if (s.properties.isNotEmpty()) properties = s.properties }
            } else {
                val id = add(s.name, s.folderId, false, s.data.copyOf())
                nodes.getValue(id).apply { properties = s.properties }
            }
            s.completedNode = node
            if (cutFinalResponse) { cutFinalResponse = false; ex.close(); return }
            return json(ex, nodeJson(node))
        }
        ex.responseHeaders.add("Range", "bytes=0-${s.received - 1}")
        ex.sendResponseHeaders(308, -1)
        ex.close()
    }

    private fun nodeJson(n: Node): String {
        val mime = when { n.folder -> DriveClient.FOLDER; n.google -> "application/vnd.google-apps.document"; else -> "application/octet-stream" }
        val size = n.bytes?.let { ""","size":"${it.size}","md5Checksum":"md5-${it.size}"""" } ?: ""
        val props = if (n.properties.isEmpty()) "" else n.properties.entries.joinToString(",", ""","properties":{""", "}") { "\"${it.key}\":\"${it.value}\"" }
        return """{"id":"${n.id}","name":"${n.name}","mimeType":"$mime"$size,"parents":["${n.parent}"]$props,"modifiedTime":"2026-12-06T00:00:00.000Z"}"""
    }

    private fun list(ex: HttpExchange, q: Map<String, String>) {
        val query = q["q"] ?: ""
        val parents = Regex("""'([^']+)' in parents""").findAll(query).map { it.groupValues[1] }.toSet()
        val name = Regex("""name = '((?:[^'\\]|\\.)*)'""").find(query)?.groupValues?.get(1)?.replace("\\'", "'")?.replace("\\\\", "\\")
        val onlyFolders = query.contains("mimeType = '${DriveClient.FOLDER}'")
        val excludeFolders = query.contains("mimeType != '${DriveClient.FOLDER}'")
        val all = nodes.values.filter {
            it.parent in parents && (name == null || it.name == name) && (!onlyFolders || it.folder) && (!excludeFolders || !it.folder)
        }
        val start = q["pageToken"]?.toInt() ?: 0
        val page = all.drop(start).take(pageSize)
        val next = if (start + pageSize < all.size) "\"nextPageToken\":\"${start + pageSize}\"," else ""
        val files = page.joinToString(",") { nodeJson(it) }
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
