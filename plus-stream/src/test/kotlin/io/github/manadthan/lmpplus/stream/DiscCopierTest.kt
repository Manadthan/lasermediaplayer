package io.github.manadthan.lmpplus.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest

/** FEAT-007a — moteur de copie déchiffrée, sur l'image synthétique (aucune donnée ni clé réelle). */
class DiscCopierTest {
    private val menuKey = byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55)
    private val titleKey = byteArrayOf(0x5A, 0x0F, 0x71, 0x2C, 0x03)

    /** Image synthétique en clair, et sa version brouillée avec [menuKey] (VTS_01_0) et [titleKey] (VTS_01_1-2). */
    private class Pair2(val clear: ByteArray, val raw: ByteArray)

    private fun images(): Pair2 {
        val clear = SyntheticDvd().image
        val raw = clear.copyOf()
        for (s in SyntheticDvd.VTS_MENU until SyntheticDvd.VTS_MENU + SyntheticDvd.VTS_MENU_N) scrambleIfAv(raw, s, menuKey)
        for (s in SyntheticDvd.VTS_VOB1 until SyntheticDvd.VTS_VOB2 + SyntheticDvd.VTS_VOB2_N) scrambleIfAv(raw, s, titleKey)
        return Pair2(clear, raw)
    }

    /** Brouille un paquet audio/vidéo (pas les NAV), comme un disque chiffré. */
    private fun scrambleIfAv(img: ByteArray, s: Long, key: ByteArray) {
        val o = (s * SECTOR).toInt()
        val id = img[o + 0x11].toInt() and 0xFF
        if (id == 0xBB) return
        // octets variés après 0x80 pour que le flot change quelque chose de visible
        for (i in 0x80 until SECTOR) img[o + i] = ((i * 7 + s).toInt() and 0xFF).toByte()
        CssDescrambler.scramble(key, img, o)
    }

    private fun keys(menu: ByteArray? = menuKey, title: ByteArray? = titleKey): TitleKeys {
        val m = HashMap<Long, ByteArray>()
        m[SyntheticDvd.VMG_VOB] = ByteArray(5)
        menu?.let { m[SyntheticDvd.VTS_MENU] = it }
        title?.let { m[SyntheticDvd.VTS_VOB1] = it }
        return TitleKeys(m)
    }

    private class Mem(val data: ByteArray, val bad: Set<Long> = emptySet(), val flaky: Map<Long, Int> = emptyMap()) : ByteSource {
        val attempts = HashMap<Long, Int>()
        override val size = data.size.toLong()
        override fun read(position: Long, length: Int): ByteArray {
            val first = position / SECTOR
            val last = (position + length - 1) / SECTOR
            for (s in first..last) {
                if (s in bad) throw IOException("secteur $s illisible")
                val f = flaky[s] ?: continue
                val n = attempts.merge(s, 1, Int::plus)!!
                if (n <= f) throw IOException("secteur $s : essai $n raté")
            }
            return data.copyOfRange(position.toInt(), minOf(size, position + length).toInt())
        }
    }

    // --- déchiffrement ------------------------------------------------------------------------------------------

    @Test fun `vecteur connu - meme resultat que libdvdcss 1_6`() {
        // Calculé avec la vraie libdvdcss (dvdcss_unscramble puis p_sec[0x14] &= 0x8f, libdvdcss.a 1.6 du labo).
        val sec = ByteArray(SECTOR) { ((it * 31 + 7) and 0xFF).toByte() }
        sec[0x14] = 0xB5.toByte()
        CssDescrambler.descramble(byteArrayOf(0x11, 0x22, 0x33, 0x44, 0x55), sec)
        assertEquals("7c8985afaeb5b3374c75d45767b041ccf92a48ec5509ac79a9b349599f26c857", sha256(sec))
    }

    @Test fun `brouiller puis dechiffrer rend le clair et efface les bits`() {
        val plain = ByteArray(SECTOR) { ((it * 13 + 1) and 0xFF).toByte() }
        plain[0x14] = 0x81.toByte()
        val b = plain.copyOf()
        CssDescrambler.scramble(titleKey, b)
        assertTrue(CssDescrambler.isScrambled(b))
        assertFalse(b.copyOfRange(0x80, SECTOR).contentEquals(plain.copyOfRange(0x80, SECTOR)))
        CssDescrambler.descramble(titleKey, b)
        assertArrayEquals(plain, b)
    }

    @Test fun `secteur non brouille laisse tel quel`() {
        val b = ByteArray(SECTOR) { it.toByte() }.also { it[0x14] = 0x80.toByte() }
        val copy = b.copyOf()
        CssDescrambler.descramble(titleKey, b)
        assertArrayEquals(copy, b)
    }

    // --- copie (S1, S2, S3, S4) -----------------------------------------------------------------------------------

    @Test fun `S1 - copie dechiffree identique au clair, index identique a celui de l'ISO final`() {
        val img = images()
        // clair attendu : les octets variés en clair, bits effacés
        val expected = img.raw.copyOf()
        // seuls les VOB sont déchiffrés (l'ancre UDF du secteur 256 a un octet 0x14 qui ressemble à des bits de brouillage)
        for (s in SyntheticDvd.VTS_MENU until SyntheticDvd.VTS_MENU + SyntheticDvd.VTS_MENU_N)
            CssDescrambler.descramble(menuKey, expected, (s * SECTOR).toInt())
        for (s in SyntheticDvd.VTS_VOB1 until SyntheticDvd.VTS_VOB2 + SyntheticDvd.VTS_VOB2_N)
            CssDescrambler.descramble(titleKey, expected, (s * SECTOR).toInt())
        val out = ByteArrayOutputStream()
        val progress = mutableListOf<Long>()
        val report = DiscCopier(chunkSectors = 64).copy(Mem(img.raw), keys(), out, progress = { d, _, _ -> progress += d })
        val iso = out.toByteArray()
        assertArrayEquals(expected, iso)
        assertEquals(SyntheticDvd.TOTAL, report.sectors)
        assertTrue("déchiffrés=${report.decryptedSectors}", report.decryptedSectors > 400)
        assertTrue(report.unreadable.isEmpty())
        assertEquals(sha256(iso), report.sha256)
        assertEquals(SyntheticDvd.TOTAL, progress.last())
        // A2 : index produit = index de l'ISO final, marqué déchiffré
        val finalIndex = DvdIndexer.index(Mem(iso))
        assertEquals(finalIndex, report.index)
        assertTrue(report.index.decrypted)
        // aucun paquet brouillé ne reste dans les VOB
        for (s in SyntheticDvd.VMG_VOB until SyntheticDvd.VTS_VOB2 + SyntheticDvd.VTS_VOB2_N) assertFalse("secteur $s", CssDescrambler.isScrambled(iso, (s * SECTOR).toInt()))
    }

    @Test fun `S2 - disque non chiffre copie tel quel`() {
        val clear = SyntheticDvd().image
        val out = ByteArrayOutputStream()
        val report = DiscCopier().copy(Mem(clear), TitleKeys(emptyMap()), out)
        assertArrayEquals(clear, out.toByteArray())
        assertEquals(0L, report.decryptedSectors)
    }

    @Test fun `S3 - secteurs illisibles remplis de zeros et rapportes, essais repetes`() {
        val img = images()
        val bad = setOf(600L, 601L, 602L, 900L)
        val src = Mem(img.raw, bad = bad, flaky = mapOf(700L to 2))      // 700 : lu au 3e essai
        val out = ByteArrayOutputStream()
        val report = DiscCopier(chunkSectors = 64).copy(src, keys(), out)
        val iso = out.toByteArray()
        assertEquals(listOf(SectorRange(600, 3), SectorRange(900, 1)), report.unreadable)
        for (s in bad) assertTrue("secteur $s", iso.copyOfRange((s * SECTOR).toInt(), ((s + 1) * SECTOR).toInt()).all { it.toInt() == 0 })
        assertFalse(CssDescrambler.isScrambled(iso, (700 * SECTOR).toInt()))
        assertEquals(3, src.attempts[700L])
    }

    @Test fun `S3 - secteur illisible dans la tete et IFO illisible - index par le BUP`() {
        val img = images()
        val bad = setOf(5L, SyntheticDvd.VTS_IFO)            // zone vide de la tête ; 1er secteur de VTS_01_0.IFO
        val out = ByteArrayOutputStream()
        val report = DiscCopier(chunkSectors = 64).copy(Mem(img.raw, bad = bad), keys(), out)
        assertEquals(listOf(SectorRange(5, 1), SectorRange(SyntheticDvd.VTS_IFO, 1)), report.unreadable)
        assertEquals(DvdIndexer.index(SyntheticDvd().source()).titles, report.index.titles)
    }

    @Test fun `S3 - plus de 1 pourcent illisible arrete la copie`() {
        val img = images()
        val bad = (860L until 880L).toSet()                                  // 20 / 1200 > 1 %
        try {
            DiscCopier(chunkSectors = 64).copy(Mem(img.raw, bad = bad), keys(), ByteArrayOutputStream())
            fail("copie non arrêtée")
        } catch (e: TooManyUnreadableException) {
            assertEquals(SyntheticDvd.TOTAL, e.total)
            assertTrue(e.unreadable.sumOf { it.count } > 12)
        }
    }

    @Test fun `FEAT-059 - continuer malgre tout - une seule question, tout le disque copie, zones a zero, un seul essai ensuite`() {
        val img = images()
        val bad = (860L until 900L).toSet()
        val never = Int.MAX_VALUE                                             // jamais lus, mais essais comptés
        val src = Mem(img.raw, bad = bad - 860L - 899L, flaky = mapOf(860L to never, 899L to never))
        val reference = ByteArrayOutputStream().also { DiscCopier(chunkSectors = 64).copy(Mem(img.raw), keys(), it) }.toByteArray()
        val out = ByteArrayOutputStream()
        val trouble = ReadTrouble()
        val asked = mutableListOf<Int>()
        val seen = mutableListOf<Long>()
        val report = DiscCopier(chunkSectors = 64).copy(src, keys(), out, progress = { _, _, b -> seen += b },
                                                       trouble = trouble, onLimit = { asked += it.count; true })
        assertEquals(listOf(13), asked)                                       // 1 % de 1200 = 12 ; demandé au 13e
        assertEquals(listOf(SectorRange(860, 40)), report.unreadable)
        for (s in bad) reference.fill(0, (s * SECTOR).toInt(), ((s + 1) * SECTOR).toInt())
        assertArrayEquals(reference, out.toByteArray())
        assertTrue("compteur suivi secteur par secteur", seen.containsAll((14L..40L).toList()))
        assertEquals("lecture du bloc + 3 essais avant la question", 4, src.attempts[860L])
        assertEquals("1 essai après", 1, src.attempts[899L])
        assertTrue(trouble.describe(), trouble.describe().startsWith("illisibles=40 zones=1 codes={"))
        assertTrue(trouble.describe().endsWith("secteurs=860+40"))
    }

    @Test fun `FEAT-059 - refus = arret comme avant, annulation et pause prises au milieu d'une zone illisible`() {
        val img = images()
        val bad = (860L until 900L).toSet()
        fun run(t: ReadTrouble, cancelled: () -> Boolean = { false }, paused: () -> Boolean = { false }, go: Boolean) =
            DiscCopier(chunkSectors = 64).copy(Mem(img.raw, bad = bad), keys(), ByteArrayOutputStream(), cancelled = cancelled,
                                               paused = paused, trouble = t, onLimit = { go })
        val refused = ReadTrouble()
        try { run(refused, go = false); fail("copie non arrêtée") } catch (e: TooManyUnreadableException) { assertEquals(13, refused.count) }
        val c = ReadTrouble()
        try { run(c, cancelled = { c.count >= 5 }, go = true); fail("non annulé") } catch (e: CopyCancelledException) { assertEquals(5, c.count) }
        val p = ReadTrouble()
        try { run(p, paused = { p.count >= 20 }, go = true); fail("non mis en pause") } catch (e: CopyPausedException) { assertEquals(20, p.count) }
    }

    @Test fun `S4 - cle de titre absente ou nulle - erreur, rien de declare dechiffre`() {
        val img = images()
        for (k in listOf(keys(title = null), keys(title = ByteArray(5)))) {
            val out = ByteArrayOutputStream()
            try {
                DiscCopier().copy(Mem(img.raw), k, out)
                fail("pas d'erreur sans clé")
            } catch (e: MissingTitleKeyException) {
                assertEquals("VTS_01_1.VOB", e.vob)
            }
        }
    }

    @Test fun `annulation entre deux blocs`() {
        val img = images()
        var n = 0
        try {
            DiscCopier(chunkSectors = 100).copy(Mem(img.raw), keys(), ByteArrayOutputStream(), cancelled = { ++n > 3 })
            fail("non annulé")
        } catch (e: CopyCancelledException) {
            assertEquals(300L, e.sectors)
        }
    }

    // --- clés ------------------------------------------------------------------------------------------------------

    @Test fun `cles lues dans le cache libdvdcss, par prefixe du disque`() {
        val root = Files.createTempDirectory("dvdcss").toFile()
        try {
            val s16 = SyntheticDvd().image.copyOfRange((16 * SECTOR), (17 * SECTOR))
            val name = DvdcssCache.dirName(s16).dropLast(10) + "a1b2c3d4e5"        // lu sur un lecteur : clé disque
            val dir = File(root, name).apply { mkdirs() }
            File(dir, DvdcssCache.keyFile(SyntheticDvd.VTS_VOB1)).writeText("5a:0f:71:2c:03\r\n")
            File(dir, DvdcssCache.keyFile(SyntheticDvd.VMG_VOB)).writeText(DvdcssCache.CLEAR_KEY)
            File(dir, "notes.txt").writeText("ignoré")
            val k = TitleKeys.fromDvdcssCache(root, s16)!!
            assertEquals(2, k.size)
            assertArrayEquals(titleKey, k.forSet(SyntheticDvd.VTS_VOB1))
            assertArrayEquals(ByteArray(5), k.forSet(SyntheticDvd.VMG_VOB))
        } finally { root.deleteRecursively() }
    }

    @Test fun `ensembles de VOB - menus a part, VOB de titres regroupes`() {
        val sets = DecryptingSource.vobSetsOf(SyntheticDvd().files.map { FsEntry(it.name, it.sector, it.sectors * SECTOR) })
        assertEquals(listOf("VIDEO_TS.VOB", "VTS_01_0.VOB", "VTS_01_1.VOB"), sets.map { it.name })
        val t = sets.last()
        assertEquals(SyntheticDvd.VTS_VOB1, t.keyStart)
        assertEquals(SyntheticDvd.VTS_VOB2 + SyntheticDvd.VTS_VOB2_N - 1, t.sectors.last)
    }

    private fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b).joinToString("") { "%02x".format(it.toInt() and 0xFF) }
}
