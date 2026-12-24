package io.github.manadthan.lmplight

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import androidx.media3.common.util.UnstableApi

/**
 * FEAT-061 S4 — garde la musique d'un CD écran éteint ou dans une autre appli : service de premier plan, notification
 * (pochette, titre, précédent, pause, suivant) et session média (casque, écran verrouillé). Classes d'Android seulement :
 * `media3-session` alourdirait l'APK.
 */
@UnstableApi
class CdService : Service(), CdMusic.Listener {
    private lateinit var session: MediaSession
    private var foreground = false
    private var lastStart = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        LightLog.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Musique", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        session = MediaSession(this, "LmpLight-CD").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = CdMusic.resume()
                override fun onPause() = CdMusic.pause()
                override fun onSkipToNext() = CdMusic.next()
                override fun onSkipToPrevious() = CdMusic.previous()
                override fun onSeekTo(pos: Long) = CdMusic.seek(pos)
                override fun onStop() = CdMusic.stop()
            })
            setSessionActivity(open())
            isActive = true
        }
        CdMusic.addListener(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        // toujours d'abord au premier plan : Android l'exige après startForegroundService, même pour s'arrêter ensuite
        goForeground()
        when (intent?.action) {
            TOGGLE -> CdMusic.toggle()
            NEXT -> CdMusic.next()
            PREVIOUS -> CdMusic.previous()
            STOP -> CdMusic.stop()
        }
        onCdChanged()
        return START_NOT_STICKY
    }

    override fun onCdChanged() {
        if (lastStart == 0) return                                 // onStartCommand pas encore passé
        if (CdMusic.disc == null) {
            foreground = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf(lastStart)
            return
        }
        updateSession()
        if (CdMusic.playing) { if (!foreground) goForeground() else show() }
        else {
            // en pause : la notification reste, mais peut être balayée
            if (foreground) { foreground = false; stopForeground(STOP_FOREGROUND_DETACH) }
            show()
        }
    }

    private fun show() = getSystemService(NotificationManager::class.java).notify(ID, notification())

    private fun goForeground() {
        val n = notification()
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(ID, n)
            foreground = true
        }.onFailure { LightLog.w("CD : premier plan refusé (${it.javaClass.simpleName})") }
    }

    private fun updateSession() {
        val d = CdMusic.disc ?: return
        val t = CdMusic.track?.let(d.tracks::getOrNull)
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, t?.title ?: d.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, t?.artist ?: d.artist.orEmpty())
            .putString(MediaMetadata.METADATA_KEY_ALBUM, d.title)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, CdMusic.durationMs)
            .apply { CdMusic.art?.let { putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, it) } }
            .build())
        val state = when {
            CdMusic.buffering -> PlaybackState.STATE_BUFFERING
            CdMusic.playing -> PlaybackState.STATE_PLAYING
            else -> PlaybackState.STATE_PAUSED
        }
        session.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP or
                PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS or PlaybackState.ACTION_SEEK_TO)
            .setState(state, CdMusic.positionMs, if (state == PlaybackState.STATE_PLAYING) 1f else 0f)
            .build())
    }

    private fun notification(): Notification {
        val d = CdMusic.disc
        val t = d?.let { CdMusic.track?.let(it.tracks::getOrNull) }
        val b = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_hud_audio)
            .setContentTitle(t?.title ?: d?.title ?: "LMP Light")
            .setContentText(CdMusic.error ?: listOfNotNull(t?.artist ?: d?.artist, d?.title).joinToString(" — "))
            .setContentIntent(open())
            .setDeleteIntent(command(STOP))
            .setVisibility(Notification.VISIBILITY_PUBLIC)
            .setShowWhen(false)
            .setOnlyAlertOnce(true)
            .setOngoing(CdMusic.playing)
        if (d == null) return b.build()
        CdMusic.art?.let { b.setLargeIcon(it) }
        fun action(icon: Int, label: String, what: String) =
            b.addAction(Notification.Action.Builder(Icon.createWithResource(this, icon), label, command(what)).build())
        action(R.drawable.ic_hud_skip_prev, "Piste précédente", PREVIOUS)
        if (CdMusic.playing) action(R.drawable.ic_hud_pause, "Pause", TOGGLE) else action(R.drawable.ic_hud_play, "Lecture", TOGGLE)
        action(R.drawable.ic_hud_skip_next, "Piste suivante", NEXT)
        return b.setStyle(Notification.MediaStyle().setMediaSession(session.sessionToken).setShowActionsInCompactView(0, 1, 2)).build()
    }

    private fun command(action: String) = PendingIntent.getForegroundService(this, action.hashCode(), intent(this).setAction(action),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private fun open() = PendingIntent.getActivity(this, 0,
        Intent(this, MainActivity::class.java).putExtra(OPEN_CD, true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    override fun onDestroy() {
        CdMusic.removeListener(this)
        session.release()
        super.onDestroy()
    }

    companion object {
        /** Extra de [MainActivity] : la notification ouvre la page du CD écouté. */
        const val OPEN_CD = "cd"
        private const val CHANNEL = "cd"
        private const val ID = 61
        private const val TOGGLE = "toggle"
        private const val NEXT = "next"
        private const val PREVIOUS = "previous"
        private const val STOP = "stop"
        fun intent(c: Context) = Intent(c, CdService::class.java)
    }
}
