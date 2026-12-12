package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.compose.runtime.mutableStateOf
import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.progress.DriveProgressRemote
import io.github.manadthan.lmpplus.progress.ProgressCodec
import io.github.manadthan.lmpplus.progress.ProgressDoc
import io.github.manadthan.lmpplus.progress.ProgressMerge
import io.github.manadthan.lmpplus.progress.ProgressPrefs
import io.github.manadthan.lmpplus.progress.ProgressSync.Status
import io.github.manadthan.lmpplus.progress.ProgressSyncRun
import io.github.manadthan.lmpplus.progress.S3ProgressRemote
import io.github.manadthan.lmpplus.storage.UserPrefsStore
import io.github.manadthan.lmpplus.stream.S3Client
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.DateFormat
import java.util.Date
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.Future
import java.util.concurrent.TimeUnit

/**
 * FEAT-020b — synchronisation de la progression (points de reprise, marque-pages, « déjà vu ») avec le cloud.
 *
 * Désactivée par défaut (Q1) : Options › Avancé › « Synchroniser la progression ». Moments (FEAT-020 §3, Q3) : accueil
 * (au plus une fois par minute), avant un dialogue de reprise (attente ≤ 2 s), après la fermeture du lecteur,
 * « Synchroniser maintenant ». Jamais pendant une lecture. Destination (Q4) : celle de la copie en fond ; l'autre source
 * configurée est lue (sans écrire). Le moteur et la conversion des préférences sont dans `plus-stream` (FEAT-020a).
 */
internal object ProgressSyncHost {
    private const val TAG = "LmpPlus/ProgressSync"
    private const val PREFS = "plus_progress_sync"
    private const val KEY_ENABLED = "enabled"
    private const val KEY_DEVICE = "device_id"
    private const val KEY_LAST_AT = "last_at"
    private const val KEY_LAST_STATUS = "last_status"
    private const val KEY_LAST_ERROR = "last_error"
    private const val HOME_INTERVAL_MS = 60_000L
    private const val RESUME_WAIT_MS = 2_000L
    private const val AFTER_PLAYBACK_DELAY_MS = 1_500L

    /** Texte d'état pour les Options (« Dernière synchro … », « Échec — … »). */
    val statusText = mutableStateOf("")

    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "LmpPlus-progress").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var lastRunMs = 0L
    @Volatile private var playing = 0
    @Volatile private var pending: Future<*>? = null
    private lateinit var app: Context

    private fun init(context: Context) {
        if (!::app.isInitialized) {
            app = context.applicationContext
            CloudLibraryHost.get(app)
            statusText.value = describe()
        }
    }

    private fun prefs(): SharedPreferences = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun isEnabled(context: Context): Boolean { init(context); return prefs().getBoolean(KEY_ENABLED, false) }

    fun setEnabled(context: Context, on: Boolean) {
        init(context)
        prefs().edit().putBoolean(KEY_ENABLED, on).apply()
        statusText.value = describe()
        if (on) syncNow(context, "activation")
    }

    /** Accueil affiché : synchro si la dernière date de plus d'une minute. */
    fun onHome(context: Context) {
        init(context)
        if (System.currentTimeMillis() - lastRunMs >= HOME_INTERVAL_MS) submit("accueil")
    }

    /** « Synchroniser maintenant » (Options) ou activation. */
    fun syncNow(context: Context, reason: String = "manuel") { init(context); submit(reason, force = true) }

    fun onPlaybackStarted() { playing++ }

    /** Lecteur fermé : synchro un peu plus tard (le point de reprise de LMP est enregistré à la fermeture). */
    fun onPlaybackClosed(context: Context) {
        init(context)
        playing = (playing - 1).coerceAtLeast(0)
        if (!isEnabled(context)) return
        io.schedule({ runSync("fin de lecture") }, AFTER_PLAYBACK_DELAY_MS, TimeUnit.MILLISECONDS)
    }

    /** Avant un dialogue de reprise : synchro attendue au plus 2 s, puis la progression locale (à jour ou non). */
    suspend fun awaitFresh(context: Context) {
        init(context)
        if (!isEnabled(context)) return
        val f = submit("avant reprise", force = true) ?: return
        withContext(Dispatchers.IO) { runCatching { f.get(RESUME_WAIT_MS, TimeUnit.MILLISECONDS) } }
    }

    private fun submit(reason: String, force: Boolean = false): Future<*>? {
        if (!prefs().getBoolean(KEY_ENABLED, false)) return null
        pending?.takeIf { !it.isDone }?.let { return it }
        if (!force && System.currentTimeMillis() - lastRunMs < HOME_INTERVAL_MS) return null
        return io.submit { runSync(reason) }.also { pending = it }
    }

    /** Sur le fil d'E/S. */
    private fun runSync(reason: String) {
        if (!prefs().getBoolean(KEY_ENABLED, false)) return
        if (playing > 0) { Log.i(TAG, "FEAT-020b: synchro reportée ($reason) : lecture en cours"); return }
        lastRunMs = System.currentTimeMillis()
        val sources = sources()
        if (sources.isEmpty()) {
            record(null, "aucune source cloud configurée")
            return
        }
        val resumePrefs = app.getSharedPreferences(RESUME_PREFS, Context.MODE_PRIVATE)
        val bookmarkPrefs = app.getSharedPreferences(BOOKMARK_PREFS, Context.MODE_PRIVATE)
        val current = ProgressPrefs.read(resumePrefs.all, bookmarkPrefs.all)
        val result = runCatching {
            ProgressSyncRun.run(loadBaseline(), current, sources, System.currentTimeMillis(), deviceId(), deviceName())
        }.getOrElse { e ->
            Log.w(TAG, "FEAT-020b: synchro impossible : $e")
            record(Status.READ_FAILED, e.message ?: e.javaClass.simpleName)
            return
        }
        result.merged?.let { merged ->
            if (playing > 0) { Log.i(TAG, "FEAT-020b: lecture commencée pendant la synchro : rien appliqué"); return@let }
            val target = ProgressMerge.values(merged)
            val re = resumePrefs.edit(); val be = bookmarkPrefs.edit()
            val n = ProgressPrefs.write(ProgressPrefs.read(resumePrefs.all, bookmarkPrefs.all), target, editor(re), editor(be),
                System.currentTimeMillis())
            re.commit(); be.commit()
            saveBaseline(merged)
            if (n > 0) main.post { LocalIsoLibrary.watchedVersion.intValue++; LocalIsoLibrary.lastPlayedVersion.intValue++ }
            Log.i(TAG, "FEAT-020b: synchro ($reason) ${result.status}, ${target.size} disque(s), $n changement(s) local(aux)")
        }
        record(result.status, result.error)
    }

    /** Sources : la destination de la copie en fond en dernier (principale), l'autre d'abord en lecture seule (Q4). */
    private fun sources(): List<ProgressSyncRun.Source> {
        val s3 = CloudLibraryHost.source()?.let { cfg ->
            val writer = cfg.forWriting()?.let { S3Client(it) }
            ProgressSyncRun.Source(S3ProgressRemote(CloudLibraryHost.clientFor(cfg), writer, S3ProgressRemote.keyFor(cfg.folder)),
                canWrite = true, label = "S3")
        }
        val drive = CloudLibraryHost.drive()?.let { cfg ->
            ProgressSyncRun.Source(DriveProgressRemote(CloudLibraryHost.driveFor(cfg), CloudLibraryHost.driveWriterFor(cfg)),
                canWrite = true, label = "Google Drive")
        }
        val configured = listOfNotNull(s3, drive)
        if (configured.size < 2) return configured
        val writable = BackgroundCopyExtension.availableDestinations()
        val primaryKind = if (writable.isEmpty()) CloudLibrary.SourceKind.S3
                          else BackgroundCopyExtension.resolveDestination(UserPrefsStore(app).backgroundCopyDestination, writable)
        val primary = if (primaryKind == CloudLibrary.SourceKind.DRIVE) drive!! else s3!!
        val secondary = (if (primary === s3) drive!! else s3!!).copy(canWrite = false)
        return listOf(secondary, primary)
    }

    private fun editor(e: SharedPreferences.Editor) = object : ProgressPrefs.Editor {
        override fun putInt(key: String, value: Int) { e.putInt(key, value) }
        override fun putLong(key: String, value: Long) { e.putLong(key, value) }
        override fun putString(key: String, value: String) { e.putString(key, value) }
        override fun remove(key: String) { e.remove(key) }
    }

    private fun baselineFile() = File(app.filesDir, "progress-sync/baseline.json")

    private fun loadBaseline(): ProgressDoc =
        runCatching { ProgressCodec.decode(baselineFile().readBytes()) }.getOrDefault(ProgressDoc.EMPTY)

    private fun saveBaseline(doc: ProgressDoc) {
        val f = baselineFile(); f.parentFile?.mkdirs()
        val tmp = File(f.path + ".tmp")
        tmp.writeBytes(ProgressCodec.encode(doc))
        if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
    }

    private fun deviceId(): String = prefs().getString(KEY_DEVICE, null) ?: UUID.randomUUID().toString().substring(0, 8)
        .also { prefs().edit().putString(KEY_DEVICE, it).apply() }

    private fun deviceName(): String = listOf(Build.MANUFACTURER, Build.MODEL).filter { !it.isNullOrBlank() }
        .joinToString(" ").ifBlank { "Android" }

    private fun record(status: Status?, error: String?) {
        prefs().edit()
            .putLong(KEY_LAST_AT, System.currentTimeMillis())
            .putString(KEY_LAST_STATUS, status?.name ?: "NONE")
            .putString(KEY_LAST_ERROR, error)
            .apply()
        if (status == null || status in setOf(Status.READ_FAILED, Status.BAD_FILE, Status.SEND_FAILED)) {
            Log.w(TAG, "FEAT-020b: synchro ${status ?: "impossible"} : $error")
        }
        main.post { statusText.value = describe() }
    }

    /** « Désactivée », « Dernière synchro : 12/12 21:04 », « Échec — cloud injoignable », etc. */
    private fun describe(): String {
        val p = prefs()
        if (!p.getBoolean(KEY_ENABLED, false)) return "Désactivée"
        val at = p.getLong(KEY_LAST_AT, 0L)
        if (at == 0L) return "Activée (pas encore synchronisée)"
        val time = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(at))
        val error = p.getString(KEY_LAST_ERROR, null)
        return when (runCatching { Status.valueOf(p.getString(KEY_LAST_STATUS, "")!!) }.getOrNull()) {
            Status.SENT, Status.UP_TO_DATE -> "Dernière synchro : $time"
            Status.RECEIVED_ONLY -> "Reçue le $time — envoi impossible (clé en lecture seule)"
            Status.SEND_FAILED -> "Reçue le $time — envoi échoué, nouvel essai à la prochaine synchro"
            Status.BAD_FILE -> "Échec — fichier de progression du cloud illisible (rien écrasé)"
            Status.READ_FAILED -> "Échec — cloud injoignable" + (error?.let { " ($it)" } ?: "")
            null -> "Échec — ${error ?: "inconnu"}"
        }
    }

    /** Préférences de `ResumeStore` (LMP) et d'`EpisodeBookmarkStore` (Plus). */
    private const val RESUME_PREFS = "discs"
    private const val BOOKMARK_PREFS = "plus_episode_bookmarks"
}

/** FEAT-020b — suit les lectures : pas de synchro pendant une lecture, une synchro après sa fermeture. */
internal class ProgressSyncExtension(private val app: Context) : PlaybackExtension {
    override fun open(request: io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest, player: PlayerAccess): PlaybackSession {
        ProgressSyncHost.onPlaybackStarted()
        return object : PlaybackSession {
            private var closed = false
            override fun close() {
                if (closed) return
                closed = true
                ProgressSyncHost.onPlaybackClosed(app)
            }
        }
    }
}
