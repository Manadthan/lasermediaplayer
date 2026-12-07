package io.github.manadthan.lmpplus.stream

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * FEAT-005 — serveur HTTP local (127.0.0.1 seulement) qui présente l'ISO distant à VLC comme un fichier HTTP à plages
 * ([url]) : VLC (accès `http`, démuxeur dvdnav) le lit comme FEAT-003 lisait S3, mais chaque octet passe par
 * [CachedSource] (blocs bornés, cache, lecture anticipée). L'en-tête d'authentification de la source (Drive) reste dans
 * [CachedSource] : VLC ne le voit jamais.
 *
 * Dès [start], les plages [urgent] puis [head] (tête de l'index, FEAT-004) sont demandées en arrière-plan (S1).
 * `GET /stats` rend les compteurs (JSON) pour le banc du labo. Le corps d'une réponse est écrit au fil de la lecture :
 * quand VLC cesse de lire, le serveur cesse d'aller chercher des blocs.
 */
class LocalIsoServer(
    private val source: CachedSource,
    private val head: List<SectorRange> = emptyList(),
    port: Int = 0,
    /** Plages prioritaires du 1er menu (`DvdIndex.menuCritical`). */
    private val urgent: List<SectorRange> = emptyList(),
    /** FEAT-005b : blocs des débuts de chapitres (`DvdIndex.chapterBlocks`), préchargés après la tête. */
    private val chapters: List<Long> = emptyList(),
    /** FEAT-006a2 S7 : réseau perdu → lectures refaites pendant 30 s ([LinkWatch]) ; null : erreur tout de suite. */
    private val link: LinkWatch? = null,
) : Closeable {
    // IPv4 127.0.0.1 explicite : sur Android (libcore), InetAddress.getLoopbackAddress() rend ::1 (IPv6),
    // alors que [url] donne http://127.0.0.1:<port>/disc.iso à libVLC (ECONNREFUSED immédiat).
    private val server = ServerSocket(port, 16, LOOPBACK_V4)
    private val started = AtomicBoolean(false)
    private val closed = AtomicBoolean(false)
    private val clients = HashSet<Socket>()
    val servedBytes = AtomicLong()
    val connections = AtomicLong()

    val port: Int get() = server.localPort
    internal val bindAddress: InetAddress get() = server.inetAddress
    val url: String get() = "http://127.0.0.1:$port/disc.iso"

    /**
     * Démarre le serveur. Le menu ([urgent], puis [head]) est demandé tout de suite : l'appli démarre le serveur quand
     * l'utilisateur ouvre l'ISO, VLC arrive quelques centaines de ms plus tard (S1).
     */
    fun start(): LocalIsoServer {
        if (started.compareAndSet(false, true) && (head.isNotEmpty() || chapters.isNotEmpty())) source.prefetch(head, urgent, chapters)
        Thread({
            while (!closed.get()) {
                val s = try { server.accept() } catch (_: IOException) { break }
                connections.incrementAndGet()
                synchronized(clients) { if (closed.get()) { s.close(); break }; clients += s }
                Thread({
                    try { s.use { serve(it) } } finally { synchronized(clients) { clients -= s } }
                }, "plus-stream-http").apply { isDaemon = true }.start()
            }
        }, "plus-stream-accept").apply { isDaemon = true }.start()
        return this
    }

    private fun serve(s: Socket) {
        s.tcpNoDelay = true
        s.sendBufferSize = 64 * 1024                      // peu d'octets d'avance dans le noyau : VLC mène la lecture
        val input = BufferedInputStream(s.getInputStream())
        val out = s.getOutputStream()
        try {
            while (!closed.get()) {
                val req = readRequest(input) ?: return
                val keep = handle(req, out)
                if (!keep || req.headers["connection"]?.equals("close", true) == true) return
            }
        } catch (e: IOException) {
            // VLC a fermé la connexion (saut) ou la source est muette (S7) : la réponse s'arrête, VLC voit l'erreur
            if (System.getenv("LMP_STREAM_DEBUG") != null) System.err.println("connexion terminée : ${e.message}")
        }
    }

    private class Request(val method: String, val path: String, val headers: Map<String, String>)

    private fun readRequest(input: InputStream): Request? {
        val buf = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val c = input.read()
            if (c < 0) return null
            buf.write(c)
            last4 = (last4 shl 8) or c
            if (last4 == 0x0D0A0D0A) break
            if (buf.size() > 16 * 1024) throw IOException("en-têtes trop longs")
        }
        val lines = String(buf.toByteArray(), Charsets.ISO_8859_1).split("\r\n").filter { it.isNotEmpty() }
        val parts = lines.firstOrNull()?.split(" ") ?: return null
        if (parts.size < 2) return null
        val headers = lines.drop(1).mapNotNull { l ->
            val i = l.indexOf(':'); if (i <= 0) null else l.substring(0, i).trim().lowercase() to l.substring(i + 1).trim()
        }.toMap()
        return Request(parts[0], parts[1], headers)
    }

    /** Répond ; renvoie false si la connexion doit être fermée. */
    private fun handle(req: Request, out: OutputStream): Boolean {
        if (req.path.startsWith("/stats")) {
            val body = source.statsJson().removeSuffix("}") +
                ""","served_bytes":${servedBytes.get()},"connections":${connections.get()}}"""
            send(out, "200 OK", listOf("Content-Type: application/json"), body.toByteArray())
            return true
        }
        if (req.method != "GET" && req.method != "HEAD") {
            send(out, "405 Method Not Allowed", listOf("Allow: GET, HEAD"), ByteArray(0)); return true
        }
        val size = source.size
        var start = 0L
        var end = size - 1
        val range = req.headers["range"]
        if (range != null) {
            val m = Regex("""bytes=(\d*)-(\d*)""").find(range)
            if (m == null) { send(out, "416 Range Not Satisfiable", listOf("Content-Range: bytes */$size"), ByteArray(0)); return true }
            val (a, b) = m.destructured
            if (a.isEmpty()) start = maxOf(0, size - (b.toLongOrNull() ?: 0))
            else { start = a.toLong(); if (b.isNotEmpty()) end = minOf(b.toLong(), size - 1) }
            if (start >= size || start > end) {
                send(out, "416 Range Not Satisfiable", listOf("Content-Range: bytes */$size"), ByteArray(0)); return true
            }
        }
        val len = end - start + 1
        val headers = mutableListOf(
            "Content-Type: application/octet-stream", "Accept-Ranges: bytes", "Content-Length: $len",
        )
        if (range != null) headers += "Content-Range: bytes $start-$end/$size"
        out.write(statusLine(if (range != null) "206 Partial Content" else "200 OK", headers))
        if (req.method == "HEAD") { out.flush(); return true }
        var p = start
        while (p <= end) {
            val at = p
            // IOException (source muette) : connexion coupée, après les réessais de [link] (FEAT-006a2 S7)
            val (b, off, avail) = link?.guard({ closed.get() }) { source.chunk(at) } ?: source.chunk(at)
            // par morceaux de 128 Kio : le cache suit la progression de VLC dans le bloc (fenêtre doublée à mi-bloc)
            val n = minOf(avail.toLong(), end - p + 1, PIECE.toLong()).toInt()
            out.write(b, off, n)
            servedBytes.addAndGet(n.toLong())
            p += n
        }
        out.flush()
        return true
    }

    private fun statusLine(status: String, headers: List<String>) =
        (listOf("HTTP/1.1 $status", "Connection: keep-alive") + headers).joinToString("\r\n", postfix = "\r\n\r\n")
            .toByteArray(Charsets.ISO_8859_1)

    private fun send(out: OutputStream, status: String, headers: List<String>, body: ByteArray) {
        out.write(statusLine(status, headers + "Content-Length: ${body.size}"))
        out.write(body)
        out.flush()
    }

    /** Arrêt du serveur = fin de la lecture : la source est fermée aussi (FEAT-005b S3, requêtes en cours annulées). */
    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        server.close()
        // FEAT-006a1 S5 : les connexions gardées ouvertes (keep-alive) de VLC sont coupées, même servies du cache
        synchronized(clients) { clients.toList().also { clients.clear() } }.forEach { runCatching { it.close() } }
        source.close()
    }

    private companion object {
        const val PIECE = 128 * 1024
        val LOOPBACK_V4: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    }
}
