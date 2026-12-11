package io.github.manadthan.lmpplus.update

import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * FEAT-017 — accès HTTPS de la mise à jour : liste des releases (API GitHub, sans jeton), `.sha256`, APK.
 * GitHub redirige les fichiers vers `objects.githubusercontent.com` / `release-assets.githubusercontent.com` :
 * `HttpURLConnection` suit les redirections https → https.
 */
class UpdateHttp(private val userAgent: String = "LaserMediaPlayerPlus-update") {

    /** Annulation demandée pendant [download]. */
    class Cancelled : InterruptedIOException("mise à jour annulée")

    @Throws(IOException::class)
    fun text(url: String, maxBytes: Int = 4 * 1024 * 1024): String {
        val c = open(url)
        try {
            val code = c.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code pour $url")
            val bytes = c.inputStream.use { input ->
                val out = java.io.ByteArrayOutputStream()
                val buf = ByteArray(16 * 1024)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > maxBytes) throw IOException("réponse trop longue : $url")
                }
                out.toByteArray()
            }
            return String(bytes, Charsets.UTF_8)
        } finally {
            c.disconnect()
        }
    }

    /**
     * Télécharge [url] dans [dest] (écrasé). [progress] reçoit (octets reçus, total ou -1) ; [cancelled] est lu
     * entre deux blocs. Le fichier partiel est supprimé en cas d'erreur ou d'annulation.
     */
    @Throws(IOException::class)
    fun download(url: String, dest: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean) {
        dest.parentFile?.mkdirs()
        var ok = false
        val c = open(url)
        try {
            val code = c.responseCode
            if (code != HttpURLConnection.HTTP_OK) throw IOException("HTTP $code pour $url")
            val total = c.contentLength.toLong()
            var done = 0L
            c.inputStream.use { input ->
                dest.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        if (cancelled()) throw Cancelled()
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        progress(done, total)
                    }
                }
            }
            if (total >= 0 && done != total) throw IOException("téléchargement incomplet : $done / $total octets")
            ok = true
        } finally {
            c.disconnect()
            if (!ok) dest.delete()
        }
    }

    private fun open(url: String): HttpURLConnection {
        require(url.startsWith("https://")) { "HTTPS seulement : $url" }
        return (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15_000
            readTimeout = 30_000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", userAgent)
            if (url.startsWith("https://api.github.com/")) setRequestProperty("Accept", "application/vnd.github+json")
        }
    }
}
