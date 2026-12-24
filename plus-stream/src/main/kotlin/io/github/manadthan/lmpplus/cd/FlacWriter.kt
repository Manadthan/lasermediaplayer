package io.github.manadthan.lmpplus.cd

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/**
 * FEAT-060 — encodeur FLAC (RFC 9639) en Kotlin pur, pour le son d'un CD : 44,1 kHz, 16 bits, stéréo. Sans perte :
 * prédicteurs fixes (ordres 0 à 4), stéréo gauche/droite, gauche/côté, côté/droite ou milieu/côté, codage de Rice par
 * partitions. L'empreinte MD5 du son est dans l'en-tête (contrôlable par `flac -t`), avec une table de sauts (un point
 * toutes les 10 s) et les titres. `MediaCodec` n'est pas utilisé : il n'est pas testable hors d'un appareil.
 *
 * [totalSamples] : échantillons par voie, connus d'avance (durée de la piste). Le fichier n'est valide qu'après [finish].
 */
class FlacWriter(file: File, private val totalSamples: Long, tags: Map<String, String> = emptyMap()) : Closeable {
    private val out = RandomAccessFile(file, "rw").apply { setLength(0) }
    private val md5 = MessageDigest.getInstance("MD5")
    private val pcm = ByteArray(BLOCK * FRAME_BYTES)
    private var fill = 0
    private var frame = 0L
    private var written = 0L
    private var minFrame = Int.MAX_VALUE
    private var maxFrame = 0
    private val bits = BitWriter()
    private val seekPoints = LongArray(((totalSamples + SEEK_EVERY - 1) / SEEK_EVERY).toInt() * 3) { -1L }
    private var nextSeek = 0
    private val seekAt: Long
    private val firstFrame: Long

    // voies : gauche, droite, milieu, côté
    private val channels = Array(4) { IntArray(BLOCK) }
    private val plans = Array(4) { Plan() }

    init {
        require(totalSamples in 1 until (1L shl 36)) { "durée invalide" }
        out.write("fLaC".toByteArray(Charsets.US_ASCII))
        out.write(blockHeader(0, last = false, length = STREAMINFO))
        out.write(ByteArray(STREAMINFO))
        val comment = vorbisComment(tags)
        out.write(blockHeader(3, last = false, length = seekPoints.size / 3 * 18))
        seekAt = out.filePointer
        out.write(ByteArray(seekPoints.size / 3 * 18))
        out.write(blockHeader(4, last = true, length = comment.size))
        out.write(comment)
        firstFrame = out.filePointer
    }

    /** Octets PCM (petit-boutiste, gauche puis droite), de longueur quelconque. */
    fun write(data: ByteArray, off: Int = 0, len: Int = data.size) {
        md5.update(data, off, len)
        var o = off
        var n = len
        while (n > 0) {
            val k = minOf(n, pcm.size - fill)
            System.arraycopy(data, o, pcm, fill, k)
            fill += k; o += k; n -= k
            if (fill == pcm.size) encodeBlock()
        }
    }

    /** Dernier bloc, puis en-tête définitif. */
    fun finish() {
        check(fill % FRAME_BYTES == 0) { "son incomplet" }
        if (fill > 0) encodeBlock()
        check(written == totalSamples) { "son incomplet : $written échantillons sur $totalSamples" }
        val b = BitWriter()
        b.put(BLOCK.toLong(), 16); b.put(BLOCK.toLong(), 16)
        b.put(minFrame.toLong(), 24); b.put(maxFrame.toLong(), 24)
        b.put(RATE.toLong(), 20); b.put(1, 3); b.put(15, 5); b.put(totalSamples, 36)
        out.seek(8)
        out.write(b.bytes, 0, b.finish())
        out.write(md5.digest())
        out.seek(seekAt)
        for (i in seekPoints.indices step 3) {
            out.writeLong(seekPoints[i])                                    // -1 : point non utilisé
            out.writeLong(if (seekPoints[i] < 0) 0 else seekPoints[i + 1])
            out.writeShort(if (seekPoints[i] < 0) 0 else seekPoints[i + 2].toInt())
        }
    }

    override fun close() = out.close()

    private fun encodeBlock() {
        val n = fill / FRAME_BYTES
        val (l, r, m, s) = channels
        for (i in 0 until n) {
            val o = i * 4
            val a = (pcm[o].toInt() and 0xFF) or (pcm[o + 1].toInt() shl 8)
            val b = (pcm[o + 2].toInt() and 0xFF) or (pcm[o + 3].toInt() shl 8)
            l[i] = a; r[i] = b; m[i] = (a + b) shr 1; s[i] = a - b
        }
        for (c in 0..3) plans[c].choose(channels[c], n, if (c == 3) 17 else 16)
        val (pl, pr, pm, ps) = plans
        val costs = longArrayOf(pl.cost + pr.cost, pl.cost + ps.cost, ps.cost + pr.cost, pm.cost + ps.cost)
        val best = (0..3).minByOrNull { costs[it] }!!
        bits.reset()
        bits.put(0xFFF8, 16)
        bits.put(if (n == BLOCK) 12 else 7, 4)
        bits.put(9, 4)                                                      // 44,1 kHz
        bits.put(longArrayOf(1, 8, 9, 10)[best], 4)
        bits.put(4, 3); bits.put(0, 1)                                      // 16 bits
        bits.putUtf8(frame)
        if (n != BLOCK) bits.put((n - 1).toLong(), 16)
        bits.put(crc8(bits.bytes, bits.size).toLong(), 8)
        val (first, second) = when (best) { 0 -> 0 to 1; 1 -> 0 to 3; 2 -> 3 to 1; else -> 2 to 3 }
        plans[first].writeTo(bits)
        plans[second].writeTo(bits)
        bits.align()
        bits.put(crc16(bits.bytes, bits.size).toLong(), 16)
        val size = bits.finish()
        if (nextSeek < seekPoints.size && written + n > nextSeek / 3 * SEEK_EVERY) {
            seekPoints[nextSeek] = written
            seekPoints[nextSeek + 1] = out.filePointer - firstFrame
            seekPoints[nextSeek + 2] = n.toLong()
            nextSeek += 3
        }
        out.write(bits.bytes, 0, size)
        minFrame = minOf(minFrame, size); maxFrame = maxOf(maxFrame, size)
        written += n
        frame++
        fill = 0
    }

    /** Codage choisi pour une voie d'un bloc : constante, prédicteur fixe + Rice, ou échantillons bruts. */
    private class Plan {
        var cost = 0L; private set
        private var x = IntArray(0)
        private var n = 0
        private var bps = 0
        private var order = 0                                              // -1 constante, -2 brut
        private var partitions = 0
        private val residual = IntArray(BLOCK)
        private val sums = LongArray(1 shl MAX_PARTITION)
        private val params = IntArray(1 shl MAX_PARTITION)
        private val trial = IntArray(1 shl MAX_PARTITION)

        fun choose(samples: IntArray, count: Int, bitsPerSample: Int) {
            x = samples; n = count; bps = bitsPerSample
            if ((1 until n).all { x[it] == x[0] }) { order = -1; cost = 8L + bps; return }
            val raw = 8L + n.toLong() * bps
            // ordre du prédicteur : plus petite somme des écarts, mesurée au même endroit pour tous
            val totals = LongArray(5)
            for (i in 4 until n) {
                val e0 = x[i]
                val e1 = e0 - x[i - 1]
                val e2 = e1 - (x[i - 1] - x[i - 2])
                val e3 = e2 - (x[i - 1] - 2 * x[i - 2] + x[i - 3])
                val e4 = e3 - (x[i - 1] - 3 * x[i - 2] + 3 * x[i - 3] - x[i - 4])
                totals[0] += abs(e0); totals[1] += abs(e1); totals[2] += abs(e2); totals[3] += abs(e3); totals[4] += abs(e4)
            }
            order = if (n <= 4) 0 else (0..4).minByOrNull { totals[it] }!!
            for (i in order until n) residual[i] = when (order) {
                0 -> x[i]
                1 -> x[i] - x[i - 1]
                2 -> x[i] - 2 * x[i - 1] + x[i - 2]
                3 -> x[i] - 3 * x[i - 1] + 3 * x[i - 2] - x[i - 3]
                else -> x[i] - 4 * x[i - 1] + 6 * x[i - 2] - 4 * x[i - 3] + x[i - 4]
            }
            var top = 0
            while (top < MAX_PARTITION && n % (1 shl (top + 1)) == 0 && (n shr (top + 1)) > order) top++
            val width = n shr top
            for (p in 0 until (1 shl top)) {
                var sum = 0L
                for (i in maxOf(order, p * width) until (p + 1) * width) sum += zigzag(residual[i])
                sums[p] = sum
            }
            var best = Long.MAX_VALUE
            for (po in top downTo 0) {
                var total = 6L
                for (p in 0 until (1 shl po)) {
                    val count2 = (n shr po) - if (p == 0) order else 0
                    val k = riceParam(sums[p], count2)
                    trial[p] = k
                    total += 4 + count2 * (k + 1L) + (sums[p] shr k)        // majorant du codage exact
                }
                if (total < best) { best = total; partitions = po; System.arraycopy(trial, 0, params, 0, 1 shl po) }
                for (p in 0 until (1 shl po) / 2) sums[p] = sums[2 * p] + sums[2 * p + 1]
            }
            cost = 8L + order * bps + best
            if (cost >= raw) { order = -2; cost = raw }
        }

        fun writeTo(b: BitWriter) {
            when (order) {
                -1 -> { b.put(0, 8); b.putSigned(x[0], bps) }
                -2 -> { b.put(2, 8); for (i in 0 until n) b.putSigned(x[i], bps) }
                else -> {
                    b.put(((8 or order) shl 1).toLong(), 8)
                    for (i in 0 until order) b.putSigned(x[i], bps)
                    b.put(0, 2); b.put(partitions.toLong(), 4)
                    val width = n shr partitions
                    for (p in 0 until (1 shl partitions)) {
                        val k = params[p]
                        b.put(k.toLong(), 4)
                        for (i in maxOf(order, p * width) until (p + 1) * width) b.putRice(zigzag(residual[i]), k)
                    }
                }
            }
        }

        private fun abs(v: Int): Long = if (v < 0) -v.toLong() else v.toLong()
        private fun zigzag(v: Int): Long = ((v shl 1) xor (v shr 31)).toLong() and 0xFFFFFFFFL
        private fun riceParam(sum: Long, count: Int): Int {
            var k = 0
            while (k < 14 && (count.toLong() shl (k + 1)) <= sum) k++
            return k
        }
    }

    /** Bits de poids fort d'abord. */
    private class BitWriter {
        var bytes = ByteArray(BLOCK * 8); private set
        var size = 0; private set
        private var acc = 0L
        private var held = 0

        fun reset() { size = 0; acc = 0; held = 0 }

        fun put(v: Long, count: Int) {
            if (count > 24) { put(v ushr 24, count - 24); put(v and 0xFFFFFF, 24); return }
            acc = (acc shl count) or (v and ((1L shl count) - 1))
            held += count
            while (held >= 8) { held -= 8; byte((acc ushr held).toInt()) }
        }

        fun putSigned(v: Int, count: Int) = put(v.toLong(), count)

        fun putRice(u: Long, k: Int) {
            var q = u ushr k
            while (q >= 24) { put(0, 24); q -= 24 }
            put(1, q.toInt() + 1)
            if (k > 0) put(u, k)
        }

        /** Numéro de trame, codé comme un caractère UTF-8 étendu. */
        fun putUtf8(v: Long) {
            if (v < 0x80) { put(v, 8); return }
            var extra = 1
            while (extra < 6 && v >= (1L shl (5 * extra + 6))) extra++
            put((((0xFF00 ushr (extra + 1)) and 0xFF).toLong()) or (v ushr (6 * extra)), 8)
            for (i in extra - 1 downTo 0) put(0x80L or ((v ushr (6 * i)) and 0x3F), 8)
        }

        fun align() { if (held > 0) put(0, 8 - held) }
        fun finish(): Int { align(); return size }

        private fun byte(b: Int) {
            if (size == bytes.size) bytes = bytes.copyOf(size * 2)
            bytes[size++] = b.toByte()
        }
    }

    companion object {
        const val RATE = 44_100
        private const val BLOCK = 4096
        private const val FRAME_BYTES = 4
        private const val STREAMINFO = 34
        private const val SEEK_EVERY = RATE * 10L
        private const val MAX_PARTITION = 6

        private fun blockHeader(type: Int, last: Boolean, length: Int) = byteArrayOf(
            (type or if (last) 0x80 else 0).toByte(), (length shr 16).toByte(), (length shr 8).toByte(), length.toByte())

        private fun vorbisComment(tags: Map<String, String>): ByteArray {
            val b = ByteArrayOutputStream()
            fun le(v: Int) { for (i in 0..3) b.write(v shr (8 * i)) }
            fun text(s: String) { val d = s.toByteArray(Charsets.UTF_8); le(d.size); b.write(d, 0, d.size) }
            text("LMP Plus")
            le(tags.size)
            for ((k, v) in tags) text("$k=$v")
            return b.toByteArray()
        }

        private val CRC8 = IntArray(256) { i -> var c = i; repeat(8) { c = if (c and 0x80 != 0) (c shl 1) xor 0x07 else c shl 1 }; c and 0xFF }
        private val CRC16 = IntArray(256) { i -> var c = i shl 8; repeat(8) { c = if (c and 0x8000 != 0) (c shl 1) xor 0x8005 else c shl 1 }; c and 0xFFFF }

        private fun crc8(b: ByteArray, n: Int): Int { var c = 0; for (i in 0 until n) c = CRC8[c xor (b[i].toInt() and 0xFF)]; return c }
        private fun crc16(b: ByteArray, n: Int): Int {
            var c = 0
            for (i in 0 until n) c = ((c shl 8) and 0xFFFF) xor CRC16[(c ushr 8) xor (b[i].toInt() and 0xFF)]
            return c
        }
    }
}
