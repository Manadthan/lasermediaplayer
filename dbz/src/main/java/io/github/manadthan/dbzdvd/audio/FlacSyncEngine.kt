package io.github.manadthan.dbzdvd.audio

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.exoplayer.ExoPlayer
import io.github.manadthan.dbzdvd.audio.port.SyncHandler
import io.github.manadthan.dbzdvd.audio.port.SyncLog
import io.github.manadthan.dbzdvd.catalog.EpisodeMapping
import io.github.manadthan.dbzdvd.catalog.ExternalAudioTrack
import kotlinx.coroutines.flow.StateFlow

/**
 * Lecteur FLAC externe synchronisé sur libVLC (FlacSync V2.1) — façade Android.
 *
 * Même API publique que FlacSyncEngine de dbz-dvd-player v4.0.2. Depuis le portage LMP (M2b), toute la
 * logique est dans [FlacSyncCore] (module :dbz-sync, Kotlin pur, exécutable par le simulateur du
 * laboratoire) ; cette classe ne fait que brancher ses ports sur ExoPlayer, le Handler du thread
 * principal, SystemClock, Log et le fichier sync.log.
 *
 * Toutes les méthodes doivent être appelées sur le thread principal (Main Looper).
 */
class FlacSyncEngine(context: Context) {

    private val appContext = context.applicationContext

    private val core = FlacSyncCore(
        exoPlayer = ExoFlacPlayer(ExoPlayer.Builder(appContext).build()),
        mainHandler = MainHandler(Handler(Looper.getMainLooper())),
        SystemClock = { SystemClock.elapsedRealtime() },
        Log = AndroidSyncLog(appContext),
    )

    val telemetry: StateFlow<FlacSyncTelemetry> get() = core.telemetry

    fun loadExternalTrack(
        episode: EpisodeMapping,
        track: ExternalAudioTrack,
        uri: Uri,
        userOffsetAdjustmentMs: Long,
    ) = core.loadExternalTrack(episode, track, uri.toString(), userOffsetAdjustmentMs)

    fun useDvdOriginal() = core.useDvdOriginal()
    fun setUserOffsetAdjustmentMs(offsetMs: Long) = core.setUserOffsetAdjustmentMs(offsetMs)
    fun onMenuStateChanged(inDvdMenu: Boolean) = core.onMenuStateChanged(inDvdMenu)
    fun onVideoPlayStateChanged(playing: Boolean) = core.onVideoPlayStateChanged(playing)
    fun onVideoTimeChanged(vlcTimeMs: Long) = core.onVideoTimeChanged(vlcTimeMs)
    fun onVideoSeeked(targetVideoMs: Long) = core.onVideoSeeked(targetVideoMs)
    fun release() = core.release()
}

private class MainHandler(private val handler: Handler) : SyncHandler {
    override fun postDelayed(r: Runnable, delayMillis: Long) = handler.postDelayed(r, delayMillis)
    override fun removeCallbacks(r: Runnable) = handler.removeCallbacks(r)
}

/** Log Android + journal de synchro lisible sans adb : Android/data/<pkg>/files/sync.log (vidé à 512 Ko). */
private class AndroidSyncLog(private val appContext: Context) : SyncLog {
    override fun d(tag: String, msg: String) { Log.d(tag, msg) }
    override fun i(tag: String, msg: String) { Log.i(tag, msg) }
    override fun e(tag: String, msg: String, tr: Throwable?) { Log.e(tag, msg, tr) }
    override fun syncLog(line: String) {
        try {
            val f = java.io.File(appContext.getExternalFilesDir(null), "sync.log")
            if (f.length() > 512 * 1024) f.writeText("")
            f.appendText("$line\n")
        } catch (_: Exception) {
        }
    }
}
