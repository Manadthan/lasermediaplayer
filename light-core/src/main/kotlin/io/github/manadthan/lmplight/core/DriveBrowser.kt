package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.HttpRoute
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.GoogleToken
import io.github.manadthan.lmpplus.stream.HttpConnect
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URLEncoder
import java.net.UnknownHostException
import java.time.Instant

/** Un dossier Google Drive. */
data class DriveFolder(val id: String, val name: String)

/**
 * FEAT-030a Q4 — navigation dans les dossiers de Google Drive (racine → sous-dossiers), lecture seule. Les ISO d'un
 * dossier choisi sont listés par [DriveClient.listIsos] (plus-stream, inchangé). Le jeton n'est jamais journalisé.
 */
class DriveBrowser(
    private val token: GoogleToken,
    private val api: String = "https://www.googleapis.com",
    private val timeoutMs: Int = 15_000,
    /** FEAT-030d (correction 1) : délai de connexion court et un nouvel essai (adresse injoignable → bascule ≤ 5 s). */
    private val connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
    private val connectAttempts: Int = CONNECT_ATTEMPTS,
) {
    /** Sous-dossiers de [parent] (`root` = Mon Drive), triés par nom. */
    fun folders(parent: String = "root"): List<DriveFolder> {
        val out = ArrayList<DriveFolder>()
        var page: String? = null
        do {
            val q = "'${parent.replace("'", "\\'")}' in parents and mimeType = '${DriveClient.FOLDER}' and trashed = false"
            val url = "$api/drive/v3/files?q=${enc(q)}&pageSize=1000&spaces=drive&orderBy=name" +
                "&fields=${enc("nextPageToken,files(id,name)")}" + (page?.let { "&pageToken=${enc(it)}" } ?: "")
            val o = get(url)
            o["files"]?.jsonArray?.forEach { f ->
                val m = f.jsonObject
                val id = m.str("id"); val name = m.str("name")
                if (id != null && name != null) out += DriveFolder(id, name)
            }
            page = o.str("nextPageToken")
        } while (page != null)
        return out.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
    }

    /**
     * FEAT-030d — contenu d'un dossier (paginé) : sous-dossiers et fichiers qui ont une taille (pas les documents Google),
     * comme `DriveClient.listIsos` ; pour [DriveTree].
     */
    fun children(parent: String): Pair<List<DriveFolder>, List<Pair<String, DriveEntry>>> {
        val subs = ArrayList<DriveFolder>()
        val files = ArrayList<Pair<String, DriveEntry>>()
        var page: String? = null
        do {
            val q = "'${parent.replace("'", "\\'")}' in parents and trashed = false"
            val url = "$api/drive/v3/files?q=${enc(q)}&pageSize=1000&spaces=drive" +
                "&fields=${enc("nextPageToken,files(id,name,mimeType,size,md5Checksum,modifiedTime,createdTime,properties)")}" +
                (page?.let { "&pageToken=${enc(it)}" } ?: "")
            val o = get(url)
            o["files"]?.jsonArray?.forEach { f ->
                val m = f.jsonObject
                val id = m.str("id") ?: return@forEach
                val name = m.str("name") ?: return@forEach
                if (m.str("mimeType") == DriveClient.FOLDER) subs += DriveFolder(id, name)
                else {
                    val size = m.str("size")?.toLongOrNull() ?: return@forEach
                    files += name to DriveEntry(id, name, size, m.str("md5Checksum") ?: m.str("modifiedTime"),
                        m.str("createdTime")?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() },
                        (m["properties"] as? JsonObject)?.str("discId"))
                }
            }
            page = o.str("nextPageToken")
        } while (page != null)
        return subs to files
    }

    private fun get(url: String): JsonObject = try { getOnce(url, token.get()) } catch (e: DriveException) {
        if (e.httpCode != 401) throw e
        getOnce(url, token.refresh())
    }

    private fun getOnce(url: String, bearer: String): JsonObject {
        val c = try {
            HttpConnect.open(connectAttempts) {
                HttpRoute.open(url).apply {
                    connectTimeout = connectTimeoutMs
                    readTimeout = timeoutMs
                    setRequestProperty("Authorization", "Bearer $bearer")
                }
            }
        } catch (e: IOException) { throw network(e) }
        try {
            val code = try { c.responseCode } catch (e: IOException) { throw network(e) }
            if (code !in 200..299) throw DriveClient.failure(code, runCatching { c.errorStream?.use { it.readBytes() } }.getOrNull())
            val text = try { c.inputStream.use { it.readBytes() }.toString(Charsets.UTF_8) } catch (e: IOException) { throw network(e) }
            return JSON.parseToJsonElement(text).jsonObject
        } finally { c.disconnect() }
    }

    companion object {
        /** FEAT-030d / 030b (retour Tab S3 : adresses IPv6 injoignables au démarrage) : connexion 2 s, 2 essais. */
        const val CONNECT_TIMEOUT_MS = 2_000
        const val CONNECT_ATTEMPTS = 2
        private val JSON = Json { ignoreUnknownKeys = true }
        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8").replace("+", "%20")
        private fun JsonObject.str(k: String) = (this[k] as? JsonPrimitive)?.contentOrNull
        private fun network(e: IOException) = DriveException(DriveException.Kind.NETWORK, null, null,
            when (e) { is UnknownHostException -> "hôte inconnu"; is SocketTimeoutException -> "pas de réponse"; else -> e.javaClass.simpleName }, e)

        /** S4 — message montré pour une erreur de Drive ou du réseau (cause visible, jamais de jeton ni d'URL). */
        fun message(e: Throwable): String = when (e) {
            is DriveException -> when (e.kind) {
                DriveException.Kind.AUTH -> "Accès Google refusé (${e.message}) : reconnecter le compte."
                DriveException.Kind.QUOTA -> "Quota Google Drive atteint (${e.message}) : réessayer plus tard."
                DriveException.Kind.NOT_FOUND -> "Introuvable sur Google Drive (${e.message})."
                DriveException.Kind.NETWORK -> "Réseau indisponible (${e.message})."
                else -> "Erreur Google Drive (${e.message})."
            }
            is UnknownHostException, is SocketTimeoutException, is java.net.ConnectException -> "Réseau indisponible (${e.javaClass.simpleName})."
            is DiscException -> "ISO illisible : ${e.message}"
            else -> "Erreur : ${e.message ?: e.javaClass.simpleName}"
        }
    }
}
