package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-030a A3 — règle matériel / logiciel d'un décodeur d'après son nom, liste triée et lisible (S2). */
class DecodersTest {
    @Test fun softwareByName() {
        for (n in listOf("OMX.google.mpeg2.decoder", "c2.android.mpeg2.decoder", "c2.android.flac.decoder",
                         "OMX.SEC.mp3.sw.dec", "c2.sec.ac3.sw", "OMX.foo.SW.bar")) assertTrue(n, DecoderRule.isSoftware(n))
        for (n in listOf("OMX.qcom.video.decoder.mpeg2", "OMX.Exynos.MPEG2.Decoder", "c2.qti.mpeg2.decoder",
                         "OMX.dolby.ac3.decoder", "OMX.swift.decoder", "c2.software")) assertFalse(n, DecoderRule.isSoftware(n))
    }

    @Test fun kindUsesFlagWhenKnown() {
        assertEquals("matériel probable", DecoderRule.kind(DecoderInfo("OMX.qcom.video.decoder.mpeg2", "video/mpeg2")))
        assertEquals("logiciel", DecoderRule.kind(DecoderInfo("OMX.google.mpeg2.decoder", "video/mpeg2")))
        // Android 10+ : l'indicateur de l'appareil l'emporte
        assertEquals("logiciel", DecoderRule.kind(DecoderInfo("OMX.vendor.x", "video/mpeg2", hardwareFlag = false)))
        assertEquals("matériel", DecoderRule.kind(DecoderInfo("c2.android.x", "video/mpeg2", hardwareFlag = true)))
    }

    @Test fun sortedAndRendered() {
        val list = listOf(
            DecoderInfo("c2.android.flac.decoder", "audio/flac", maxChannels = 8),
            DecoderInfo("OMX.google.mpeg2.decoder", "video/mpeg2", 720, 576),
            DecoderInfo("OMX.qcom.video.decoder.mpeg2", "video/mpeg2", 1920, 1088),
            DecoderInfo("OMX.google.h264.decoder", "video/avc", 4096, 2304),
        )
        assertEquals(listOf("OMX.qcom.video.decoder.mpeg2", "OMX.google.mpeg2.decoder", "c2.android.flac.decoder", "OMX.google.h264.decoder"),
            DecoderRule.sorted(list).map { it.name })
        assertEquals("""
            video/mpeg2 :
              OMX.qcom.video.decoder.mpeg2 — matériel probable — max 1920×1088
              OMX.google.mpeg2.decoder — logiciel — max 720×576
            audio/ac3 :
              aucun décodeur
            audio/flac :
              c2.android.flac.decoder — logiciel — 8 canaux max
            video/avc :
              OMX.google.h264.decoder — logiciel — max 4096×2304
            """.trimIndent() + "\n", DecoderRule.render(list))
        assertTrue(DecoderRule.hasMpeg2(list))
        assertFalse(DecoderRule.hasMpeg2(list.filter { it.mime != "video/mpeg2" }))
    }
}
