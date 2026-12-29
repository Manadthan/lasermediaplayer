package io.github.manadthan.lmplight.core

/** FEAT-104 — une trame AC-3 entière dans [data] ; [timeUs] : instant de son premier échantillon. */
class Ac3Frame(val data: ByteArray, val timeUs: Long)

/**
 * FEAT-104 — trames AC-3 entières et datées, à partir des paquets de son du DVD, qui les coupent n'importe où : le décodeur AC-3
 * intégré (FFmpeg) veut des trames entières. L'instant d'un paquet est celui de la première trame qui y commence ; les suivantes
 * durent 32 ms chacune. Au départ et après une coupure, une trame n'est retenue que si une autre la suit exactement.
 */
class Ac3Framer {
    private var buf = ByteArray(8 * 1024)
    private var len = 0
    private var locked = false
    private var nextUs = UNSET
    private var lastPacketUs = UNSET
    /** Paquets dont l'instant n'est pas encore attribué : octet de [buf] où il commence, instant. */
    private val marks = ArrayDeque<Pair<Int, Long>>()

    /** Instant attendu de la prochaine trame (µs) ; null : aucune trame rendue depuis le départ ou le dernier saut. */
    val expectedUs: Long? get() = nextUs.takeIf { it != UNSET }

    /** Octets sautés faute de trame : flux abîmé, ou fin de la trame coupée par un saut. */
    var lost = 0L; private set
    /** Plus grand écart entre l'instant annoncé d'une trame et la fin de la précédente (µs). */
    var maxGapUs = 0L; private set

    /** Ajoute un paquet ; rend les trames qu'il termine. */
    fun feed(src: ByteArray, offset: Int, length: Int, packetUs: Long): List<Ac3Frame> {
        if (packetUs != lastPacketUs) { marks += len to packetUs; lastPacketUs = packetUs }      // sinon : paquet sans instant à lui
        if (len + length > buf.size) buf = buf.copyOf(2 * (len + length))
        src.copyInto(buf, len, offset, offset + length)
        len += length
        val out = ArrayList<Ac3Frame>(2)
        var o = 0
        while (o + HEADER <= len) {
            val size = sizeAt(o)
            if (size <= 0) { locked = false; lost++; o++; continue }
            val need = if (locked) size else size + HEADER
            if (o + need > len) break
            if (!locked && sizeAt(o + size) <= 0) { lost++; o++; continue }
            locked = true
            while (marks.isNotEmpty() && marks.first().first <= o) {
                val at = marks.removeFirst().second
                if (nextUs != UNSET) maxGapUs = maxOf(maxGapUs, kotlin.math.abs(at - nextUs))
                nextUs = at
            }
            out += Ac3Frame(buf.copyOfRange(o, o + size), nextUs)
            nextUs += FRAME_US
            o += size
        }
        if (o > 0) {
            buf.copyInto(buf, 0, o, len)
            len -= o
            for (i in marks.indices) marks[i] = marks[i].first - o to marks[i].second
        }
        return out
    }

    private fun sizeAt(o: Int): Int =
        if (buf[o] == 0x0B.toByte() && buf[o + 1] == 0x77.toByte()) MenuAc3Demuxer.ac3FrameSize(buf[o + 4].toInt() and 0xFF) else -1

    /** Après un saut. */
    fun reset() { len = 0; locked = false; nextUs = UNSET; lastPacketUs = UNSET; marks.clear() }

    companion object {
        const val SAMPLE_RATE = 48_000
        const val SAMPLES = 1536
        const val FRAME_US = 32_000L
        private const val HEADER = 5
        private const val UNSET = Long.MIN_VALUE
    }
}
