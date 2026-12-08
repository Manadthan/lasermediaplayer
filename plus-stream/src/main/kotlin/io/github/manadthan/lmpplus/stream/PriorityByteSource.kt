package io.github.manadthan.lmpplus.stream

import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.locks.ReentrantLock

/**
 * FEAT-015 — arbitre prioritaire sur une source unique (le [DriveDisc] d'un lecteur USB) partagée entre :
 *  - la **lecture** ([highPriority], via `CachedSource` + `LocalIsoServer`) : passe toujours en premier ;
 *  - la **copie en tâche de fond** ([lowPriority], via `DiscCopier`) : lit par petites rafales ([burstBytes])
 *    uniquement lorsqu'aucune lecture prioritaire n'est en cours ou en attente, avec un léger répit ([yieldMs])
 *    quand une lecture vient d'avoir lieu (limite les allers-retours de tête optique).
 *
 * La fermeture d'une vue (`highPriority().close()` ou `lowPriority().close()`) ne ferme pas la source sous-jacente ;
 * seul [PriorityByteSource.close] libère [delegate] (une seule fois, idempotent).
 */
class PriorityByteSource(
    private val delegate: ByteSource,
    private val burstBytes: Int = DEFAULT_BURST_BYTES,
    private val yieldMs: Long = DEFAULT_YIELD_MS,
    private val activeWindowMs: Long = DEFAULT_ACTIVE_WINDOW_MS,
    private val clockNanos: () -> Long = System::nanoTime,
    private val sleeper: (Long) -> Unit = Thread::sleep,
) : AutoCloseable {
    init {
        require(burstBytes >= SECTOR && burstBytes % SECTOR == 0) { "rafale invalide : $burstBytes" }
    }

    val size: Long get() = delegate.size

    private val lock = ReentrantLock()
    private val noHigh = lock.newCondition()
    private val highCount = AtomicInteger(0)
    private val closed = AtomicBoolean(false)
    @Volatile private var lastHighNanos = 0L

    /** Compteurs de diagnostic (tests A1/A2). */
    val highReads = AtomicLong()
    val lowReads = AtomicLong()
    val lowYields = AtomicLong()

    /** Vue prioritaire pour la lecture (`CachedSource` / `LocalIsoServer`). */
    fun highPriority(): ByteSource = object : ByteSource {
        override val size: Long get() = delegate.size
        override fun read(position: Long, length: Int): ByteArray = readHigh(position, length)
        override fun close() {}
    }

    /** Vue basse priorité pour la copie en tâche de fond (`DiscCopier`). */
    fun lowPriority(): ByteSource = object : ByteSource {
        override val size: Long get() = delegate.size
        override fun read(position: Long, length: Int): ByteArray = readLow(position, length)
        override fun close() {}
    }

    private fun readHigh(position: Long, length: Int): ByteArray {
        if (closed.get()) throw IOException("source fermée")
        highCount.incrementAndGet()
        lock.lock()
        try {
            if (closed.get()) throw IOException("source fermée")
            highReads.incrementAndGet()
            val data = delegate.read(position, length)
            lastHighNanos = clockNanos()
            return data
        } finally {
            val left = highCount.decrementAndGet()
            if (left == 0) noHigh.signalAll()
            lock.unlock()
        }
    }

    private fun readLow(position: Long, length: Int): ByteArray {
        if (length <= 0 || position >= size) return ByteArray(0)
        val total = minOf(length.toLong(), size - position).toInt()
        if (total <= burstBytes) return readLowBurst(position, total)
        val out = ByteArray(total)
        var off = 0
        while (off < total) {
            val n = minOf(burstBytes, total - off)
            val part = readLowBurst(position + off, n)
            part.copyInto(out, off)
            off += part.size
            if (part.size < n) return out.copyOf(off)
        }
        return out
    }

    private fun readLowBurst(position: Long, length: Int): ByteArray {
        if (yieldMs > 0 && activeWindowMs > 0) {
            val last = lastHighNanos
            if (last != 0L && (clockNanos() - last) < activeWindowMs * 1_000_000L) {
                lowYields.incrementAndGet()
                try {
                    sleeper(yieldMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("lecture interrompue")
                }
            }
        }
        lock.lock()
        try {
            while (highCount.get() > 0 && !closed.get()) {
                lowYields.incrementAndGet()
                try {
                    noHigh.await()
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw IOException("lecture interrompue")
                }
            }
            if (closed.get()) throw IOException("source fermée")
            lowReads.incrementAndGet()
            return delegate.read(position, length)
        } finally {
            lock.unlock()
        }
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        lock.lock()
        try {
            noHigh.signalAll()
            delegate.close()
        } finally {
            lock.unlock()
        }
    }

    companion object {
        /** Rafale basse priorité : 256 Kio (128 secteurs) ≈ 30 ms sur un lecteur 8x. */
        const val DEFAULT_BURST_BYTES = 256 * 1024
        const val DEFAULT_YIELD_MS = 20L
        const val DEFAULT_ACTIVE_WINDOW_MS = 250L
    }
}
