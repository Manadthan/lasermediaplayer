package io.github.manadthan.lmplight.dvdnav

import io.github.manadthan.lmplight.core.DvdSpuDecoder
import io.github.manadthan.lmplight.core.SpuAssembler
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.util.zip.CRC32

/**
 * FEAT-088 A1 — relevé des menus par le pont de Light, bouton par bouton, pour la page web (light-web/test/menuwalk.ts fait le même
 * parcours et compare). `LIGHT_MENU_REFERENCE` : fichier à écrire ; `LIGHT_MENU_ISOS` : « nom=chemin », séparés par « ; ».
 */
class DvdMenuReferenceTest {
    @Test fun writeMenus() {
        val out = System.getenv("LIGHT_MENU_REFERENCE")
        val isos = System.getenv("LIGHT_MENU_ISOS")
        assumeTrue("relevé non demandé", !out.isNullOrBlank() && !isos.isNullOrBlank())
        assertTrue("liblmplight.so hôte absente", DvdNavNative.available)
        File(out!!).writeText(isos!!.split(";").joinToString("") { item ->
            val (name, path) = item.split("=", limit = 2)
            RandomAccessFile(File(path), "r").use { f -> "== $name\n" + walk(f).joinToString("") { "$it\n" } }
        })
    }

    private fun walk(file: RandomAccessFile): List<String> {
        val size = file.length()
        val reader = DvdNavReader { offset, dst, len ->
            if (offset >= size) 0 else { file.seek(offset); file.read(dst, 0, minOf(len.toLong(), size - offset).toInt()) }
        }
        val out = ArrayList<String>()
        val seen = HashSet<String>()
        val queue = ArrayDeque(listOf(emptyList<Int>()))
        val buf = ByteArray(2048)
        val meta = IntArray(6)
        while (queue.isNotEmpty() && out.size < PATHS) {
            val path = queue.removeFirst()
            val h = DvdNavNative.nativeOpen(reader, null)
            if (h == 0L) { out += "illisible"; break }
            var crc = CRC32()
            var jumped = false
            fun root() = DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_ROOT) != 0 || DvdNavNative.nativeJumpMenu(h, DvdNavNative.MENU_TITLE) != 0
            fun buttons() = DvdNavNative.nativeButtons(h).toList().chunked(5).filter { it.size == 5 }
            fun run(rootIfNone: Boolean): String {
                var blocks = 0
                var empty = 0
                while (blocks < REACH && empty < EMPTY) {
                    val e = DvdNavNative.nativeNextBlock(h, buf, meta)
                    crc.update(e)
                    if (e == DvdNavNative.BLOCK_OK || e == DvdNavNative.NAV_PACKET) { if (e == DvdNavNative.BLOCK_OK) crc.update(buf); blocks++; empty = 0 } else empty++
                    if (e < 0 || e == DvdNavNative.STOP) return "S"
                    val look = e == DvdNavNative.NAV_PACKET || e == DvdNavNative.HIGHLIGHT || e == DvdNavNative.STILL_FRAME
                    val all = if (look) buttons() else emptyList()
                    if (rootIfNone && !jumped && look && all.isEmpty()) { jumped = root(); continue }
                    if (meta[2] != 0 && meta[3] > 0) {
                        if (rootIfNone && !jumped) { jumped = root(); continue }
                        return "T ${meta[3]} ${meta[4]}"
                    }
                    if (all.isNotEmpty() && e != DvdNavNative.HIGHLIGHT) return "M ${meta[5]} " + all.joinToString(" ") { "${it[0]}[${it[1]},${it[2]},${it[3]},${it[4]}]" }
                    if (e == DvdNavNative.STILL_FRAME) DvdNavNative.nativeStillSkip(h)
                }
                return "…"
            }
            var drawing = "-"
            var end = run(true)
            for (b in path) {
                if (!end.startsWith("M")) break
                end = if (DvdNavNative.nativeActivateButton(h, b) != 0) run(false) else "refusé $b"
            }
            if (end.startsWith("M")) {
                crc = CRC32()
                val button = buttons().firstOrNull { it[0] == meta[5].coerceAtLeast(1) }
                val spu = SpuAssembler()
                val clut = IntArray(16)
                for (i in 0 until LINGER) {
                    val e = DvdNavNative.nativeNextBlock(h, buf, meta)
                    crc.update(e)
                    if (e == DvdNavNative.BLOCK_OK) {
                        crc.update(buf)
                        spu.feedSector(buf, buf.size) { pkt ->
                            DvdNavNative.nativeClut(h, clut)
                            val image = if (drawing == "-") DvdSpuDecoder.decode(pkt, clut) else null
                            if (image != null) {
                                val argb = button?.let { image.withHighlight(it[1], it[2], it[3], it[4], DvdSpuDecoder.clutToArgb(clut)) } ?: image.pixels
                                val sum = CRC32()
                                for (p in argb) { sum.update(p shr 16); sum.update(p shr 8); sum.update(p); sum.update(p ushr 24) }
                                drawing = "${image.x},${image.y},${image.width},${image.height}:${sum.value.toString(16)}"
                            }
                        }
                    } else if (e == DvdNavNative.STILL_FRAME || e < 0 || e == DvdNavNative.STOP) break
                }
                if (path.size < DEPTH && seen.add(end.drop(2) + crc.value)) Regex("""(\d+)\[""").findAll(end).forEach { queue += path + it.groupValues[1].toInt() }
            }
            out += "${path.joinToString(".").ifEmpty { "-" }} $end ${crc.value.toString(16)} $drawing"
            DvdNavNative.nativeClose(h)
        }
        return out
    }

    private companion object { const val REACH = 12_000; const val LINGER = 500; const val EMPTY = 500; const val PATHS = 40; const val DEPTH = 3 }
}
