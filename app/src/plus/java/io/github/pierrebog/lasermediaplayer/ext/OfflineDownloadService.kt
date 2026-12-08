package io.github.pierrebog.lasermediaplayer.ext

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import io.github.pierrebog.lasermediaplayer.R

/**
 * Service au premier plan pour les téléchargements hors-ligne (ISO + FLAC + sous-titres + jaquette) :
 * affiche une notification de progression (avec action « Annuler ») et empêche Android de couper
 * un téléchargement de plusieurs Go lorsque l'écran s'éteint ou que l'application passe en arrière-plan.
 */
class OfflineDownloadService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_CANCEL -> {
                OfflineLibrary.cancelDownload()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_STOP -> {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) stopForeground(STOP_FOREGROUND_REMOVE)
                else @Suppress("DEPRECATION") stopForeground(true)
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                val title = intent?.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Téléchargement hors-ligne" }
                val text = intent?.getStringExtra(EXTRA_TEXT).orEmpty()
                val pct = intent?.getIntExtra(EXTRA_PCT, -1) ?: -1
                val notif = buildNotification(title, text, pct)
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        startForeground(NOTIF_ID, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
                    } else {
                        startForeground(NOTIF_ID, notif)
                    }
                }
                return START_NOT_STICKY
            }
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val mgr = getSystemService(NotificationManager::class.java) ?: return
        if (mgr.getNotificationChannel(CHANNEL_ID) != null) return
        val ch = NotificationChannel(CHANNEL_ID, "Téléchargements hors-ligne", NotificationManager.IMPORTANCE_LOW).apply {
            description = "Progression du téléchargement des DVD hors-ligne"
            setShowBadge(false)
        }
        mgr.createNotificationChannel(ch)
    }

    private fun buildNotification(title: String, text: String, pct: Int): Notification {
        ensureChannel()
        val cancelIntent = Intent(this, OfflineDownloadService::class.java).setAction(ACTION_CANCEL)
        val piFlags = PendingIntent.FLAG_UPDATE_CURRENT or
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) PendingIntent.FLAG_IMMUTABLE else 0
        val cancelPi = PendingIntent.getService(this, 1, cancelIntent, piFlags)

        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            @Suppress("DEPRECATION") Notification.Builder(this)
        }
        builder.setSmallIcon(R.drawable.ic_download)
            .setContentTitle(title)
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, pct.coerceIn(0, 100), pct < 0)
            .addAction(Notification.Action.Builder(null, "Annuler", cancelPi).build())
        return builder.build()
    }

    companion object {
        private const val CHANNEL_ID = "lmpplus_offline_downloads"
        private const val NOTIF_ID = 4102
        private const val ACTION_UPDATE = "io.github.pierrebog.lasermediaplayer.OFFLINE_UPDATE"
        private const val ACTION_CANCEL = "io.github.pierrebog.lasermediaplayer.OFFLINE_CANCEL"
        private const val ACTION_STOP = "io.github.pierrebog.lasermediaplayer.OFFLINE_STOP"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_TEXT = "text"
        private const val EXTRA_PCT = "pct"

        fun update(context: Context, title: String, text: String, pct: Int) {
            val app = context.applicationContext
            val intent = Intent(app, OfflineDownloadService::class.java)
                .setAction(ACTION_UPDATE)
                .putExtra(EXTRA_TITLE, title)
                .putExtra(EXTRA_TEXT, text)
                .putExtra(EXTRA_PCT, pct)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) app.startForegroundService(intent)
                else app.startService(intent)
            }
        }

        fun stop(context: Context) {
            val app = context.applicationContext
            val intent = Intent(app, OfflineDownloadService::class.java).setAction(ACTION_STOP)
            runCatching { app.startService(intent) }
        }
    }
}
