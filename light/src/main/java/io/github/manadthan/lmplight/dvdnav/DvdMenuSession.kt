package io.github.manadthan.lmplight.dvdnav

import io.github.manadthan.lmplight.core.DvdSpuDecoder
import io.github.manadthan.lmplight.core.MenuAc3Demuxer
import io.github.manadthan.lmplight.core.RangeFetcher
import io.github.manadthan.lmplight.core.SpuAssembler
import io.github.manadthan.lmplight.core.SpuImage
import io.github.manadthan.lmplight.mpeg2.Mpeg2Native
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.LinkedHashMap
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
 * FEAT-031a — lecteur d'octets avec cache LRU par blocs de 64 Kio (cap 12 Mio) au-dessus d'un [RangeFetcher]
 * (Drive ou [io.github.manadthan.lmplight.core.FileRangeFetcher]). Évite les petites requêtes HTTP 2 Kio de
 * `libdvdread`/`libdvdnav` et compte les octets réellement lus sur le réseau (A2 : ≤ 15 Mo).
 */
class BlockCachedReader(
    private val fetcher: RangeFetcher,
    private val totalSize: Long,
    private val blockSize: Int = 64 * 1024,
    private val maxBlocks: Int = 192, // 12 Mio max
) : DvdNavReader {
    val fetchedBytes = AtomicLong(0)
    val fetchCount = AtomicLong(0)

    private val cache = object : LinkedHashMap<Long, ByteArray>(maxBlocks, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, ByteArray>?): Boolean = size > maxBlocks
    }

    @Synchronized
    override fun readAt(offset: Long, dst: ByteArray, len: Int): Int {
        if (offset < 0L || offset >= totalSize || len <= 0) return 0
        val want = minOf(len.toLong(), totalSize - offset).toInt()
        var done = 0
        var pos = offset
        while (done < want) {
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
        cache[idx]?.let { return it }
        val start = idx * blockSize
        val len = minOf(blockSize.toLong(), totalSize - start)
        if (len <= 0L) return ByteArray(0)
        val out = ByteArrayOutputStream(len.toInt())
        fetcher.fetch(start, len) { b, o, n -> out.write(b, o, n) }
        val bytes = out.toByteArray()
        fetchedBytes.addAndGet(bytes.size.toLong())
        fetchCount.incrementAndGet()
        cache[idx] = bytes
        return bytes
    }
}

/**
 * FEAT-031a — extrait le flux élémentaire MPEG-2 vidéo (`0xE0`) des secteurs DVD de 2 048 octets renvoyés par
 * `libdvdnav` (`DVDNAV_BLOCK_OK`) et le décode via [Mpeg2Native] (le décodeur FFmpeg intégré).
 */
class MenuVideoDecoder : AutoCloseable {
    private var mpeg2Handle: Long = 0L
    private val videoBuf = ByteArrayOutputStream(131072)
    private var directIn: ByteBuffer = ByteBuffer.allocateDirect(262144)
    private var yuvBuf: ByteBuffer = ByteBuffer.allocateDirect(720 * 576 * 3 / 2)
    private val info = LongArray(Mpeg2Native.INFO)
    var width = 720; private set
    var height = 480; private set
    var framesDecoded = 0; private set

    private fun ensureOpen(): Boolean {
        if (mpeg2Handle != 0L) return true
        if (!Mpeg2Native.status.available) return false
        mpeg2Handle = Mpeg2Native.nativeOpen(1, null, null)
        return mpeg2Handle != 0L
    }

    /** Alimente un secteur DVD de 2 048 octets ; retourne les octets YUV prêts si une image est décodée. */
    fun feedSector(sector: ByteArray, len: Int, onFrame: (ByteBuffer, Int, Int) -> Unit) {
        if (len < 14) return
        // En-tête Pack MPEG-2 : 00 00 01 BA
        if (sector[0] != 0.toByte() || sector[1] != 0.toByte() || sector[2] != 1.toByte() || (sector[3].toInt() and 0xFF) != 0xBA) return
        val stuffing = sector[13].toInt() and 0x07
        var pos = 14 + stuffing
        while (pos + 6 <= len) {
            if (sector[pos] != 0.toByte() || sector[pos + 1] != 0.toByte() || sector[pos + 2] != 1.toByte()) break
            val streamId = sector[pos + 3].toInt() and 0xFF
            val pesLen = ((sector[pos + 4].toInt() and 0xFF) shl 8) or (sector[pos + 5].toInt() and 0xFF)
            val next = if (pesLen == 0) len else minOf(len, pos + 6 + pesLen)
            if (streamId == 0xE0 && pos + 9 <= next) {
                val hdrLen = sector[pos + 8].toInt() and 0xFF
                val dataStart = pos + 9 + hdrLen
                if (dataStart < next) {
                    videoBuf.write(sector, dataStart, next - dataStart)
                    if (videoBuf.size() >= 32768) flushPackets(onFrame)
                }
            }
            pos = next
        }
    }

    /** Force le décodage des octets accumulés (still frame / fin de cellule). */
    fun flush(onFrame: (ByteBuffer, Int, Int) -> Unit) {
        flushPackets(onFrame)
        if (mpeg2Handle == 0L) return
        while (Mpeg2Native.nativeDrain(mpeg2Handle, info) == 1) {
            emitFrame(onFrame)
        }
        Mpeg2Native.nativeFlush(mpeg2Handle)
    }

    private fun flushPackets(onFrame: (ByteBuffer, Int, Int) -> Unit) {
        if (videoBuf.size() == 0 || !ensureOpen()) return
        val bytes = videoBuf.toByteArray()
        videoBuf.reset()
        if (directIn.capacity() < bytes.size) {
            directIn = ByteBuffer.allocateDirect(maxOf(bytes.size, directIn.capacity() * 2))
        }
        directIn.clear()
        directIn.put(bytes)
        directIn.flip()
        if (Mpeg2Native.nativeDecode(mpeg2Handle, directIn, 0, bytes.size, 0L, info) == 1) {
            emitFrame(onFrame)
        }
    }

    private fun emitFrame(onFrame: (ByteBuffer, Int, Int) -> Unit) {
        val w = info[0].toInt()
        val h = info[1].toInt()
        if (w <= 0 || h <= 0) return
        width = w; height = h
        val need = w * h + 2 * ((w + 1) / 2) * ((h + 1) / 2)
        if (yuvBuf.capacity() < need) yuvBuf = ByteBuffer.allocateDirect(need)
        if (Mpeg2Native.nativeCopy(mpeg2Handle, yuvBuf, w, (w + 1) / 2) == 0) {
            framesDecoded++
            onFrame(yuvBuf, w, h)
        }
    }

    override fun close() {
        if (mpeg2Handle != 0L) {
            Mpeg2Native.nativeClose(mpeg2Handle)
            mpeg2Handle = 0L
        }
        videoBuf.reset()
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
    private val onButtons: (List<DvdMenuButton>, Int) -> Unit = { _, _ -> },
    private val onSpu: (SpuImage, IntArray, List<DvdMenuButton>, Int) -> Unit = { _, _, _, _ -> },
    private val onAc3Frame: (ByteArray) -> Unit = {},
    private val shouldHandoffToEpisode: (title: Int, chapter: Int) -> Boolean = { _, _ -> true },
    private val onTitleEntered: (title: Int, chapter: Int) -> Unit = { _, _ -> },
    private val onError: (String) -> Unit = {},
) : AutoCloseable {
    private val closed = AtomicBoolean(false)
    private val lock = ReentrantLock()
    private val wake = lock.newCondition()
    @Volatile private var handle: Long = 0L
    @Volatile private var pendingAction: (() -> Unit)? = null
    @Volatile private var currentButtons: List<DvdMenuButton> = emptyList()
    @Volatile private var currentHighlight: Int = 1
    @Volatile private var inBonusTitle: Boolean = false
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

    /** Clic tactile en coordonnées DVD (0..719, 0..479/575). */
    fun tap(dvdX: Int, dvdY: Int) {
        postAction {
            val h = handle
            if (h != 0L) {
                DvdNavNative.nativeMouseActivate(h, dvdX, dvdY)
                DvdNavNative.nativeStillSkip(h)
            }
        }
    }

    /** Active directement un bouton par son numéro (1..N). */
    fun activateButton(buttonId: Int) {
        postAction {
            val h = handle
            if (h != 0L) {
                DvdNavNative.nativeActivateButton(h, buttonId)
                DvdNavNative.nativeStillSkip(h)
            }
        }
    }

    fun jumpRootMenu() {
        postAction {
            val h = handle
            if (h != 0L) {
                inBonusTitle = false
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
        val decoder = MenuVideoDecoder()
        val spuAssembler = SpuAssembler()
        val ac3Demuxer = MenuAc3Demuxer()
        var lastSpu: SpuImage? = null
        var jumpedToRoot = false
        var menuShown = false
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
                    } else if (!jumpedToRoot) {
                        jumpedToRoot = true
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
                        decoder.feedSector(buf, len, onFrame)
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
                        } else if (!jumpedToRoot && !menuShown) {
                            // Clip d'intro sans boutons (ex. logo Pony Canyon) : saut direct au menu racine (A2 ≤ 15 Mo)
                            if (DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_ROOT) != 0 ||
                                DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_TITLE) != 0) {
                                jumpedToRoot = true
                            }
                        }
                    }
                    DvdNavNative.STILL_FRAME -> {
                        decoder.flush(onFrame)
                        if (refreshButtons(h)) menuShown = true
                        lastSpu?.let { onSpu(it, clut.copyOf(), currentButtons, currentHighlight) }
                        val stillSec = meta[1]
                        if (!menuShown && !jumpedToRoot) {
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
                    DvdNavNative.CELL_CHANGE, DvdNavNative.VTS_CHANGE -> {
                        decoder.flush(onFrame)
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
        thread?.let { t ->
            if (t !== Thread.currentThread()) runCatching { t.join(2000) }
        }
        thread = null
    }
}
