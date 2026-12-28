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
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import io.github.manadthan.lmplight.core.DownloadCancelledException
import io.github.manadthan.lmplight.core.InsufficientSpaceException
import io.github.manadthan.lmplight.core.LightOfflineStore
import io.github.manadthan.lmplight.core.PinnedVolume
import io.github.manadthan.lmplight.core.RangeFetcher
import java.util.concurrent.CopyOnWriteArraySet
import java.util.concurrent.Executors

/**
 * FEAT-092 S2 — gestionnaire de portée processus pour le téléchargement hors-ligne d'un volume.
 * Survit à la mise en arrière-plan et à la recréation de [MainActivity] ; couplé à [OfflineDownloadService].
 */
object OfflineDownloads {
    interface Listener {
        fun onOfflineProgress(isoKey: String, percent: Int) {}
        fun onOfflineFinished(isoKey: String, title: String, result: Result<PinnedVolume>) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val exec = Executors.newSingleThreadExecutor { Thread(it, "LmpLight-offline").apply { isDaemon = true } }
    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile var activeKey: String? = null; private set
    @Volatile var activeTitle: String? = null; private set
    @Volatile var percent: Int = 0; private set
    @Volatile var paused: Boolean = false
    @Volatile private var cancelRequested: Boolean = false

    fun addListener(l: Listener) { listeners += l }
    fun removeListener(l: Listener) { listeners -= l }

    fun cancel() { cancelRequested = true }

    fun start(
        context: Context,
        store: LightOfflineStore,
        isoKey: String,
        title: String,
        isoName: String,
        totalBytes: Long,
        fetcher: RangeFetcher,
        auxFiles: List<Pair<String, Pair<Long, RangeFetcher>>>,
        version: String?,
    ): Boolean {
        synchronized(this) {
            if (activeKey != null) return false
            activeKey = isoKey
            activeTitle = title
            percent = 0
            cancelRequested = false
        }
        val app = context.applicationContext
        OfflineDownloadService.start(app)
        exec.execute {
            val res = runCatching {
                store.download(
                    isoKey = isoKey,
                    title = title,
                    isoName = isoName,
                    totalBytes = totalBytes,
                    fetcher = fetcher,
                    auxFiles = auxFiles,
                    paused = { paused },
                    cancelled = { cancelRequested },
                    version = version,
                    onProgress = { done, total ->
                        val pct = if (total > 0L) ((done * 100L) / total).toInt().coerceIn(0, 100) else 0
                        if (pct != percent) {
                            percent = pct
                            main.post { listeners.forEach { it.onOfflineProgress(isoKey, pct) } }
                        }
                    },
                )
            }
            main.post {
                activeKey = null
                activeTitle = null
                res.onSuccess {
                    LightLog.i("Hors-ligne terminé : $title (${it.bytesTotal shr 20} Mo)")
                }.onFailure { e ->
                    when (e) {
                        is DownloadCancelledException -> LightLog.i("Hors-ligne annulé (reprise gardée) : $title")
                        is InsufficientSpaceException -> LightLog.w("Hors-ligne espace insuffisant : ${e.message}")
                        else -> LightLog.e("Hors-ligne erreur ($title) : ${e.message}")
                    }
                }
                listeners.forEach { it.onOfflineFinished(isoKey, title, res) }
            }
        }
        return true
    }
}

/**
 * FEAT-092 S2 — service au premier plan gardant le téléchargement hors-ligne actif quand l'utilisateur quitte l'écran
 * ou verrouille la tablette (Android 9+). Modèle identique à [CdService].
 */
class OfflineDownloadService : Service(), OfflineDownloads.Listener {
    private var lastStart = 0
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        LightLog.init(this)
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Téléchargements hors-ligne", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) },
        )
        OfflineDownloads.addListener(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStart = startId
        goForeground()
        if (intent?.action == ACTION_CANCEL) OfflineDownloads.cancel()
        refresh()
        return START_NOT_STICKY
    }

    override fun onOfflineProgress(isoKey: String, percent: Int) = refresh()

    override fun onOfflineFinished(isoKey: String, title: String, result: Result<PinnedVolume>) = refresh()

    private fun refresh() {
        if (lastStart == 0) return
        if (OfflineDownloads.activeKey == null) {
            if (foreground) {
                foreground = false
                stopForeground(STOP_FOREGROUND_REMOVE)
            }
            stopSelf(lastStart)
            return
        }
        if (!foreground) goForeground() else getSystemService(NotificationManager::class.java).notify(ID, buildNotification())
    }

    private fun goForeground() {
        val n = buildNotification()
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(ID, n)
            foreground = true
        }.onFailure { LightLog.w("Hors-ligne : premier plan refusé (${it.javaClass.simpleName})") }
    }

    private fun buildNotification(): Notification {
        val title = OfflineDownloads.activeTitle ?: "Téléchargement hors-ligne"
        val pct = OfflineDownloads.percent
        val status = if (OfflineDownloads.paused) "En pause pendant la lecture ($pct %)" else "$pct %"
        val openIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancelIntent = PendingIntent.getService(
            this, 1,
            Intent(this, OfflineDownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_light)
            .setContentTitle(title)
            .setContentText(status)
            .setProgress(100, pct, false)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openIntent)
            .addAction(Notification.Action.Builder(Icon.createWithResource(this, R.drawable.ic_light), "Annuler", cancelIntent).build())
            .build()
    }

    override fun onDestroy() {
        OfflineDownloads.removeListener(this)
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "lmp_light_offline"
        private const val ID = 92
        private const val ACTION_CANCEL = "io.github.manadthan.lmplight.OFFLINE_CANCEL"

        fun start(context: Context) {
            runCatching { context.startForegroundService(Intent(context, OfflineDownloadService::class.java)) }
                .onFailure { LightLog.w("Hors-ligne : démarrage service impossible (${it.javaClass.simpleName})") }
        }
    }
}
