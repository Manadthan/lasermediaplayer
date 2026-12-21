package io.github.manadthan.lmplight.core

import kotlin.math.abs

/**
 * FEAT-039 S1 / S2 / S5 / A1 — machine d'état pure des gestes tactiles du lecteur :
 * - double-tap tiers gauche (−10 s) / tiers droit (+10 s), cumulable dans les 700 ms ;
 * - glissement vertical (seuil 24 dp, hors marge système 24 dp haut/bas) : moitié gauche = luminosité (5 %..100 %),
 *   moitié droite = volume (0 %..100 %) ;
 * - verrouillage tactile (cadenas) : bloque gestes et HUD, renvoie uniquement [GestureAction.ShowUnlockHint].
 */
enum class GestureZone { LEFT, CENTER, RIGHT }

sealed class GestureAction {
    object ToggleHud : GestureAction()
    object ShowUnlockHint : GestureAction()
    data class DoubleTapSeek(val deltaSec: Int, val cumulativeSec: Int, val zone: GestureZone) : GestureAction()
    data class DragBrightness(val fraction: Float) : GestureAction()
    data class DragVolume(val fraction: Float) : GestureAction()
    object DragEnd : GestureAction()
}

class PlayerGestureEngine(private val density: Float = 1f) {

    var locked: Boolean = false

    private enum class DragMode { NONE, BRIGHTNESS, VOLUME }

    private var downX = 0f
    private var downY = 0f
    private var edgeIgnored = false
    private var dragMode = DragMode.NONE
    private var startBrightness = 0.5f
    private var startVolume = 0.5f

    private var lastTapMs = 0L
    private var lastTapZone: GestureZone? = null
    private var lastSeekMs = 0L
    private var lastSeekZone: GestureZone? = null
    private var cumulativeSeekSec = 0

    private val dragThresholdPx: Float get() = DRAG_THRESHOLD_DP * density
    private val edgeMarginPx: Float get() = EDGE_EXCLUSION_DP * density

    fun zoneOf(x: Float, width: Float): GestureZone {
        if (width <= 0f) return GestureZone.CENTER
        val ratio = x / width
        return when {
            ratio < 1f / 3f -> GestureZone.LEFT
            ratio > 2f / 3f -> GestureZone.RIGHT
            else -> GestureZone.CENTER
        }
    }

    fun onDown(
        x: Float,
        y: Float,
        width: Float,
        height: Float,
        initialBrightness: Float,
        initialVolume: Float,
    ) {
        downX = x
        downY = y
        dragMode = DragMode.NONE
        startBrightness = initialBrightness.coerceIn(MIN_BRIGHTNESS, 1f)
        startVolume = initialVolume.coerceIn(0f, 1f)
        edgeIgnored = height > 0f && (y < edgeMarginPx || y > height - edgeMarginPx)
    }

    fun onMove(x: Float, y: Float, width: Float, height: Float): GestureAction? {
        if (locked || edgeIgnored || height <= 0f) return null
        val dx = x - downX
        val dy = y - downY
        if (dragMode == DragMode.NONE) {
            if (abs(dy) < dragThresholdPx || abs(dy) <= abs(dx)) return null
            dragMode = if (downX < width * 0.5f) DragMode.BRIGHTNESS else DragMode.VOLUME
        }
        // Glisser vers le haut (dy < 0) augmente la valeur ; 60 % de la hauteur = pleine plage 0..1
        val span = (height * 0.6f).coerceAtLeast(1f)
        val delta = -dy / span
        return when (dragMode) {
            DragMode.BRIGHTNESS -> GestureAction.DragBrightness((startBrightness + delta).coerceIn(MIN_BRIGHTNESS, 1f))
            DragMode.VOLUME -> GestureAction.DragVolume((startVolume + delta).coerceIn(0f, 1f))
            DragMode.NONE -> null
        }
    }

    fun onUp(x: Float, y: Float, width: Float, nowMs: Long): GestureAction? {
        if (dragMode != DragMode.NONE) {
            dragMode = DragMode.NONE
            return GestureAction.DragEnd
        }
        if (edgeIgnored) return null
        if (locked) return GestureAction.ShowUnlockHint

        val dx = x - downX
        val dy = y - downY
        if (abs(dx) > dragThresholdPx || abs(dy) > dragThresholdPx) return null

        val zone = zoneOf(x, width)
        // Cumul rapide après un double-tap récent sur le même côté (≤ 700 ms)
        if (zone != GestureZone.CENTER && lastSeekZone == zone && nowMs - lastSeekMs <= CUMULATIVE_SEEK_WINDOW_MS) {
            val step = if (zone == GestureZone.LEFT) -SEEK_STEP_SEC else SEEK_STEP_SEC
            cumulativeSeekSec += step
            lastSeekMs = nowMs
            lastTapMs = 0L
            return GestureAction.DoubleTapSeek(step, cumulativeSeekSec, zone)
        }
        // 2e appui rapide sur le même tiers latéral (≤ 300 ms) → double-tap ±10 s
        if (zone != GestureZone.CENTER && lastTapZone == zone && nowMs - lastTapMs <= DOUBLE_TAP_WINDOW_MS) {
            val step = if (zone == GestureZone.LEFT) -SEEK_STEP_SEC else SEEK_STEP_SEC
            cumulativeSeekSec = step
            lastSeekMs = nowMs
            lastSeekZone = zone
            lastTapMs = 0L
            return GestureAction.DoubleTapSeek(step, cumulativeSeekSec, zone)
        }
        lastTapMs = nowMs
        lastTapZone = zone
        return GestureAction.ToggleHud
    }

    fun reset() {
        dragMode = DragMode.NONE
        edgeIgnored = false
        lastTapMs = 0L
        lastTapZone = null
        lastSeekMs = 0L
        lastSeekZone = null
        cumulativeSeekSec = 0
    }

    companion object {
        const val SEEK_STEP_SEC = 10
        const val DOUBLE_TAP_WINDOW_MS = 300L
        const val CUMULATIVE_SEEK_WINDOW_MS = 700L
        const val DRAG_THRESHOLD_DP = 24f
        const val EDGE_EXCLUSION_DP = 24f
        const val MIN_BRIGHTNESS = 0.05f
    }
}
