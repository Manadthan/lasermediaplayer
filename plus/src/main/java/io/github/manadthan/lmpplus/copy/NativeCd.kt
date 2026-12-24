package io.github.manadthan.lmpplus.copy

import io.github.manadthan.lmpplus.cd.CdDevice
import io.github.manadthan.lmpplus.cd.CdToc

/** FEAT-060 — le CD audio du lecteur USB, lu par liblaser (bibliothèque native `plusdisc`). À fermer ([close]). */
class NativeCd private constructor(private var handle: Long) : CdDevice {
    /** Pistes audio du disque, ou null (table des matières illisible, aucune piste audio). */
    fun toc(): CdToc? = nativeToc(handle, 0)?.let { CdToc.parse(it, nativeToc(handle, 1)) }

    override fun read(lba: Int, count: Int, out: ByteArray): Int = nativeRead(handle, lba, count, out)

    @Synchronized override fun close() {
        if (handle != 0L) { nativeClose(handle); handle = 0L }
    }

    companion object {
        private val loaded: Boolean by lazy { runCatching { System.loadLibrary("plusdisc") }.isSuccess }

        /** Ouvre le CD du lecteur au jeton liblaser [token], ou null. */
        fun open(token: Int): NativeCd? {
            if (!loaded) return null
            val h = nativeOpen(token)
            return if (h == 0L) null else NativeCd(h)
        }

        @JvmStatic private external fun nativeOpen(token: Int): Long
        @JvmStatic private external fun nativeToc(h: Long, format: Int): ByteArray?
        @JvmStatic private external fun nativeRead(h: Long, lba: Int, count: Int, out: ByteArray): Int
        @JvmStatic private external fun nativeClose(h: Long)
    }
}
