package io.github.manadthan.lmplight.dvdnav

import io.github.manadthan.lmplight.mpeg2.Mpeg2Native

/**
 * FEAT-031a — interface de lecture positionnée passée au flux `libdvdnav` (`dvdnav_open_stream2`).
 * Implémentée en Kotlin sur un [io.github.manadthan.lmplight.core.RangeFetcher] avec cache de blocs (Drive ou local).
 */
fun interface DvdNavReader {
    fun readAt(offset: Long, dst: ByteArray, len: Int): Int
}

/**
 * FEAT-031a — pont JNI vers `libdvdnav 6.1.1` + `libdvdread 6.1.3` (GPLv2) dans `liblmplight.so`.
 * Charge la même bibliothèque native que [Mpeg2Native].
 */
object DvdNavNative {
    // Constantes d'événements exactes de dvdnav_events.h
    const val BLOCK_OK = 0
    const val NOP = 1
    const val STILL_FRAME = 2
    const val SPU_STREAM_CHANGE = 3
    const val AUDIO_STREAM_CHANGE = 4
    const val VTS_CHANGE = 5
    const val CELL_CHANGE = 6
    const val NAV_PACKET = 7
    const val STOP = 8
    const val HIGHLIGHT = 9
    const val SPU_CLUT_CHANGE = 10
    const val HOP_CHANNEL = 12
    const val WAIT = 13

    // DVDMenuID_t
    const val MENU_TITLE = 2
    const val MENU_ROOT = 3

    val available: Boolean get() = Mpeg2Native.status.available

    fun version(): String = if (available) nativeVersion() else "indisponible"

    @JvmStatic external fun nativeVersion(): String
    @JvmStatic external fun nativeOpenCount(): Int
    @JvmStatic external fun nativeOpen(reader: DvdNavReader, err: Array<String?>?): Long
    @JvmStatic external fun nativeClose(handle: Long)
    @JvmStatic external fun nativeNextBlock(handle: Long, buf: ByteArray, meta: IntArray): Int
    @JvmStatic external fun nativeStillSkip(handle: Long)
    @JvmStatic external fun nativeButtons(handle: Long): IntArray
    @JvmStatic external fun nativeMouseActivate(handle: Long, x: Int, y: Int): Int
    @JvmStatic external fun nativeActivateButton(handle: Long, button: Int): Int
    @JvmStatic external fun nativeJumpMenu(handle: Long, menuId: Int): Int
    @JvmStatic external fun nativeClut(handle: Long, out: IntArray): Int
}
