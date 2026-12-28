package io.github.manadthan.lmplight.dvdnav

import io.github.manadthan.lmplight.core.DvdSpuDecoder
import io.github.manadthan.lmplight.core.MenuAc3Demuxer
import io.github.manadthan.lmplight.core.MenuHandoff
import io.github.manadthan.lmplight.core.Mpeg2EsParser
import io.github.manadthan.lmplight.core.RangeFetcher
import io.github.manadthan.lmplight.core.SequenceInfo
import io.github.manadthan.lmplight.core.SpuAssembler
import io.github.manadthan.lmplight.core.SpuImage
import io.github.manadthan.lmplight.core.VideoFrame
import io.github.manadthan.lmplight.core.VideoSink
import io.github.manadthan.lmplight.core.VobDemuxer
import io.github.manadthan.lmplight.mpeg2.Mpeg2Native
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.LinkedHashMap
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/** FEAT-031a — un bouton interactif du menu DVD en coordonnées vidéo natives (720×480 NTSC ou 720×576 PAL). */
data class DvdMenuButton(
    val id: Int,
    val x1: Int,
    val y1: Int,
    val x2: Int,
    val y2: Int,
) {
    fun contains(x: Int, y: Int): Boolean = x in x1..x2 && y in y1..y2
}

/**
 * FEAT-031a — lecteur d'octets avec cache LRU par blocs de 256 Kio (cap 24 Mio) + lecture anticipée séquentielle
 * parallèle (jusqu'à 6 blocs = 1,5 Mio d'avance sur 3 travailleurs, uniquement en lecture continue) au-dessus d'un
 * [RangeFetcher] (Drive ou fichier local). Élimine les saccades réseau sur les annonces d'avant-menu et les menus
 * animés tout en gardant zéro prélecture spéculative sur les accès aléatoires IFO/UDF (A2 ≤ 15 Mo).
 */
class BlockCachedReader(
    private val fetcher: RangeFetcher,
    private val totalSize: Long,
    private val blockSize: Int = 256 * 1024,
    private val maxBlocks: Int = 112, // 28 Mio max
    private val prefetchAhead: Int = 8,
    private val workers: Int = 4,
    private val retries: Int = 2,
    private val retryDelayMs: Long = 200L,
    private val onWarn: (String) -> Unit = {},
) : DvdNavReader, AutoCloseable {
    val fetchedBytes = AtomicLong(0)
    val fetchCount = AtomicLong(0)

    private val closed = AtomicBoolean(false)
    private val cacheLock = Any()
    private val cache = object : LinkedHashMap<Long, ByteArray>(maxBlocks, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean = size > maxBlocks
    }
    private val inflight = HashMap<Long, Future<ByteArray>>()
    private var lastBlockIdx = -2L
    private var seqRun = 0
    private val prefetchExec = Executors.newFixedThreadPool(workers.coerceAtLeast(1)) { r ->
        Thread(r, "LmpLight-dvdmenu-prefetch").apply { isDaemon = true }
    }

    override fun readAt(offset: Long, dst: ByteArray, len: Int): Int {
        if (closed.get() || offset < 0L || offset >= totalSize || len <= 0) return 0
        val want = minOf(len.toLong(), totalSize - offset).toInt()
        var done = 0
        var pos = offset
        while (done < want && !closed.get()) {
            val blockIdx = pos / blockSize
            val blockOff = (pos % blockSize).toInt()
            val block = getBlock(blockIdx)
            if (block.isEmpty()) break
            val avail = block.size - blockOff
            if (avail <= 0) break
            val n = minOf(want - done, avail)
            System.arraycopy(block, blockOff, dst, done, n)
            done += n
            pos += n
        }
        return done
    }

    private fun getBlock(idx: Long): ByteArray {
        val future: Future<ByteArray>?
        val cached: ByteArray?
        synchronized(cacheLock) {
            if (idx == lastBlockIdx + 1) {
                seqRun++
            } else if (idx != lastBlockIdx) {
                seqRun = 0
            }
            lastBlockIdx = idx
            cached = cache[idx]
            if (cached != null) {
                if (seqRun >= 1) scheduleWindowLocked(idx)
                return cached
            }
            future = inflight[idx] ?: submitLocked(idx)
            if (seqRun >= 1) scheduleWindowLocked(idx)
        }
        var bytes = if (future != null) {
            runCatching { future.get(20, java.util.concurrent.TimeUnit.SECONDS) }.onFailure { err ->
                if (!closed.get()) {
                    val cause = (err as? java.util.concurrent.ExecutionException)?.cause ?: err
                    onWarn("Menu DVD : bloc $idx échoué (${cause.javaClass.simpleName}: ${cause.message})")
                }
            }.getOrElse { ByteArray(0) }
        } else {
            runCatching { fetchBlock(idx) }.onFailure { err ->
                if (!closed.get()) onWarn("Menu DVD : bloc $idx échoué (${err.javaClass.simpleName}: ${err.message})")
            }.getOrElse { ByteArray(0) }
        }
        var attempt = 0
        while (bytes.isEmpty() && attempt < retries && !closed.get()) {
            attempt++
            if (retryDelayMs > 0L) runCatching { Thread.sleep(retryDelayMs * attempt) }
            if (closed.get()) break
            bytes = runCatching { fetchBlock(idx) }.onFailure { err ->
                if (!closed.get()) onWarn("Menu DVD : bloc $idx nouvel essai $attempt/$retries échoué (${err.javaClass.simpleName})")
            }.getOrElse { ByteArray(0) }
        }
        synchronized(cacheLock) {
            inflight.remove(idx)
            if (bytes.isNotEmpty() && !closed.get()) cache[idx] = bytes
        }
        return bytes
    }

    private fun scheduleWindowLocked(currentIdx: Long) {
        if (closed.get()) return
        val ahead = if (seqRun >= 2) prefetchAhead else minOf(4, prefetchAhead)
        for (d in 1..ahead) {
            val nextIdx = currentIdx + d
            if (nextIdx * blockSize >= totalSize) break
            if (!cache.containsKey(nextIdx) && !inflight.containsKey(nextIdx)) {
                submitLocked(nextIdx)
            }
        }
    }

    private fun submitLocked(idx: Long): Future<ByteArray>? {
        if (closed.get() || idx * blockSize >= totalSize) return null
        val f = runCatching {
            prefetchExec.submit<ByteArray> {
                try {
                    val data = fetchBlock(idx)
                    if (data.isNotEmpty()) {
                        synchronized(cacheLock) {
                            if (!closed.get()) cache[idx] = data
                        }
                    }
                    data
                } finally {
                    synchronized(cacheLock) { inflight.remove(idx) }
                }
            }
        }.getOrNull() ?: return null
        inflight[idx] = f
        return f
    }

    private fun fetchBlock(idx: Long): ByteArray {
        val start = idx * blockSize
        val len = minOf(blockSize.toLong(), totalSize - start)
        if (len <= 0L || closed.get()) return ByteArray(0)
        val out = ByteArrayOutputStream(len.toInt())
        fetcher.fetch(start, len) { b, o, n -> out.write(b, o, n) }
        val bytes = out.toByteArray()
        fetchedBytes.addAndGet(bytes.size.toLong())
        fetchCount.incrementAndGet()
        return bytes
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        synchronized(cacheLock) {
            inflight.values.forEach { it.cancel(true) }
            inflight.clear()
        }
        prefetchExec.shutdownNow()
    }
}

/**
 * FEAT-031a — extrait le flux élémentaire MPEG-2 vidéo (`0xE0`) des secteurs DVD de 2 048 octets renvoyés par
 * `libdvdnav` (`DVDNAV_BLOCK_OK`), le découpe en unités d'accès complètes via [Mpeg2EsParser] (sans jamais couper
 * une image en deux), et le décode via [Mpeg2Native] (le décodeur FFmpeg intégré).
 */
class MenuVideoDecoder(
    private val onAspect: (Float) -> Unit = {},
) : AutoCloseable {
    private var mpeg2Handle: Long = 0L
    private var directIn: ByteBuffer = ByteBuffer.allocateDirect(262144)
    private var yuvBuf: ByteBuffer = ByteBuffer.allocateDirect(720 * 576 * 3 / 2)
    private val info = LongArray(Mpeg2Native.INFO)
    private var currentCallback: ((ByteBuffer, Int, Int, Long) -> Unit)? = null
    private var lastAspect: Float = 0f
    var width = 720; private set
    var height = 480; private set
    var framesDecoded = 0; private set

    private val esParser = Mpeg2EsParser(object : VideoSink {
        override fun onSequence(info: SequenceInfo) {
            val aspect = info.displayAspect?.toFloat() ?: (4f / 3f)
            if (aspect != lastAspect) {
                lastAspect = aspect
                onAspect(aspect)
            }
        }

        override fun onFrame(frame: VideoFrame) {
            val cb = currentCallback ?: return
            decodeAccessUnit(frame.data, frame.pts, cb)
        }
    })

    private fun ensureOpen(): Boolean {
        if (mpeg2Handle != 0L) return true
        if (!Mpeg2Native.status.available) return false
        mpeg2Handle = Mpeg2Native.nativeOpen(2, null, null)
        return mpeg2Handle != 0L
    }

    /** Alimente un secteur DVD de 2 048 octets ; invoque [onFrame] (yuv, w, h, pts90k) pour chaque image complète. */
    fun feedSector(sector: ByteArray, len: Int, onFrame: (ByteBuffer, Int, Int, Long) -> Unit) {
        if (len < 14) return
        // En-tête Pack MPEG-2 : 00 00 01 BA
        if (sector[0] != 0.toByte() || sector[1] != 0.toByte() || sector[2] != 1.toByte() || (sector[3].toInt() and 0xFF) != 0xBA) return
        currentCallback = onFrame
        val stuffing = sector[13].toInt() and 0x07
        var pos = 14 + stuffing
        while (pos + 6 <= len) {
            if (sector[pos] != 0.toByte() || sector[pos + 1] != 0.toByte() || sector[pos + 2] != 1.toByte()) break
            val streamId = sector[pos + 3].toInt() and 0xFF
            val pesLen = ((sector[pos + 4].toInt() and 0xFF) shl 8) or (sector[pos + 5].toInt() and 0xFF)
            val next = if (pesLen == 0) len else minOf(len, pos + 6 + pesLen)
            if (streamId == 0xE0 && pos + 9 <= next) {
                val flags = sector[pos + 7].toInt() and 0xFF
                val hdrLen = sector[pos + 8].toInt() and 0xFF
                val dataStart = pos + 9 + hdrLen
                val pts = if ((flags and 0x80) != 0 && pos + 14 <= next) VobDemuxer.readPts(sector, pos + 9) else null
                if (dataStart < next) {
                    esParser.feed(sector, dataStart, next - dataStart, pts, 0)
                }
            }
            pos = next
        }
    }

    /** Force le décodage des images accumulées (still frame / fin de cellule) puis réinitialise pour la cellule suivante. */
    fun flush(onFrame: (ByteBuffer, Int, Int, Long) -> Unit) {
        currentCallback = onFrame
        esParser.flush()
        if (mpeg2Handle != 0L) {
            while (Mpeg2Native.nativeDrain(mpeg2Handle, info) == 1) {
                emitFrame(onFrame)
            }
            Mpeg2Native.nativeFlush(mpeg2Handle)
        }
        esParser.resync()
    }

    private fun decodeAccessUnit(data: ByteArray, pts90k: Long, onFrame: (ByteBuffer, Int, Int, Long) -> Unit) {
        if (data.isEmpty() || !ensureOpen()) return
        if (directIn.capacity() < data.size) {
            directIn = ByteBuffer.allocateDirect(maxOf(data.size, directIn.capacity() * 2))
        }
        directIn.clear()
        directIn.put(data)
        directIn.flip()
        if (Mpeg2Native.nativeDecode(mpeg2Handle, directIn, 0, data.size, pts90k, info) == 1) {
            emitFrame(onFrame)
        }
    }

    private fun emitFrame(onFrame: (ByteBuffer, Int, Int, Long) -> Unit) {
        val w = info[0].toInt()
        val h = info[1].toInt()
        if (w <= 0 || h <= 0) return
        width = w; height = h
        val need = w * h + 2 * ((w + 1) / 2) * ((h + 1) / 2)
        if (yuvBuf.capacity() < need) yuvBuf = ByteBuffer.allocateDirect(need)
        if (Mpeg2Native.nativeCopy(mpeg2Handle, yuvBuf, w, (w + 1) / 2) == 0) {
            framesDecoded++
            onFrame(yuvBuf, w, h, info[2])
        }
    }

    override fun close() {
        currentCallback = null
        if (mpeg2Handle != 0L) {
            Mpeg2Native.nativeClose(mpeg2Handle)
            mpeg2Handle = 0L
        }
        esParser.resync()
    }
}

/**
 * FEAT-031a — session interactive `libdvdnav` isolée : tourne sur un seul fil dédié uniquement tant que le menu DVD est
 * affiché. Sur `STILL_FRAME`, le fil attend sur un verrou (0 % CPU). Dès qu'un titre vidéo est atteint ou que
 * l'utilisateur quitte, [close] détruit immédiatement la session native (0 thread, 0 impact sur `EpisodePlayer`).
 */
class DvdMenuSession(
    private val reader: DvdNavReader,
    private val onFrame: (yuv: ByteBuffer, width: Int, height: Int) -> Unit = { _, _, _ -> },
    private val onAspect: (Float) -> Unit = {},
    private val onButtons: (List<DvdMenuButton>, Int) -> Unit = { _, _ -> },
    private val onSpu: (SpuImage, IntArray, List<DvdMenuButton>, Int) -> Unit = { _, _, _, _ -> },
    private val onAc3Frame: (ByteArray) -> Unit = {},
    private val shouldHandoffToEpisode: (title: Int, chapter: Int) -> Boolean = { _, _ -> true },
    private val onTitleEntered: (title: Int, chapter: Int) -> Unit = { _, _ -> },
    private val onError: (String) -> Unit = {},
    private val playPreMenuIntros: Boolean = true,
    private val pacePlayback: Boolean = true,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    @Volatile private var handle: Long = 0L
    @Volatile private var pendingAction: (() -> Unit)? = null
    @Volatile private var currentButtons: List<DvdMenuButton> = emptyList()
    @Volatile private var currentHighlight: Int = 1
    @Volatile private var inBonusTitle: Boolean = false
    private val handoff = MenuHandoff()
    private var clockBasePts: Long = -1L
    private var clockBaseWallNs: Long = 0L
    private var thread: Thread? = null

    val buttons: List<DvdMenuButton> get() = currentButtons
    val highlight: Int get() = currentHighlight
    val playingBonus: Boolean get() = inBonusTitle

    fun start() {
        if (thread != null) return
        thread = Thread({ loop() }, "LmpLight-dvdmenu").apply {
            isDaemon = true
            start()
        }
    }

    /**
     * Clic tactile en coordonnées DVD (0..719, 0..479/575).
     * Important : ne JAMAIS appeler `nativeStillSkip` après `nativeMouseActivate` : `libdvdnav` exécute déjà la
     * commande VM du bouton et quitte l'image fixe courante ; un `still_skip` supplémentaire sauterait l'image fixe
     * du menu de destination (ex. sous-menu des épisodes) et mènerait à `DVDNAV_STOP`.
     */
    fun tap(dvdX: Int, dvdY: Int) {
        postAction {
            val h = handle
            if (h != 0L) {
                val hit = DvdNavNative.nativeMouseActivate(h, dvdX, dvdY) != 0
                if (hit) handoff.onChosen()
                if (!hit && currentButtons.isEmpty()) {
                    DvdNavNative.nativeStillSkip(h)
                }
            }
        }
    }

    /** Active directement un bouton par son numéro (1..N). */
    fun activateButton(buttonId: Int) {
        postAction {
            val h = handle
            if (h != 0L) {
                if (DvdNavNative.nativeActivateButton(h, buttonId) != 0) handoff.onChosen()
            }
        }
    }

    fun jumpRootMenu() {
        postAction {
            val h = handle
            if (h != 0L) {
                inBonusTitle = false
                resetClock()
                if (DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_ROOT) == 0) {
                    DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_TITLE)
                }
            }
        }
    }

    private fun postAction(action: () -> Unit) {
        lock.withLock {
            pendingAction = action
            wake.signalAll()
        }
    }

    private fun resetClock() {
        clockBasePts = -1L
        clockBaseWallNs = 0L
    }

    private fun paceAndEmit(yuv: ByteBuffer, w: Int, h: Int, pts90k: Long) {
        if (closed.get()) return
        if (pacePlayback && pts90k >= 0L) {
            val now = System.nanoTime()
            if (clockBasePts < 0L || pts90k < clockBasePts) {
                clockBasePts = pts90k
                clockBaseWallNs = now
            } else {
                val targetNs = clockBaseWallNs + (pts90k - clockBasePts) * 1_000_000_000L / 90_000L
                val waitNs = targetNs - now
                if (waitNs > 2_000_000_000L || waitNs < -150_000_000L) {
                    // Discontinuité PTS (> 2 s) ou retard réseau (> 150 ms) : réancrer l'horloge pour éviter les rafales
                    clockBasePts = pts90k
                    clockBaseWallNs = now
                } else if (waitNs > 1_000_000L) {
                    var rem = waitNs
                    lock.withLock {
                        while (!closed.get() && pendingAction == null && rem > 0L) {
                            rem = wake.awaitNanos(rem)
                        }
                    }
                }
            }
        }
        if (!closed.get()) onFrame(yuv, w, h)
    }

    private fun loop() {
        if (!DvdNavNative.available) {
            onError("Bibliothèque native libdvdnav indisponible")
            return
        }
        val err = arrayOfNulls<String>(1)
        val h = DvdNavNative.nativeOpen(reader, err)
        if (h == 0L) {
            onError(err[0] ?: "Impossible d'ouvrir l'ISO dans libdvdnav")
            return
        }
        handle = h
        val buf = ByteArray(2048)
        val meta = IntArray(6)
        val clut = IntArray(16)
        val decoder = MenuVideoDecoder(onAspect)
        val spuAssembler = SpuAssembler()
        val ac3Demuxer = MenuAc3Demuxer()
        var lastSpu: SpuImage? = null
        val frameSink: (ByteBuffer, Int, Int, Long) -> Unit = { yuv, w, fh, pts -> paceAndEmit(yuv, w, fh, pts) }
        try {
            while (!closed.get()) {
                runPendingAction()
                val ev = DvdNavNative.nativeNextBlock(h, buf, meta)
                if (ev < 0) {
                    if (!closed.get()) onError("Erreur de lecture libdvdnav")
                    break
                }
                if (ev == DvdNavNative.STOP) break
                val isVts = meta[2] != 0
                val title = meta[3]
                val part = meta[4]
                if (isVts && title > 0) {
                    when (handoff.onTitle(shouldHandoffToEpisode(title, part), skipIntros = !playPreMenuIntros)) {
                        MenuHandoff.Action.PLAYER -> {
                            // Titre du catalogue : fermeture immédiate et bascule vers EpisodePlayer
                            if (!closed.get()) onTitleEntered(title, part)
                            break
                        }
                        MenuHandoff.Action.ROOT_MENU -> {
                            // Fin des annonces d'avant-menu sur un disque qui enchaîne vers Play All (ex. DBZ Vol. 18) :
                            // comme l'utilisateur a demandé le menu DVD, bascule vers le menu racine.
                            resetClock()
                            if (DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_ROOT) == 0) {
                                DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_TITLE)
                            }
                            continue
                        }
                        // FEAT-031b : bonus / titre hors catalogue lu directement avec son AC-3
                        MenuHandoff.Action.STAY -> if (handoff.menuShown) inBonusTitle = true
                    }
                } else {
                    inBonusTitle = false
                }
                when (ev) {
                    DvdNavNative.BLOCK_OK -> {
                        val len = meta[0]
                        decoder.feedSector(buf, len, frameSink)
                        spuAssembler.feedSector(buf, len) { pkt ->
                            if (closed.get()) return@feedSector
                            DvdNavNative.nativeClut(h, clut)
                            DvdSpuDecoder.decode(pkt, clut)?.let { img ->
                                lastSpu = img
                                if (!closed.get()) onSpu(img, clut.copyOf(), currentButtons, currentHighlight)
                            }
                        }
                        ac3Demuxer.feedSector(buf, len) { frame ->
                            if (!closed.get()) onAc3Frame(frame)
                        }
                    }
                    DvdNavNative.SPU_CLUT_CHANGE -> {
                        DvdNavNative.nativeClut(h, clut)
                        if (!closed.get()) lastSpu?.let { onSpu(it, clut.copyOf(), currentButtons, currentHighlight) }
                    }
                    DvdNavNative.NAV_PACKET, DvdNavNative.HIGHLIGHT -> {
                        currentHighlight = meta[5].coerceAtLeast(1)
                        if (refreshButtons(h)) {
                            handoff.onButtons()
                            if (!closed.get()) lastSpu?.let { onSpu(it, clut.copyOf(), currentButtons, currentHighlight) }
                        } else if (!playPreMenuIntros && !handoff.jumpedToRoot && !handoff.menuShown) {
                            // Mode saut d'intro : saut direct au menu racine (A1/A2 ≤ 15 Mo)
                            if (DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_ROOT) != 0 ||
                                DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_TITLE) != 0) {
                                handoff.onRootJump()
                                resetClock()
                            }
                        }
                    }
                    DvdNavNative.STILL_FRAME -> {
                        decoder.flush(frameSink)
                        resetClock()
                        if (refreshButtons(h)) handoff.onButtons()
                        if (!closed.get()) lastSpu?.let { onSpu(it, clut.copyOf(), currentButtons, currentHighlight) }
                        val stillSec = meta[1]
                        if (!playPreMenuIntros && !handoff.menuShown && !handoff.jumpedToRoot) {
                            handoff.onRootJump()
                            DvdNavNative.nativeStillSkip(h)
                            if (DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_ROOT) == 0) {
                                DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_TITLE)
                            }
                            continue
                        }
                        waitStill(stillSec)
                        if (!closed.get() && stillSec in 1..254) {
                            DvdNavNative.nativeStillSkip(h)
                        }
                    }
                    DvdNavNative.CELL_CHANGE, DvdNavNative.VTS_CHANGE, DvdNavNative.HOP_CHANNEL -> {
                        decoder.flush(frameSink)
                        resetClock()
                        spuAssembler.reset()
                        lastSpu = null
                        ac3Demuxer.reset()
                        DvdNavNative.nativeClut(h, clut)
                        if (refreshButtons(h)) handoff.onButtons()
                    }
                }
            }
        } catch (t: Throwable) {
            if (!closed.get()) onError(t.message ?: t.javaClass.simpleName)
        } finally {
            decoder.close()
            (reader as? AutoCloseable)?.let { runCatching { it.close() } }
            handle = 0L
            DvdNavNative.nativeClose(h)
        }
    }

    private fun runPendingAction() {
        val act = lock.withLock {
            val a = pendingAction
            pendingAction = null
            a
        }
        act?.invoke()
    }

    private fun waitStill(stillSec: Int) {
        if (!pacePlayback && stillSec in 1..254) return
        lock.withLock {
            if (closed.get() || pendingAction != null) return
            if (stillSec == 0xFF || stillSec <= 0) {
                while (!closed.get() && pendingAction == null) {
                    wake.await()
                }
            } else {
                var nanos = stillSec * 1_000_000_000L
                while (!closed.get() && pendingAction == null && nanos > 0L) {
                    nanos = wake.awaitNanos(nanos)
                }
            }
        }
    }

    private fun refreshButtons(h: Long): Boolean {
        if (closed.get()) return false
        val raw = DvdNavNative.nativeButtons(h)
        val list = ArrayList<DvdMenuButton>(raw.size / 5)
        var i = 0
        while (i + 4 < raw.size) {
            list += DvdMenuButton(raw[i], raw[i + 1], raw[i + 2], raw[i + 3], raw[i + 4])
            i += 5
        }
        if (list != currentButtons) {
            currentButtons = list
            if (!closed.get()) onButtons(list, currentHighlight)
        }
        return list.isNotEmpty()
    }

    override fun close() = close(waitMs = 2000L)

    /** FEAT-092 S1 — [waitMs] = 0 côté UI pour ne jamais bloquer le fil principal (les tests gardent 2000 ms). */
    fun close(waitMs: Long) {
        if (!closed.compareAndSet(false, true)) return
        lock.withLock { wake.signalAll() }
        (reader as? AutoCloseable)?.let { runCatching { it.close() } }
        thread?.let { t ->
            t.interrupt()
            if (waitMs > 0L && t !== Thread.currentThread()) runCatching { t.join(waitMs) }
        }
        thread = null
    }
}
