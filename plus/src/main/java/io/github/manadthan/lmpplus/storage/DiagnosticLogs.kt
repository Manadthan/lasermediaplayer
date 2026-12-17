package io.github.manadthan.lmpplus.storage

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.SystemClock
import android.provider.MediaStore
import androidx.core.content.FileProvider
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Journaux Avancé (Android/data/<pkg>/files) : écriture avec rotation (le fichier plein devient « .1 » au lieu
 * d'être vidé), marqueurs de lecture dans sync.log, et export en un zip (journaux + version + réglages) à partager
 * ou copié dans Téléchargements — Android/data n'est plus lisible par la plupart des apps Fichiers depuis Android 11.
 */
object DiagnosticLogs {
    const val SYNC_LOG = "sync.log"
    const val SESSION_LOG = "dbz.log"
    private const val SYNC_MAX = 2L * 1024 * 1024      // ~2 h de lecture
    private const val SESSION_LOG_MAX = 512L * 1024

    private fun dir(context: Context): File? = context.getExternalFilesDir(null)

    /** Ajoute [line] à [name], en faisant tourner le fichier (name -> name.1) au-delà de [max] octets. */
    @Synchronized
    fun append(context: Context, name: String, line: String, max: Long = if (name == SYNC_LOG) SYNC_MAX else SESSION_LOG_MAX) {
        try {
            val d = dir(context) ?: return
            val f = File(d, name)
            if (f.length() > max) {
                val old = File(d, "$name.1")
                old.delete(); f.renameTo(old)
            }
            File(d, name).appendText("$line\n")
        } catch (_: Exception) {
        }
    }

    /** Marque le début d'une lecture dans sync.log (le labo analyse chaque lecture séparément). */
    fun markSession(context: Context, description: String) =
        append(context, SYNC_LOG, "${SystemClock.elapsedRealtime()} SESSION $description")

    /** Résultat de l'export : zip partageable, et copie dans Téléchargements (Android 10+) si elle a réussi. */
    data class Export(val shareUri: Uri, val fileName: String, val savedToDownloads: Boolean)

    /** Prépare le zip : journaux (et leurs « .1 »), [info] (version, réglages…). */
    fun export(context: Context, info: String): Export {
        val stamp = SimpleDateFormat("yyyyMMdd-HHmm", Locale.ROOT).format(Date())
        val version = versionName(context)
        val name = "LMPPlus-journaux-$version-$stamp.zip"
        val outDir = File(context.cacheDir, "dbz-logs").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val zip = File(outDir, name)
        ZipOutputStream(zip.outputStream()).use { z ->
            z.putNextEntry(ZipEntry("info.txt")); z.write(info.toByteArray()); z.closeEntry()
            listOf(SESSION_LOG, "$SESSION_LOG.1", SYNC_LOG, "$SYNC_LOG.1").forEach { n ->
                val f = dir(context)?.let { File(it, n) }
                if (f != null && f.isFile) { z.putNextEntry(ZipEntry(n)); f.inputStream().use { it.copyTo(z) }; z.closeEntry() }
            }
            ownLogcat()?.let { z.putNextEntry(ZipEntry(LOGCAT)); z.write(it); z.closeEntry() }
        }
        val saved = if (Build.VERSION.SDK_INT >= 29) runCatching {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, name)
                put(MediaStore.Downloads.MIME_TYPE, "application/zip")
                put(MediaStore.Downloads.RELATIVE_PATH, "Download/LaserMediaPlayerPlus")
            }
            val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: error("insert")
            context.contentResolver.openOutputStream(uri)!!.use { out -> zip.inputStream().use { it.copyTo(out) } }
            true
        }.getOrDefault(false) else false
        val uri = FileProvider.getUriForFile(context, context.packageName + ".dbzlogs", zip)
        return Export(uri, name, saved)
    }

    const val LOGCAT = "logcat.txt"
    private const val LOGCAT_LINES = "20000"
    private const val LOGCAT_MAX_BYTES = 8 * 1024 * 1024

    /**
     * Le logcat de l'application (une app lit ses propres lignes sans permission) : seul endroit où un plantage natif
     * (« Fatal signal », libVLC, GL) laisse une trace, et il survit au redémarrage de l'app (tampon circulaire du
     * système). Sans `adb` (Tab S3), c'est ce qui permet de distinguer un plantage d'une sortie normale.
     */
    private fun ownLogcat(): ByteArray? = runCatching {
        val p = ProcessBuilder("logcat", "-d", "-v", "threadtime", "-t", LOGCAT_LINES).redirectErrorStream(true).start()
        val out = java.io.ByteArrayOutputStream()
        p.inputStream.use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                if (out.size() < LOGCAT_MAX_BYTES) out.write(buf, 0, minOf(n, LOGCAT_MAX_BYTES - out.size()))
            }
        }
        p.waitFor()
        out.toByteArray().takeIf { it.isNotEmpty() }
    }.getOrNull()

    @Volatile private var crashLogInstalled = false

    /**
     * Toute exception non rattrapée est écrite dans dbz.log (« PLANTAGE ») avant que le gestionnaire d'Android ne
     * termine l'app : l'export des journaux montre alors pourquoi l'app s'est fermée. Idempotent.
     */
    @Synchronized
    fun installCrashLog(context: Context) {
        if (crashLogInstalled) return
        crashLogInstalled = true
        val app = context.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                val stamp = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT).format(Date())
                append(app, SESSION_LOG, "$stamp PLANTAGE (thread ${thread.name}) : ${android.util.Log.getStackTraceString(e)}")
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** Feuille de partage Android pour [export]. */
    fun shareIntent(export: Export): Intent = Intent.createChooser(
        Intent(Intent.ACTION_SEND).apply {
            type = "application/zip"
            putExtra(Intent.EXTRA_STREAM, export.shareUri)
            putExtra(Intent.EXTRA_SUBJECT, export.fileName)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Journaux Laser Media Player Plus")

    fun versionName(context: Context): String = runCatching {
        @Suppress("DEPRECATION") context.packageManager.getPackageInfo(context.packageName, 0).versionName
    }.getOrNull() ?: "?"

    /** En-tête commun de info.txt : application et appareil. */
    fun deviceInfo(context: Context): String = buildString {
        appendLine("application : ${context.packageName} ${versionName(context)}")
        appendLine("appareil : ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("export : ${SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT).format(Date())} · elapsedRealtime ${SystemClock.elapsedRealtime()}")
    }
}
