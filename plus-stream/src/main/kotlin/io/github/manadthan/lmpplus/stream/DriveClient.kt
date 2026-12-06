package io.github.manadthan.lmpplus.stream

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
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
) : RemoteStore {
    override val storeId: String get() = "drive"

    private val authorizer = object : HttpByteSource.Authorizer {
        override fun header() = "Bearer " + token.get()
        override fun refresh() { token.refresh() }
    }

    override fun rangeSource(iso: CloudIso): HttpByteSource =
        HttpByteSource(mediaUrl(iso.key), timeoutMs = timeoutMs, knownSize = iso.size, auth = authorizer, failure = ::failure)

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

    override fun get(key: String, maxBytes: Long): ByteArray = request(mediaUrl(key)) { c ->
        val len = c.getHeaderField("Content-Length")?.toLongOrNull()
        if (len != null && len > maxBytes) throw DriveException(DriveException.Kind.OTHER, 200, null, "fichier trop gros : $len octets")
        c.inputStream.use { readUpTo(it, (maxBytes + 1).toInt()) }.also {
            if (it.size > maxBytes) throw DriveException(DriveException.Kind.OTHER, 200, null, "fichier trop gros")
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
                val q = "'$parent' in parents and name = '${name.replace("\\", "\\\\").replace("'", "\\'")}' " +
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

    private fun files(q: String, pageToken: String?): Pair<List<JsonObject>, String?> {
        val url = "$api/drive/v3/files?q=${enc(q)}&pageSize=$PAGE_SIZE&spaces=drive" +
            "&fields=${enc("nextPageToken,files(id,name,mimeType,size,md5Checksum,modifiedTime)")}" +
            (pageToken?.let { "&pageToken=${enc(it)}" } ?: "")
        val o = request(url) { json(it) }
        return (o["files"] as? JsonArray ?: JsonArray(emptyList())).map { it.jsonObject } to o.str("nextPageToken")
    }

    // --- HTTP ------------------------------------------------------------------------------------------------

    private fun mediaUrl(id: String) = "$api/drive/v3/files/${enc(id)}?alt=media"

    /** Une requête GET authentifiée ; 401 → jeton renouvelé une fois. */
    private fun <T> request(url: String, body: (HttpURLConnection) -> T): T = try {
        requestOnce(url, token.get(), body)
    } catch (e: DriveException) {
        if (e.httpCode != 401) throw e
        requestOnce(url, token.refresh(), body)
    }

    private fun <T> requestOnce(url: String, bearer: String, body: (HttpURLConnection) -> T): T {
        val c = try { URL(url).openConnection() as HttpURLConnection } catch (e: IOException) { throw network(e) }
        try {
            c.connectTimeout = timeoutMs
            c.readTimeout = timeoutMs
            c.setRequestProperty("Authorization", "Bearer $bearer")
            val code = try { c.responseCode } catch (e: IOException) { throw network(e) }
            if (code !in 200..299) throw failure(code, runCatching { c.errorStream?.use { readUpTo(it, 8192) } }.getOrNull())
            return try { body(c) } catch (e: DriveException) { throw e } catch (e: IOException) { throw network(e) }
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
        private const val PAGE_SIZE = 1000
        /** Garde-fous d'un « Mon Drive » entier : au plus tant de dossiers parcourus, à cette profondeur. */
        const val MAX_FOLDERS = 500
        const val MAX_DEPTH = 8
        private val FOLDER_LINK = Regex("""/folders/([A-Za-z0-9_-]{10,})""")
        private val ID = Regex("""^[A-Za-z0-9_-]{25,}$""")
        private val JSON = Json { ignoreUnknownKeys = true }

        /** Raisons 403/429 de Drive qui sont des quotas (S5) ; les autres 403 : droits du compte (S4). */
        val QUOTA_REASONS = setOf("userRateLimitExceeded", "rateLimitExceeded", "downloadQuotaExceeded", "quotaExceeded",
                                  "dailyLimitExceeded", "sharingRateLimitExceeded", "dailyLimitExceededUnreg")

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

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
