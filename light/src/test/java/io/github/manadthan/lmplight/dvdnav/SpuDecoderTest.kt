package io.github.manadthan.lmplight.dvdnav

import io.github.manadthan.lmplight.core.DvdSpuDecoder
import io.github.manadthan.lmplight.core.LightDisc
import io.github.manadthan.lmplight.core.MenuAc3Demuxer
import io.github.manadthan.lmplight.core.RangeFetcher
import io.github.manadthan.lmplight.core.SECTOR
import io.github.manadthan.lmplight.core.SpuImage
import io.github.manadthan.lmpplus.stream.FileByteSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * FEAT-031b A1/A2 — décodeur SPU 4 couleurs + palette CLUT sur paquet SPU réel de l'ISO Vol. 18,
 * et démuxage audio AC-3 de menu / titre sans erreur.
 */
class SpuDecoderTest {

    private fun vol18Iso(): File {
        val prop = System.getProperty("light.iso")
        if (!prop.isNullOrBlank()) return File(prop)
        val mediaDir = System.getenv("MEDIA_DIR") ?: "${System.getProperty("user.home")}/lab-media"
        return File(mediaDir, "dvd/DBZ_Vol18.iso")
    }

    private fun fileFetcher(file: File): Pair<RangeFetcher, AutoCloseable> {
        val raf = RandomAccessFile(file, "r")
        val ch = raf.channel
        val f = RangeFetcher { pos, len, sink ->
            val avail = (file.length() - pos).coerceAtLeast(0L)
            var rem = minOf(len, avail)
            val arr = ByteArray(65536)
            var cur = pos
            while (rem > 0L) {
                val want = minOf(rem, arr.size.toLong()).toInt()
                val bb = ByteBuffer.wrap(arr, 0, want)
                var got = 0
                while (got < want) {
                    val n = ch.read(bb, cur + got)
                    if (n <= 0) break
                    got += n
                }
                if (got <= 0) break
                sink(arr, 0, got)
                cur += got
                rem -= got
            }
        }
        return f to raf
    }

    /** A1 — paquet SPU réel extrait du menu Vol. 18 : dimensions valides, CLUT appliquée, zone bouton surlignée. */
    @Test fun a1RealVol18SpuDecodeAndButtonHighlight() {
        assumeTrue("liblmplight.so hôte absente", DvdNavNative.available)
        val iso = vol18Iso()
        assumeTrue("ISO Vol. 18 absent : $iso", iso.isFile)

        val (fetcher, closeable) = fileFetcher(iso)
        closeable.use {
            val reader = BlockCachedReader(fetcher, iso.length())
            val spuLatch = CountDownLatch(1)
            val spuRef = AtomicReference<SpuImage?>(null)
            val clutRef = AtomicReference<IntArray?>(null)
            val btnsRef = AtomicReference<List<DvdMenuButton>>(emptyList())

            val session = DvdMenuSession(
                reader = reader,
                onSpu = { img, clut, btns, _ ->
                    if (spuRef.get() == null) {
                        spuRef.set(img)
                        clutRef.set(clut)
                        if (btns.isNotEmpty()) btnsRef.set(btns)
                        spuLatch.countDown()
                    }
                },
                onButtons = { btns, _ ->
                    if (btns.isNotEmpty()) btnsRef.set(btns)
                },
                playPreMenuIntros = false,
                pacePlayback = false,
            )
            session.start()
            try {
                assertTrue("paquet SPU réel décodé depuis le menu Vol. 18", spuLatch.await(3000, TimeUnit.MILLISECONDS))
                val img = spuRef.get()
                assertNotNull(img)
                assertTrue("largeur SPU valide (${img!!.width})", img.width in 16..720)
                assertTrue("hauteur SPU valide (${img.height})", img.height in 16..576)
                val clutArgb = DvdSpuDecoder.clutToArgb(clutRef.get()!!)
                assertEquals(16, clutArgb.size)
                val btn = btnsRef.get().firstOrNull() ?: DvdMenuButton(1, 100, 100, 300, 160)
                val highlighted = img.withHighlight(btn.x1, btn.y1, btn.x2, btn.y2, clutArgb)
                assertEquals(img.width * img.height, highlighted.size)
                assertTrue("pixels surlignés non transparents dans la zone bouton", highlighted.any { (it ushr 24) > 0 })
            } finally {
                session.close()
            }
        }
    }

    /** A2 — démuxage audio AC-3 de menu / titre sur l'ISO Vol. 18 sans erreur (trames 0x0B 0x77 valides). */
    @Test fun a2RealVol18Ac3MenuAndTitleDemux() {
        val iso = vol18Iso()
        assumeTrue("ISO Vol. 18 absent : $iso", iso.isFile)

        val demuxer = MenuAc3Demuxer()
        val validFrames = AtomicInteger(0)
        FileByteSource(iso).use { src ->
            val disc = LightDisc.open(src)
            val cells = disc.cells(disc.episodes.first())
            val firstSec = cells.first().firstSector
            val lastSec = minOf(cells.first().lastSector, firstSec + 400)
            for (sec in firstSec..lastSec) {
                val data = src.read(sec * SECTOR, SECTOR)
                demuxer.feedSector(data, data.size) { frame ->
                    assertEquals(0x0B, frame[0].toInt() and 0xFF)
                    assertEquals(0x77, frame[1].toInt() and 0xFF)
                    assertTrue(frame.size >= 128)
                    validFrames.incrementAndGet()
                }
            }
        }
        assertTrue("trames AC-3 démuxées depuis Vol. 18 (${validFrames.get()})", validFrames.get() > 10)
    }
}
