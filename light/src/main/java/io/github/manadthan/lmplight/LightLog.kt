package io.github.manadthan.lmplight

import android.content.Context
import android.util.Log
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
                prev?.uncaughtException(t, e)
            }
        }
    }

    val files: List<File> get() = listOf(File(file.parentFile, "light.log.1"), file).filter { it.isFile }

    fun i(msg: String) = write('I', msg)
    fun w(msg: String) = write('W', msg)
    fun e(msg: String, t: Throwable? = null) = write('E', msg + (t?.let { " (${it.javaClass.simpleName}: ${it.message})" } ?: ""))

    @Synchronized private fun write(level: Char, msg: String) {
        when (level) { 'E' -> Log.e(TAG, msg); 'W' -> Log.w(TAG, msg); else -> Log.i(TAG, msg) }
        if (!::file.isInitialized) return
        runCatching {
            if (file.length() > MAX) file.renameTo(File(file.parentFile, "light.log.1"))
            file.appendText("${fmt.format(Date())} $level $msg\n")
        }
    }
}
