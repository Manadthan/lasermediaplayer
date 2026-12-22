package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.HttpRoute
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.GoogleToken
import java.io.Closeable
import java.io.IOException
import java.io.InterruptedIOException
import java.net.HttpURLConnection

/** FEAT-030c — lit une plage d'octets d'un fichier distant, en une tentative (les nouveaux essais sont à [FluxRunner]). */
fun interface RangeFetcher {
    /** Lit [length] octets à [position] ; [sink] reçoit les morceaux dans l'ordre. Lève l'erreur classée par [FluxFailures]. */
    fun fetch(position: Long, length: Long, sink: (ByteArray, Int, Int) -> Unit)
}

/**
 * FEAT-030c — plage d'un fichier Google Drive (`alt=media` + `Range: bytes=a-b`). Jeton refusé (401) → renouvelé une
 * fois (S6, sans interruption visible) ; autre code → [DriveClient.failure] (401 après renouvellement = AUTH, 403
 * `downloadQuotaExceeded` = QUOTA, 5xx). Le jeton n'est jamais journalisé. `HttpURLConnection` : testable sur JVM.
 */
class DriveRangeFetcher(
    private val url: String,
    private val token: GoogleToken,
    private val timeoutMs: Int = FluxPolicy.HTTP_TIMEOUT_MS,
) : RangeFetcher {
    private val active = java.util.Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<HttpURLConnection, Boolean>())

    /** Interrompt les requêtes HTTP en cours (saut, changement de piste : libère aussitôt la bande passante). */
    fun cancelAll() { active.forEach { runCatching { it.disconnect() } } }

    override fun fetch(position: Long, length: Long, sink: (ByteArray, Int, Int) -> Unit) {
        var c = connect(position, length, token.get())
        active += c
        try {
            if (c.responseCode == 401) {
                active -= c; c.disconnect()
                c = connect(position, length, token.refresh())
                active += c
            }
            val code = c.responseCode
            if (code !in 200..299) {
                val body = runCatching { c.errorStream?.use { it.readBytes() } }.getOrNull()
                throw DriveClient.failure(code, body)
            }
            c.inputStream.use { input ->
                if (code == 200 && position > 0) {                    // plage ignorée : sauter le début
                    var skip = position
                    while (skip > 0) { val k = input.skip(skip); if (k <= 0) throw IOException("réponse tronquée de Google Drive"); skip -= k }
                }
                val buf = ByteArray(64 * 1024)
                var left = length
                while (left > 0) {
                    val n = input.read(buf, 0, minOf(left, buf.size.toLong()).toInt())
                    if (n < 0) throw IOException("réponse tronquée de Google Drive")
                    sink(buf, 0, n)
                    left -= n
                }
            }
        } finally { active -= c; c.disconnect() }
    }

    private fun connect(position: Long, length: Long, bearer: String): HttpURLConnection {
        val c = HttpRoute.open(url)
        c.connectTimeout = minOf(timeoutMs, DriveBrowser.CONNECT_TIMEOUT_MS)   // FEAT-030d correction 1 (nouveaux essais : FluxPolicy)
        c.readTimeout = timeoutMs
        c.instanceFollowRedirects = true
        c.setRequestProperty("User-Agent", "LMPLight")
        c.setRequestProperty("Authorization", "Bearer $bearer")
        c.setRequestProperty("Accept-Encoding", "identity")
        c.setRequestProperty("Range", "bytes=$position-${position + length - 1}")
        return c
    }
}

/**
 * FEAT-030c — la vidéo de l'épisode : une plage du flux virtuel ([EpisodeTimeline], suite des secteurs des cellules)
 * devient une ou plusieurs plages de l'ISO (une par suite contiguë de secteurs) : aucune lecture hors des cellules.
 */
class EpisodeRangeFetcher(private val timeline: EpisodeTimeline, private val iso: RangeFetcher) : RangeFetcher {
    fun cancelAll() { (iso as? DriveRangeFetcher)?.cancelAll() }

    override fun fetch(position: Long, length: Long, sink: (ByteArray, Int, Int) -> Unit) {
        var pos = position
        var left = length
        for ((sector, count) in timeline.runsFrom(position / SECTOR)) {
            if (left <= 0) break
            val intra = if (pos == position) position % SECTOR else 0
            val n = minOf(left, count * SECTOR - intra)
            iso.fetch(sector * SECTOR + intra, n, sink)
            pos += n; left -= n
        }
    }
}

/**
 * FEAT-030c — exécute [FluxEngine] : [FluxPolicy.PARALLEL] + 1 fils de requêtes (anticipation + urgence), lecture
 * bloquante pour Media3 ([read]), nouveaux essais (Q6 / S5), débit mesuré, compteurs. Rien n'est écrit sur disque
 * hors du cache FLAC. Un lecteur bloqué lève l'erreur définitive, ou « Réseau perdu » si le réseau manque depuis
 * plus de 30 s.
 */
class FluxRunner(
    val engine: FluxEngine,
    fetchers: List<RangeFetcher>,
    private val clock: () -> Long = { System.nanoTime() / 1_000_000 },
    private val sleep: (Long) -> Unit = Thread::sleep,
    private val onBytes: (Long) -> Unit = {},
) : Closeable {
    private val lock = Object()
    private val fetchers = fetchers.toMutableList()
    private val streamGen = IntArray(engine.streams.size)
    val meter = ThroughputMeter()
    @Volatile private var closed = false
    /** Début de la perte du réseau en cours (S5), null si le dernier essai a réussi. */
    private var lostSince: Long? = null
    private val threads = List(FluxPolicy.PARALLEL + 1) { k ->
        Thread({ work() }, "lmplight-flux-$k").apply { isDaemon = true; start() }
    }

    /** Lit à [pos] du flux [s] ; bloque tant que le bloc manque. */
    fun read(s: Int, pos: Long, out: ByteArray, at: Int, length: Int): Int = synchronized(lock) {
        val block = engine.streams[s].block
        engine.reader(s, pos)
        lock.notifyAll()
        val since = clock()
        while (true) {
            if (closed) throw InterruptedIOException("flux fermé")
            val n = engine.read(s, pos, out, at, length)
            if (n >= 0) return n
            engine.fatal?.let { throw it }
            lostSince?.let { if (clock() - it >= FluxPolicy.NET_LOST_MS) throw FluxException(FluxException.Kind.NETWORK_LOST, "réseau absent depuis ${(clock() - it) / 1000} s") }
            engine.demand(s, pos / block)
            // filet du démarrage : l'estimation de l'avance ne doit jamais bloquer Media3 avant sa 1re image
            if (!engine.primed && clock() - since >= FluxPolicy.START_UNBLOCK_MS) engine.onFirstFrame()
            lock.notifyAll()
            try { lock.wait(100) } catch (e: InterruptedException) {
                Thread.currentThread().interrupt(); throw InterruptedIOException("lecture interrompue")
            }
        }
        @Suppress("UNREACHABLE_CODE")
        0
    }

    /** Media3 ouvre le flux [s] à [pos] (démarrage, saut). */
    fun open(s: Int, pos: Long) = synchronized(lock) { engine.reader(s, pos); lock.notifyAll() }

    /** Tampon de Media3 devant la position de lecture (ms) de chaque flux ; à appeler régulièrement (avance, éviction). */
    fun buffered(vararg ms: Long) = synchronized(lock) {
        for ((s, m) in ms.withIndex()) if (s < engine.streams.size) engine.buffered(s, m)
        lock.notifyAll()
    }

    fun onFirstFrame() = synchronized(lock) { engine.onFirstFrame(); lock.notifyAll() }

    /**
     * Saut : annule les requêtes périmées (libère la bande passante), repasse en anticipation de démarrage jusqu'à la
     * 1re image suivante, et si [videoBytePos] est fourni, amorce aussitôt la lecture de la nouvelle position vidéo.
     */
    fun onSeek(videoBytePos: Long? = null) {
        val toCancel = synchronized(lock) {
            for (i in streamGen.indices) streamGen[i]++
            engine.cancelActive()
            engine.restart()
            if (videoBytePos != null && engine.streams.isNotEmpty()) {
                val st = engine.streams[0]
                val pos = videoBytePos.coerceIn(0, st.size)
                engine.reader(0, pos)
                val b = pos / st.block
                if (pos < st.size && !st.storage.has(b)) engine.demand(0, b)
            }
            lock.notifyAll()
            fetchers.toList()
        }
        toCancel.forEach { cancelFetcher(it) }
    }

    /**
     * FEAT-030b A10 — remplace un seul flux (piste FLAC, [index] = 1) sans fermer le runner ni jeter les blocs vidéo
     * en mémoire : 0 octet vidéo relu, 0 mise en mémoire si l'avance vidéo est déjà là.
     */
    fun switchStream(index: Int, stream: FluxStream, fetcher: RangeFetcher) {
        val (oldStorage, oldFetcher) = synchronized(lock) {
            streamGen[index]++
            val oldSt = engine.streams[index].storage
            val oldF = fetchers[index]
            fetchers[index] = fetcher
            engine.replaceStream(index, stream)
            lock.notifyAll()
            oldSt to oldF
        }
        cancelFetcher(oldFetcher)
        runCatching { oldStorage.close() }
    }

    private fun cancelFetcher(f: RangeFetcher) {
        when (f) {
            is DriveRangeFetcher -> f.cancelAll()
            is EpisodeRangeFetcher -> f.cancelAll()
        }
    }

    /** « Réessayer » : oublie l'erreur ; si le réseau manque encore, lui laisse de nouveau 30 s. */
    fun retry() = synchronized(lock) {
        engine.fatal = null
        if (lostSince != null) lostSince = clock()
        lock.notifyAll()
    }

    /** Erreur à montrer pendant une mise en mémoire : définitive, ou réseau absent depuis plus de 30 s (S5). */
    fun failure(): FluxException? = synchronized(lock) {
        engine.fatal ?: lostSince?.takeIf { clock() - it >= FluxPolicy.NET_LOST_MS }
            ?.let { FluxException(FluxException.Kind.NETWORK_LOST, "réseau absent depuis ${(clock() - it) / 1000} s") }
    }

    fun <T> locked(f: (FluxEngine) -> T): T = synchronized(lock) { f(engine) }

    /** Débit mesuré (Mbit/s, 5 dernières secondes de réception). */
    fun mbps(): Double? = synchronized(lock) { meter.mbps(clock()) }

    private class StaleRequest : IOException("requête périmée")

    private fun work() {
        while (!closed) {
            val task = synchronized(lock) {
                var x = engine.next()
                while (x == null && !closed) {
                    try { lock.wait(200) } catch (_: InterruptedException) { return }
                    x = engine.next()
                }
                x?.let { Triple(it, streamGen[it.stream], fetchers[it.stream]) }
            } ?: return
            execute(task.first, task.second, task.third)
        }
    }

    private fun isStale(stream: Int, gen: Int) = closed || synchronized(lock) { streamGen[stream] != gen }

    private fun execute(r: FluxRequest, gen: Int, fetcher: RangeFetcher) {
        val st = synchronized(lock) {
            if (streamGen[r.stream] != gen) return
            engine.streams[r.stream]
        }
        val end = minOf(st.size, (r.first + r.count) * st.block)
        var block = r.first
        var filled = 0
        var buf = ByteArray(st.blockLength(block))
        val retry = RetryState()
        while (true) {
            if (isStale(r.stream, gen)) return
            val from = block * st.block
            try {
                synchronized(lock) { meter.start(clock()) }
                try {
                    fetcher.fetch(from, end - from) { data, o, n ->
                        if (closed) throw InterruptedIOException("flux fermé")
                        if (isStale(r.stream, gen)) throw StaleRequest()
                        var k = 0
                        while (k < n) {
                            val m = minOf(n - k, buf.size - filled)
                            System.arraycopy(data, o + k, buf, filled, m)
                            filled += m; k += m
                            if (filled == buf.size) {
                                val done = buf
                                val b = block
                                synchronized(lock) {
                                    if (streamGen[r.stream] != gen) throw StaleRequest()
                                    meter.bytes(done.size.toLong(), clock())
                                    engine.onBlock(r, b, done)
                                    onBytes(done.size.toLong())
                                    lostSince = null
                                    lock.notifyAll()
                                }
                                block++
                                filled = 0
                                if (block < r.first + r.count) buf = ByteArray(st.blockLength(block))
                            }
                        }
                    }
                } finally { synchronized(lock) { meter.stop(clock()) } }
                synchronized(lock) {
                    retry.success()
                    if (streamGen[r.stream] == gen) engine.onDone(r)
                    lock.notifyAll()
                }
                return
            } catch (e: Exception) {
                filled = 0                                                  // bloc partiel : relu en entier
                if (closed || e is StaleRequest || isStale(r.stream, gen)) {
                    synchronized(lock) { if (streamGen[r.stream] == gen) engine.onDone(r); lock.notifyAll() }
                    return
                }
                val kind = FluxFailures.kind(e)
                val delay = retry.next(kind)
                synchronized(lock) {
                    if (streamGen[r.stream] != gen) return
                    if (kind == FailureKind.NETWORK && lostSince == null) lostSince = clock()
                    if (delay == null) {
                        engine.fatal = FluxFailures.fatal(e)
                        engine.onDone(r)
                        lock.notifyAll()
                    } else engine.retries++
                }
                if (delay == null) return
                try { sleep(delay) } catch (_: InterruptedException) {
                    synchronized(lock) { if (streamGen[r.stream] == gen) engine.onDone(r) }
                    return
                }
            }
        }
    }

    override fun close() {
        closed = true
        val toCancel = synchronized(lock) { lock.notifyAll(); fetchers.toList() }
        toCancel.forEach { cancelFetcher(it) }
        threads.forEach { it.interrupt() }
        engine.streams.forEach { runCatching { it.storage.close() } }
    }
}
