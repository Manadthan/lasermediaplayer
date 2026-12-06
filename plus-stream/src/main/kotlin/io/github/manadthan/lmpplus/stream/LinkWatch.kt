package io.github.manadthan.lmpplus.stream

import java.io.IOException

/**
 * FEAT-006a2 S7 — le réseau perdu pendant la lecture. Le serveur local lit le cache à travers [guard] : une lecture qui
 * échoue (source muette ou injoignable) est refaite toutes les [pauseMs] pendant [retryMs] ; VLC attend, la lecture
 * reprend où elle était si le réseau revient. Sinon l'état passe à [State.LOST] (définitif) et l'erreur remonte : la
 * réponse à VLC s'interrompt, l'appli revient à la liste avec le message réseau.
 *
 * Les octets déjà en cache sont servis sans passer par le réseau : tant qu'il y en a, la lecture continue.
 */
class LinkWatch(
    private val retryMs: Long = 30_000,
    private val pauseMs: Long = 1_000,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sleep: (Long) -> Unit = Thread::sleep,
) {
    enum class State { OK, RETRYING, LOST }

    @Volatile var state: State = State.OK
        private set
    private val listeners = java.util.concurrent.CopyOnWriteArrayList<(State) -> Unit>()

    /** [listener] reçoit chaque changement d'état (sur le fil du serveur). */
    fun listen(listener: (State) -> Unit) { listeners += listener }
    fun unlisten(listener: (State) -> Unit) { listeners -= listener }

    /**
     * [block] (une lecture du cache), refaite tant que la panne dure moins de [retryMs]. [stopped] vrai (lecture
     * fermée) : l'erreur remonte tout de suite, sans réessai.
     */
    fun <T> guard(stopped: () -> Boolean = { false }, block: () -> T): T {
        var since = -1L
        while (true) {
            if (state == State.LOST) throw IOException("réseau perdu")
            try {
                val r = block()
                set(State.OK)
                return r
            } catch (e: IOException) {
                if (stopped()) throw e
                val now = clock()
                if (since < 0) since = now
                if (now - since >= retryMs) { set(State.LOST); throw e }
                set(State.RETRYING)
                sleep(pauseMs)
            }
        }
    }

    @Synchronized private fun set(s: State) {
        if (state == s || state == State.LOST) return
        state = s
        listeners.forEach { runCatching { it(s) } }
    }
}

/**
 * FEAT-006a2 S4 — annulation d'une ouverture (Retour pendant l'attente) : les sources enregistrées sont fermées, plus
 * aucune requête n'en part.
 */
class Cancellation {
    @Volatile var cancelled = false
        private set
    private val toClose = ArrayList<java.io.Closeable>()

    fun cancel() {
        val all = synchronized(this) { cancelled = true; toClose.toList().also { toClose.clear() } }
        all.forEach { runCatching { it.close() } }
    }

    /** [c] est fermé à l'annulation (tout de suite si elle a déjà eu lieu). */
    fun onCancel(c: java.io.Closeable) {
        val now = synchronized(this) { if (!cancelled) { toClose += c; false } else true }
        if (now) runCatching { c.close() }
    }

    fun check() { if (cancelled) throw CancelledException() }
}

class CancelledException : IOException("ouverture annulée")
