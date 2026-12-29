package io.github.manadthan.lmplight.mpeg2

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * FEAT-030a2 A2 (+ A4, partie bibliothèque) — décodeur intégré compilé pour l'hôte, sans médias : clip MPEG-2
 * synthétique (`synthetic-opengop.m2v` : 352×240, 36 images, GOP de 12, 2 images B, GOP ouverts après le premier),
 * flux tronqué au milieu d'une image, GOP ouvert sans référence après un saut, 10 000 paquets aléatoires. Les images
 * abîmées sont sautées et comptées, jamais de plantage, aucune fuite (décodeurs ouverts, mémoire allouée).
 */
class Mpeg2RobustnessTest {
    private val clip = Mpeg2Host.split(Mpeg2Host.resource("synthetic-opengop.m2v"))

    /** Chaque paquet donne une image ou une erreur comptée (après drain : rien n'est retenu). */
    private fun assertAccounted(h: Mpeg2Host) = assertEquals("images + erreurs = paquets", h.packets, h.frames + h.errors)

    @Test fun libraryIsReducedLgplMpeg2() {
        Mpeg2Host.ensureLoaded()
        val s = Mpeg2Native.status
        assertEquals("mpeg2video,ac3", s.decoders)
        assertTrue(s.license, s.license!!.startsWith("LGPL version 2.1"))
        val cfg = Mpeg2Native.nativeConfiguration()
        assertTrue(cfg, "--disable-everything" in cfg && "--enable-decoder=mpeg2video" in cfg)
        assertTrue(cfg, "--enable-gpl" !in cfg && "--enable-nonfree" !in cfg)
        Mpeg2Host.report("A4 bibliothèque", "FFmpeg ${s.version}, décodeurs ${s.decoders}, licence ${s.license}")
        assertEquals("9.1", s.version)
    }

    @Test fun cleanClip() {
        assertEquals(36, clip.size)
        Mpeg2Host().use { h ->
            clip.forEach { h.decode(it.data, pts = it.pts) }
            h.drain()
            assertEquals(36, h.out.size)
            assertEquals(0L, h.errors)
            assertEquals(clip.map { it.pts }.sorted(), h.out.map { it.pts })
            assertAccounted(h)
        }
    }

    @Test fun truncatedPicture() {
        Mpeg2Host().use { h ->
            for ((i, f) in clip.withIndex()) h.decode(f.data, 0, if (i == 3) f.data.size / 2 else f.data.size, f.pts)
            h.drain()
            assertTrue("image tronquée comptée : ${h.errors}", h.errors >= 1)
            assertTrue("la lecture continue : ${h.out.size} images", h.out.size >= 30)
            assertAccounted(h)
            Mpeg2Host.report("A2 image tronquée", "${h.out.size} images rendues, ${h.errors} sautée(s) et comptée(s) sur ${h.packets}")
        }
    }

    @Test fun openGopAfterJump() {
        val second = clip.indices.filter { clip[it].key }[1]
        Mpeg2Host().use { h ->
            clip.take(5).forEach { h.decode(it.data, pts = it.pts) }
            h.flush()                                         // saut : reprise au 2e GOP (ouvert)
            val before = h.errors
            val n0 = h.out.size
            clip.drop(second).forEach { h.decode(it.data, pts = it.pts) }
            h.drain()
            val skipped = h.errors - before
            assertEquals("images B de tête du GOP ouvert, sans référence", 2L, skipped)
            assertEquals(clip.size - second - 2, h.out.size - n0)
            Mpeg2Host.report("A2 GOP ouvert après un saut", "$skipped images B sautées et comptées, ${h.out.size - n0} rendues")
        }
    }

    @Test fun randomPacketsNoCrashNoLeak() {
        val rnd = Random(30_2)
        val seq = clip.first().data.copyOfRange(0, 64)        // en-tête de séquence + GOP réels : va plus loin dans le décodeur
        fun garbage(): ByteArray {
            val n = rnd.nextInt(0, 64 * 1024)
            val b = rnd.nextBytes(n)
            if (rnd.nextInt(4) == 0 && n > 200) {             // un quart : début valide, image et tranches aléatoires
                System.arraycopy(seq, 0, b, 0, seq.size)
                b[seq.size] = 0; b[seq.size + 1] = 0; b[seq.size + 2] = 1; b[seq.size + 3] = 0
            }
            return b
        }
        fun cycle(packets: Int): Pair<Long, Long> = Mpeg2Host().use { h ->
            var pts = 0L
            repeat(packets) { h.decode(garbage(), pts = pts); pts += 3003 }
            h.flush()
            repeat(3) { clip.forEach { f -> h.decode(f.data, pts = f.pts) }; h.drain(); h.flush() }
            assertTrue("le décodeur décode encore après les octets aléatoires", h.out.size >= 3 * 36)
            h.packets to h.errors
        }
        val (packets, errors) = cycle(10_000)
        assertTrue("erreurs comptées : $errors", errors > 0)
        assertEquals("décodeurs ouverts", 0, Mpeg2Native.nativeOpenCount())
        val m0 = Mpeg2Native.nativeMallocBytes()
        repeat(5) { cycle(2_000) }
        val m1 = Mpeg2Native.nativeMallocBytes()
        assertEquals("décodeurs ouverts", 0, Mpeg2Native.nativeOpenCount())
        val growth = if (m0 >= 0 && m1 >= 0) m1 - m0 else 0
        assertTrue("mémoire native : +${growth / 1024} Kio après 5 cycles", growth < 32L * 1024 * 1024)
        Mpeg2Host.report("A2 octets aléatoires", "$packets paquets (10 000 aléatoires + clip), $errors erreurs comptées, " +
            "aucun plantage ; 5 cycles de plus : mémoire native ${if (m0 >= 0) "%+d Kio".format(growth / 1024) else "n/d"}, décodeurs ouverts 0")
    }
}
