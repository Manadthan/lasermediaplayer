package io.github.manadthan.dbzdvd.stream

import java.io.Closeable
import java.io.IOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import java.util.concurrent.atomic.AtomicInteger

/**
 * FEAT-005 — un ISO distant lu par blocs de 1 Mio à travers un cache mémoire ([ramBytes], Q3 : 32 Mo) et disque
 * ([disk], dossier [key]). Règles :
 *  - la source ne reçoit que des plages **bornées** et alignées sur les blocs, au plus [maxParallel] à la fois (Q5) ;
 *  - un bloc en cache n'est jamais redemandé (S4) ; un bloc déjà demandé est attendu, pas redemandé ;
 *  - lecture séquentielle : une fenêtre de lecture anticipée qui double à chaque bloc suivant (1, 2, 4, 8 Mio,
 *    [maxWindowBlocks]) et revient à 1 sur un saut — à 1,1 s par requête (Drive), 1 Mio à la fois ne suit pas le débit
 *    d'un DVD ; le réglage fin est FEAT-005b ;
 *  - une source muette rend une [IOException] après [timeoutMs] (Q8 : 15 s, S7).
 */
class CachedSource(
    private val remote: ByteSource,
    private val disk: DiskCache? = null,
    val key: String? = null,
    ramBytes: Long = 32L * 1024 * 1024,
    private val maxParallel: Int = 4,
    private val timeoutMs: Long = 15_000,
    private val maxWindowBlocks: Int = 8,
    /** Fenêtre bornée d'après la latence mesurée de la source ([windowCap]) ; false : toujours [maxWindowBlocks]. */
    private val adaptiveWindow: Boolean = true,
    /**
     * Blocs des VOB de titres (index : `DvdIndex.titleBlocks`) : un saut qui y tombe (début de titre, chapitre) est
     * suivi d'une lecture continue ; ailleurs (menus, IFO, paquets NAV), dvdnav saute souvent pour peu d'octets.
     * Vide : tout l'ISO est traité comme des titres.
     */
    private val titleBlocks: List<LongRange> = emptyList(),
) : Closeable {
    val size: Long = remote.size
    val blockCount: Long = (size + BLOCK - 1) / BLOCK
    private val ramBlocks = (ramBytes / BLOCK).toInt().coerceAtLeast(2)
    private val ram = object : LinkedHashMap<Long, ByteArray>(64, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<Long, ByteArray>?) = size > ramBlocks
    }
    private val inflight = HashMap<Long, CompletableFuture<Unit>>()
    private val pool = Executors.newFixedThreadPool(maxParallel) { r -> Thread(r, "dbz-stream-fetch").apply { isDaemon = true } }
    private val running = AtomicInteger()

    /** Blocs du disque à l'ouverture : un bloc qui y était ne doit jamais être redemandé (A6). */
    val diskAtOpen: Set<Long> = if (disk != null && key != null) disk.blocks(key) else emptySet()

    // statistiques (critères A2, A5, A6)
    var requests = 0; private set
    var networkBytes = 0L; private set
    var ramHits = 0L; private set
    var diskHits = 0L; private set
    var maxConcurrent = 0; private set
    val fetchedBlocks = sortedSetOf<Long>()
    val ranges = mutableListOf<Pair<Long, Long>>()      // plages demandées à la source (octets, début et fin incluse)

    private var lastBlock = -2L
    private var window = 1

    /** Bloc [i] (le dernier peut être court), en le demandant à la source s'il le faut. */
    fun block(i: Long): ByteArray {
        require(i in 0 until blockCount) { "bloc $i hors de l'ISO" }
        repeat(2) { fetchOnce(i)?.let { return it } }      // évincé de la mémoire entre-temps (sans disque) : redemander
        return fetchOnce(i) ?: throw IOException("bloc $i absent après lecture")
    }

    private fun fetchOnce(i: Long): ByteArray? {
        val f = synchronized(this) {
            advanceLocked(i)
            cachedLocked(i)?.let { readAheadLocked(i); return it }
            (inflight[i] ?: scheduleLocked(i, runLocked(i, window))).also { readAheadLocked(i) }
        }
        await(f, i)
        return synchronized(this) { cachedLocked(i) }
    }

    /** [length] octets à partir de [position]. */
    fun read(position: Long, length: Int): ByteArray {
        val end = minOf(size, position + length)
        if (position >= end) return ByteArray(0)
        val out = ByteArray((end - position).toInt())
        var p = position
        while (p < end) {
            val b = block(p / BLOCK)
            val off = (p % BLOCK).toInt()
            val n = minOf(b.size - off, (end - p).toInt())
            System.arraycopy(b, off, out, (p - position).toInt(), n)
            p += n
        }
        return out
    }

    /**
     * Demande en arrière-plan la tête [ranges] (index FEAT-004), sans attendre. Priorité au menu : les plages
     * [urgent] (`DvdIndex.menuCritical` : IFO, début des menus, ~1 Mo) partent d'abord, chacune en une requête à la
     * taille exacte, servies dès leur arrivée ([chunk]) ; les blocs entiers de la tête suivent, regroupés, ensuite.
     * Sans [urgent] : le 1er bloc de chaque plage de la tête part d'abord, seul.
     */
    fun prefetch(ranges: List<SectorRange>, urgent: List<SectorRange> = emptyList()) = synchronized(this) {
        val runs = ranges.sortedBy { it.sector }.map { r ->
            val a = r.sector * SECTOR / BLOCK
            val b = (minOf(size, (r.sector + r.count) * SECTOR) - 1) / BLOCK
            (a..b).filter { it in 0 until blockCount }
        }.filter { it.isNotEmpty() }
        val first: List<CompletableFuture<Unit>>
        val rest: List<Long>
        if (urgent.isNotEmpty()) {
            first = urgent.filter { u ->
                val a = u.sector * SECTOR
                !spanCoveredLocked(a, u.count * SECTOR) &&
                    !(a / BLOCK..(minOf(size, a + u.count * SECTOR) - 1) / BLOCK).all { cachedOrPending(it) }
            }
                .map { u -> scheduleSpanLocked(u.sector * SECTOR, minOf(u.count * SECTOR, size - u.sector * SECTOR).toInt()) }
            rest = runs.flatten().toSortedSet().toList()
        } else {
            val firstBlocks = runs.map { it.first() }.distinct().filter { !cachedOrPending(it) }
            first = firstBlocks.map { scheduleLocked(it, 1) }
            rest = (runs.flatten().toSortedSet() - firstBlocks.toSet()).toList()
        }
        CompletableFuture.allOf(*first.toTypedArray()).whenComplete { _, _ ->
            synchronized(this) { background.addAll(rest); pumpBackgroundLocked() }
        }
    }

    /**
     * Reste de la tête, en arrière-plan : un bloc à la fois, et seulement quand aucune lecture demandée par VLC n'est
     * en cours. Une grosse requête de fond ferait attendre VLC (sa lecture anticipée, puis le saut de dvdnav vers l'IFO
     * suivant) derrière des Mio dont il n'a pas encore besoin : ouvertures lentes « bimodales » mesurées au banc.
     */
    private val background = ArrayDeque<Long>()
    private var backgroundBusy = false
    private var foreground = 0

    private fun pumpBackgroundLocked() {
        if (backgroundBusy || foreground > 0) return
        while (background.isNotEmpty()) {
            val b = background.removeFirst()
            if (cachedOrPending(b)) continue
            backgroundBusy = true
            scheduleLocked(b, 1, isBackground = true)
            return
        }
    }

    /** Plages d'octets reçues hors blocs (priorité au menu) : début -> octets. */
    private val spans = java.util.TreeMap<Long, ByteArray>()
    /** Plages prioritaires en cours : début -> (longueur, requête). */
    private val pendingSpans = java.util.TreeMap<Long, Pair<Int, CompletableFuture<Unit>>>()

    private fun spanCoveredLocked(pos: Long, len: Long): Boolean {
        val e = spans.floorEntry(pos) ?: return false
        return pos + len <= e.key + e.value.size
    }

    private fun scheduleSpanLocked(pos: Long, len: Int): CompletableFuture<Unit> {
        dbg { "plage $pos+$len" }
        val f = CompletableFuture<Unit>()
        pendingSpans[pos] = len to f
        foreground++
        pool.execute {
            val now = running.incrementAndGet()
            try {
                synchronized(this) { maxConcurrent = maxOf(maxConcurrent, now) }
                val t0 = System.nanoTime()
                val data = remote.read(pos, len)
                if (data.size != len) throw IOException("réponse courte : ${data.size}/$len octets")
                synchronized(this) {
                    requests++; networkBytes += len; ranges += pos to pos + len - 1; spans[pos] = data
                    measuredLocked((System.nanoTime() - t0) / 1e6, null)
                }
                f.complete(Unit)
            } catch (e: Throwable) {
                f.completeExceptionally(e)
            } finally {
                running.decrementAndGet()
                synchronized(this) { pendingSpans.remove(pos); foreground--; pumpBackgroundLocked() }
            }
        }
        return f
    }

    /**
     * Les octets disponibles à partir de [position] : (tableau, début, longueur). Bloc en cache, sinon plage reçue en
     * priorité qui couvre [position] (sans attendre le bloc), sinon le bloc, attendu.
     */
    fun chunk(position: Long): Triple<ByteArray, Int, Int> {
        val i = position / BLOCK
        dbg { "chunk $position (bloc $i)" }
        // une plage prioritaire en cours couvre cette position : l'attendre plutôt que redemander le bloc entier
        val pending = synchronized(this) {
            if (ram.containsKey(i) || (disk != null && key != null && disk.contains(key, i))) null
            else pendingSpans.floorEntry(position)?.takeIf { position < it.key + it.value.first }?.value?.second
        }
        if (pending != null) try { await(pending, i) } catch (_: IOException) { /* le bloc sera demandé */ }
        synchronized(this) {
            val b = ram[i] ?: if (disk == null || key == null || !disk.contains(key, i)) null else cachedLocked(i)
            if (b != null) {
                val off = (position % BLOCK).toInt()
                if (i != lastBlock) { advanceLocked(i); readAheadLocked(i) }   // lecture servie du cache : la fenêtre avance aussi
                else if (off >= BLOCK / 2 && !midBlock) {                      // mi-bloc atteint en lecture suivie
                    midBlock = true; window = minOf(window * 2, capLocked()); readAheadLocked(i)
                }
                return Triple(b, off, b.size - off)
            }
            spans.floorEntry(position)?.let { (start, data) ->
                val off = position - start
                if (off < data.size) {
                    val end = minOf(start + data.size, (i + 1) * BLOCK)    // ne pas déborder sur le bloc suivant
                    return Triple(data, off.toInt(), (end - position).toInt())
                }
            }
        }
        val b = block(i)
        val off = (position % BLOCK).toInt()
        return Triple(b, off, b.size - off)
    }

    private fun cachedOrPending(i: Long) = ram.containsKey(i) || inflight.containsKey(i) ||
        (disk != null && key != null && disk.contains(key, i))

    private fun cachedLocked(i: Long): ByteArray? {
        ram[i]?.let { ramHits++; return it }
        if (disk == null || key == null) return null
        return disk.get(key, i)?.also { diskHits++; ram[i] = it }
    }

    /** Lecture du bloc [i] : la fenêtre double si [i] suit le bloc précédent, repart au minimum sur un saut ([midBlock]). */
    private fun advanceLocked(i: Long) {
        if (i != lastBlock) midBlock = false
        window = when (i) {
            lastBlock + 1 -> minOf(window * 2, capLocked())
            lastBlock -> window
            // saut : 1 Mio, ou une demi-fenêtre sur une source limitée par sa latence et non par son débit (Drive : le
            // 2e bloc arrive 0,2 s après le 1er au lieu d'une requête de plus à 1,1 s — coupures mesurées au démarrage
            // d'un titre) ; en 4G (débit limité), ce 2e bloc prendrait le débit de la lecture anticipée
            else -> if (latencyBoundLocked() && inTitle(i)) maxOf(1, capLocked() / 2) else 1
        }
        lastBlock = i
    }

    /**
     * La lecture a passé le milieu de [lastBlock] : la fenêtre double aussi à ce moment. Après un saut (début de titre,
     * chapitre), elle repart d'1 Mio ; à 1,1 s par requête (Drive), la doubler seulement à chaque bloc laissait VLC
     * attendre le bloc suivant (coupures mesurées au banc juste après le démarrage).
     */
    private var midBlock = false

    // latence de la source (ms, moyennes glissantes) : délai jusqu'au 1er bloc d'une requête, puis durée d'un bloc
    private var latencyMs = -1.0
    private var blockMs = 0.0

    private fun measuredLocked(firstMs: Double?, nextMs: Double?) {
        if (firstMs != null) latencyMs = if (latencyMs < 0) firstMs else 0.7 * latencyMs + 0.3 * firstMs
        if (nextMs != null) blockMs = if (blockMs == 0.0) nextMs else 0.7 * blockMs + 0.3 * nextMs
    }

    /** Latence encore inconnue (aucune requête finie) : 2 Mio, le minimum ; les plages du menu la mesurent dès l'ouverture. */
    private fun inTitle(i: Long) = titleBlocks.isEmpty() || titleBlocks.any { i in it }

    /** Attente avant le 1er octet (≈ 1er bloc − durée d'un bloc) plus longue que la durée d'un bloc. */
    private fun latencyBoundLocked() = latencyMs > 0 && latencyMs - blockMs > blockMs

    private fun capLocked(): Int = when {
        !adaptiveWindow -> maxWindowBlocks
        latencyMs < 0 -> minOf(2, maxWindowBlocks)
        else -> windowCap(latencyMs, blockMs, maxWindowBlocks)
    }

    /** Nombre de blocs manquants consécutifs à partir de [i], au plus [max]. */
    private fun runLocked(i: Long, max: Int): Int {
        var n = 1
        while (n < max && i + n < blockCount && !cachedOrPending(i + n)) n++
        return n
    }

    /**
     * Lecture anticipée : quand il reste moins d'une demi-fenêtre d'avance après [i] (blocs en cache ou demandés),
     * l'avance est complétée jusqu'à une fenêtre, d'un coup (requêtes d'au moins une demi-fenêtre) : jamais plus de
     * [maxWindowBlocks] Mio d'avance, donc au plus autant de téléchargé pour rien à l'arrêt ou sur un saut.
     */
    private fun readAheadLocked(i: Long) {
        window = minOf(window, capLocked())
        if (window <= 1 || readAheads > 0) return     // une lecture anticipée à la fois : elle ne prend pas le débit du bloc attendu
        var b = i + 1
        while (b < blockCount && b <= i + window && cachedOrPending(b)) b++
        val ahead = (b - (i + 1)).toInt()
        if (b >= blockCount || b > i + window || ahead >= window / 2) return
        scheduleLocked(b, runLocked(b, window - ahead), readAhead = true)
    }

    /** Lectures anticipées en cours (au plus une série) ; à la fin de l'une, la suivante part si VLC a avancé. */
    private var readAheads = 0

    private val debug = System.getenv("DBZ_STREAM_DEBUG") != null
    private val t0 = System.nanoTime()
    /** Journal de mise au point (variable d'environnement DBZ_STREAM_DEBUG) ; ni URL ni jeton. */
    private inline fun dbg(msg: () -> String) { if (debug) System.err.println("[%6d ms] %s".format((System.nanoTime() - t0) / 1_000_000, msg())) }

    /**
     * Demande les blocs [first]..[first]+[count]-1 en une requête bornée ; chaque bloc est servi dès son arrivée
     * (`readPieces`), sans attendre la fin de la requête : à 10 Mbit/s, 8 Mio mettent ~7 s. Rend l'attente du 1er bloc.
     */
    private fun scheduleLocked(
        first: Long, count: Int, isBackground: Boolean = false, readAhead: Boolean = false,
    ): CompletableFuture<Unit> {
        // 1er bloc dont le début est déjà reçu (plage du menu) : demandé seul, pour ne demander que sa suite
        if (count > 1 && (spans[first * BLOCK]?.size ?: BLOCK) < BLOCK) {
            val f = scheduleLocked(first, 1, isBackground, readAhead)
            scheduleLocked(first + 1, count - 1, isBackground, readAhead)
            return f
        }
        dbg { "blocs $first+$count${if (isBackground) " (fond)" else ""}${if (readAhead) " (avance)" else ""}" }
        if (readAhead) readAheads++
        val futures = List(count) { CompletableFuture<Unit>() }
        for (k in 0 until count) inflight[first + k] = futures[k]
        if (!isBackground) foreground++
        val start = first * BLOCK
        val len = (minOf(size, (first + count) * BLOCK) - start).toInt()
        pool.execute {
            val now = running.incrementAndGet()
            try {
                // bloc seul dont le début est déjà là (plage prioritaire du menu) : ne demander que la suite
                val prefix = synchronized(this) {
                    if (count != 1) null
                    else spans[start]?.takeIf { it.size < len }
                }
                val from = start + (prefix?.size ?: 0)
                val n = len - (prefix?.size ?: 0)
                synchronized(this) { maxConcurrent = maxOf(maxConcurrent, now); requests++; ranges += from to start + len - 1 }
                val t0 = System.nanoTime()
                var last = t0
                remote.readPieces(from, n, if (prefix != null) n else BLOCK) { off0, part ->   // plage bornée
                    val t = System.nanoTime()
                    val chunk = if (prefix != null) prefix + part else part
                    val off = off0 + (prefix?.size ?: 0)
                    val k = off / BLOCK
                    val b = first + k
                    synchronized(this) {
                        if (k == 0) measuredLocked((t - t0) / 1e6, null) else measuredLocked(null, (t - last) / 1e6)
                        last = t
                        networkBytes += part.size
                        ram[b] = chunk
                        fetchedBlocks += b
                        if (disk != null && key != null) disk.put(key, b, chunk)
                        if (inflight[b] === futures[k]) inflight.remove(b)
                    }
                    futures[k].complete(Unit)
                }
                futures.forEach { it.complete(Unit) }                       // sans effet sur les blocs déjà servis
            } catch (e: Throwable) {
                futures.forEach { it.completeExceptionally(e) }
            } finally {
                running.decrementAndGet()
                synchronized(this) {
                    for (k in 0 until count) if (inflight[first + k] === futures[k]) inflight.remove(first + k)
                    if (isBackground) backgroundBusy = false else foreground--
                    if (readAhead) { readAheads--; if (lastBlock >= 0) readAheadLocked(lastBlock) }
                    pumpBackgroundLocked()
                }
            }
        }
        return futures[0]
    }

    private fun await(f: CompletableFuture<Unit>, i: Long) {
        try {
            f.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: TimeoutException) {
            throw IOException("source muette depuis ${timeoutMs / 1000} s (bloc $i)")
        } catch (e: ExecutionException) {
            throw e.cause as? IOException ?: IOException("lecture du bloc $i : ${e.cause}", e.cause)
        }
    }

    /** Blocs redemandés alors qu'ils étaient sur le disque à l'ouverture (doit rester 0, A6). */
    val refetchedFromDisk: Int get() = synchronized(this) { fetchedBlocks.count { it in diskAtOpen } }

    fun statsJson(): String = synchronized(this) {
        """{"size":$size,"requests":$requests,"network_bytes":$networkBytes,"ram_hits":$ramHits,"disk_hits":$diskHits,""" +
            """"max_concurrent":$maxConcurrent,"window_cap":${capLocked()},"latency_ms":${latencyMs.toInt()},"fetched_blocks":${fetchedBlocks.size},"disk_blocks_at_open":${diskAtOpen.size},""" +
            """"refetched_from_disk":$refetchedFromDisk,"max_range_bytes":${ranges.maxOfOrNull { it.second - it.first + 1 } ?: 0}}"""
    }

    companion object {
        /** Débit maximal d'un DVD-Video (10,08 Mbit/s) en blocs de 1 Mio par seconde. */
        private const val DVD_BLOCKS_PER_S = 1.26

        /**
         * Fenêtre de lecture anticipée nécessaire (blocs) pour une source qui rend le 1er bloc d'une requête en
         * [latencyMs] puis un bloc toutes les [blockMs] : la lecture anticipée repart à mi-fenêtre, donc une
         * demi-fenêtre doit couvrir ce délai au débit maximal d'un DVD, avec 25 % de marge. Bornée à [2, max] :
         * Wi-Fi (≈ 0,2 s) → 2 Mio ; Drive (≈ 1,4 s) → 5 Mio ; tout ce qui est d'avance est perdu à l'arrêt ou sur un saut.
         */
        fun windowCap(latencyMs: Double, blockMs: Double, max: Int): Int {
            val need = 2 * DVD_BLOCKS_PER_S * 1.25 * (latencyMs + blockMs) / 1000
            return Math.ceil(need).toInt().coerceIn(2, maxOf(2, max))
        }
    }

    override fun close() {
        pool.shutdownNow()
        remote.close()
    }
}
