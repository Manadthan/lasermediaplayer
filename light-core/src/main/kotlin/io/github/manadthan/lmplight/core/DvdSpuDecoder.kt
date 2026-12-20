package io.github.manadthan.lmplight.core

import java.io.ByteArrayOutputStream

/**
 * FEAT-031b — image SPU (subpicture DVD 4 couleurs) décodée, en pixels ARGB_8888 + coordonnées d'affichage (720×480/576).
 */
data class SpuImage(
    val x: Int,
    val y: Int,
    val width: Int,
    val height: Int,
    val pixels: IntArray,
    val indices: ByteArray,
    val colors: IntArray,
    val alphas: IntArray,
    val startDelayMs: Long = 0L,
    val endDelayMs: Long = DEFAULT_DURATION_MS,
    val forced: Boolean = false,
) {
    companion object {
        /** Durée de sécurité si un paquet SPU ne contient pas de commande `STP_DSP` (FEAT-037 S6). */
        const val DEFAULT_DURATION_MS = 8_000L
    }

    /**
     * Rend une copie ARGB mettant en valeur la zone d'un bouton (`bx1..bx2, by1..by2`) avec un contraste plein
     * (surbrillance tactile / sélection de bouton).
     */
    fun withHighlight(bx1: Int, by1: Int, bx2: Int, by2: Int, clutArgb: IntArray): IntArray {
        val out = pixels.copyOf()
        val rx1 = (bx1 - x).coerceIn(0, width)
        val rx2 = (bx2 - x).coerceIn(0, width)
        val ry1 = (by1 - y).coerceIn(0, height)
        val ry2 = (by2 - y).coerceIn(0, height)
        var nonZero = 0
        for (py in ry1 until ry2) {
            val row = py * width
            for (px in rx1 until rx2) {
                val idx = indices[row + px].toInt() and 0x03
                if (idx != 0) {
                    nonZero++
                    val cIdx = colors[idx].coerceIn(0, 15)
                    val rgb = clutArgb.getOrElse(cIdx) { 0xFFFFD54F.toInt() } and 0x00FFFFFF
                    out[row + px] = (0xE0 shl 24) or rgb
                }
            }
        }
        // Si le bouton n'a pas de pixels SPU non-nuls (bouton sur fond animé pur), cadre discret de surbrillance
        if (nonZero == 0 && rx2 > rx1 + 4 && ry2 > ry1 + 4) {
            val border = 0xCCFFD54F.toInt()
            for (px in rx1 until rx2) {
                for (t in 0 until 3) {
                    if (ry1 + t < height) out[(ry1 + t) * width + px] = border
                    if (ry2 - 1 - t >= 0) out[(ry2 - 1 - t) * width + px] = border
                }
            }
            for (py in ry1 until ry2) {
                for (t in 0 until 3) {
                    if (rx1 + t < width) out[py * width + rx1 + t] = border
                    if (rx2 - 1 - t >= 0) out[py * width + rx2 - 1 - t] = border
                }
            }
        }
        return out
    }
}

/** FEAT-037 — une réplique VOBSUB horodatée sur l'axe vidéo (ms), liée à son sous-flux (`0x20..0x3F`). */
data class TimedSpu(
    val streamId: Int,
    val startMs: Long,
    val endMs: Long,
    val image: SpuImage,
)

/**
 * FEAT-037 — tampon borné thread-safe des répliques VOBSUB décodées pendant la lecture d'un épisode.
 * Vidé immédiatement sur saut (`clear()`) pour éviter toute réplique fantôme (S4).
 */
class VobSubBuffer(private val maxEntries: Int = 16) {
    private val items = ArrayDeque<TimedSpu>()

    @Synchronized
    fun add(spu: TimedSpu) {
        if (items.size >= maxEntries) items.removeFirst()
        items.addLast(spu)
    }

    @Synchronized
    fun activeAt(videoMs: Long, streamId: Int): TimedSpu? {
        while (items.isNotEmpty() && items.first().endMs < videoMs - 2_000L) {
            items.removeFirst()
        }
        var best: TimedSpu? = null
        for (it in items) {
            if (it.streamId == streamId && videoMs in it.startMs..it.endMs) best = it
        }
        return best
    }

    @Synchronized
    fun clear() = items.clear()

    @Synchronized
    fun size(): Int = items.size
}

/**
 * FEAT-037 — collecteur [SpuSink] par sous-flux (`0x20..0x3F`) : réassemble les fragments PES SPU, décode avec la
 * palette CLUT du PGC et alimente [buffer]. Zéro octet réseau supplémentaire.
 */
class VobSubCollector(
    private val clut: IntArray,
    val buffer: VobSubBuffer = VobSubBuffer(),
) : SpuSink {
    private class Pending {
        val buf = ByteArrayOutputStream(8192)
        var expected = 0
        var pts90k = 0L
    }

    private val pending = HashMap<Int, Pending>()

    @Synchronized
    override fun onSpu(streamId: Int, pts90k: Long, data: ByteArray, offset: Int, length: Int) {
        if (length <= 0) return
        val p = pending.getOrPut(streamId) { Pending() }
        if (p.buf.size() == 0) {
            if (length < 2) return
            p.expected = ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
            p.pts90k = pts90k
            if (p.expected < 4 || p.expected > 65536) {
                p.expected = 0
                return
            }
        }
        p.buf.write(data, offset, length)
        if (p.expected >= 4 && p.buf.size() >= p.expected) {
            val pkt = p.buf.toByteArray()
            val baseMs = p.pts90k / 90L
            p.buf.reset()
            p.expected = 0
            val img = DvdSpuDecoder.decode(pkt, clut) ?: return
            buffer.add(TimedSpu(streamId, baseMs + img.startDelayMs, baseMs + img.endDelayMs, img))
        }
    }

    @Synchronized
    fun reset() {
        pending.clear()
        buffer.clear()
    }
}

/**
 * FEAT-031b / FEAT-037 — décodeur pur JVM des subpictures DVD (SPU 4 couleurs RLE + palette CLUT 16 entrées YCbCr
 * + horodatage `STA_DSP` / `FSTA_DSP` / `STP_DSP`).
 */
object DvdSpuDecoder {

    /** Convertit une entrée CLUT DVD (0x00YYCbCr, big-endian 24 bits) en ARGB opaque. */
    fun clutEntryToArgb(entry: Int): Int {
        val y = ((entry ushr 16) and 0xFF) - 16
        val cr = ((entry ushr 8) and 0xFF) - 128
        val cb = (entry and 0xFF) - 128
        val r = ((298 * y + 409 * cr + 128) shr 8).coerceIn(0, 255)
        val g = ((298 * y - 100 * cb - 208 * cr + 128) shr 8).coerceIn(0, 255)
        val b = ((298 * y + 516 * cb + 128) shr 8).coerceIn(0, 255)
        return (0xFF shl 24) or (r shl 16) or (g shl 8) or b
    }

    fun clutToArgb(clutYCbCr: IntArray): IntArray = IntArray(16) { i ->
        clutEntryToArgb(clutYCbCr.getOrElse(i) { 0x00EB8080 })
    }

    /** Décode un paquet SPU complet (en-tête 4 octets + RLE + séquence de contrôle) avec la palette [clutYCbCr]. */
    fun decode(packet: ByteArray, clutYCbCr: IntArray): SpuImage? {
        if (packet.size < 4) return null
        val pktSize = u16(packet, 0)
        val ctrlOff = u16(packet, 2)
        if (ctrlOff < 4 || ctrlOff >= packet.size || pktSize < 4) return null

        val colors = IntArray(4) { it }
        val alphas = intArrayOf(0, 15, 15, 15)
        var x1 = 0; var x2 = 719; var y1 = 0; var y2 = 479
        var topOff = -1; var botOff = -1
        var startDelayMs = 0L
        var endDelayMs = -1L
        var forced = false

        var seqPos = ctrlOff
        var guard = 0
        while (seqPos + 4 <= packet.size && guard++ < 16) {
            val date = u16(packet, seqPos)
            val delayMs = (date.toLong() * 1024L * 1000L) / 90_000L
            val nextSeq = u16(packet, seqPos + 2)
            var p = seqPos + 4
            while (p < packet.size) {
                val cmd = packet[p++].toInt() and 0xFF
                when (cmd) {
                    0x00 -> { startDelayMs = delayMs; forced = true }
                    0x01 -> { startDelayMs = delayMs }
                    0x02 -> { endDelayMs = delayMs }
                    0x03 -> {
                        if (p + 2 > packet.size) break
                        val b0 = packet[p++].toInt() and 0xFF
                        val b1 = packet[p++].toInt() and 0xFF
                        colors[3] = (b0 ushr 4) and 0x0F
                        colors[2] = b0 and 0x0F
                        colors[1] = (b1 ushr 4) and 0x0F
                        colors[0] = b1 and 0x0F
                    }
                    0x04 -> {
                        if (p + 2 > packet.size) break
                        val b0 = packet[p++].toInt() and 0xFF
                        val b1 = packet[p++].toInt() and 0xFF
                        alphas[3] = (b0 ushr 4) and 0x0F
                        alphas[2] = b0 and 0x0F
                        alphas[1] = (b1 ushr 4) and 0x0F
                        alphas[0] = b1 and 0x0F
                    }
                    0x05 -> {
                        if (p + 6 > packet.size) break
                        val b0 = packet[p++].toInt() and 0xFF
                        val b1 = packet[p++].toInt() and 0xFF
                        val b2 = packet[p++].toInt() and 0xFF
                        val b3 = packet[p++].toInt() and 0xFF
                        val b4 = packet[p++].toInt() and 0xFF
                        val b5 = packet[p++].toInt() and 0xFF
                        x1 = (b0 shl 4) or (b1 ushr 4)
                        x2 = ((b1 and 0x0F) shl 8) or b2
                        y1 = (b3 shl 4) or (b4 ushr 4)
                        y2 = ((b4 and 0x0F) shl 8) or b5
                    }
                    0x06 -> {
                        if (p + 4 > packet.size) break
                        topOff = u16(packet, p); p += 2
                        botOff = u16(packet, p); p += 2
                    }
                    0x07 -> {
                        if (p + 2 > packet.size) break
                        val sz = u16(packet, p)
                        p += sz.coerceAtLeast(2)
                    }
                    0xFF -> break
                    else -> break
                }
            }
            if (nextSeq <= seqPos || nextSeq >= packet.size) break
            seqPos = nextSeq
        }

        val w = (x2 - x1 + 1).coerceIn(1, 720)
        val h = (y2 - y1 + 1).coerceIn(1, 576)
        if (topOff < 0 || topOff >= ctrlOff) return null
        val indices = ByteArray(w * h)
        decodeField(packet, topOff, if (botOff in (topOff + 1) until ctrlOff) botOff else ctrlOff, indices, w, h, 0)
        if (botOff in 4 until ctrlOff) {
            decodeField(packet, botOff, ctrlOff, indices, w, h, 1)
        }

        val argbPalette = clutToArgb(clutYCbCr)
        val pixels = IntArray(w * h)
        for (i in indices.indices) {
            val idx = indices[i].toInt() and 0x03
            val a = (alphas[idx] * 255) / 15
            val rgb = argbPalette[colors[idx].coerceIn(0, 15)] and 0x00FFFFFF
            pixels[i] = (a shl 24) or rgb
        }
        val safeEnd = if (endDelayMs > startDelayMs) endDelayMs else startDelayMs + SpuImage.DEFAULT_DURATION_MS
        return SpuImage(x1, y1, w, h, pixels, indices, colors, alphas, startDelayMs, safeEnd, forced)
    }

    private fun decodeField(data: ByteArray, start: Int, end: Int, dst: ByteArray, w: Int, h: Int, startY: Int) {
        var nibblePos = start * 2
        val nibbleEnd = end * 2
        fun nextNibble(): Int {
            if (nibblePos >= nibbleEnd) return 0
            val b = data[nibblePos ushr 1].toInt() and 0xFF
            val v = if ((nibblePos and 1) == 0) (b ushr 4) and 0x0F else b and 0x0F
            nibblePos++
            return v
        }
        var y = startY
        var x = 0
        while (y < h && nibblePos < nibbleEnd) {
            val n0 = nextNibble()
            val code: Int
            if (n0 >= 4) {
                code = n0
            } else {
                val n1 = nextNibble()
                val v8 = (n0 shl 4) or n1
                if (v8 >= 16) {
                    code = v8
                } else {
                    val n2 = nextNibble()
                    val v12 = (v8 shl 4) or n2
                    if (v12 >= 64) {
                        code = v12
                    } else {
                        val n3 = nextNibble()
                        code = (v12 shl 4) or n3
                    }
                }
            }
            val color = code and 0x03
            var run = code ushr 2
            if (run == 0) run = w - x
            val rowOff = y * w
            val count = minOf(run, w - x)
            for (i in 0 until count) dst[rowOff + x + i] = color.toByte()
            x += count
            if (x >= w) {
                x = 0
                y += 2
                if ((nibblePos and 1) != 0) nibblePos++ // alignement octet en fin de ligne
            }
        }
    }

    private fun u16(b: ByteArray, o: Int): Int =
        ((b[o].toInt() and 0xFF) shl 8) or (b[o + 1].toInt() and 0xFF)
}

/**
 * FEAT-031b — réassembleur de paquets SPU (`0xBD` sous-flux `0x20..0x3F`) à partir des secteurs DVD de 2 048 octets.
 */
class SpuAssembler(private val streamId: Int = 0x20) {
    private val buf = ByteArrayOutputStream(8192)
    private var expectedSize = 0

    fun feedSector(sector: ByteArray, len: Int, onPacket: (ByteArray) -> Unit) {
        if (len < 14) return
        if (sector[0] != 0.toByte() || sector[1] != 0.toByte() || sector[2] != 1.toByte() || (sector[3].toInt() and 0xFF) != 0xBA) return
        var pos = 14 + (sector[13].toInt() and 0x07)
        while (pos + 6 <= len) {
            if (sector[pos] != 0.toByte() || sector[pos + 1] != 0.toByte() || sector[pos + 2] != 1.toByte()) break
            val sid = sector[pos + 3].toInt() and 0xFF
            val pesLen = ((sector[pos + 4].toInt() and 0xFF) shl 8) or (sector[pos + 5].toInt() and 0xFF)
            val next = if (pesLen == 0) len else minOf(len, pos + 6 + pesLen)
            if (sid == 0xBD && pos + 9 <= next) {
                val hdrLen = sector[pos + 8].toInt() and 0xFF
                val subPos = pos + 9 + hdrLen
                if (subPos + 1 < next && (sector[subPos].toInt() and 0xFF) == streamId) {
                    val payloadStart = subPos + 1
                    val payloadLen = next - payloadStart
                    if (buf.size() == 0 && payloadLen >= 2) {
                        expectedSize = ((sector[payloadStart].toInt() and 0xFF) shl 8) or (sector[payloadStart + 1].toInt() and 0xFF)
                    }
                    buf.write(sector, payloadStart, payloadLen)
                    if (expectedSize >= 4 && buf.size() >= expectedSize) {
                        val full = buf.toByteArray()
                        buf.reset()
                        expectedSize = 0
                        onPacket(full)
                    }
                }
            }
            pos = next
        }
    }

    fun reset() { buf.reset(); expectedSize = 0 }
}

/**
 * FEAT-031b — démuxeur AC-3 (`0xBD` sous-flux `0x80..0x87`) des secteurs DVD de menu ou de bonus.
 * Découpe le flux en trames AC-3 complètes commençant par le mot de synchro `0x0B 0x77`.
 */
class MenuAc3Demuxer(private val subStreamId: Int = 0x80) {
    private val buf = ByteArrayOutputStream(16384)
    var framesEmitted = 0; private set

    fun feedSector(sector: ByteArray, len: Int, onFrame: (ByteArray) -> Unit) {
        if (len < 14) return
        if (sector[0] != 0.toByte() || sector[1] != 0.toByte() || sector[2] != 1.toByte() || (sector[3].toInt() and 0xFF) != 0xBA) return
        var pos = 14 + (sector[13].toInt() and 0x07)
        while (pos + 6 <= len) {
            if (sector[pos] != 0.toByte() || sector[pos + 1] != 0.toByte() || sector[pos + 2] != 1.toByte()) break
            val sid = sector[pos + 3].toInt() and 0xFF
            val pesLen = ((sector[pos + 4].toInt() and 0xFF) shl 8) or (sector[pos + 5].toInt() and 0xFF)
            val next = if (pesLen == 0) len else minOf(len, pos + 6 + pesLen)
            if (sid == 0xBD && pos + 9 <= next) {
                val hdrLen = sector[pos + 8].toInt() and 0xFF
                val subPos = pos + 9 + hdrLen
                if (subPos + 4 < next && (sector[subPos].toInt() and 0xFF) == subStreamId) {
                    val dataStart = subPos + 4 // 4 octets d'en-tête DVD AC-3 (subId, frameCount, firstAccess)
                    buf.write(sector, dataStart, next - dataStart)
                    drainFrames(onFrame)
                }
            }
            pos = next
        }
    }

    private fun drainFrames(onFrame: (ByteArray) -> Unit) {
        val arr = buf.toByteArray()
        var i = 0
        var lastEnd = 0
        while (i + 6 <= arr.size) {
            if ((arr[i].toInt() and 0xFF) == 0x0B && (arr[i + 1].toInt() and 0xFF) == 0x77) {
                val frameBytes = ac3FrameSize(arr[i + 4].toInt() and 0xFF)
                if (frameBytes > 0 && i + frameBytes <= arr.size) {
                    framesEmitted++
                    onFrame(arr.copyOfRange(i, i + frameBytes))
                    i += frameBytes
                    lastEnd = i
                    continue
                } else if (frameBytes > 0) {
                    break // trame incomplète, attendre le prochain secteur
                }
            }
            i++
        }
        if (lastEnd > 0) {
            buf.reset()
            if (lastEnd < arr.size) buf.write(arr, lastEnd, arr.size - lastEnd)
        } else if (arr.size > 32768) {
            buf.reset()
        }
    }

    fun reset() { buf.reset() }

    companion object {
        // Table ETSI TS 102 366 (fscod 0 = 48 kHz, frmsizecod 0..37 → taille en mots de 16 bits)
        private val WORDS_48K = intArrayOf(
            64, 64, 80, 80, 96, 96, 112, 112, 128, 128, 160, 160, 192, 192, 224, 224, 256, 256,
            320, 320, 384, 384, 448, 448, 512, 512, 640, 640, 768, 768, 896, 896, 1024, 1024,
            1152, 1152, 1280, 1280,
        )

        fun ac3FrameSize(fscodFrmsizecod: Int): Int {
            val fscod = (fscodFrmsizecod ushr 6) and 0x03
            val idx = fscodFrmsizecod and 0x3F
            if (fscod == 0 && idx < WORDS_48K.size) return WORDS_48K[idx] * 2
            return -1
        }
    }
}
