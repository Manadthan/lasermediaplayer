package io.github.manadthan.lmpplus.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream

/**
 * FEAT-007b — [DriveDisc] (le lecteur USB vu par le moteur de copie) contre un faux lecteur qui se comporte comme
 * libdvdcss : une clé de titre courante, changée seulement par une demande de clé (`keyAt`), et appliquée aux secteurs
 * brouillés quand on demande le déchiffrement. Image synthétique brouillée avec deux clés (aucune donnée réelle).
 */
class DriveDiscTest {
    private val menuKey = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55)
    private val titleKey = byteArrayOf(0x5A, 0x0F, 0x71, 0x2C, 0x03)

    private val raw: ByteArray = SyntheticDvd().image.copyOf().also { img ->
        fun scr(range: LongRange, key: ByteArray) = range.forEach { s ->
            val o = (s * SECTOR).toInt()
            if (img[o + 0x11].toInt() and 0xFF == 0xBB) return@forEach
            for (i in 0x80 until SECTOR) img[o + i] = ((i * 7 + s).toInt() and 0xFF).toByte()
            CssDescrambler.scramble(key, img, o)
        }
        scr(SyntheticDvd.VTS_MENU until SyntheticDvd.VTS_MENU + SyntheticDvd.VTS_MENU_N, menuKey)
        scr(SyntheticDvd.VTS_VOB1 until SyntheticDvd.VTS_VOB2 + SyntheticDvd.VTS_VOB2_N, titleKey)
    }

    private val expected: ByteArray = raw.copyOf().also { e ->
        for (s in SyntheticDvd.VTS_MENU until SyntheticDvd.VTS_MENU + SyntheticDvd.VTS_MENU_N) CssDescrambler.descramble(menuKey, e, (s * SECTOR).toInt())
        for (s in SyntheticDvd.VTS_VOB1 until SyntheticDvd.VTS_VOB2 + SyntheticDvd.VTS_VOB2_N) CssDescrambler.descramble(titleKey, e, (s * SECTOR).toInt())
    }

    /** Faux lecteur « libdvdcss » : [fail] : secteur → statut négatif à renvoyer pour une lecture qui le contient. */
    private inner class FakeDrive(val fail: Map<Long, Int> = emptyMap(), val failTimes: Int = Int.MAX_VALUE) : SectorDevice {
        val keyRequests = mutableListOf<Int>()
        var current: ByteArray? = null
        var closed = false
        private val failed = HashMap<Long, Int>()
        override fun capacity() = raw.size.toLong() / SECTOR
        override fun read(lba: Int, count: Int, out: ByteArray, keyAt: Int, decrypt: Boolean): Int {
            if (keyAt >= 0) {
                keyRequests += keyAt
                current = when (keyAt.toLong()) {
                    SyntheticDvd.VTS_MENU -> menuKey; SyntheticDvd.VTS_VOB1 -> titleKey; else -> ByteArray(5)
                }
            }
            for (s in lba.toLong() until lba.toLong() + count) fail[s]?.let { st ->
                val n = failed.merge(s, 1, Int::plus)!!
                if (n <= failTimes) return if (s == lba.toLong()) st else (s - lba).toInt()      // lecture courte avant
            }
            raw.copyInto(out, 0, lba * SECTOR, (lba + count) * SECTOR)
            if (decrypt) for (i in 0 until count) {
                val k = current ?: continue
                if (k.all { it.toInt() == 0 }) continue
                CssDescrambler.descramble(k, out, i * SECTOR)
            }
            return count
        }
        override fun close() { closed = true }
    }

    @Test fun `copie depuis le lecteur - identique au clair, une demande de cle par ensemble de VOB`() {
        val drive = FakeDrive()
        val out = ByteArrayOutputStream()
        val report = DriveDisc(drive).use { DiscCopier(chunkSectors = 64).copy(it, TitleKeys(emptyMap()), out) }
        assertArrayEquals(expected, out.toByteArray())
        assertTrue(report.index.decrypted)
        assertEquals(0L, report.decryptedSectors)                     // déjà déchiffrés par « libdvdcss »
        // une clé à chaque entrée dans un ensemble de VOB différent du précédent
        assertTrue(drive.keyRequests.toSet() == setOf(SyntheticDvd.VMG_VOB.toInt(), SyntheticDvd.VTS_MENU.toInt(), SyntheticDvd.VTS_VOB1.toInt()))
        assertTrue(drive.closed)
    }

    @Test fun `cle refusee par le lecteur - secteurs encore brouilles - aucune copie declaree dechiffree`() {
        val drive = object : SectorDevice by FakeDrive() {
            override fun read(lba: Int, count: Int, out: ByteArray, keyAt: Int, decrypt: Boolean) =
                (this as SectorDevice).let { raw.copyInto(out, 0, lba * SECTOR, (lba + count) * SECTOR); count }
        }
        try {
            DiscCopier().copy(DriveDisc(drive), TitleKeys(emptyMap()), ByteArrayOutputStream()); fail("pas d'erreur")
        } catch (e: MissingTitleKeyException) { }
    }

    @Test fun `secteur illisible - relu, puis zeros et rapport`() {
        val bad = 600L
        val drive = FakeDrive(fail = mapOf(bad to -2))                 // LASER_ERR_IO
        val out = ByteArrayOutputStream()
        val report = DiscCopier(chunkSectors = 64).copy(DriveDisc(drive), TitleKeys(emptyMap()), out)
        assertEquals(listOf(SectorRange(bad, 1)), report.unreadable)
        val iso = out.toByteArray()
        val o = (bad * SECTOR).toInt()
        assertTrue(iso.copyOfRange(o, o + SECTOR).all { it.toInt() == 0 })
        expected.copyOfRange(o, o + SECTOR).fill(0)
        assertArrayEquals(expected.copyOfRange(0, o), iso.copyOfRange(0, o))
    }

    @Test fun `disque retire - arret immediat`() {
        val drive = FakeDrive(fail = mapOf(700L to DriveReadException.LASER_ERR_MEDIA_GONE))
        try {
            DiscCopier(chunkSectors = 64).copy(DriveDisc(drive), TitleKeys(emptyMap()), ByteArrayOutputStream()); fail("pas d'arrêt")
        } catch (e: DiscGoneException) { }
    }
}
