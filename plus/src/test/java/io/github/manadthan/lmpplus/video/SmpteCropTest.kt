package io.github.manadthan.lmpplus.video

import io.github.manadthan.lmpplus.session.PlusPlaybackController
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-027 A1 (calcul du rognage SMPTE) et A2 (option libVLC sans shader). */
class SmpteCropTest {
    private fun keptColumns(f: Float, width: Int) = Math.round(width * (1 - 2 * f))

    @Test
    fun dvdSourcesAreCroppedToTheCentral708Columns() {
        // 720×480 pixel 8:9 (4:3) ; 720×480 pixel 32:27 (16:9) ; 720×576 pixel 16:15 (PAL 4:3) ; 720×576 64:45 (PAL 16:9)
        for ((h, aspect) in listOf(480 to 4f / 3f, 480 to 16f / 9f, 576 to 4f / 3f, 576 to 16f / 9f)) {
            val f = SmpteCrop.sideFraction(true, 720, h, aspect)
            assertEquals("720x$h $aspect", 6f / 720f, f, 1e-7f)
            assertEquals(708, keptColumns(f, 720))
            // colonnes gardées : 6..713
            assertEquals(6, Math.round(720 * f))
        }
        // pixel SMPTE : 708 × 160/177 = 640 = 720 × 8/9 (le rapport déclaré reste la cible de l'affichage)
        assertEquals(720.0 * 8 / 9, 708.0 * 160 / 177, 1e-9)
        assertEquals(720.0 * 32 / 27, 708.0 * 640 / 531, 1e-9)
    }

    @Test
    fun otherSourcesAndSettingOffAreNotCropped() {
        assertEquals(0f, SmpteCrop.sideFraction(true, 704, 480, 4f / 3f))      // 704 : déjà la zone utile (Q3)
        assertEquals(0f, SmpteCrop.sideFraction(true, 1920, 1080, 16f / 9f))   // fichier HD, pixel carré
        assertEquals(0f, SmpteCrop.sideFraction(true, 352, 480, 4f / 3f))      // VCD
        assertEquals(0f, SmpteCrop.sideFraction(true, 720, 540, 720f / 540f))  // 720 de large à pixel carré
        assertEquals(0f, SmpteCrop.sideFraction(false, 720, 480, 4f / 3f))     // réglage désactivé
    }

    @Test
    fun menusAreNeverCropped() {
        val cfg = VideoFilterConfig.fromPreset(VideoFilterPreset.PURIST).copy(smpteCrop = true)
        assertTrue(cfg.smpteCrop)
        assertFalse(cfg.forDvdMenu().smpteCrop)
        assertEquals(0f, SmpteCrop.sideFraction(cfg.forDvdMenu().smpteCrop, 720, 480, 4f / 3f))
        // Les interrupteurs de filtres ne touchent pas le réglage
        assertTrue(cfg.applyToggles(VideoFilterToggles.ALL_ON.copy(overscan = false)).smpteCrop)
    }

    @Test
    fun cropMatrixKeepsTheCentralBand() {
        val f = 6f / 720f
        val m = SmpteCrop.cropMatrix(f)
        // u' = m · (u, v, 0, 1) (ordre colonne-majeur)
        fun apply(u: Float, v: Float) = floatArrayOf(m[0] * u + m[4] * v + m[12], m[1] * u + m[5] * v + m[13])
        assertArrayEquals(floatArrayOf(f, 0f), apply(0f, 0f), 1e-6f)
        assertArrayEquals(floatArrayOf(1f - f, 1f), apply(1f, 1f), 1e-6f)
        assertArrayEquals(floatArrayOf(0.5f, 0.5f), apply(0.5f, 0.5f), 1e-6f)
        assertArrayEquals(floatArrayOf(1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f, 0f, 0f, 0f, 0f, 1f), SmpteCrop.cropMatrix(0f), 0f)
    }

    @Test
    fun vlcOptionOnlyWithoutShader() {
        val on = VideoFilterConfig.fromPreset(VideoFilterPreset.PURIST).copy(smpteCrop = true)
        val off = on.copy(smpteCrop = false)
        // Sans shader : rognage par libVLC (forme « bordures » de vout_ParseCrop), même avec l'image de LMP
        assertTrue(":crop=6+0+6+0" in PlusPlaybackController.mediaOptionsOf(on, lmp = true, gl = false))
        assertTrue(":crop=6+0+6+0" in PlusPlaybackController.mediaOptionsOf(on, lmp = false, gl = false))
        // Réglage coupé : rien ; shader actif : le shader rogne, pas libVLC
        assertFalse(PlusPlaybackController.mediaOptionsOf(off, lmp = false, gl = false).any { it.startsWith(":crop") })
        assertFalse(PlusPlaybackController.mediaOptionsOf(on, lmp = false, gl = true).any { it.startsWith(":crop") })
        // Le reste est inchangé (MPEG-2 logiciel imposé par le shader)
        assertEquals(listOf(":mediacodec-exclude=mpgv"), PlusPlaybackController.mediaOptionsOf(on, lmp = true, gl = true))
        assertEquals(emptyList<String>(), PlusPlaybackController.mediaOptionsOf(off, lmp = true, gl = false))
        assertEquals(SmpteCrop.vlcMediaOption(true, false), ":crop=6+0+6+0")
    }

    // ---- Diagnostic des proportions (retour Tab S3 2026-12-18) ----

    @Test
    fun geometryLineShowsRoundnessOfTheDvdPixel() {
        // Tab S3 4:3 plein écran : sans rognage, un rond du DVD reste rond ; avec SMPTE, élargi de 720/708
        assertEquals("Géométrie source=720x480 rapport=1.333 (SAR 0.889) vue=2048x1536 image=2048x1536+0+0 " +
            "rognage=720.000 col. pixel=0.889 rond=1.000",
            FrameGeometry.describe(720, 480, 4f / 3f, 2048, 1536, 0, 0, 2048, 1536, 0f))
        val smpte = FrameGeometry.describe(720, 480, 4f / 3f, 2048, 1536, 0, 0, 2048, 1536, SmpteCrop.SIDE_COLUMNS / 720f)
        assertTrue(smpte, smpte.endsWith("rognage=708.000 col. pixel=0.904 rond=1.017"))
        // rapport 3:2 (SAR inconnu) : bandes en haut et en bas
        assertTrue(FrameGeometry.describe(720, 480, 1.5f, 2048, 1536, 0, 85, 2048, 1365, 0f).contains("SAR 1.000"))
    }
}
