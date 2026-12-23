package io.github.manadthan.lmplight.core

import java.io.ByteArrayOutputStream

/**
 * FEAT-056 — trames FLAC de silence, au format du flux (fréquence, canaux, bits : bloc `STREAMINFO`). Insérées entre deux
 * trames de la VF, elles sont décodées comme le reste : une seule piste continue pour le lecteur.
 * Une trame = en-tête (CRC-8), un sous-bloc « constante 0 » par canal, CRC-16 (RFC 9639).
 */
class FlacSilence(private val sampleRate: Int, private val channels: Int, private val bits: Int, val blockSize: Int) {

    /** Une trame de [samples] échantillons (1..65536) à 0. */
    fun frame(samples: Int): ByteArray {
        val out = header(samples)
        repeat((channels * (8 + bits) + 7) / 8) { out.write(0) }     // par canal : 8 bits « constante », puis la valeur 0
        return close(out)
    }

    internal fun header(samples: Int, number: Int = 0): ByteArrayOutputStream {
        require(samples in 1..65536 && number in 0..127)
        val out = ByteArrayOutputStream(32)
        out.write(0xFF); out.write(0xF8)                               // synchro, taille de bloc fixe
        out.write((if (samples == 4096) 0xC0 else 0x70) or when (sampleRate) { 44_100 -> 9; 48_000 -> 10; 96_000 -> 11; else -> 0 })
        out.write(((channels - 1) shl 4) or (when (bits) { 16 -> 4; 24 -> 6; else -> 0 } shl 1))
        out.write(number)
        if (samples != 4096) { out.write((samples - 1) shr 8); out.write((samples - 1) and 0xFF) }
        out.write(crc(out.toByteArray(), 8, 0x07))
        return out
    }

    internal fun close(out: ByteArrayOutputStream): ByteArray {
        val c = crc(out.toByteArray(), 16, 0x8005)
        out.write(c shr 8); out.write(c and 0xFF)
        return out.toByteArray()
    }

    companion object {
        /** Depuis « fLaC » + `STREAMINFO` (données d'initialisation de la piste) ; null si ce n'en est pas un. */
        fun of(info: ByteArray): FlacSilence? {
            if (info.size < 42 || String(info, 0, 4, Charsets.US_ASCII) != "fLaC") return null
            val b = { i: Int -> info[i].toInt() and 0xFF }
            val rate = (b(18) shl 12) or (b(19) shl 4) or (b(20) shr 4)
            val block = (b(10) shl 8) or b(11)
            if (rate == 0 || block == 0) return null
            return FlacSilence(rate, ((b(20) shr 1) and 7) + 1, (((b(20) and 1) shl 4) or (b(21) shr 4)) + 1, block)
        }

        internal fun crc(data: ByteArray, width: Int, poly: Int): Int {
            var c = 0
            val top = 1 shl (width - 1)
            for (x in data) {
                c = c xor ((x.toInt() and 0xFF) shl (width - 8))
                repeat(8) { c = if (c and top != 0) (c shl 1) xor poly else c shl 1 }
                c = c and ((1 shl width) - 1)
            }
            return c
        }
    }
}

/**
 * FEAT-056 S3 bis — bords d'un silence sans claquement, durée inchangée : le son qui s'arrête net finit en [FADE] ms dans le
 * silence, celui qui repart monte en [FADE] ms. Un « silence » = au moins [MIN_ZEROS] ms de zéros exacts.
 */
class SilenceEdges(sampleRate: Int, private val channels: Int) {
    private val fade = (sampleRate * FADE / 1000).coerceAtLeast(1)
    private val minZeros = (sampleRate * MIN_ZEROS / 1000).coerceAtLeast(1)
    private val last = ShortArray(channels)
    private val from = ShortArray(channels)
    private var zeros = 0
    private var tail = 0
    private var rise = 0

    fun reset() { last.fill(0); zeros = 0; tail = 0; rise = 0 }

    /** Traite sur place les échantillons entrelacés [pcm] (nombre entier de trames). */
    fun process(pcm: ShortArray) {
        val frames = pcm.size / channels
        fun zero(f: Int): Boolean { for (c in 0 until channels) if (pcm[f * channels + c].toInt() != 0) return false; return true }
        var checkedTo = 0                                               // zéros déjà vérifiés jusqu'ici
        for (f in 0 until frames) {
            val base = f * channels
            if (f < checkedTo || zero(f)) {
                if (zeros == 0) {
                    // entrée dans un silence ? (un simple passage par zéro n'en est pas un)
                    var e = f + 1
                    while (e < frames && e - f < minZeros && zero(e)) e++
                    checkedTo = e
                    if (e - f >= minZeros) { last.copyInto(from); tail = fade }
                }
                zeros++
                rise = 0
                if (tail > 0) { tail--; for (c in 0 until channels) pcm[base + c] = (from[c] * tail / fade).toShort() }
            } else {
                if (zeros >= minZeros) rise = fade
                zeros = 0; tail = 0
                if (rise > 0) { rise--; for (c in 0 until channels) pcm[base + c] = (pcm[base + c] * (fade - rise) / fade).toShort() }
                for (c in 0 until channels) last[c] = pcm[base + c]
            }
        }
    }

    companion object { const val FADE = 5; const val MIN_ZEROS = 20 }
}
