package io.github.pierrebog.lasermediaplayer.ui.player

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.util.Log
import android.view.Display
import android.view.Window
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Asks the display for a refresh rate that [frameRate] divides - 24 Hz (or
 * 23.976) for a 24p film, 50 Hz for a 25 fps one - so that every picture
 * stays on screen as long as the others: a 24p film on a 60 Hz output
 * judders. Only among the modes of the current resolution. On mains power
 * - a TV box, or a phone charging - the highest such rate; on battery, the
 * lowest, which uses less of it; followed when the charger comes or goes.
 * When no rate fits, the highest on mains power, the system's on battery.
 * Back to the system's choice when the screen goes. A display that lists a
 * single mode - many TV boxes' - is left as it is.
 */
@Composable
fun MatchDisplayRate(frameRate: Float) {
    val activity = LocalActivity.current ?: return
    /* Null until the battery's state is known. */
    var powered by remember { mutableStateOf<Boolean?>(null) }
    DisposableEffect(activity) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                powered = isPowered(intent)
            }
        }
        /* A sticky broadcast: the current state at once, then each change. */
        val battery = ContextCompat.registerReceiver(activity, receiver,
            IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        powered = isPowered(battery)
        onDispose {
            activity.unregisterReceiver(receiver)
            preferMode(activity.window, 0)
        }
    }
    LaunchedEffect(activity, frameRate, powered) {
        val mains = powered ?: return@LaunchedEffect
        if (frameRate <= 0f) return@LaunchedEffect
        val mode = modeFor(displayOf(activity), frameRate, mains) ?: return@LaunchedEffect
        preferMode(activity.window, mode)
    }
}

/* On mains power: plugged in, or no battery at all (a TV box), or nothing
 * known of it. */
private fun isPowered(battery: Intent?): Boolean {
    if (battery == null) return true
    if (!battery.getBooleanExtra(BatteryManager.EXTRA_PRESENT, true)) return true
    return battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
}

@Suppress("DEPRECATION")
private fun displayOf(activity: Activity): Display =
    if (android.os.Build.VERSION.SDK_INT >= 30) activity.display ?: activity.windowManager.defaultDisplay
    else activity.windowManager.defaultDisplay

/* The mode to ask for: of the current resolution, a refresh rate that is a
 * whole multiple of the frame rate, within half a percent - 24 Hz still
 * does for 23.976 fps, when there is no 23.976 Hz mode. An exact rate
 * first; then on mains power the highest multiple, on battery the lowest.
 * If none fits, the highest rate on mains power, else null. */
private fun modeFor(display: Display, frameRate: Float, mains: Boolean): Int? {
    val current = display.mode
    val fits = display.supportedModes
        .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
        .mapNotNull { mode ->
            val multiple = (mode.refreshRate / frameRate).roundToInt()
            if (multiple < 1) return@mapNotNull null
            val error = abs(mode.refreshRate - multiple * frameRate) / mode.refreshRate
            if (error > RATE_TOLERANCE) null else Fit(mode, multiple, error <= RATE_EXACT)
        }
    val best = fits.minWithOrNull(compareBy<Fit>({ !it.exact },
                                                 { if (mains) -it.multiple else it.multiple }))?.mode
    /* None fits: on mains power the highest rate, whose judder is the
     * smallest - each picture held 4 or 5 refreshes of 8 ms at 120 Hz,
     * rather than 2 or 3 of 17 ms at 60 Hz; on battery, the system's
     * choice. */
    val fallback = if (best == null && mains)
        display.supportedModes
            .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
            .maxByOrNull { it.refreshRate }
    else null
    val chosen = best ?: fallback
    Log.d(LASER_TAG, "display ${current.refreshRate} Hz, video $frameRate fps, " +
          (if (mains) "mains" else "battery") + ": " +
          (chosen?.let { "mode ${it.modeId} at ${it.refreshRate} Hz" + if (best == null) ", none fits" else "" }
              ?: "no mode fits") +
          " (${display.supportedModes.joinToString { "${it.physicalWidth}x${it.physicalHeight}@${it.refreshRate}" }})")
    return chosen?.modeId
}

private class Fit(val mode: Display.Mode, val multiple: Int, val exact: Boolean)

/* 0: the system's choice. */
private fun preferMode(window: Window, modeId: Int) {
    val attributes = window.attributes
    if (attributes.preferredDisplayModeId == modeId) return
    attributes.preferredDisplayModeId = modeId
    window.attributes = attributes
}

/* Within half a percent: 24 Hz for 23.976 fps (0.1 %). Exact: within
 * 0.05 %, 23.976 Hz for 23.976 fps. */
private const val RATE_TOLERANCE = 0.005f
private const val RATE_EXACT = 0.0005f
