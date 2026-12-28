package io.github.manadthan.lmplight.core

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverShapeTest {
    @Test fun `boite carree a dix pour cent pres`() {
        for ((w, h) in listOf(325 to 325, 600 to 590, 500 to 540, 540 to 500)) assertTrue("$w x $h", CoverShape.isSquare(w, h))
    }

    @Test fun `boitier vertical, image large ou absente`() {
        for ((w, h) in listOf(1000 to 1400, 700 to 1000, 500 to 560, 720 to 576, 0 to 0, -1 to -1)) assertFalse("$w x $h", CoverShape.isSquare(w, h))
    }
}
