package io.github.manadthan.lmpplus.stream

import io.github.manadthan.lmpplus.cd.CdFiles
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException

/**
 * FEAT-006b — la source Google Drive : [folder] = le dossier des ISO, vide pour tout « Mon Drive » ; sinon le lien du
 * dossier (`…/folders/<id>`), son identifiant, ou son chemin depuis « Mon Drive » (`Films/DVD`).
 */
data class DriveConfig(val folder: String = "") {
    /** Rien de secret ici (le jeton est fourni par le compte Google de l'appareil, jamais enregistré par l'appli). */
    override fun toString() = "DriveConfig(folder=${if (folder.isBlank()) "Mon Drive" else "…"})"
}

/** Erreur de Google Drive, par cause visible (S4, S5). */
class DriveException(val kind: Kind, val httpCode: Int? = null, val reason: String? = null, message: String, cause: Throwable? = null) :
    IOException(message, cause) {
    enum class Kind {
        /** S4 — accès Google expiré, retiré ou jamais donné : reconnecter le compte. */
        AUTH,
        /** S5 — quota de Drive (débit ou téléchargement) : réessayer plus tard. */
        QUOTA,
        /** Espace de stockage Google Drive insuffisant (`storageQuotaExceeded`). */
        NO_SPACE,
        /** Dossier ou fichier introuvable. */
        NOT_FOUND,
        NETWORK, OTHER,
    }
}

/**
 * FEAT-006b — le jeton d'accès Google (portée `drive.readonly`) : fourni par la connexion Google d'Android dans l'appli,
 * par un faux dans les tests. Jamais journalisé ni placé dans une URL (A4).
 */
interface GoogleToken {
    /** Le jeton en cours (en obtient un s'il n'y en a pas) ; lève [DriveException] AUTH s'il faut se reconnecter. */
    fun get(): String
    /** Le jeton a été refusé : en obtenir un neuf ; lève [DriveException] AUTH s'il faut se reconnecter. */
    fun refresh(): String
}

/**
 * FEAT-006b — Google Drive API v3 en lecture : liste des ISO du dossier et de ses sous-dossiers (paginée), petits
 * fichiers entiers (index, jaquettes), ISO par plages (`alt=media` + `Range` + `Authorization: Bearer`).
 * Les objets sont désignés par leur identifiant de fichier Drive ; [CloudIso.name] est le chemin sous le dossier.
 */
class DriveClient(
    val config: DriveConfig,
    private val token: GoogleToken,
    /** `https://www.googleapis.com` ; un faux serveur dans les tests. */
    private val api: String = "https://www.googleapis.com",
    private val timeoutMs: Int = 15_000,
    /** FEAT-030d (Light) : délai de connexion (défaut = [timeoutMs], comme avant) et essais de connexion des GET. */
    private val connectTimeoutMs: Int = timeoutMs,
    private val connectAttempts: Int = 1,
) : RemoteStore {
    override val storeId: String get() = "drive"

    private val authorizer = object : HttpByteSource.Authorizer {
        override fun header() = "Bearer " + token.get()
        override fun refresh() { token.refresh() }
    }

    override fun rangeSource(iso: CloudIso): HttpByteSource =
        HttpByteSource(mediaUrl(iso.key), timeoutMs = timeoutMs, knownSize = iso.size, auth = authorizer, failure = ::failure,
            connectTimeoutMs = connectTimeoutMs)

    /** Teste la source (S1) : le dossier existe et se lit avec ce compte. */
    fun test() { folderId() }

    /** Les ISO du dossier et de ses sous-dossiers, avec jaquettes et index voisins, triés par chemin (A1). */
    fun listIsos(): List<CloudIso> {
        val byPath = LinkedHashMap<String, CloudObject>()      // chemin sous le dossier → fichier (clé = identifiant)
        val queue = ArrayDeque(listOf(folderId() to ""))
        var folders = 0
        while (queue.isNotEmpty() && folders < MAX_FOLDERS) {
            val (id, path) = queue.removeFirst()
            folders++
            children(id).forEach { f ->
                val name = f.str("name") ?: return@forEach
                if (f.str("mimeType") == FOLDER) {
                    if (path.count { it == '/' } < MAX_DEPTH) queue += f.str("id")!! to "$path$name/"
                } else {
                    val size = f.str("size")?.toLongOrNull() ?: return@forEach   // documents Google : pas d'octets
                    val key = "$path$name"                                       // putIfAbsent : API 24
                    if (key !in byPath) byPath[key] = CloudObject(f.str("id")!!, size, f.str("md5Checksum") ?: f.str("modifiedTime"))
                }
            }
        }
        // mêmes règles de voisinage que S3 (jaquette / index de même nom de base), sur les chemins
        val byPathKey = byPath.map { (p, o) -> CloudObject(p, o.size, o.etag) }
        return S3Client.isosOf(byPathKey, "").map { iso ->
            fun real(o: CloudObject?) = o?.let { byPath[it.key] }
            CloudIso(byPath[iso.key]!!, iso.name, real(iso.cover), real(iso.index))
        }
    }

    /** FEAT-014 — liste les fichiers sous [subfolder] (lien/ID Drive, chemin relatif au dossier configuré, ou vide). */
    override fun listFiles(subfolder: String, extensions: Set<String>): List<CloudFile> {
        val lower = extensions.map { it.lowercase(java.util.Locale.ROOT) }.toSet()
        val startId = resolveSubfolderId(subfolder)
        val out = ArrayList<CloudFile>()
        val queue = ArrayDeque(listOf(startId to ""))
        var folders = 0
        while (queue.isNotEmpty() && folders < MAX_FOLDERS) {
            val (id, path) = queue.removeFirst()
            folders++
            children(id).forEach { f ->
                val name = f.str("name") ?: return@forEach
                if (f.str("mimeType") == FOLDER) {
                    // FEAT-060 S8 : les dossiers des CD copiés ne sont pas des médias de DVD
                    if (path.count { it == '/' } < MAX_DEPTH && !CdFiles.isInCd("$path$name/")) queue += f.str("id")!! to "$path$name/"
                } else {
                    val size = f.str("size")?.toLongOrNull() ?: return@forEach
                    if (size <= 0) return@forEach
                    val ext = name.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT)
                    if (ext in lower) {
                        out += CloudFile(f.str("id")!!, "$path$name", size, f.str("md5Checksum") ?: f.str("modifiedTime"))
                    }
                }
            }
        }
        return out.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.path })
    }

    /** FEAT-014 — télécharge [file] en flux dans [dest] (tampon 64 Kio, renouvellement 401 automatique). */
    override fun downloadTo(file: CloudFile, dest: File, maxBytes: Long) {
        withAuthRetry { bearer ->
            val c = open(mediaUrl(file.key), bearer, "GET", readTimeout = maxOf(timeoutMs, UPLOAD_TIMEOUT_MS))
            try {
                val code = responseCode(c)
                if (code !in 200..299) throw failure(code, errorBody(c))
                val len = c.getHeaderField("Content-Length")?.toLongOrNull()
                if (len != null && len > maxBytes) throw DriveException(DriveException.Kind.OTHER, 200, null, "fichier trop gros : $len octets")
                dest.parentFile?.mkdirs()
                val buf = ByteArray(64 * 1024)
                var total = 0L
                c.inputStream.use { input ->
                    dest.outputStream().use { out ->
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            total += n
                            if (total > maxBytes) throw DriveException(DriveException.Kind.OTHER, 200, null, "fichier trop gros")
                            out.write(buf, 0, n)
                        }
                    }
                }
            } finally { c.disconnect() }
        }
    }

    fun resolveSubfolderId(subfolder: String): String {
        val f = subfolder.trim()
        if (f.isEmpty() || f == "/") return folderId()
        FOLDER_LINK.find(f)?.let { return it.groupValues[1] }
        if (ID.matches(f)) return f
        val base = folderId()
        return f.trim('/').split('/').filter { it.isNotBlank() }.fold(base) { parent, name ->
            val q = "'$parent' in parents and name = '${escapeQuery(name)}' and mimeType = '$FOLDER' and trashed = false"
            files(q, null).first.firstOrNull()?.str("id")
                ?: throw DriveException(DriveException.Kind.NOT_FOUND, 404, "notFound", "dossier introuvable : $name")
        }
    }

    override fun get(key: String, maxBytes: Long): ByteArray = request(mediaUrl(key)) { c ->
        val len = c.getHeaderField("Content-Length")?.toLongOrNull()
        if (len != null && len > maxBytes) throw DriveException(DriveException.Kind.OTHER, 200, null, "fichier trop gros : $len octets")
        c.inputStream.use { readUpTo(it, (maxBytes + 1).toInt()) }.also {
            if (it.size > maxBytes) throw DriveException(DriveException.Kind.OTHER, 200, null, "fichier trop gros")
        }
    }

    // --- envoi reprenable (Drive API v3 uploadType=resumable) ------------------------------------------------

    /** État d'une session d'envoi reprenable Google Drive. */
    sealed class UploadStatus {
        /** Envoi en cours : [receivedBytes] octets déjà reçus par Google (HTTP 308). */
        data class Incomplete(val receivedBytes: Long) : UploadStatus()
        /** Envoi terminé : fichier créé ou remplacé (HTTP 200/201). */
        data class Complete(val file: CloudObject) : UploadStatus()
        /** Session expirée ou abandonnée (HTTP 404/410) : repartir à zéro. */
        data object Gone : UploadStatus()
    }

    /** Cherche un fichier (non dossier, non supprimé) par nom exact directement dans [folderId]. */
    fun findInFolder(folderId: String, name: String): CloudObject? {
        val q = "'$folderId' in parents and name = '${escapeQuery(name)}' and mimeType != '$FOLDER' and trashed = false"
        val f = files(q, null).first.firstOrNull() ?: return null
        val id = f.str("id") ?: return null
        val size = f.str("size")?.toLongOrNull() ?: 0L
        return CloudObject(id, size, f.str("md5Checksum") ?: f.str("modifiedTime"))
    }

    /**
     * Démarre une session d'envoi reprenable (création dans [folderId], ou remplacement de [existingFileId] via
     * `X-HTTP-Method-Override: PATCH` pour compatibilité JVM / Android 6). Renvoie l'URI de session (`Location`).
     */
    fun startResumableUpload(
        folderId: String,
        name: String,
        totalBytes: Long,
        contentType: String = "application/octet-stream",
        existingFileId: String? = null,
        properties: Map<String, String> = emptyMap(),
    ): String {
        val fields = enc("id,name,size,md5Checksum,modifiedTime")
        val url = if (existingFileId == null) "$api/upload/drive/v3/files?uploadType=resumable&fields=$fields"
                  else "$api/upload/drive/v3/files/${enc(existingFileId)}?uploadType=resumable&fields=$fields"
        val props = if (properties.isEmpty()) "" else ""","properties":""" + jsonMap(properties)
        val meta = if (existingFileId == null) """{"name":${jsonStr(name)},"parents":[${jsonStr(folderId)}]$props}"""
                   else """{"name":${jsonStr(name)}$props}"""
        val body = meta.toByteArray(Charsets.UTF_8)
        return withAuthRetry { bearer ->
            val c = open(url, bearer, "POST", readTimeout = timeoutMs)
            try {
                if (existingFileId != null) c.setRequestProperty("X-HTTP-Method-Override", "PATCH")
                c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                c.setRequestProperty("X-Upload-Content-Type", contentType)
                c.setRequestProperty("X-Upload-Content-Length", totalBytes.toString())
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                try { c.outputStream.use { it.write(body) } } catch (e: IOException) { throw network(e) }
                val code = responseCode(c)
                if (code !in 200..299) throw failure(code, errorBody(c))
                c.getHeaderField("Location")
                    ?: throw DriveException(DriveException.Kind.OTHER, code, null, "Location absente")
            } finally { c.disconnect() }
        }
    }

    /**
     * Envoie un bloc [[startByte], [startByte] + [data].size - 1] sur [totalBytes] vers [sessionUri].
     * Taille recommandée : multiple de 256 Kio (sauf le dernier bloc).
     */
    fun uploadChunk(sessionUri: String, startByte: Long, data: ByteArray, totalBytes: Long): UploadStatus {
        val endByte = startByte + data.size - 1
        val rt = if (data.size > 1_000_000) maxOf(timeoutMs, UPLOAD_TIMEOUT_MS) else timeoutMs
        return withAuthRetry { bearer ->
            val c = open(sessionUri, bearer, "PUT", readTimeout = rt)
            try {
                c.instanceFollowRedirects = false
                c.setRequestProperty("Content-Range", "bytes $startByte-$endByte/$totalBytes")
                c.doOutput = true
                c.setFixedLengthStreamingMode(data.size)
                try { c.outputStream.use { it.write(data) } } catch (e: IOException) { throw network(e) }
                parseUploadResponse(c, fallbackReceived = endByte + 1)
            } finally { c.disconnect() }
        }
    }

    /** Interroge l'avancement d'une session d'envoi reprenable (reprise après coupure). */
    fun queryUploadStatus(sessionUri: String, totalBytes: Long): UploadStatus = withAuthRetry { bearer ->
        val c = open(sessionUri, bearer, "PUT", readTimeout = timeoutMs)
        try {
            c.instanceFollowRedirects = false
            c.setRequestProperty("Content-Range", "bytes */$totalBytes")
            c.doOutput = true
            c.setFixedLengthStreamingMode(0)
            try { c.outputStream.close() } catch (e: IOException) { throw network(e) }
            parseUploadResponse(c, fallbackReceived = 0L)
        } finally { c.disconnect() }
    }

    /** Abandonne une session d'envoi reprenable (annulation ou erreur définitive : aucun fichier visible). */
    fun abortResumableUpload(sessionUri: String) {
        withAuthRetry { bearer ->
            val c = open(sessionUri, bearer, "DELETE", readTimeout = timeoutMs)
            try {
                val code = responseCode(c)
                if (code !in 200..299 && code != 404 && code != 410 && code != 499) throw failure(code, errorBody(c))
            } finally { c.disconnect() }
        }
    }

    /** Envoie un petit fichier (ex. `.idx`) en une seule passe reprenable ; remplace [existingFileId] s'il existe. */
    fun uploadSmall(
        folderId: String,
        name: String,
        data: ByteArray,
        contentType: String,
        existingFileId: String? = null,
        properties: Map<String, String> = emptyMap(),
    ): CloudObject {
        val uri = startResumableUpload(folderId, name, data.size.toLong(), contentType, existingFileId, properties)
        val status = uploadChunk(uri, 0L, data, data.size.toLong())
        return (status as? UploadStatus.Complete)?.file
            ?: throw DriveException(DriveException.Kind.OTHER, null, null, "envoi incomplet")
    }

    // --- dossiers et propriétés (FEAT-060, copie de CD audio) ------------------------------------------------------

    /** Un fichier ou un dossier, avec son dossier parent et ses propriétés publiques. */
    data class Item(val id: String, val name: String, val parent: String?, val properties: Map<String, String>)

    fun findFolder(parent: String, name: String): String? =
        items("'$parent' in parents and name = '${escapeQuery(name)}' and mimeType = '$FOLDER' and trashed = false").firstOrNull()?.id

    /** Nom du dossier [id]. */
    fun folderName(id: String): String? = request("$api/drive/v3/files/${enc(id)}?fields=id,name,mimeType") { json(it) }.str("name")

    /** Sous-dossiers directs de [parent]. */
    fun folders(parent: String): List<Item> = items("'$parent' in parents and mimeType = '$FOLDER' and trashed = false")

    /** Fichiers (pas les dossiers) directement dans [parent]. */
    fun filesIn(parent: String): List<Item> = items("'$parent' in parents and mimeType != '$FOLDER' and trashed = false")

    fun isEmpty(folder: String): Boolean = items("'$folder' in parents and trashed = false").isEmpty()

    /** Fichiers nommés [name] dans l'un des dossiers [parents] : une requête pour [PARENTS_PER_QUERY] dossiers. */
    fun named(name: String, parents: List<String>): List<Item> = parents.chunked(PARENTS_PER_QUERY).flatMap { some ->
        items("(" + some.joinToString(" or ") { "'$it' in parents" } + ") and name = '${escapeQuery(name)}' and mimeType != '$FOLDER' and trashed = false")
    }

    /** Crée un dossier et renvoie son identifiant. */
    fun createFolder(parent: String, name: String): String {
        val body = """{"name":${jsonStr(name)},"mimeType":"$FOLDER","parents":[${jsonStr(parent)}]}""".toByteArray(Charsets.UTF_8)
        return withAuthRetry { bearer ->
            val c = open("$api/drive/v3/files?fields=id", bearer, "POST", readTimeout = timeoutMs)
            try {
                c.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                c.doOutput = true
                c.setFixedLengthStreamingMode(body.size)
                try { c.outputStream.use { it.write(body) } } catch (e: IOException) { throw network(e) }
                val code = responseCode(c)
                if (code !in 200..299) throw failure(code, errorBody(c))
                val o = try { json(c) } catch (e: IOException) { throw network(e) }
                o.str("id") ?: throw DriveException(DriveException.Kind.OTHER, code, null, "id absent")
            } finally { c.disconnect() }
        }
    }

    /** Efface définitivement un fichier ou un dossier ; déjà absent : rien. */
    fun delete(id: String) {
        withAuthRetry { bearer ->
            val c = open("$api/drive/v3/files/${enc(id)}", bearer, "DELETE", readTimeout = timeoutMs)
            try {
                val code = responseCode(c)
                if (code !in 200..299 && code != 404) throw failure(code, errorBody(c))
            } finally { c.disconnect() }
        }
    }

    private fun items(q: String): List<Item> {
        val all = ArrayList<Item>()
        var page: String? = null
        do {
            val (found, next) = files(q, page, "id,name,parents,properties")
            for (f in found) all += Item(
                f.str("id") ?: continue, f.str("name") ?: continue,
                (f["parents"] as? JsonArray)?.firstOrNull()?.jsonPrimitive?.contentOrNull,
                (f["properties"] as? JsonObject)?.mapValues { it.value.jsonPrimitive.contentOrNull.orEmpty() }.orEmpty())
            page = next
        } while (page != null)
        return all
    }

    private fun parseUploadResponse(c: HttpURLConnection, fallbackReceived: Long): UploadStatus {
        val code = responseCode(c)
        return when (code) {
            200, 201 -> {
                val o = try { json(c) } catch (e: IOException) { throw network(e) }
                val id = o.str("id") ?: throw DriveException(DriveException.Kind.OTHER, code, null, "id absent")
                val size = o.str("size")?.toLongOrNull() ?: 0L
                UploadStatus.Complete(CloudObject(id, size, o.str("md5Checksum") ?: o.str("modifiedTime")))
            }
            308 -> {
                val range = c.getHeaderField("Range")
                val received = range?.let { RANGE_END.find(it)?.groupValues?.get(1)?.toLongOrNull()?.plus(1) } ?: fallbackReceived
                UploadStatus.Incomplete(received)
            }
            404, 410 -> UploadStatus.Gone
            else -> throw failure(code, errorBody(c))
        }
    }

    // --- dossier ---------------------------------------------------------------------------------------------

    @Volatile private var resolved: Pair<String, String>? = null

    /** L'identifiant du dossier configuré (lien, identifiant ou chemin depuis « Mon Drive »). */
    fun folderId(): String {
        val f = config.folder.trim()
        resolved?.takeIf { it.first == f }?.let { return it.second }
        val id = when {
            f.isEmpty() || f == "/" -> "root"
            FOLDER_LINK.find(f) != null -> FOLDER_LINK.find(f)!!.groupValues[1]
            ID.matches(f) -> f
            else -> f.trim('/').split('/').filter { it.isNotBlank() }.fold("root") { parent, name ->
                val q = "'$parent' in parents and name = '${escapeQuery(name)}' " +
                    "and mimeType = '$FOLDER' and trashed = false"
                files(q, null).first.firstOrNull()?.str("id")
                    ?: throw DriveException(DriveException.Kind.NOT_FOUND, 404, "notFound", "dossier introuvable")
            }
        }
        if (id != "root" && (FOLDER_LINK.find(f) != null || ID.matches(f))) {
            // un identifiant donné : vérifier qu'il désigne bien un dossier lisible
            val meta = request("$api/drive/v3/files/${enc(id)}?fields=id,mimeType") { json(it) }
            if (meta.str("mimeType") != FOLDER) throw DriveException(DriveException.Kind.NOT_FOUND, 404, "notFolder", "pas un dossier")
        }
        resolved = f to id
        return id
    }

    private fun children(parent: String): List<JsonObject> {
        val all = ArrayList<JsonObject>()
        var page: String? = null
        do {
            val (files, next) = files("'$parent' in parents and trashed = false", page)
            all += files
            page = next
        } while (page != null)
        return all
    }

    private fun files(q: String, pageToken: String?, fields: String = "id,name,mimeType,size,md5Checksum,modifiedTime"): Pair<List<JsonObject>, String?> {
        val url = "$api/drive/v3/files?q=${enc(q)}&pageSize=$PAGE_SIZE&spaces=drive" +
            "&fields=${enc("nextPageToken,files($fields)")}" +
            (pageToken?.let { "&pageToken=${enc(it)}" } ?: "")
        val o = request(url) { json(it) }
        return (o["files"] as? JsonArray ?: JsonArray(emptyList())).map { it.jsonObject } to o.str("nextPageToken")
    }

    // --- HTTP ------------------------------------------------------------------------------------------------

    private fun mediaUrl(id: String) = "$api/drive/v3/files/${enc(id)}?alt=media"

    private fun <T> withAuthRetry(call: (String) -> T): T = try {
        call(token.get())
    } catch (e: DriveException) {
        if (e.httpCode != 401) throw e
        call(token.refresh())
    }

    private fun open(url: String, bearer: String, method: String, readTimeout: Int): HttpURLConnection {
        val c = try { HttpRoute.open(url) } catch (e: IOException) { throw network(e) }
        c.requestMethod = method
        c.connectTimeout = connectTimeoutMs
        c.readTimeout = readTimeout
        c.setRequestProperty("Authorization", "Bearer $bearer")
        return c
    }

    private fun responseCode(c: HttpURLConnection): Int = try { c.responseCode } catch (e: IOException) { throw network(e) }

    private fun errorBody(c: HttpURLConnection): ByteArray? = runCatching { c.errorStream?.use { readUpTo(it, 8192) } }.getOrNull()

    /** Une requête GET authentifiée ; 401 → jeton renouvelé une fois. */
    private fun <T> request(url: String, body: (HttpURLConnection) -> T): T = withAuthRetry { bearer ->
        val c = try { HttpConnect.open(connectAttempts) { open(url, bearer, "GET", readTimeout = timeoutMs) } } catch (e: IOException) { throw network(e) }
        try {
            val code = responseCode(c)
            if (code !in 200..299) throw failure(code, errorBody(c))
            try { body(c) } catch (e: DriveException) { throw e } catch (e: IOException) { throw network(e) }
        } finally {
            c.disconnect()
        }
    }

    private fun json(c: HttpURLConnection): JsonObject =
        JSON.parseToJsonElement(c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8)).jsonObject

    companion object {
        const val FOLDER = "application/vnd.google-apps.folder"
        /** Portée OAuth demandée par l'appli : lecture seule de tout le Drive (les ISO existants). */
        const val SCOPE = "https://www.googleapis.com/auth/drive.readonly"
        /** Portée OAuth en écriture : copie d'un DVD vers le dossier Drive configuré. */
        const val SCOPE_WRITE = "https://www.googleapis.com/auth/drive"
        private const val UPLOAD_TIMEOUT_MS = 120_000
        private const val PAGE_SIZE = 1000
        private const val PARENTS_PER_QUERY = 30
        /** Les blocs d'un envoi reprenable sont des multiples de cette taille (sauf le dernier). */
        const val UPLOAD_UNIT = 256 * 1024
        /** Garde-fous d'un « Mon Drive » entier : au plus tant de dossiers parcourus, à cette profondeur. */
        const val MAX_FOLDERS = 500
        const val MAX_DEPTH = 8
        private val FOLDER_LINK = Regex("""/folders/([A-Za-z0-9_-]{10,})""")
        private val ID = Regex("""^[A-Za-z0-9_-]{25,}$""")
        private val RANGE_END = Regex("""bytes=\d+-(\d+)""")
        private val JSON = Json { ignoreUnknownKeys = true }

        /** Raisons 403/429 de Drive qui sont des quotas (S5) ; les autres 403 : droits du compte (S4). */
        val QUOTA_REASONS = setOf("userRateLimitExceeded", "rateLimitExceeded", "downloadQuotaExceeded", "quotaExceeded",
                                  "dailyLimitExceeded", "sharingRateLimitExceeded", "dailyLimitExceededUnreg")
        /** Raisons 403 de Drive indiquant un espace de stockage plein. */
        val NO_SPACE_REASONS = setOf("storageQuotaExceeded")

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        private fun escapeQuery(s: String) = s.replace("\\", "\\\\").replace("'", "\\'")
        private fun jsonMap(m: Map<String, String>) = m.entries.joinToString(",", "{", "}") { "${jsonStr(it.key)}:${jsonStr(it.value)}" }
        private fun jsonStr(s: String) = kotlinx.serialization.json.JsonPrimitive(s).toString()

        private fun JsonObject.str(k: String) = (this[k] as? kotlinx.serialization.json.JsonPrimitive)?.contentOrNull

        /** La raison d'une réponse d'erreur de Google (`error.errors[0].reason`, sinon `error.status`). */
        internal fun reasonOf(body: ByteArray?): String? = runCatching {
            val e = JSON.parseToJsonElement(body!!.toString(Charsets.UTF_8)).jsonObject["error"]!!.jsonObject
            e["errors"]?.jsonArray?.firstOrNull()?.jsonObject?.get("reason")?.jsonPrimitive?.contentOrNull
                ?: e["status"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()

        /** Code HTTP + corps → cause visible (S4, S5). Le message ne contient ni jeton ni URL. */
        fun failure(code: Int, body: ByteArray?): DriveException {
            val reason = reasonOf(body)
            val kind = when {
                code == 507 || reason in NO_SPACE_REASONS -> DriveException.Kind.NO_SPACE
                code == 429 || reason in QUOTA_REASONS -> DriveException.Kind.QUOTA
                code == 401 || code == 403 -> DriveException.Kind.AUTH
                code == 404 -> DriveException.Kind.NOT_FOUND
                else -> DriveException.Kind.OTHER
            }
            return DriveException(kind, code, reason, "HTTP $code" + (reason?.let { " ($it)" } ?: ""))
        }

        private fun network(e: IOException) = DriveException(DriveException.Kind.NETWORK, null, null,
            when (e) {
                is UnknownHostException -> "hôte inconnu"
                is SocketTimeoutException -> "pas de réponse"
                else -> e.javaClass.simpleName
            }, e)
    }
}
