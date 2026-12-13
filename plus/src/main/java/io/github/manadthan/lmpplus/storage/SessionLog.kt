package io.github.manadthan.lmpplus.storage

import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Journal de diagnostic DBZ, lisible sans adb : Android/data/<pkg>/files/dbz.log (rotation en dbz.log.1 à 512 Ko, DiagnosticLogs), à côté de
 * sync.log ; et résumé de la dernière lecture, affiché dans Options › Avancé.
 */
object SessionLog {
    private const val TAG = "LmpPlus/Session"
    private val time = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT)

    fun i(context: Context, msg: String) { Log.i(TAG, msg); write(context, "I $msg") }

    fun e(context: Context, msg: String, t: Throwable? = null) {
        Log.e(TAG, msg, t)
        write(context, "E $msg" + (t?.let { " : ${it.javaClass.simpleName}: ${it.message}" } ?: ""))
    }

    /** Résumé de la dernière lecture (une ou deux lignes). */
    fun saveSummary(context: Context, summary: String) =
        context.getSharedPreferences("dbz_diag", Context.MODE_PRIVATE).edit().putString("last", summary).apply()

    fun summary(context: Context): String? =
        context.getSharedPreferences("dbz_diag", Context.MODE_PRIVATE).getString("last", null)

    /**
     * FEAT-022c : ligne écrite à la fois dans le logcat (tag [tag], inchangé) et dans dbz.log, pour qu'« Exporter les
     * journaux » suffise sans PC. Réservé aux lignes rares (pas une par image).
     */
    fun tagged(context: Context, tag: String, priority: Int, msg: String, t: Throwable? = null) {
        if (t != null) Log.println(priority, tag, msg + "\n" + Log.getStackTraceString(t)) else Log.println(priority, tag, msg)
        val full = msg + (t?.let { " : ${it.javaClass.simpleName}: ${it.message}" } ?: "")
        DiagnosticLogs.append(context, DiagnosticLogs.SESSION_LOG, formatLine(Date(), priority, tag, full))
    }

    /** GPU (GL_RENDERER) de la dernière lecture avec shader GL, pour info.txt (FEAT-022c). */
    fun saveGpu(context: Context, renderer: String?) {
        if (renderer.isNullOrBlank()) return
        context.getSharedPreferences("dbz_diag", Context.MODE_PRIVATE).edit().putString("gpu", renderer).apply()
    }

    fun gpu(context: Context): String? =
        context.getSharedPreferences("dbz_diag", Context.MODE_PRIVATE).getString("gpu", null)

    /** `<MM-dd HH:mm:ss> <I/W/E> [<fin du tag>] <msg>` ; le préfixe « LmpPlus/ » du tag est omis. */
    fun formatLine(date: Date, priority: Int, tag: String, msg: String): String {
        val level = when {
            priority >= Log.ERROR -> "E"
            priority == Log.WARN -> "W"
            priority == Log.INFO -> "I"
            else -> "D"
        }
        val stamp = synchronized(time) { time.format(date) }
        return "$stamp $level [${tag.substringAfterLast('/')}] $msg"
    }

    private fun write(context: Context, line: String) =
        DiagnosticLogs.append(context, DiagnosticLogs.SESSION_LOG, "${synchronized(time) { time.format(Date()) }} $line")
}
