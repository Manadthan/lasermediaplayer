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
            window = if (i == lastBlock + 1) minOf(window * 2, maxWindowBlocks) else 1
            lastBlock = i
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
            synchronized(this) { scheduleRunsLocked(rest.filter { !cachedOrPending(it) }) }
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
        pool.execute {
            val now = running.incrementAndGet()
            try {
                synchronized(this) { maxConcurrent = maxOf(maxConcurrent, now) }
                val data = remote.read(pos, len)
                if (data.size != len) throw IOException("réponse courte : ${data.size}/$len octets")
                synchronized(this) { requests++; networkBytes += len; ranges += pos to pos + len - 1; spans[pos] = data }
                f.complete(Unit)
            } catch (e: Throwable) {
                f.completeExceptionally(e)
            } finally {
                running.decrementAndGet()
                synchronized(this) { pendingSpans.remove(pos) }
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

    /** Blocs [blocks] (triés) demandés par séries consécutives d'au plus 16 blocs. */
    private fun scheduleRunsLocked(blocks: List<Long>) {
        var i = 0
        while (i < blocks.size) {
            var j = i
            while (j + 1 < blocks.size && blocks[j + 1] == blocks[j] + 1 && j + 1 - i < 16) j++
            scheduleLocked(blocks[i], j - i + 1)
            i = j + 1
        }
    }

    private fun cachedOrPending(i: Long) = ram.containsKey(i) || inflight.containsKey(i) ||
        (disk != null && key != null && disk.contains(key, i))

    private fun cachedLocked(i: Long): ByteArray? {
        ram[i]?.let { ramHits++; return it }
        if (disk == null || key == null) return null
        return disk.get(key, i)?.also { diskHits++; ram[i] = it }
    }

    /** Nombre de blocs manquants consécutifs à partir de [i], au plus [max]. */
    private fun runLocked(i: Long, max: Int): Int {
        var n = 1
        while (n < max && i + n < blockCount && !cachedOrPending(i + n)) n++
        return n
    }

    /**
     * Lecture anticipée : quand il reste moins d'une demi-fenêtre d'avance après [i] (blocs en cache ou demandés),
     * une fenêtre entière est demandée d'un coup à partir du 1er bloc manquant (requêtes de taille [window]).
     */
    private fun readAheadLocked(i: Long) {
        if (window <= 1) return
        var b = i + 1
        while (b < blockCount && b <= i + window && cachedOrPending(b)) b++
        if (b >= blockCount || b > i + window || b - (i + 1) >= window / 2) return
        scheduleLocked(b, runLocked(b, window))
    }

    private val debug = System.getenv("DBZ_STREAM_DEBUG") != null
    private val t0 = System.nanoTime()
    /** Journal de mise au point (variable d'environnement DBZ_STREAM_DEBUG) ; ni URL ni jeton. */
    private inline fun dbg(msg: () -> String) { if (debug) System.err.println("[%6d ms] %s".format((System.nanoTime() - t0) / 1_000_000, msg())) }

    private fun scheduleLocked(first: Long, count: Int): CompletableFuture<Unit> {
        dbg { "blocs $first+$count (${Thread.currentThread().name})" }
        val f = CompletableFuture<Unit>()
        for (b in first until first + count) inflight[b] = f
        val start = first * BLOCK
        val len = (minOf(size, (first + count) * BLOCK) - start).toInt()
        pool.execute {
            val now = running.incrementAndGet()
            try {
                synchronized(this) { maxConcurrent = maxOf(maxConcurrent, now) }
                val data = remote.read(start, len)                       // plage bornée [start, start+len-1]
                if (data.size != len) throw IOException("réponse courte : ${data.size}/$len octets")
                synchronized(this) {
                    requests++; networkBytes += len; ranges += start to start + len - 1
                    for (k in 0 until count) {
                        val b = first + k
                        val chunk = data.copyOfRange(k * BLOCK, minOf(len, (k + 1) * BLOCK))
                        ram[b] = chunk
                        fetchedBlocks += b
                        if (disk != null && key != null) disk.put(key, b, chunk)
                    }
                }
                f.complete(Unit)
            } catch (e: Throwable) {
                f.completeExceptionally(e)
            } finally {
                running.decrementAndGet()
                synchronized(this) { for (b in first until first + count) if (inflight[b] === f) inflight.remove(b) }
            }
        }
        return f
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
            """"max_concurrent":$maxConcurrent,"fetched_blocks":${fetchedBlocks.size},"disk_blocks_at_open":${diskAtOpen.size},""" +
            """"refetched_from_disk":$refetchedFromDisk,"max_range_bytes":${ranges.maxOfOrNull { it.second - it.first + 1 } ?: 0}}"""
    }

    override fun close() {
        pool.shutdownNow()
        remote.close()
    }
}
