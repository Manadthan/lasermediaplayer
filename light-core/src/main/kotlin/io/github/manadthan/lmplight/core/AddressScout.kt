package io.github.manadthan.lmplight.core

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.HttpURLConnection
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.util.Locale
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * FEAT-054 lot A — évite les adresses IPv6 muettes de Google. `HttpURLConnection` essaie les adresses d'un serveur l'une
 * après l'autre (8 adresses IPv6 × 2 s = 16 s au premier accès sur Tab S3) et ne permet pas d'en choisir une.
 *
 * Avant la première connexion à un serveur, les deux familles sont sondées en parallèle (simple ouverture TCP). Si IPv4
 * répond et pas IPv6, les connexions passent par un relais local (tunnel `CONNECT` sur 127.0.0.1) qui ouvre directement
 * une adresse IPv4 : le chiffrement et la vérification du certificat restent de bout en bout, entre Android et Google.
 * Dans tous les autres cas (IPv6 répond, une seule famille, aucune réponse) : connexion directe, comme avant.
 *
 * Le choix est gardé jusqu'au changement de réseau ([network]) ou à un échec du relais.
 */
class AddressScout(
    private val log: (String) -> Unit = {},
    /** Serveurs concernés : le relais refuse tous les autres. */
    private val allowed: (host: String, port: Int) -> Boolean = ::isGoogle,
    private val resolve: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val connect: (InetAddress, Int, Int) -> Socket = ::tcp,
    /** Empreinte du réseau en cours : l'adresse locale utilisée pour sortir (aucun paquet envoyé). */
    private val network: () -> String = ::localAddress,
) {
    private class Choice(val network: String, val relayTo: List<InetAddress>)
    private class Slot { @Volatile var choice: Choice? = null }

    private val slots = HashMap<String, Slot>()
    private var server: ServerSocket? = null

    fun open(url: URL): HttpURLConnection {
        val port = if (url.port > 0) url.port else url.defaultPort
        val relayed = url.protocol == "https" && allowed(url.host, port) && relayAddresses(url.host, port).isNotEmpty()
        val proxy = if (relayed) runCatching { Proxy(Proxy.Type.HTTP, InetSocketAddress(LOOPBACK, relayPort())) }.getOrNull() else null
        return (if (proxy != null) url.openConnection(proxy) else url.openConnection()) as HttpURLConnection
    }

    /** Sonde d'avance (démarrage de l'appli), sur le fil appelant. */
    fun warm(host: String) { if (allowed(host, 443)) relayAddresses(host, 443) }

    /** Adresses IPv4 à utiliser par le relais ; vide = connexion directe. Les appels simultanés partagent une sonde. */
    fun relayAddresses(host: String, port: Int): List<InetAddress> {
        val slot = synchronized(slots) { slots.getOrPut("$host:$port") { Slot() } }
        slot.current()?.let { return it.relayTo }
        synchronized(slot) {
            slot.current()?.let { return it.relayTo }
            slot.choice = null
            val c = runCatching { probe(host, port) }.getOrNull() ?: return emptyList()   // pas de réseau : l'erreur viendra d'Android
            slot.choice = c
            return c.relayTo
        }
    }

    private fun Slot.current(): Choice? = choice?.takeIf { it.network == network() }

    private fun probe(host: String, port: Int): Choice? {
        val t0 = System.nanoTime()
        fun ms() = (System.nanoTime() - t0) / 1_000_000
        val all = resolve(host)
        val v6 = all.filterIsInstance<Inet6Address>()
        val v4 = all.filterIsInstance<Inet4Address>()
        if (v6.isEmpty() || v4.isEmpty()) {
            if (all.isEmpty()) return null
            report(host, v6.size, v4.size, if (v6.isEmpty()) "IPv4" else "IPv6", 0, ms())
            return Choice(network(), emptyList())
        }
        val answers = LinkedBlockingQueue<Pair<InetAddress, Boolean>>()
        val tried = v6.take(PER_FAMILY) + v4.take(PER_FAMILY)
        for (a in tried) thread(isDaemon = true, name = "LmpLight-sonde") {
            val ok = try { connect(a, port, if (a is Inet6Address) PROBE_MS else PROBE4_MS).close(); true } catch (e: Exception) { false }
            answers += a to ok
        }
        var deadline = PROBE_MS.toLong()
        var good4: InetAddress? = null
        var took4 = 0L
        var failed = 0; var failed6 = 0; var left = tried.size
        while (left > 0 && failed6 < v6.take(PER_FAMILY).size) {
            val (a, ok) = answers.poll((deadline - ms()).coerceAtLeast(0), TimeUnit.MILLISECONDS) ?: break
            left--
            if (!ok) { failed++; if (a is Inet6Address) failed6++; continue }
            if (a is Inet6Address) {
                report(host, v6.size, v4.size, "IPv6", failed, ms())
                return Choice(network(), emptyList())
            }
            if (good4 == null) { good4 = a; took4 = ms(); deadline = minOf(deadline, ms() * 3 + GRACE_MS) }
        }
        // IPv6 refusé ou muet : laisser à IPv4 le temps de répondre (Wi-Fi qui se réveille au démarrage)
        deadline = PROBE4_MS.toLong()
        while (good4 == null && left > 0) {
            val (a, ok) = answers.poll((deadline - ms()).coerceAtLeast(0), TimeUnit.MILLISECONDS) ?: break
            left--
            if (ok && a is Inet4Address) { good4 = a; took4 = ms() } else failed++
        }
        val first = good4
        if (first == null) {
            report(host, v6.size, v4.size, "aucun", tried.size, ms())
            return null                                      // rien n'est retenu : nouvelle sonde à la prochaine connexion
        }
        report(host, v6.size, v4.size, "IPv4 (relais, réponse en $took4 ms)", tried.count { it is Inet6Address }, ms())
        return Choice(network(), listOf(first) + (v4 - first))
    }

    private fun report(host: String, v6: Int, v4: Int, kept: String, failed: Int, ms: Long) =
        log(String.format(Locale.ROOT, "Réseau adresses %s IPv6=%d IPv4=%d retenu=%s sans_réponse=%d en %d ms", host, v6, v4, kept, failed, ms))

    // --- relais ---------------------------------------------------------------------------------------------------

    @Synchronized fun relayPort(): Int {
        server?.takeIf { !it.isClosed }?.let { return it.localPort }
        val s = ServerSocket(0, 32, LOOPBACK)
        server = s
        thread(isDaemon = true, name = "LmpLight-relais") {
            try {
                while (true) { val c = s.accept(); thread(isDaemon = true, name = "LmpLight-tunnel") { serve(c) } }
            } catch (e: IOException) { runCatching { s.close() } }      // rouvert à la prochaine connexion
        }
        return s.localPort
    }

    private fun serve(client: Socket) {
        var upstream: Socket? = null
        try {
            client.tcpNoDelay = true
            client.soTimeout = HEAD_TIMEOUT_MS
            val input = client.getInputStream()
            val target = readHead(input)
            val host = target?.substringBeforeLast(':').orEmpty()
            val port = target?.substringAfterLast(':')?.toIntOrNull() ?: 0
            if (!allowed(host, port)) { answer(client, "403 Forbidden"); return }
            upstream = dial(host, port)
            if (upstream == null) {
                synchronized(slots) { slots["$host:$port"] }?.choice = null
                answer(client, "502 Bad Gateway"); return
            }
            upstream.tcpNoDelay = true
            client.soTimeout = 0
            answer(client, "200 Connection established")
            val up = upstream
            val back = thread(isDaemon = true, name = "LmpLight-tunnel") {
                runCatching { pump(up.getInputStream(), client.getOutputStream()); client.shutdownOutput() }
                    .onFailure { runCatching { client.close() } }
            }
            runCatching { pump(input, up.getOutputStream()) }
            up.close()                                        // le lecteur a fermé (fin ou saut) : plus rien à recevoir
            back.join()
        } catch (e: IOException) {
            // connexion abandonnée par un des deux côtés
        } finally {
            runCatching { upstream?.close() }
            runCatching { client.close() }
        }
    }

    private fun dial(host: String, port: Int): Socket? {
        for (a in relayAddresses(host, port).take(DIAL_MAX)) {
            try { return connect(a, port, DriveBrowser.CONNECT_TIMEOUT_MS) } catch (e: IOException) { /* adresse suivante */ }
        }
        return null
    }

    /** Première ligne `CONNECT serveur:port …` ; les en-têtes sont lus octet par octet pour ne rien prendre du tunnel. */
    private fun readHead(input: InputStream): String? {
        val sb = StringBuilder()
        while (!sb.endsWith("\r\n\r\n")) {
            val b = input.read()
            if (b < 0 || sb.length > HEAD_MAX) return null
            sb.append(b.toChar())
        }
        val first = sb.substring(0, sb.indexOf("\r\n")).split(' ')
        return first.getOrNull(1)?.takeIf { first[0] == "CONNECT" }
    }

    private fun answer(c: Socket, status: String) { c.getOutputStream().apply { write("HTTP/1.1 $status\r\n\r\n".toByteArray()); flush() } }

    private fun pump(from: InputStream, to: OutputStream) {
        val buf = ByteArray(32 * 1024)
        while (true) { val n = from.read(buf); if (n < 0) return; to.write(buf, 0, n) }
    }

    companion object {
        /** Délai laissé à IPv6 ; IPv4 a plus de temps, car sans lui la connexion directe attendrait chaque adresse. */
        const val PROBE_MS = 1_000
        const val PROBE4_MS = 2_500
        /** Attente d'IPv6 une fois IPv4 arrivé (plus 2 fois le temps d'IPv4 : Wi-Fi lent). */
        const val GRACE_MS = 200
        private const val PER_FAMILY = 2
        private const val DIAL_MAX = 3
        private const val HEAD_TIMEOUT_MS = 10_000
        private const val HEAD_MAX = 8 * 1024
        private val LOOPBACK: InetAddress = InetAddress.getByAddress("127.0.0.1", byteArrayOf(127, 0, 0, 1))
        /** Adresse de documentation (RFC 5737) : sert seulement à connaître l'adresse locale de sortie. */
        private val LOCAL_HINT: InetAddress = InetAddress.getByAddress(byteArrayOf(192.toByte(), 0, 2, 1))

        fun isGoogle(host: String, port: Int): Boolean =
            port == 443 && (host.endsWith(".googleapis.com") || host.endsWith(".googleusercontent.com"))

        private fun tcp(a: InetAddress, port: Int, timeoutMs: Int): Socket {
            val s = Socket()
            try { s.connect(InetSocketAddress(a, port), timeoutMs) } catch (e: Exception) { s.close(); throw e }
            return s
        }

        private fun localAddress(): String = runCatching {
            java.net.DatagramSocket().use { it.connect(InetSocketAddress(LOCAL_HINT, 443)); it.localAddress.hostAddress }
        }.getOrNull().orEmpty()
    }
}
