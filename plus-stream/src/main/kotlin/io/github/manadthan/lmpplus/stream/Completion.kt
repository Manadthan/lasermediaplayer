package io.github.manadthan.lmpplus.stream

import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * FEAT-006a1 — le strict nécessaire de `CompletableFuture` (API Android 24) pour Android 6 (`minSdk 23`) : un résultat
 * attendu ([get] borné dans le temps), rempli une fois ([complete] / [completeExceptionally]), avec des suites
 * ([whenComplete]) appelées sur le fil qui le remplit, ou tout de suite s'il l'est déjà — comme `CompletableFuture`.
 */
class Completion<T> {
    private val lock = Object()
    private var done = false
    private var value: T? = null
    private var error: Throwable? = null
    private val callbacks = ArrayList<(T?, Throwable?) -> Unit>()

    val isDone: Boolean get() = synchronized(lock) { done }

    fun complete(v: T): Boolean = finish(v, null)

    fun completeExceptionally(e: Throwable): Boolean = finish(null, e)

    private fun finish(v: T?, e: Throwable?): Boolean {
        val run: List<(T?, Throwable?) -> Unit>
        synchronized(lock) {
            if (done) return false
            done = true; value = v; error = e
            run = callbacks.toList(); callbacks.clear()
            lock.notifyAll()
        }
        run.forEach { it(v, e) }
        return true
    }

    /** Le résultat ; [TimeoutException] après [timeout] ; [ExecutionException] (cause : l'erreur) si échec. */
    @Throws(TimeoutException::class, ExecutionException::class, InterruptedException::class)
    fun get(timeout: Long, unit: TimeUnit): T {
        val end = System.nanoTime() + unit.toNanos(timeout)
        synchronized(lock) {
            while (!done) {
                val left = end - System.nanoTime()
                if (left <= 0) throw TimeoutException()
                TimeUnit.NANOSECONDS.timedWait(lock, left)
            }
            error?.let { throw ExecutionException(it) }
            @Suppress("UNCHECKED_CAST")
            return value as T
        }
    }

    fun whenComplete(action: (T?, Throwable?) -> Unit): Completion<T> {
        val now: Boolean
        synchronized(lock) { now = done; if (!done) callbacks += action }
        if (now) action(value, error)
        return this
    }

    companion object {
        /** Rempli quand tous le sont (avec ou sans erreur) ; tout de suite si la liste est vide. */
        fun <T> allOf(all: List<Completion<T>>): Completion<Unit> {
            val r = Completion<Unit>()
            if (all.isEmpty()) { r.complete(Unit); return r }
            val left = java.util.concurrent.atomic.AtomicInteger(all.size)
            all.forEach { c -> c.whenComplete { _, _ -> if (left.decrementAndGet() == 0) r.complete(Unit) } }
            return r
        }
    }
}
