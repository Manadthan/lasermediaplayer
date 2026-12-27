package io.github.manadthan.lmplight

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-068 S9 : une TV est reconnue par un seul indice ; une tablette tactile n'est jamais prise pour une TV. */
class TvDetectionTest {
    private fun tv(ui: Boolean, vararg features: String) = Tv.isTv(ui) { it in features }
    private val touch = "android.hardware.touchscreen"

    @Test fun tabletIsNotTv() = assertFalse(tv(false, touch))

    @Test fun anyTvSignIsEnough() {
        assertTrue(tv(true, touch))
        assertTrue(tv(false, touch, "android.software.leanback"))
        assertTrue(tv(false, touch, "android.hardware.type.television"))
        assertTrue(tv(false))
    }
}
