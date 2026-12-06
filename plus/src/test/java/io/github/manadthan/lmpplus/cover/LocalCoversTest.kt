package io.github.manadthan.lmpplus.cover

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** FEAT-002 — A1 (correspondance disque → fichier, nom attendu) et A2 (sources ignorées sans erreur). */
class LocalCoversTest {

    private val label = "DBZ_VOL_18"
    private val discId = "0123456789abcdef0123456789abcdef"

    // --- A1 : correspondance -----------------------------------------------------------------------------------

    @Test fun `nominal - image nommee d'apres l'etiquette de volume`() {
        assertEquals("DBZ_VOL_18.jpg", LocalCovers.match(listOf("autre.jpg", "DBZ_VOL_18.jpg"), label, discId))
    }

    @Test fun `la casse du nom et de l'extension est ignoree`() {
        assertEquals("dbz_vol_18.JPG", LocalCovers.match(listOf("dbz_vol_18.JPG"), label, discId))
        assertEquals("Dbz_Vol_18.Png", LocalCovers.match(listOf("Dbz_Vol_18.Png"), label, null))
    }

    @Test fun `extensions acceptees jpg jpeg png webp`() {
        for (ext in listOf("jpg", "jpeg", "png", "webp"))
            assertEquals("DBZ_VOL_18.$ext", LocalCovers.match(listOf("DBZ_VOL_18.$ext"), label, discId))
    }

    @Test fun `extensions refusees`() {
        assertNull(LocalCovers.match(listOf("DBZ_VOL_18.gif", "DBZ_VOL_18.bmp", "DBZ_VOL_18", "DBZ_VOL_18.jpg.txt"),
                                     label, discId))
    }

    @Test fun `le nom doit etre exactement l'etiquette`() {
        assertNull(LocalCovers.match(listOf("DBZ_VOL_1.jpg", "DBZ_VOL_180.jpg", "xDBZ_VOL_18.jpg"), label, discId))
    }

    @Test fun `l'identifiant du disque passe avant l'etiquette`() {
        val names = listOf("DBZ_VOL_18.jpg", "$discId.png")
        assertEquals("$discId.png", LocalCovers.match(names, label, discId))
        assertEquals("$discId.png", LocalCovers.match(names.reversed(), label, discId))
        assertEquals("${discId.uppercase()}.jpg", LocalCovers.match(listOf("${discId.uppercase()}.jpg"), label, discId))
    }

    @Test fun `plusieurs extensions pour le meme nom - ordre jpg jpeg png webp, quel que soit l'ordre du dossier`() {
        val names = listOf("DBZ_VOL_18.webp", "DBZ_VOL_18.png", "DBZ_VOL_18.jpg")
        assertEquals("DBZ_VOL_18.jpg", LocalCovers.match(names, label, discId))
        assertEquals("DBZ_VOL_18.png", LocalCovers.match(names.take(2), label, discId))
    }

    @Test fun `aucune image - dossier vide, etiquette et identifiant absents`() {
        assertNull(LocalCovers.match(emptyList(), label, discId))
        assertNull(LocalCovers.match(listOf("DBZ_VOL_18.jpg"), null, null))
        assertNull(LocalCovers.match(listOf(".jpg"), "  ", ""))
    }

    @Test fun `nom attendu - etiquette, sinon identifiant, sinon rien`() {
        assertEquals("DBZ_VOL_18.jpg", LocalCovers.expectedName(label, discId))
        assertEquals("DBZ_VOL_18.jpg", LocalCovers.expectedName(" DBZ_VOL_18 ", discId))
        assertEquals("$discId.jpg", LocalCovers.expectedName("", discId))
        assertNull(LocalCovers.expectedName(null, null))
    }

    @Test fun `nom attendu reconnu par la correspondance`() {
        val expected = LocalCovers.expectedName(label, discId)!!
        assertEquals(expected, LocalCovers.match(listOf(expected), label, discId))
    }

    // --- A2 : sources ignorées (image illisible, dossier inaccessible) -----------------------------------------

    @Test fun `resolution nominale`() {
        assertEquals("image:DBZ_VOL_18.jpg",
                     LocalCovers.resolve({ listOf("DBZ_VOL_18.jpg") }, label, discId) { "image:$it" })
    }

    @Test fun `dossier inaccessible - liste nulle ou en erreur - aucune image`() {
        assertNull(LocalCovers.resolve({ null }, label, discId) { "image:$it" })
        assertNull(LocalCovers.resolve({ throw SecurityException("permission perdue") }, label, discId) { "image:$it" })
    }

    @Test fun `image illisible - chargement nul ou en erreur - aucune image`() {
        assertNull(LocalCovers.resolve({ listOf("DBZ_VOL_18.jpg") }, label, discId) { null })
        assertNull(LocalCovers.resolve({ listOf("DBZ_VOL_18.jpg") }, label, discId) { throw java.io.IOException() })
    }

    @Test fun `pas de correspondance - le chargement n'est pas tente`() {
        var loads = 0
        assertNull(LocalCovers.resolve({ listOf("autre.jpg") }, label, discId) { loads++; "x" })
        assertEquals(0, loads)
    }

    // --- S4 : remplacement ------------------------------------------------------------------------------------

    @Test fun `nom en cache - change quand le fichier source change`() {
        val a = LocalCovers.cacheName("DBZ_VOL_18.jpg", 1000L, 5000L)
        assertEquals(a, LocalCovers.cacheName("DBZ_VOL_18.jpg", 1000L, 5000L))
        assertNotEquals(a, LocalCovers.cacheName("DBZ_VOL_18.jpg", 2000L, 5000L))
        assertNotEquals(a, LocalCovers.cacheName("DBZ_VOL_18.jpg", 1000L, 6000L))
        assertNotEquals(a, LocalCovers.cacheName("DBZ_VOL_18.png", 1000L, 5000L))
        assertEquals(true, a.startsWith(LocalCovers.cachePrefix("DBZ_VOL_18.jpg")))
        assertEquals(true, a.endsWith(".jpg"))
    }
}
