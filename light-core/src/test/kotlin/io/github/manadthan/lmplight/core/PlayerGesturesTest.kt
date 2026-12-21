package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-039 A1 — tests unitaires de la machine d'état des gestes tactiles du lecteur. */
class PlayerGesturesTest {

    @Test
    fun feat039A1DoubleTapZonesAndCumulativeSeek() {
        val g = PlayerGestureEngine(density = 2f)
        val w = 1200f
        val h = 900f

        // 1er tap à droite → ToggleHud
        g.onDown(1000f, 450f, w, h, 0.5f, 0.5f)
        assertEquals(GestureAction.ToggleHud, g.onUp(1000f, 450f, w, 1000L))

        // 2e tap à droite dans les 300 ms → +10 s
        g.onDown(1000f, 450f, w, h, 0.5f, 0.5f)
        assertEquals(GestureAction.DoubleTapSeek(10, 10, GestureZone.RIGHT), g.onUp(1000f, 450f, w, 1200L))

        // 3e tap dans les 700 ms → cumul +20 s
        g.onDown(1000f, 450f, w, h, 0.5f, 0.5f)
        assertEquals(GestureAction.DoubleTapSeek(10, 20, GestureZone.RIGHT), g.onUp(1000f, 450f, w, 1700L))

        // Double-tap gauche → −10 s
        g.onDown(150f, 450f, w, h, 0.5f, 0.5f)
        assertEquals(GestureAction.ToggleHud, g.onUp(150f, 450f, w, 3000L))
        g.onDown(150f, 450f, w, h, 0.5f, 0.5f)
        assertEquals(GestureAction.DoubleTapSeek(-10, -10, GestureZone.LEFT), g.onUp(150f, 450f, w, 3200L))

        // Double-tap au centre ne saute pas
        g.onDown(600f, 450f, w, h, 0.5f, 0.5f)
        assertEquals(GestureAction.ToggleHud, g.onUp(600f, 450f, w, 4000L))
        g.onDown(600f, 450f, w, h, 0.5f, 0.5f)
        assertEquals(GestureAction.ToggleHud, g.onUp(600f, 450f, w, 4150L))
    }

    @Test
    fun feat039A1VerticalDragBrightnessAndVolumeAndEdgeExclusion() {
        val g = PlayerGestureEngine(density = 2f) // seuil 48 px, marge bord 48 px
        val w = 1200f
        val h = 1000f

        // Glissement gauche vers le haut → luminosité augmente
        g.onDown(200f, 500f, w, h, 0.4f, 0.5f)
        assertNull(g.onMove(200f, 470f, w, h)) // 30 px < 48 px
        val b = g.onMove(200f, 380f, w, h) // -120 px sur 600 px = +0.20 → 0.60
        assertTrue(b is GestureAction.DragBrightness)
        assertEquals(0.6f, (b as GestureAction.DragBrightness).fraction, 0.01f)
        assertEquals(GestureAction.DragEnd, g.onUp(200f, 380f, w, 1000L))

        // Glissement droit vers le bas → volume diminue
        g.onDown(900f, 500f, w, h, 0.5f, 0.8f)
        val v = g.onMove(900f, 680f, w, h) // +180 px sur 600 px = -0.30 → 0.50
        assertTrue(v is GestureAction.DragVolume)
        assertEquals(0.5f, (v as GestureAction.DragVolume).fraction, 0.01f)
        assertEquals(GestureAction.DragEnd, g.onUp(900f, 680f, w, 1100L))

        // Exclusion bord supérieur (< 48 px) : ignoré
        g.onDown(200f, 20f, w, h, 0.5f, 0.5f)
        assertNull(g.onMove(200f, 200f, w, h))
        assertNull(g.onUp(200f, 200f, w, 1200L))
    }

    @Test
    fun feat039A1TouchLockBlocksGesturesAndReturnsUnlockHint() {
        val g = PlayerGestureEngine(density = 2f)
        g.locked = true
        g.onDown(200f, 500f, 1200f, 1000f, 0.5f, 0.5f)
        assertNull(g.onMove(200f, 200f, 1200f, 1000f))
        assertEquals(GestureAction.ShowUnlockHint, g.onUp(200f, 500f, 1200f, 1000L))
    }
}
