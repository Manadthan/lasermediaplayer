package io.github.manadthan.lmpplus.stream

import java.io.Closeable
import java.io.IOException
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
 *  - une source muette rend une [IOException] après [timeoutMs] (Q8 : 15 s, S7) ;
 *  - FEAT-005b : un bloc demandé est servi au fil de son arrivée (morceaux de [NET_PIECE]) ; après la tête, les débuts
 *    de chapitres sont préchargés en fond ([prefetch]) ; [close] annule tout ce qui est en cours (S3).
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
    /**
     * Fenêtre minimale de lecture anticipée, en blocs (0 : seulement la fenêtre adaptative). Lecture d'un ISO du cloud
     * (Tab S3, 2026-12-19) : la fenêtre adaptative (~5 Mio sur Drive, ≈ 4 s de DVD) laissait la cadence tomber à
     * 4-13 i/s ; [CloudOpener] demande [LAUNCH_AHEAD_BLOCKS] × ~1,2 pour garder ~10 s d'avance.
     */
    private val minWindowBlocks: Int = 0,
) : Closeable {
    val size: Long = remote.size
    val blockCount: Long = (size + BLOCK - 1) / BLOCK
    private val ramBlocks = (ramBytes / BLOCK).toInt().coerceAtLeast(2)
    private val ram = RamLru(ramBlocks)
    private val inflight = HashMap<Long, Completion<Unit>>()
    private val pool = Executors.newFixedThreadPool(maxParallel) { r -> Thread(r, "plus-stream-fetch").apply { isDaemon = true } }
    private val running = AtomicInteger()
    @Volatile private var closed = false

    /**
     * Bloc en cours de réception : octets [base, filled) déjà là, servis sans attendre la fin du bloc (FEAT-005b).
     * [base] > 0 : la requête est partie de la position du saut, le début du bloc arrive après ([prefixDone]).
     */
    private class Partial(val buf: ByteArray, @Volatile var base: Int = 0) {
        @Volatile var filled = base
        @Volatile var error: Throwable? = null
        @Synchronized fun advance(n: Int) { filled = n; (this as Object).notifyAll() }
        @Synchronized fun prefixDone() { base = 0; (this as Object).notifyAll() }
        @Synchronized fun fail(e: Throwable) { error = e; (this as Object).notifyAll() }
        private fun has(off: Int) = off >= base && filled > off
        /** Attend qu'il y ait des octets après [off] ; rend `filled`, ou lève l'erreur de la requête. */
        @Synchronized fun await(off: Int, timeoutMs: Long): Int {
            val end = System.nanoTime() + timeoutMs * 1_000_000
            while (!has(off) && error == null) {
                val left = (end - System.nanoTime()) / 1_000_000
                if (left <= 0) throw IOException("source muette depuis ${timeoutMs / 1000} s")
                (this as Object).wait(left)
            }
            if (has(off)) return filled
            throw error as? IOException ?: IOException("lecture : $error", error)
        }
    }
    private val partial = HashMap<Long, Partial>()

    /** Requête de lecture anticipée, annulable : un saut de chapitre ailleurs la rend inutile (FEAT-005b). */
    private class Ahead(val first: Long, val count: Int, val chapter: Boolean = false) { @Volatile var cancelled = false }
    private val aheads = ArrayList<Ahead>()
    /** Requêtes de fond en cours (tête, chapitres) : préemptées par une lecture attendue sur une source à débit limité. */
    private val backs = ArrayList<Ahead>()

    /**
     * Une lecture attendue par VLC ou une lecture anticipée va partir : sur une source limitée par son débit (4G), les requêtes de fond en
     * cours sont coupées et leurs blocs remis en tête de file — au démarrage d'un titre juste après l'ouverture, la
     * tête de fond prenait la moitié du débit du 1er bloc du titre (coupures mesurées au banc).
     */
    private fun preemptBackgroundLocked() {
        if (!bandwidthBoundLocked()) return
        for (a in backs) if (!a.cancelled) {
            a.cancelled = true; dbg { "préempte fond ${a.first}" }
            if (a.chapter) chapterQueue.addFirst(a.first) else background.addFirst(a.first)
        }
    }

    /** Débit limité : mesuré, ou, avant la 1re mesure d'un bloc, 1er octet rapide (≤ 500 ms : pas Drive). */
    private fun bandwidthBoundLocked() = !latencyBoundLocked() && (blockMs > 0 || latencyMs in 0.0..SLOW_FIRST_BYTE_MS)
    /** Requête annulée (lecture anticipée devenue inutile) : le bloc sera redemandé s'il sert encore. */
    private class Cancelled : IOException("lecture anticipée annulée")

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
    /** FEAT-005b (A2) : blocs de débuts de chapitres demandés par le préchargement, et octets reçus pour eux. */
    var chapterRequests = 0; private set
    var chapterBytes = 0L; private set
    var maxBackground = 0; private set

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
        try { await(f, i) } catch (_: Cancelled) { return null }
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
    fun prefetch(
        ranges: List<SectorRange>,
        urgent: List<SectorRange> = emptyList(),
        /** FEAT-005b : blocs des débuts de chapitres (`DvdIndex.chapterBlocks`), demandés après la tête. */
        chapters: List<Long> = emptyList(),
    ) = synchronized(this) {
        chapterQueue.addAll(chapters.filter { it in 0 until blockCount })
        val runs = ranges.sortedBy { it.sector }.map { r ->
            val a = r.sector * SECTOR / BLOCK
            val b = (minOf(size, (r.sector + r.count) * SECTOR) - 1) / BLOCK
            (a..b).filter { it in 0 until blockCount }
        }.filter { it.isNotEmpty() }
        val first: List<Completion<Unit>>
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
        Completion.allOf(first).whenComplete { _, _ ->
            synchronized(this) { background.addAll(rest); pumpBackgroundLocked() }
        }
    }

    /**
     * Reste de la tête, en arrière-plan : un bloc à la fois, et seulement quand aucune lecture demandée par VLC n'est
     * en cours. Une grosse requête de fond ferait attendre VLC (sa lecture anticipée, puis le saut de dvdnav vers l'IFO
     * suivant) derrière des Mio dont il n'a pas encore besoin : ouvertures lentes « bimodales » mesurées au banc.
     */
    private val background = ArrayDeque<Long>()
    private val chapterQueue = ArrayDeque<Long>()
    private var backgroundRunning = 0
    private var foreground = 0

    /**
     * Requêtes de fond permises en même temps. Source limitée par son débit (Wi-Fi, 4G) : une seule, et seulement
     * quand VLC n'attend rien — elle prendrait du débit à la lecture. Source limitée par sa latence (Drive, ~1,1 s par
     * requête) : jusqu'à [maxParallel] − 1 tant que VLC n'attend rien, une sinon ; sans cela, 32 débuts de chapitres
     * prendraient 40 s à arriver, au lieu des 10 s de S1.
     */
    private fun backgroundLanesLocked(): Int = when {
        !latencyBoundLocked() -> if (foreground > 0 || !bufferFullLocked()) 0 else 1
        foreground > 0 -> maxOf(1, maxParallel - 2)        // + lecture anticipée + bloc attendu par VLC = 4
        else -> maxOf(1, maxParallel - 1)
    }

    /**
     * Lecture d'un titre en cours avec assez d'avance en cache (une demi-fenêtre après [lastBlock]) — ou pas de
     * lecture de titre (menu). Sur une source limitée par son débit, le fond attend ce moment : au démarrage d'un
     * titre en 4G, un préchargement de chapitre prenait la moitié du débit (coupure mesurée au banc).
     */
    private fun bufferFullLocked(): Boolean {
        if (lastBlock < 0 || titleBlocks.isEmpty() || !inTitle(lastBlock)) return true
        if (System.nanoTime() - lastServedNs > IDLE_NS) return true    // VLC ne lit plus (menu fixe, pause)
        val need = maxOf(2, capLocked() / 2)        // au-dessus du seuil où la lecture anticipée repart
        var n = 0
        while (n < need && lastBlock + 1 + n < blockCount && (ram.containsKey(lastBlock + 1 + n) ||
                (disk != null && key != null && disk.contains(key, lastBlock + 1 + n)))) n++
        return n >= need || lastBlock + 1 + n >= blockCount
    }

    /** Dernière lecture servie à VLC (horloge `nanoTime`). */
    @Volatile private var lastServedNs = 0L
    private var repumpScheduled = false
    private val timer = java.util.concurrent.Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "plus-stream-timer").apply { isDaemon = true }
    }

    private fun pumpBackgroundLocked() {
        if (closed) return
        // en attente d'avance de lecture : revoir dans 0,5 s (VLC peut s'arrêter de lire sans autre événement)
        if ((background.isNotEmpty() || chapterQueue.isNotEmpty()) && !repumpScheduled && !closed) {
            repumpScheduled = true
            timer.schedule({ synchronized(this) { repumpScheduled = false; pumpBackgroundLocked() } }, 500,
                java.util.concurrent.TimeUnit.MILLISECONDS)
        }
        // bloc déjà demandé par ailleurs (lecture anticipée) : gardé en fin de file, il peut être annulé par un saut
        val deferred = ArrayList<Pair<Long, Boolean>>()
        try { while (backgroundRunning < backgroundLanesLocked()) {
            // la tête d'abord (menus), puis les débuts de chapitres
            val (b, chapter) = when {
                background.isNotEmpty() -> background.removeFirst() to false
                chapterQueue.isNotEmpty() && pendingSpans.isEmpty() -> chapterQueue.removeFirst() to true
                else -> return
            }
            if (ram.containsKey(b) || (disk != null && key != null && disk.contains(key, b))) continue
            if (inflight.containsKey(b) || partial.containsKey(b)) { deferred += b to chapter; continue }
            backgroundRunning++
            maxBackground = maxOf(maxBackground, backgroundRunning)
            if (chapter) chapterRequests++
            scheduleLocked(b, 1, isBackground = true, chapter = chapter)
        } } finally {
            for ((b, chapter) in deferred) if (chapter) chapterQueue.addLast(b) else background.addLast(b)
        }
    }

    /** Plages d'octets reçues hors blocs (priorité au menu) : début -> octets. */
    private val spans = java.util.TreeMap<Long, ByteArray>()
    /** Plages prioritaires en cours : début -> (longueur, requête). */
    private val pendingSpans = java.util.TreeMap<Long, Pair<Int, Completion<Unit>>>()

    private fun spanCoveredLocked(pos: Long, len: Long): Boolean {
        val e = spans.floorEntry(pos) ?: return false
        return pos + len <= e.key + e.value.size
    }

    private fun scheduleSpanLocked(pos: Long, len: Int): Completion<Unit> {
        dbg { "plage $pos+$len" }
        val f = Completion<Unit>()
        pendingSpans[pos] = len to f
        foreground++
        pool.execute {
            val now = running.incrementAndGet()
            try {
                synchronized(this) { maxConcurrent = maxOf(maxConcurrent, now) }
                val t0 = System.nanoTime()
                val data = ByteArray(len)
                var got = 0
                remote.readPieces(pos, len, NET_PIECE) { o, piece ->
                    if (closed) throw IOException("source fermée")
                    if (got == 0) synchronized(this) { measuredLocked((System.nanoTime() - t0) / 1e6, null) }  // 1er octet
                    System.arraycopy(piece, 0, data, o, piece.size); got += piece.size
                }
                if (got != len) throw IOException("réponse courte : $got/$len octets")
                synchronized(this) {
                    requests++; networkBytes += len; ranges += pos to pos + len - 1; spans[pos] = data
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
     * priorité qui couvre [position], sinon le bloc demandé (ou déjà en route), servi dès que ses premiers octets après
     * [position] sont arrivés (FEAT-005b : en 4G, attendre le Mio entier coûtait 0,56 s par lecture de dvdnav).
     */
    fun chunk(position: Long): Triple<ByteArray, Int, Int> {
        val i = position / BLOCK
        val off = (position % BLOCK).toInt()
        dbg { "chunk $position (bloc $i)" }
        // une plage prioritaire en cours couvre cette position : l'attendre plutôt que redemander le bloc entier
        val pending = synchronized(this) {
            if (ram.containsKey(i) || (disk != null && key != null && disk.contains(key, i))) null
            else pendingSpans.floorEntry(position)?.takeIf { position < it.key + it.value.first }?.value?.second
        }
        if (pending != null) try { await(pending, i) } catch (_: IOException) { /* le bloc sera demandé */ }
        var lastError: IOException? = null
        repeat(3) {
            if (closed) throw IOException("source fermée")
            val p = synchronized(this) {
                val b = ram[i] ?: if (disk == null || key == null || !disk.contains(key, i)) null else cachedLocked(i)
                if (b != null) {
                    servedLocked(i, off)
                    return Triple(b, off, b.size - off)
                }
                spans.floorEntry(position)?.let { (start, data) ->
                    val o = position - start
                    if (o < data.size) {
                        val end = minOf(start + data.size, (i + 1) * BLOCK)    // ne pas déborder sur le bloc suivant
                        return Triple(data, o.toInt(), (end - position).toInt())
                    }
                }
                partial[i]?.also { servedLocked(i, off) } ?: run {
                    lastServedNs = System.nanoTime()
                    advanceLocked(i)
                    // saut au milieu d'un bloc absent : la requête part de la position (secteur), le début du bloc
                    // vient ensuite — en 4G, 0,5 Mio d'avance inutile coûte 0,28 s
                    val from = if (off >= SKIP_MIN) off / SECTOR * SECTOR else 0
                    if (!inflight.containsKey(i)) scheduleLocked(i, runLocked(i, window), fromOffset = from)
                    readAheadLocked(i)
                    partial[i]
                }
            } ?: return@repeat                                     // arrivé entre-temps : relire le cache
            try {
                val filled = p.await(off, timeoutMs)
                return Triple(p.buf, off, filled - off)
            } catch (e: IOException) {
                lastError = e
                if (p.error == null) throw IOException("${e.message} (bloc $i)", e)   // délai dépassé (S7)
            }
        }
        throw lastError ?: IOException("bloc $i absent après lecture")
    }

    /** Octets du bloc [i] servis à VLC : la fenêtre avance (nouveau bloc) ou double à mi-bloc ([midBlock]). */
    private fun servedLocked(i: Long, off: Int) {
        lastServedNs = System.nanoTime()
        if (i != lastBlock) { advanceLocked(i); readAheadLocked(i) }   // lecture servie du cache : la fenêtre avance aussi
        else if (off >= BLOCK / 2 && !midBlock) {                      // mi-bloc atteint en lecture suivie
            midBlock = true; window = minOf(window * 2, capLocked()); readAheadLocked(i)
        }
    }

    private fun cachedOrPending(i: Long) = ram.containsKey(i) || inflight.containsKey(i) || partial.containsKey(i) ||
        (disk != null && key != null && disk.contains(key, i))

    private fun cachedLocked(i: Long): ByteArray? {
        ram[i]?.let { ramHits++; return it }
        if (disk == null || key == null) return null
        return disk.get(key, i)?.also { diskHits++; ram[i] = it }
    }

    /** Lecture du bloc [i] : la fenêtre double si [i] suit le bloc précédent, repart au minimum sur un saut ([midBlock]). */
    private fun advanceLocked(i: Long) {
        if (i != lastBlock) midBlock = false
        // saut dans un titre (chapitre) : la lecture anticipée d'ailleurs prendrait le débit du bloc attendu (4G)
        if (i != lastBlock && i != lastBlock + 1 && titleBlocks.isNotEmpty() && inTitle(i)) {
            for (a in aheads) if (i !in a.first - 1 until a.first + a.count && !a.cancelled) {
                a.cancelled = true; dbg { "annule avance ${a.first}+${a.count} (saut $i)" }
            }
        }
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

    // latence de la source (ms, moyennes glissantes) : délai jusqu'au 1er octet d'une requête (1er morceau reçu), puis
    // durée de réception d'un bloc de 1 Mio une fois la réponse partie (mesurée au fil des morceaux, même sur une
    // requête d'un seul bloc : FEAT-005b)
    private var latencyMs = -1.0
    private var blockMs = 0.0

    private fun measuredLocked(firstMs: Double?, nextMs: Double?) {
        if (firstMs != null) latencyMs = if (latencyMs < 0) firstMs else 0.7 * latencyMs + 0.3 * firstMs
        if (nextMs != null) blockMs = if (blockMs == 0.0) nextMs else 0.7 * blockMs + 0.3 * nextMs
        dbg { "mesure ${firstMs?.toInt()} ${nextMs?.toInt()} -> latence ${latencyMs.toInt()} bloc ${blockMs.toInt()}" }
    }

    /** Latence encore inconnue (aucune requête finie) : 2 Mio, le minimum ; les plages du menu la mesurent dès l'ouverture. */
    private fun inTitle(i: Long) = titleBlocks.isEmpty() || titleBlocks.any { i in it }

    /** Attente avant le 1er octet plus longue que la durée d'un bloc (Drive : 1,1 s contre 0,17 s). */
    private fun latencyBoundLocked() = latencyMs > 0 && (if (blockMs > 0) latencyMs > blockMs else latencyMs > SLOW_FIRST_BYTE_MS)

    private fun capLocked(): Int = when {
        !adaptiveWindow -> maxWindowBlocks
        latencyMs < 0 -> minOf(2, maxWindowBlocks)
        else -> windowCap(latencyMs + blockMs, blockMs, maxWindowBlocks)     // 1er bloc entier, puis un bloc
    }.coerceAtLeast(minWindowBlocks)

    /**
     * Préchargement au lancement d'un ISO du cloud : demande les blocs manquants des [blocks] blocs qui suivent la
     * dernière lecture de VLC (une requête par plage manquante, annulée par un saut comme une lecture anticipée), même
     * quand VLC ne lit plus (lecture en pause pour précharger). Rend [aheadBlocks]. Sans lecture encore : 0.
     */
    fun fillAhead(blocks: Int): Int = synchronized(this) {
        if (closed || lastBlock < 0) return 0
        var i = lastBlock + 1
        val end = minOf(blockCount, lastBlock + 1 + blocks)
        while (i < end) {
            if (cachedOrPending(i)) { i++; continue }
            var n = 1
            while (i + n < end && !cachedOrPending(i + n)) n++
            scheduleLocked(i, n, readAhead = true)
            i += n
        }
        aheadBlocksLocked(blocks)
    }

    /** Blocs consécutifs déjà en cache (mémoire ou disque) après la dernière lecture de VLC, au plus [max]. */
    fun aheadBlocks(max: Int): Int = synchronized(this) { aheadBlocksLocked(max) }

    private fun aheadBlocksLocked(max: Int): Int {
        if (lastBlock < 0) return 0
        var n = 0
        while (n < max && lastBlock + 1 + n < blockCount && (ram.containsKey(lastBlock + 1 + n) ||
                (disk != null && key != null && disk.contains(key, lastBlock + 1 + n)))) n++
        return if (lastBlock + 1 + n >= blockCount) max else n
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

    private val debug = System.getenv("LMP_STREAM_DEBUG") != null
    private val t0 = System.nanoTime()
    /** Journal de mise au point (variable d'environnement LMP_STREAM_DEBUG) ; ni URL ni jeton. */
    private inline fun dbg(msg: () -> String) { if (debug) System.err.println("[%6d ms] %s".format((System.nanoTime() - t0) / 1_000_000, msg())) }

    /**
     * Demande les blocs [first]..[first]+[count]-1 en une requête bornée ; chaque bloc est servi au fil de son arrivée
     * (`readPieces`, morceaux de [NET_PIECE], [Partial]) : à 10 Mbit/s, 8 Mio mettent ~7 s, et 1 Mio 0,56 s en 4G.
     * Rend l'attente du 1er bloc entier.
     */
    private fun scheduleLocked(
        first: Long, count: Int, isBackground: Boolean = false, readAhead: Boolean = false, chapter: Boolean = false,
        fromOffset: Int = 0,
    ): Completion<Unit> {
        // 1er bloc dont le début est déjà reçu (plage du menu) : demandé seul, pour ne demander que sa suite
        if (count > 1 && (spans[first * BLOCK]?.size ?: BLOCK) < BLOCK) {
            val f = scheduleLocked(first, 1, isBackground, readAhead, fromOffset = fromOffset)
            scheduleLocked(first + 1, count - 1, isBackground, readAhead)
            return f
        }
        dbg { "blocs $first+$count${if (isBackground) " (fond)" else ""}${if (readAhead) " (avance)" else ""}${if (chapter) " (chapitre)" else ""}" }
        val ahead = when {
            readAhead -> { preemptBackgroundLocked(); Ahead(first, count).also { readAheads++; aheads += it } }
            isBackground -> Ahead(first, count, chapter).also { backs += it }
            else -> { preemptBackgroundLocked(); null }                  // lecture attendue par VLC
        }
        val futures = List(count) { Completion<Unit>() }
        val parts = List(count) { k ->
            val b = first + k
            Partial(ByteArray((minOf(size, (b + 1) * BLOCK) - b * BLOCK).toInt()))
        }
        for (k in 0 until count) { inflight[first + k] = futures[k]; partial[first + k] = parts[k] }
        if (!isBackground) foreground++
        val start = first * BLOCK
        val len = (minOf(size, (first + count) * BLOCK) - start).toInt()
        // bloc seul dont le début est déjà là (plage prioritaire du menu) : ne demander que la suite
        val prefix = if (count == 1) spans[start]?.takeIf { it.size < len } else null
        if (prefix != null) { System.arraycopy(prefix, 0, parts[0].buf, 0, prefix.size); parts[0].advance(prefix.size) }
        // sinon, départ à la position du saut : le début du bloc [first] est demandé après le reste de la requête
        val skip = if (prefix == null && fromOffset in 1 until parts[0].buf.size) fromOffset else 0
        if (skip > 0) { parts[0].base = skip; parts[0].advance(skip) }
        pool.execute {
            val now = running.incrementAndGet()
            try {
                if (closed) throw IOException("source fermée")
                val head = prefix?.size ?: skip                                  // octets du bloc [first] non demandés ici
                val from = start + head
                val n = len - head
                synchronized(this) { maxConcurrent = maxOf(maxConcurrent, now); requests++; ranges += from to start + len - 1 }
                val t0 = System.nanoTime()
                var firstAt = 0L                                                 // 1er morceau reçu
                var firstLen = 0
                var last = t0                                                    // fin du bloc précédent
                remote.readPieces(from, n, NET_PIECE) { off0, piece ->           // plage bornée
                    if (closed) throw IOException("source fermée")             // S3 : abandon, la requête est coupée
                    if (ahead?.cancelled == true) throw Cancelled()
                    var pOff = 0
                    while (pOff < piece.size) {
                        val off = off0 + head + pOff                                 // dans la plage, depuis le bloc [first]
                        val k = off / BLOCK
                        val part = parts[k]
                        val inBlock = off % BLOCK
                        // départ à la position d'un saut : un morceau peut chevaucher deux blocs
                        val n = minOf(piece.size - pOff, part.buf.size - inBlock)
                        System.arraycopy(piece, pOff, part.buf, inBlock, n)
                        val done = inBlock + n == part.buf.size && (k > 0 || skip == 0)
                        val b = first + k
                        synchronized(this) {
                            val t = System.nanoTime()
                            // mesures seulement d'une requête seule : à plusieurs, le débit partagé gonflait la durée d'un
                            // bloc (×2-3 en 4G) et la fenêtre montait à 8 Mio (FEAT-005b)
                            val alone = running.get() == 1
                            if (firstAt == 0L) { firstAt = t; firstLen = piece.size; if (alone) measuredLocked((t - t0) / 1e6, null) }
                            networkBytes += n
                            if (chapter) chapterBytes += n
                            if (done) {
                                // durée d'un Mio : après le 1er morceau pour le 1er bloc de la requête, puis bloc à bloc
                                val got = if (k == 0) part.buf.size - head - firstLen else part.buf.size
                                val since = if (k == 0) firstAt else last
                                if (got >= BLOCK / 4 && alone) measuredLocked(null, (t - since) / 1e6 * BLOCK / got)
                                last = t
                                ram[b] = part.buf
                                fetchedBlocks += b
                                if (disk != null && key != null) disk.put(key, b, part.buf)
                                if (inflight[b] === futures[k]) inflight.remove(b)
                                if (partial[b] === part) partial.remove(b)
                            }
                        }
                        part.advance(inBlock + n)
                        if (done) futures[k].complete(Unit)
                        pOff += n
                    }
                }
                if (skip > 0) {                                                 // début du bloc du saut, en dernier
                    val p0 = parts[0]
                    synchronized(this) { requests++; ranges += start to start + skip - 1 }
                    remote.readPieces(start, skip, NET_PIECE) { o, piece ->
                        if (closed) throw IOException("source fermée")
                        if (ahead?.cancelled == true) throw Cancelled()
                        System.arraycopy(piece, 0, p0.buf, o, piece.size)
                        synchronized(this) { networkBytes += piece.size; if (chapter) chapterBytes += piece.size }
                    }
                    synchronized(this) {
                        ram[first] = p0.buf; fetchedBlocks += first
                        if (disk != null && key != null) disk.put(key, first, p0.buf)
                        if (inflight[first] === futures[0]) inflight.remove(first)
                        if (partial[first] === p0) partial.remove(first)
                    }
                    p0.prefixDone()
                    futures[0].complete(Unit)
                }
                futures.forEach { it.complete(Unit) }                       // sans effet sur les blocs déjà servis
            } catch (e: Throwable) {
                parts.forEach { it.fail(e) }
                futures.forEach { it.completeExceptionally(e) }
            } finally {
                running.decrementAndGet()
                synchronized(this) {
                    for (k in 0 until count) {
                        if (inflight[first + k] === futures[k]) inflight.remove(first + k)
                        if (partial[first + k] === parts[k]) partial.remove(first + k)
                    }
                    if (isBackground) backgroundRunning-- else foreground--
                    if (readAhead && ahead != null) { readAheads--; aheads -= ahead; if (lastBlock >= 0) readAheadLocked(lastBlock) }
                    if (isBackground && ahead != null) backs -= ahead
                    pumpBackgroundLocked()
                }
            }
        }
        return futures[0]
    }

    private fun await(f: Completion<Unit>, i: Long) {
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
            """"max_concurrent":$maxConcurrent,"max_background":$maxBackground,"chapter_requests":$chapterRequests,"chapter_bytes":$chapterBytes,"window_cap":${capLocked()},"latency_ms":${latencyMs.toInt()},"block_ms":${blockMs.toInt()},"fetched_blocks":${fetchedBlocks.size},"disk_blocks_at_open":${diskAtOpen.size},""" +
            """"refetched_from_disk":$refetchedFromDisk,"max_range_bytes":${ranges.maxOfOrNull { it.second - it.first + 1 } ?: 0}}"""
    }

    companion object {
        /** Débit maximal d'un DVD-Video (10,08 Mbit/s) en blocs de 1 Mio par seconde. */
        private const val DVD_BLOCKS_PER_S = 1.26
        /** Préchargement au lancement d'un ISO du cloud : ~10 s de DVD (1,26 Mio/s). */
        const val LAUNCH_AHEAD_BLOCKS = 13
        /** Fenêtre minimale d'un ISO du cloud : la lecture anticipée repart sous une demi-fenêtre, d'où ~8-16 Mio d'avance. */
        const val CLOUD_MIN_WINDOW_BLOCKS = 16

        /** FEAT-005b : granularité de réception d'un bloc (un bloc en cours est servi par morceaux de cette taille). */
        const val NET_PIECE = 64 * 1024

        /** FEAT-005b : un saut à au moins cette distance du début d'un bloc absent part de sa position. */
        const val SKIP_MIN = 128 * 1024

        /** Avant toute mesure de la durée d'un bloc : 1er octet au-delà de ce délai = source à latence élevée (Drive). */
        const val SLOW_FIRST_BYTE_MS = 500.0

        /** Sans lecture de VLC depuis ce délai, la source est libre pour le préchargement (menu fixe, pause). */
        private const val IDLE_NS = 1_500_000_000L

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

    /** S3 (FEAT-005b) : abandon de la lecture — files de fond vidées, requêtes en cours coupées, plus aucune requête. */
    override fun close() {
        closed = true
        synchronized(this) { background.clear(); chapterQueue.clear(); partial.values.forEach { it.fail(IOException("source fermée")) } }
        pool.shutdownNow()
        timer.shutdownNow()
        remote.close()
    }
}

/**
 * Blocs en RAM, les moins récemment lus évincés au-delà de [max]. Pas de sous-classe de LinkedHashMap : Kotlin y génère
 * des ponts vers `getOrDefault` / `remove(k, v)`, absents d'Android 6 (contrôle Animal Sniffer, API 23).
 */
private class RamLru(private val max: Int) {
    private val map = LinkedHashMap<Long, ByteArray>(64, 0.75f, true)
    fun containsKey(k: Long) = map.containsKey(k)
    operator fun get(k: Long): ByteArray? = map[k]
    operator fun set(k: Long, v: ByteArray) {
        map[k] = v
        if (map.size > max) map.entries.iterator().run { next(); remove() }
    }
}
