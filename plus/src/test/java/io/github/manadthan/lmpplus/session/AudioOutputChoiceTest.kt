package io.github.manadthan.lmpplus.session

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AudioOutputChoiceTest {
    @Test fun `Android 6 a 8 - choix de libVLC garde`() {
        for (sdk in 23..27) assertNull(AudioOutputChoice.choose(sdk, volumeEffectUsable = false))
    }

    @Test fun `Android 9 et 10 (Tab S3) - AudioTrack d'office`() {
        assertEquals("audiotrack", AudioOutputChoice.choose(28, volumeEffectUsable = true))
        assertEquals("audiotrack", AudioOutputChoice.choose(29, volumeEffectUsable = true))
    }

    @Test fun `Android 11 et plus - AAudio si son effet de volume marche`() {
        assertNull(AudioOutputChoice.choose(33, volumeEffectUsable = true)) // RP6 inchangé
        assertEquals("audiotrack", AudioOutputChoice.choose(33, volumeEffectUsable = false))
    }
}
