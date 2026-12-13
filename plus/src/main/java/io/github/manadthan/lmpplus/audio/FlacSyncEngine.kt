package io.github.manadthan.lmpplus.audio

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import io.github.manadthan.lmpplus.audio.port.SyncHandler
import io.github.manadthan.lmpplus.audio.port.SyncLog
import io.github.manadthan.lmpplus.catalog.EpisodeMapping
import io.github.manadthan.lmpplus.catalog.ExternalAudioTrack
import kotlinx.coroutines.flow.StateFlow

/**
 * Lecteur FLAC externe synchronisé sur libVLC (FlacSync V2.1) — façade Android.
 *
 * Même API publique que FlacSyncEngine de dbz-dvd-player v4.0.2. Depuis le portage LMP (M2b), toute la
 * logique est dans [FlacSyncCore] (module :plus-sync, Kotlin pur, exécutable par le simulateur du
 * laboratoire) ; cette classe ne fait que brancher ses ports sur ExoPlayer, le Handler du thread
 * principal, SystemClock, Log et le fichier sync.log.
 *
 * Toutes les méthodes doivent être appelées sur le thread principal (Main Looper).
 */
class FlacSyncEngine(context: Context) {

    private val appContext = context.applicationContext

    private val core = FlacSyncCore(
        exoPlayer = ExoFlacPlayer(
            ExoPlayer.Builder(
                appContext,
                // Vitesse appliquée par AudioTrack.setPlaybackParams (API 23+) et non par la chaîne
                // Sonic de Media3 : avec Sonic, chaque changement de vitesse de la PLL vide la chaîne
                // de traitement (drainToEndOfStream), et le passage 0,97 -> 1,000 la désactive. Sur
                // RP6 (épisode 103 complet, M7), les 9 underruns -> blocage -> hard seek (saccades
                // entendues) suivaient tous un changement de vitesse de 0,1 à 0,6 s. Le tampon
                // AudioTrack est aussi dimensionné pour la vitesse max (plus de marge).
                DefaultRenderersFactory(appContext).setEnableAudioTrackPlaybackParams(true),
            )
                // media3 >= 1.11 active par défaut l'ordonnancement dynamique : en lecture audio seule, la
                // boucle de travail ne tourne plus qu'environ une fois par seconde (réveil plafonné à
                // 1000 ms) et currentPosition avance par paliers d'une seconde. FlacSync mesurait alors
                // une dérive de ±500 ms qui n'existait pas, faisait varier la vitesse (0,97-1,03) et des
                // seeks durs : VF décalée sur RP6 depuis l'APK 209 (media3-session 1.11.1 de l'amont
                // v0.2.2 aligne media3-exoplayer sur 1.11.1). Boucle à intervalle fixe comme en 1.5.1.
                .experimentalSetDynamicSchedulingEnabled(false)
                .build(),
        ),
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

/** Log Android + journal de synchro lisible sans adb : Android/data/<pkg>/files/sync.log (rotation en sync.log.1, DiagnosticLogs). */
private class AndroidSyncLog(private val appContext: Context) : SyncLog {
    override fun d(tag: String, msg: String) { Log.d(tag, msg) }
    override fun i(tag: String, msg: String) { Log.i(tag, msg) }
    override fun e(tag: String, msg: String, tr: Throwable?) { Log.e(tag, msg, tr) }
    override fun syncLog(line: String) = io.github.manadthan.lmpplus.storage.DiagnosticLogs.append(appContext, io.github.manadthan.lmpplus.storage.DiagnosticLogs.SYNC_LOG, line)
}
