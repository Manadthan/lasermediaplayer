package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-030a2 A3 — choix du décodeur vidéo (S2) et message S4. */
class VideoDecoderChoiceTest {
    private val lib = IntegratedDecoder("9.1", null, "mpeg2video", "LGPL version 2.1 or later")
    private val noLib = IntegratedDecoder(null, "bibliothèque liblmplight.so absente ou refusée par l'appareil : x86")
    private val tabS3 = listOf(
        DecoderInfo("OMX.dolby.ac3.decoder", "audio/ac3", maxChannels = 6),
        DecoderInfo("OMX.SEC.flac.dec", "audio/flac", maxChannels = 8),
        DecoderInfo("OMX.google.flac.decoder", "audio/flac", maxChannels = 8),
    )

    @Test fun mediaCodecFirst() {
        val list = tabS3 + DecoderInfo("OMX.google.mpeg2.decoder", "video/mpeg2", 720, 576) +
            DecoderInfo("OMX.qcom.video.decoder.mpeg2", "video/mpeg2", 1920, 1088)
        val c = VideoDecoderRule.choose(list, lib)
        assertEquals(VideoDecoderChoice.MediaCodec("OMX.qcom.video.decoder.mpeg2"), c)   // matériel d'abord
        assertEquals("décodeur=matériel OMX.qcom.video.decoder.mpeg2", c.log)
        assertEquals("matériel", c.kind)
        // même sans bibliothèque : MediaCodec suffit
        assertEquals(VideoDecoderChoice.MediaCodec("OMX.qcom.video.decoder.mpeg2"), VideoDecoderRule.choose(list, noLib))
    }

    @Test fun integratedWithoutMediaCodec() {
        val c = VideoDecoderRule.choose(tabS3, lib)
        assertEquals(VideoDecoderChoice.Integrated("9.1"), c)
        assertEquals("décodeur=intégré ffmpeg-mpeg2video 9.1", c.log)
        assertEquals("intégré", c.kind)
    }

    /** FEAT-068 A3 — TV : intégré d'abord, MediaCodec en repli ; hors TV, inchangé. */
    @Test fun tvPrefersIntegrated() {
        val shield = listOf(DecoderInfo("OMX.fabricant.mpeg2.decode", "video/mpeg2", 1920, 1088))
        assertEquals(VideoDecoderChoice.Integrated("9.1"), VideoDecoderRule.choose(shield, lib, tv = true))
        assertEquals(VideoDecoderChoice.MediaCodec("OMX.fabricant.mpeg2.decode"), VideoDecoderRule.choose(shield, noLib, tv = true))
        assertEquals(VideoDecoderChoice.MediaCodec("OMX.fabricant.mpeg2.decode"), VideoDecoderRule.choose(shield, lib))
        assertTrue(VideoDecoderRule.choose(emptyList(), noLib, tv = true) is VideoDecoderChoice.Unavailable)
        assertTrue(VideoDecoderRule.render(shield, lib, 2, tv = true).endsWith("vidéo MPEG-2 : décodeur intégré (TV)\n"))
    }

    @Test fun unavailableMessage() {
        val c = VideoDecoderRule.choose(tabS3, noLib) as VideoDecoderChoice.Unavailable
        assertEquals("Décodeur intégré indisponible (bibliothèque liblmplight.so absente ou refusée par l'appareil : x86)", c.message)
        assertTrue(c.log.startsWith("décodeur=aucun"))
        assertEquals("Décodeur intégré indisponible (bibliothèque absente)",
            (VideoDecoderRule.choose(emptyList(), IntegratedDecoder(null, null)) as VideoDecoderChoice.Unavailable).message)
    }

    @Test fun decodersScreenLines() {
        assertEquals("décodeur intégré : ffmpeg-mpeg2video 9.1 — disponible (liblmplight.so, 2 threads, décodeurs : mpeg2video)\n" +
            "licence : FFmpeg 9.1, LGPL 2.1, sources : https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz\n" +
            "vidéo MPEG-2 : décodeur intégré (aucun décodeur video/mpeg2 MediaCodec)\n", VideoDecoderRule.render(tabS3, lib, 2))
        assertTrue(VideoDecoderRule.render(tabS3, noLib, 2).startsWith("décodeur intégré : indisponible (bibliothèque liblmplight.so"))
    }
}
