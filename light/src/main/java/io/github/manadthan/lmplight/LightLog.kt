package io.github.manadthan.lmplight

import android.content.Context
import android.util.Log
import io.github.manadthan.lmplight.core.LogWriter
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * FEAT-030a S5 — journal de Light : `light.log` (dossier privé de l'appli, rotation à 512 Kio vers `light.log.1`) et
 * logcat (tag `LmpLight`). Lignes `MM-dd HH:mm:ss I message`, comme `dbz.log` de Plus (lu par `rp6-report`).
 * Jamais de jeton, d'ID client ni de nom de fichier de l'utilisateur dans un message de l'appli publiée en dépôt.
 */
object LightLog {
    private const val TAG = "LmpLight"
    private const val MAX = 512 * 1024L
    private lateinit var file: File
    private val fmt = SimpleDateFormat("MM-dd HH:mm:ss", Locale.ROOT)

    private var crashHookInstalled = false

    fun init(context: Context) {
        file = File(context.filesDir, "light.log")
        if (!crashHookInstalled) {
            crashHookInstalled = true
            val prev = Thread.getDefaultUncaughtExceptionHandler()
            Thread.setDefaultUncaughtExceptionHandler { t, e ->
                write('E', "Plantage (${t.name}) : ${Log.getStackTraceString(e)}")
                writer.flush()
                prev?.uncaughtException(t, e)
            }
        }
    }

    /** Fichiers du journal, lignes en attente comprises (envoi du zip). */
    val files: List<File> get() { writer.flush(); return listOf(File(file.parentFile, "light.log.1"), file).filter { it.isFile } }

    fun i(msg: String) = write('I', msg)
    fun w(msg: String) = write('W', msg)
    fun e(msg: String, t: Throwable? = null) = write('E', msg + (t?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: ""))

    private fun write(level: Char, msg: String) {
        when (level) { 'E' -> Log.e(TAG, msg); 'W' -> Log.w(TAG, msg); else -> Log.i(TAG, msg) }
        if (!::file.isInitialized) return
        writer.add(Line(System.currentTimeMillis(), level, msg))
    }

    private class Line(val at: Long, val level: Char, val msg: String)

    /** FEAT-054 — écriture sur un fil à part : le fil de dessin n'attend plus le stockage. */
    private val writer = LogWriter<Line> { lines ->
        if (file.length() > MAX) file.renameTo(File(file.parentFile, "light.log.1"))
        file.appendText(lines.joinToString("") { "${fmt.format(Date(it.at))} ${it.level} ${it.msg}\n" })
    }
}
