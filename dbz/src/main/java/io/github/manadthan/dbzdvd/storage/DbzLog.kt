package io.github.manadthan.dbzdvd.storage

import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Journal de diagnostic DBZ, lisible sans adb : Android/data/<pkg>/files/dbz.log (vidé à 256 Ko), à côté de
 * sync.log ; et résumé de la dernière lecture, affiché dans Options › Lecture › Dragon Ball Z.
 */
object DbzLog {
    private const val TAG = "DbzDvd/Session"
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

    private fun write(context: Context, line: String) {
        try {
            val f = java.io.File(context.getExternalFilesDir(null), "dbz.log")
            if (f.length() > 256 * 1024) f.writeText("")
            f.appendText("${time.format(Date())} $line\n")
        } catch (_: Exception) {
        }
    }
}
