package io.github.manadthan.lmplight.core

import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/**
 * FEAT-054 lot B — file d'attente du journal : l'appelant (fil de dessin compris) dépose sa ligne et repart, un seul fil
 * de fond appelle [sink], dans l'ordre des dépôts et par paquets.
 */
class LogWriter<T>(private val sink: (List<T>) -> Unit) {
    private val lock = Object()
    private var pending = ArrayList<T>()
    private var added = 0L
    private var written = 0L
    private var started = false

    fun add(line: T) = synchronized(lock) {
        pending.add(line); added++
        if (!started) { started = true; thread(isDaemon = true, name = "LmpLight-journal") { loop() } }
        lock.notifyAll()
    }

    /** Attend l'écriture des lignes déjà déposées ; faux si [timeoutMs] est dépassé. */
    fun flush(timeoutMs: Long = 2_000): Boolean = synchronized(lock) {
        val goal = added
        val end = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)
        while (written < goal) {
            val ms = (end - System.nanoTime()) / 1_000_000
            if (ms <= 0) return false
            lock.wait(ms)
        }
        true
    }

    private fun loop() {
        while (true) {
            val batch = synchronized(lock) {
                while (pending.isEmpty()) lock.wait()
                pending.also { pending = ArrayList() }
            }
            runCatching { sink(batch) }
            synchronized(lock) { written += batch.size; lock.notifyAll() }
        }
    }
}
