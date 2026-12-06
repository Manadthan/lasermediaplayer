package io.github.manadthan.lmpplus.stream

/** Encodage Base64 standard (avec `=`) : `java.util.Base64` n'existe qu'à partir d'Android 8 (API 26), minSdk 23. */
object Base64Compat {
    private const val ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

    fun encode(b: ByteArray): String {
        val out = StringBuilder((b.size + 2) / 3 * 4)
        var i = 0
        while (i < b.size) {
            val n = minOf(3, b.size - i)
            var v = 0
            for (k in 0 until 3) v = (v shl 8) or (if (k < n) b[i + k].toInt() and 0xFF else 0)
            for (k in 0 until 4) out.append(if (k <= n) ALPHABET[(v ushr (18 - 6 * k)) and 0x3F] else '=')
            i += 3
        }
        return out.toString()
    }
}
