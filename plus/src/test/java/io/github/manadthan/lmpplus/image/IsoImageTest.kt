package io.github.manadthan.lmpplus.image

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InputStream

/** FEAT-001 : choix d'une image ISO depuis l'accueil (critères A2, A3). */
class IsoImageTest {

    /** Une image avec un descripteur de volume [id] au secteur 16 (octets 32769-32773). */
    private fun image(id: String, size: Int = 40_000): ByteArray = ByteArray(size).also { bytes ->
        bytes[IsoImage.DESCRIPTOR_OFFSET.toInt()] = 1
        id.toByteArray(Charsets.US_ASCII).copyInto(bytes, IsoImage.DESCRIPTOR_OFFSET.toInt() + 1)
    }

    private fun header(id: String) = IsoImage.readHeader(ByteArrayInputStream(image(id)))

    // --- nom du fichier

    @Test fun `extension iso reconnue quelle que soit la casse`() {
        assertTrue(IsoImage.hasIsoName("DBZ_Vol18.iso"))
        assertTrue(IsoImage.hasIsoName("DBZ_VOL_18.ISO"))
        assertTrue(IsoImage.hasIsoName("film.v2.Iso"))
    }

    @Test fun `autres noms refuses`() {
        assertFalse(IsoImage.hasIsoName(null))
        assertFalse(IsoImage.hasIsoName(""))
        assertFalse(IsoImage.hasIsoName("iso"))
        assertFalse(IsoImage.hasIsoName(".iso"))
        assertFalse(IsoImage.hasIsoName("episode.flac"))
        assertFalse(IsoImage.hasIsoName("image.img"))
        assertFalse(IsoImage.hasIsoName("image.iso.part"))
    }

    // --- en-tête

    @Test fun `en-tete lu au secteur 16`() {
        val h = header("CD001")
        assertArrayEquals("CD001".toByteArray(), h!!.copyOfRange(1, 6))
        assertTrue(IsoImage.hasVolumeDescriptor(h))
    }

    @Test fun `UDF seul accepte (BEA01)`() = assertTrue(IsoImage.hasVolumeDescriptor(header("BEA01")))

    @Test fun `fichier sans descripteur refuse`() = assertFalse(IsoImage.hasVolumeDescriptor(header("XXXXX")))

    @Test fun `fichier trop court illisible`() {
        assertNull(IsoImage.readHeader(ByteArrayInputStream(ByteArray(1000))))
        assertFalse(IsoImage.hasVolumeDescriptor(null))
    }

    @Test fun `erreur de lecture illisible`() {
        val broken = object : InputStream() { override fun read(): Int = throw IOException("débranché") }
        assertNull(IsoImage.readHeader(broken))
    }

    // --- décision : lecture ou message (A2, A3)

    @Test fun `A2 iso valide - la demande de lecture est celle de Ouvrir avec, telle quelle`() {
        val request = Any()   // la PlaybackRequest de DiscImage.request(context, uri), chemin de « Ouvrir avec »
        var calls = 0
        val choice = IsoImage.decide("DBZ_Vol18.iso", header("CD001")) { calls++; request }
        assertEquals(IsoImage.Choice.Play(request), choice)
        assertTrue((choice as IsoImage.Choice.Play).request === request)
        assertEquals(1, calls)
    }

    @Test fun `A3 mauvaise extension - message, pas de lecture`() {
        var calls = 0
        val choice = IsoImage.decide("episode.flac", header("CD001")) { calls++; Any() }
        assertEquals(IsoImage.Choice.NotAnImage, choice)
        assertEquals(0, calls)
    }

    @Test fun `A3 iso illisible ou sans descripteur - message, pas de lecture`() {
        var calls = 0
        assertEquals(IsoImage.Choice.NotAnImage, IsoImage.decide("vide.iso", null) { calls++; Any() })
        assertEquals(IsoImage.Choice.NotAnImage, IsoImage.decide("faux.iso", header("XXXXX")) { calls++; Any() })
        assertEquals(0, calls)
    }

    @Test fun `A3 demande de lecture impossible - message`() =
        assertEquals(IsoImage.Choice.NotAnImage, IsoImage.decide("DBZ_Vol18.iso", header("CD001")) { null })
}
