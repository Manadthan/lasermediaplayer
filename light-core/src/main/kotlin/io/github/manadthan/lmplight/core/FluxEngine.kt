package io.github.manadthan.lmplight.core

import java.util.Locale

/**
 * FEAT-030c — un flux lu par blocs : la vidéo de l'épisode (flux « virtuel » des secteurs des cellules, en mémoire)
 * ou le FLAC de la piste (fichier entier, cache disque). [timeMs] : instant (ms, sur l'axe propre du flux) de l'octet.
 */
class FluxStream(val name: String, val size: Long, val storage: BlockStorage, val timeMs: (Long) -> Long, val block: Int = FluxPolicy.BLOCK) {
    val blockCount: Long = (size + block - 1) / block
    fun blockLength(i: Long): Int = (minOf(size, (i + 1) * block) - i * block).toInt()
    internal val inflight = HashSet<Long>()
    /** Position de lecture de Media3 (octet), null tant que le flux n'est pas ouvert. */
    internal var reader: Long? = null
    /**
     * Données déjà dans le tampon de Media3 devant la position de lecture (ms, mesuré par le lecteur). L'avance =
     * ce tampon + l'écart (instant estimé) entre la position de lecture de Media3 et la fin du contigu en mémoire : les
     * erreurs de l'estimation au prorata (débit variable dans une cellule, FLAC à débit variable) s'annulent localement.
     */
    internal var bufferedMs = 0L
    /** Instant estimé de la position de lecture (pour l'éviction) : position de Media3 − son tampon. */
    internal fun playRef(): Long = timeMs(reader ?: 0) - bufferedMs
    /** Instant d'un octet relatif à la position de lecture. */
    internal fun rel(byte: Long): Long = timeMs(byte) - timeMs(reader ?: 0) + bufferedMs
    /** Bloc attendu par un lecteur bloqué. */
    internal var demand: Long? = null
    /** Tout le fichier est voulu (FLAC sur disque : rempli quand la vidéo a son avance). */
    val keepAll: Boolean get() = !storage.evictable

    companion object {
        /** Vidéo de l'épisode : instant d'un octet du flux virtuel, au prorata des secteurs dans sa cellule. */
        fun videoClock(tl: EpisodeTimeline): (Long) -> Long = { byte ->
            val v = byte / SECTOR
            if (tl.cells.isEmpty()) 0L else {
                val c = tl.cells[tl.cellAt(v.coerceAtMost(tl.totalSectors - 1))]
                val frac = ((byte - c.virtualStart * SECTOR).toDouble() / (c.cell.sectors * SECTOR)).coerceIn(0.0, 1.0)
                ((c.outStart + frac * c.duration) / 90).toLong()
            }
        }
    }
}

/**
 * FEAT-030c — FLAC : instant d'un octet au prorata de la durée lue dans `STREAMINFO` (en-tête, 1er bloc), sinon
 * [fallbackMs] (durée de la vidéo).
 */
class FlacClock(private val size: Long, private val fallbackMs: Long) : (Long) -> Long {
    @Volatile var durationMs: Long? = null; private set

    fun learn(head: ByteArray) {
        if (durationMs != null || head.size < 42) return
        if (head[0] != 'f'.code.toByte() || head[1] != 'L'.code.toByte() || head[2] != 'a'.code.toByte() || head[3] != 'C'.code.toByte()) return
        val b = { i: Int -> head[i].toLong() and 0xFF }
        val rate = (b(18) shl 12) or (b(19) shl 4) or (b(20) shr 4)
        val samples = ((b(21) and 0x0F) shl 32) or (b(22) shl 24) or (b(23) shl 16) or (b(24) shl 8) or b(25)
        if (rate > 0 && samples > 0) durationMs = samples * 1000 / rate
    }

    override fun invoke(byte: Long): Long = ((durationMs ?: fallbackMs) * (byte.toDouble() / size)).toLong()
}

/** FEAT-030c — une requête : [count] blocs consécutifs du flux [stream] à partir de [first]. */
data class FluxRequest(val stream: Int, val first: Long, val count: Int, val urgent: Boolean)

/**
 * FEAT-030c — décisions du flux optimisé, sans fil ni horloge (testables, rejouées par le simulateur des tests) :
 * quels blocs demander (plages exactes de l'épisode et du FLAC, jamais un bloc déjà en mémoire ou en route), quoi
 * évincer (borne mémoire Q3), quelle avance (S1, S3). L'appelant ([FluxRunner]) synchronise les appels.
 *
 * Ordre : (1) bloc attendu par un lecteur bloqué (requête urgente, 1-2 blocs) ; (2) le flux qui a le moins d'avance
 * sous sa cible (démarrage : [FluxPolicy.START_AHEAD_MS] + un bloc, ensuite [FluxPolicy.TARGET_AHEAD_MS]) ;
 * (3) quand la vidéo a son avance, le reste du FLAC (cache disque, relectures sans réseau).
 */
class FluxEngine(streams: List<FluxStream>, private val storeBytes: Long = FluxPolicy.STORE_BYTES) {
    private val _streams = streams.toMutableList()
    val streams: List<FluxStream> get() = _streams
    /** Après la 1re image : l'anticipation passe de la cible de démarrage à la cible de lecture. */
    var primed = false; private set
    /** Erreur définitive : les lecteurs bloqués la lèvent, plus aucune requête. */
    var fatal: FluxException? = null
    /** Octets reçus, requêtes, nouveaux essais (S7). */
    var bytes = 0L; private set
    var requests = 0; private set
    var retries = 0
    /** Octets reçus une 2e fois (bloc évincé puis redemandé) : S2 / A4 « données encore utiles non relues ». */
    var refetchedBytes = 0L; private set
    private val received = streams.map { java.util.BitSet() }.toMutableList()
    /** Pic de mémoire des blocs (A5). */
    var peakMemory = 0L; private set
    val inflightRequests: Int get() = active.size
    private val active = ArrayList<FluxRequest>()

    init {
        // FLAC déjà (en partie) dans le cache disque : durée lue dans son en-tête
        for (st in _streams) learnFlacClock(st)
    }

    private fun learnFlacClock(st: FluxStream) {
        val clock = st.timeMs as? FlacClock ?: return
        if (st.storage.has(0)) clock.learn(ByteArray(st.blockLength(0)).also { st.storage.read(0, 0, it, 0, it.size) })
    }

    /**
     * FEAT-030b A10 — remplace un seul flux (ex. piste FLAC, index 1) en gardant les autres flux intacts (vidéo en
     * mémoire : 0 octet vidéo jeté ni relu, avance vidéo gardée).
     */
    fun replaceStream(index: Int, stream: FluxStream) {
        active.removeAll { it.stream == index }
        _streams[index] = stream
        received[index] = java.util.BitSet()
        learnFlacClock(stream)
    }

    /** Annule les requêtes actives d'un flux (ou de tous si [streamIndex] == null) lors d'un saut. */
    fun cancelActive(streamIndex: Int? = null) {
        val it = active.iterator()
        while (it.hasNext()) {
            val r = it.next()
            if (streamIndex == null || r.stream == streamIndex) {
                it.remove()
                val st = _streams[r.stream]
                for (k in 0 until r.count) st.inflight -= r.first + k
            }
        }
    }

    fun onFirstFrame() { primed = true }

    /** Saut : jusqu'à la 1re image suivante, anticipation de démarrage (la bande passante va à la nouvelle position). */
    fun restart() { primed = false }

    /** Media3 lit le flux [s] à l'octet [pos]. */
    fun reader(s: Int, pos: Long) { streams[s].reader = pos }

    /** Tampon de Media3 devant la position de lecture pour le flux [s] (ms). */
    fun buffered(s: Int, ms: Long) { streams[s].bufferedMs = ms.coerceAtLeast(0) }

    fun demand(s: Int, block: Long?) { streams[s].demand = block }

    fun has(s: Int, block: Long) = streams[s].storage.has(block)

    /** Mémoire des blocs : reçus + en route (place réservée), flux en mémoire seulement. */
    val memoryBytes: Long get() = streams.sumOf { st ->
        st.storage.memoryBytes + if (st.storage.evictable) st.inflight.sumOf { st.blockLength(it).toLong() } else 0L
    }

    /** Fin du bloc contigu en mémoire à partir de [pos] (octet), sans dépasser [limit] blocs. */
    fun contiguousEnd(s: Int, pos: Long, limit: Long = Long.MAX_VALUE): Long {
        val st = streams[s]
        var b = pos / st.block
        var n = 0L
        while (b < st.blockCount && st.storage.has(b) && n < limit) { b++; n++ }
        return minOf(st.size, b * st.block).coerceAtLeast(pos)
    }

    /** Avance du flux (ms) : tampon de Media3 + contigu en mémoire après sa position de lecture ; MAX si tout est là. */
    fun aheadMs(s: Int): Long {
        val st = streams[s]
        val r = st.reader ?: return 0
        val end = contiguousEnd(s, r)
        if (end >= st.size) return Long.MAX_VALUE
        return st.rel(end)
    }

    /**
     * FEAT-048 S7 — débit nécessaire à la lecture des [FluxPolicy.NEED_WINDOW_MS] à venir (Mbit/s, vitesse 1×) ; un flux
     * dont tout le reste est là (FLAC en cache) ne compte pas.
     */
    fun needMbps(): Double = streams.indices.sumOf { s ->
        val st = streams[s]
        val from = st.reader ?: 0L
        val t0 = st.timeMs(from)
        if (from >= st.size || complete(s)) 0.0 else {
            var lo = from; var hi = st.size                       // 1er octet à t0 + 30 s (timeMs croît avec l'octet)
            while (hi - lo > SECTOR) {
                val mid = (lo + hi) / 2
                if (st.timeMs(mid) - t0 < FluxPolicy.NEED_WINDOW_MS) lo = mid else hi = mid
            }
            val ms = st.timeMs(hi.coerceAtMost(st.size - 1)) - t0
            if (ms <= 0) 0.0 else (hi - from) * 8.0 / ms / 1000.0
        }
    }

    /** Tout le reste du flux [s] est en mémoire. */
    fun complete(s: Int): Boolean = streams[s].reader?.let { contiguousEnd(s, it) >= streams[s].size } ?: false

    private fun target(s: Int): Long = if (primed) FluxPolicy.TARGET_AHEAD_MS else FluxPolicy.START_AHEAD_MS

    /** Prochaine requête à lancer, ou null. */
    fun next(): FluxRequest? {
        if (fatal != null) return null
        // (1) lecteur bloqué : 1 à 2 blocs, sur la place réservée
        for ((i, st) in streams.withIndex()) {
            val d = st.demand ?: continue
            if (st.storage.has(d) || d in st.inflight) continue
            // démarrage : Media3 a ses 2 s, il attendra la 1re image pour lire plus loin (A1)
            if (!primed && st.rel(d * st.block) > FluxPolicy.START_AHEAD_MS + FluxPolicy.START_MARGIN_MS) continue
            if (active.size >= FluxPolicy.PARALLEL + 1) return null
            return launch(i, d, FluxPolicy.URGENT_BLOCKS, urgent = true)
        }
        if (active.count { !it.urgent } >= FluxPolicy.PARALLEL || active.size >= FluxPolicy.PARALLEL + 1) return null
        // (2) le flux le moins en avance sous sa cible
        val cand = streams.indices.filter { streams[it].reader != null }
            .map { it to aheadMs(it) }.filter { (i, a) -> a < target(i) }.sortedBy { it.second }
        for ((i, a) in cand) {
            val first = nextMissing(i, streams[i].reader!!) ?: continue
            val st = streams[i]
            // démarrage : ne pas dépasser la cible de plus d'un bloc (A1 : octets lus avant la 1re image)
            if (!primed && st.rel(first * st.block) > target(i)) continue
            val want = if (a < FluxPolicy.STALL_MS || !primed) FluxPolicy.URGENT_BLOCKS else FluxPolicy.MAX_REQUEST_BLOCKS
            return launch(i, first, want, urgent = false) ?: continue
        }
        // (3) le reste du FLAC (disque) quand chacun a son avance
        if (primed && cand.isEmpty()) {
            for ((i, st) in streams.withIndex()) {
                if (!st.keepAll || st.reader == null) continue
                val first = nextMissing(i, 0) ?: continue
                return launch(i, first, FluxPolicy.MAX_REQUEST_BLOCKS, urgent = false)
            }
        }
        return null
    }

    private fun nextMissing(s: Int, from: Long): Long? {
        val st = streams[s]
        var b = from / st.block
        while (b < st.blockCount && (st.storage.has(b) || b in st.inflight)) b++
        return if (b < st.blockCount) b else null
    }

    private fun launch(s: Int, first: Long, want: Int, urgent: Boolean): FluxRequest? {
        val st = streams[s]
        var n = 0
        while (n < want && first + n < st.blockCount && !st.storage.has(first + n) && (first + n) !in st.inflight) n++
        if (n == 0) return null
        if (st.storage.evictable) {
            val need = (0 until n).sumOf { st.blockLength(first + it).toLong() }
            if (!makeRoom(need, protectFrom = st.reader ?: 0, s = s)) {
                if (!urgent) return null
                n = 1                                    // urgent : un bloc, quitte à évincer ce qui est derrière
                makeRoom(st.blockLength(first).toLong(), st.reader ?: 0, s, force = true)
            }
        }
        val r = FluxRequest(s, first, n, urgent)
        for (k in 0 until n) st.inflight += first + k
        active += r
        requests++
        return r
    }

    /**
     * Place pour [need] octets : évince d'abord les blocs derrière la position au-delà de [FluxPolicy.KEEP_BEHIND_MS]
     * (le plus loin d'abord), puis ceux devant au-delà de la cible, puis (si [force]) ceux derrière dans la fenêtre.
     */
    private fun makeRoom(need: Long, protectFrom: Long, s: Int, force: Boolean = false): Boolean {
        if (memoryBytes + need <= storeBytes) return true
        val victims = ArrayList<Pair<Int, Long>>()
        for ((i, st) in streams.withIndex()) {
            if (!st.storage.evictable) continue
            val reader = st.reader ?: 0
            val readerBlock = reader / st.block
            val play = st.playRef()
            val behindLimit = play - FluxPolicy.KEEP_BEHIND_MS
            val aheadLimit = play + FluxPolicy.TARGET_AHEAD_MS
            val blocks = st.storage.blocks()
            // derrière, hors fenêtre : du plus loin au plus près
            blocks.filter { it < readerBlock && st.timeMs((it + 1) * st.block) < behindLimit }.forEach { victims += i to it }
            // devant, au-delà de la cible : du plus loin au plus près
            blocks.filter { it > readerBlock && st.timeMs(it * st.block) > aheadLimit }.sortedDescending().forEach { victims += i to it }
            if (force) blocks.filter { it < readerBlock }.forEach { victims += i to it }
        }
        for ((i, b) in victims) {
            if (memoryBytes + need <= storeBytes) break
            streams[i].storage.remove(b)
        }
        return memoryBytes + need <= storeBytes
    }

    /** Bloc reçu. */
    fun onBlock(r: FluxRequest, block: Long, data: ByteArray) {
        val st = streams[r.stream]
        st.inflight -= block
        bytes += data.size
        val seen = received[r.stream]
        if (seen.get(block.toInt())) refetchedBytes += data.size else seen.set(block.toInt())
        st.storage.put(block, data)
        if (block == 0L) (st.timeMs as? FlacClock)?.learn(data)
        peakMemory = maxOf(peakMemory, memoryBytes)
        if (st.demand == block) st.demand = null
    }

    /** Requête terminée (reçue entièrement, ou abandonnée : blocs non reçus libérés). */
    fun onDone(r: FluxRequest) {
        active.remove(r)
        val st = streams[r.stream]
        for (k in 0 until r.count) st.inflight -= r.first + k
    }

    /** Lit jusqu'à [length] octets du flux [s] à [pos] s'ils sont en mémoire ; -1 si le bloc manque. */
    fun read(s: Int, pos: Long, out: ByteArray, at: Int, length: Int): Int {
        val st = streams[s]
        if (pos >= st.size) return 0
        val b = pos / st.block
        if (!st.storage.has(b)) return -1
        val off = (pos - b * st.block).toInt()
        val n = minOf(length, st.blockLength(b) - off)
        st.storage.read(b, off, out, at, n)
        return n
    }

    /** Résumé (journal). */
    fun summary(): String = streams.indices.joinToString(" ") { i ->
        val a = aheadMs(i)
        String.format(Locale.ROOT, "avance_%s=%s", streams[i].name, if (a == Long.MAX_VALUE) "fin" else String.format(Locale.ROOT, "%.1f s", a / 1000.0))
    }
}
