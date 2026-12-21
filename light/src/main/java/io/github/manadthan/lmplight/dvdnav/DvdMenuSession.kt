package io.github.manadthan.lmplight.dvdnav

import io.github.manadthan.lmplight.core.DvdSpuDecoder
import io.github.manadthan.lmplight.core.MenuAc3Demuxer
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
 * FEAT-031a — lecteur d'octets avec cache LRU par blocs de 256 Kio (cap 16 Mio) + lecture anticipée séquentielle
 * (1 bloc d'avance uniquement en lecture continue) au-dessus d'un [RangeFetcher] (Drive ou fichier local).
 * Réduit fortement le nombre de requêtes HTTP séquentielles sur les menus animés et annonces d'avant-menu tout en
 * gardant les lectures IFO/menu racine sous 15 Mo (A2).
 */
class BlockCachedReader(
    private val fetcher: RangeFetcher,
    private val totalSize: Long,
    private val blockSize: Int = 256 * 1024,
    private val maxBlocks: Int = 64, // 16 Mio max
) : DvdNavReader, AutoCloseable {
    val fetchedBytes = AtomicLong(0)
    val fetchCount = AtomicLong(0)

    private val closed = AtomicBoolean(false)
    private val cache = object : LinkedHashMap<Long, ByteArray>(maxBlocks, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean = size > maxBlocks
    }
    private var lastMissIdx = -2L
    private var prefetchIdx = -1L
    private var prefetchFuture: Future<ByteArray>? = null
    private var prefetchExec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "LmpLight-dvdmenu-prefetch").apply { isDaemon = true }
    }

    @Synchronized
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
        cache[idx]?.let {
            if (idx == lastMissIdx + 1) schedulePrefetch(idx + 1)
            return it
        }
        val bytes = if (prefetchIdx == idx && prefetchFuture != null) {
            val f = prefetchFuture!!
            prefetchIdx = -1L
            prefetchFuture = null
            runCatching { f.get() }.getOrElse { fetchBlock(idx) }
        } else {
            fetchBlock(idx)
        }
        val sequential = idx == lastMissIdx + 1
        lastMissIdx = idx
        if (bytes.isNotEmpty()) {
            cache[idx] = bytes
            if (sequential) schedulePrefetch(idx + 1)
        }
        return bytes
    }

    private fun schedulePrefetch(nextIdx: Long) {
        if (closed.get() || cache.containsKey(nextIdx) || prefetchIdx == nextIdx) return
        if (nextIdx * blockSize >= totalSize) return
        prefetchIdx = nextIdx
        prefetchFuture = runCatching {
            prefetchExec.submit<ByteArray> { fetchBlock(nextIdx) }
        }.getOrNull()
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
        prefetchFuture?.cancel(true)
        prefetchFuture = null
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
        mpeg2Handle = Mpeg2Native.nativeOpen(1, null, null)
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

    /** Clic tactile en coordonnées DVD (0..719, 0..479/575). Ne saute pas le still frame si le clic est hors bouton. */
    fun tap(dvdX: Int, dvdY: Int) {
        postAction {
            val h = handle
            if (h != 0L) {
                val hit = DvdNavNative.nativeMouseActivate(h, dvdX, dvdY) != 0
                if (hit || currentButtons.isEmpty()) {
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
                if (DvdNavNative.nativeActivateButton(h, buttonId) != 0) {
                    DvdNavNative.nativeStillSkip(h)
                }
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
                DvdNavNative.nativeStillSkip(h)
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
                if (waitNs > 2_000_000_000L) {
                    // Discontinuité PTS (> 2 s) : réancrer l'horloge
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
        var jumpedToRoot = false
        var menuShown = false
        val frameSink: (ByteBuffer, Int, Int, Long) -> Unit = { yuv, w, fh, pts -> paceAndEmit(yuv, w, fh, pts) }
        try {
            while (!closed.get()) {
                runPendingAction()
                val ev = DvdNavNative.nativeNextBlock(h, buf, meta)
                if (ev < 0 || ev == DvdNavNative.STOP) break
                val isVts = meta[2] != 0
                val title = meta[3]
                val part = meta[4]
                if (isVts && title > 0) {
                    if (menuShown) {
                        if (shouldHandoffToEpisode(title, part)) {
                            // Titre du catalogue : fermeture immédiate et bascule vers EpisodePlayer
                            onTitleEntered(title, part)
                            break
                        } else {
                            // FEAT-031b : bonus / titre hors catalogue lu directement avec son AC-3
                            inBonusTitle = true
                        }
                    } else if (!jumpedToRoot && (!playPreMenuIntros || shouldHandoffToEpisode(title, part))) {
                        // Fin des annonces d'avant-menu sur un disque qui enchaîne vers Play All (ex. DBZ Vol. 18) :
                        // comme l'utilisateur a demandé le menu DVD, bascule vers le menu racine.
                        jumpedToRoot = true
                        resetClock()
                        if (DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_ROOT) == 0) {
                            DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_TITLE)
                        }
                        continue
                    }
                } else {
                    inBonusTitle = false
                }
                when (ev) {
                    DvdNavNative.BLOCK_OK -> {
                        val len = meta[0]
                        decoder.feedSector(buf, len, frameSink)
                        spuAssembler.feedSector(buf, len) { pkt ->
                            DvdNavNative.nativeClut(h, clut)
                            DvdSpuDecoder.decode(pkt, clut)?.let { img ->
                                lastSpu = img
                                onSpu(img, clut.copyOf(), currentButtons, currentHighlight)
                            }
                        }
                        ac3Demuxer.feedSector(buf, len, onAc3Frame)
                    }
                    DvdNavNative.SPU_CLUT_CHANGE -> {
                        DvdNavNative.nativeClut(h, clut)
                        lastSpu?.let { onSpu(it, clut.copyOf(), currentButtons, currentHighlight) }
                    }
                    DvdNavNative.NAV_PACKET, DvdNavNative.HIGHLIGHT -> {
                        currentHighlight = meta[5].coerceAtLeast(1)
                        if (refreshButtons(h)) {
                            menuShown = true
                            lastSpu?.let { onSpu(it, clut.copyOf(), currentButtons, currentHighlight) }
                        } else if (!playPreMenuIntros && !jumpedToRoot && !menuShown) {
                            // Mode saut d'intro : saut direct au menu racine (A1/A2 ≤ 15 Mo)
                            if (DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_ROOT) != 0 ||
                                DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_TITLE) != 0) {
                                jumpedToRoot = true
                                resetClock()
                            }
                        }
                    }
                    DvdNavNative.STILL_FRAME -> {
                        decoder.flush(frameSink)
                        resetClock()
                        if (refreshButtons(h)) menuShown = true
                        lastSpu?.let { onSpu(it, clut.copyOf(), currentButtons, currentHighlight) }
                        val stillSec = meta[1]
                        if (!playPreMenuIntros && !menuShown && !jumpedToRoot) {
                            jumpedToRoot = true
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
                        ac3Demuxer.reset()
                        DvdNavNative.nativeClut(h, clut)
                        if (refreshButtons(h)) menuShown = true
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
        val raw = DvdNavNative.nativeButtons(h)
        val list = ArrayList<DvdMenuButton>(raw.size / 5)
        var i = 0
        while (i + 4 < raw.size) {
            list += DvdMenuButton(raw[i], raw[i + 1], raw[i + 2], raw[i + 3], raw[i + 4])
            i += 5
        }
        if (list != currentButtons) {
            currentButtons = list
            onButtons(list, currentHighlight)
        }
        return list.isNotEmpty()
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        lock.withLock { wake.signalAll() }
        (reader as? AutoCloseable)?.let { runCatching { it.close() } }
        thread?.let { t ->
            if (t !== Thread.currentThread()) runCatching { t.join(2000) }
        }
        thread = null
    }
}
