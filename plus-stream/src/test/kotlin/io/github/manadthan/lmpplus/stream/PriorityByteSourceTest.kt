package io.github.manadthan.lmpplus.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * FEAT-015 (A1) — arbitre prioritaire [PriorityByteSource] : une lecture prioritaire passe devant la copie entre deux
 * rafales ; lecture et copie simultanées sur la même source produisent un ISO et un index identiques octet pour octet
 * à une copie dédiée.
 */
class PriorityByteSourceTest {

    @Test fun `A1 - la lecture prioritaire passe devant la copie et ne subit aucune corruption`() {
        val dvd = SyntheticDvd()
        val raw = ByteArray(dvd.image.size * 3).also { dvd.image.copyInto(it) }
        val closeCount = AtomicInteger()
        val delegate = object : ByteSource {
            override val size = raw.size.toLong()
            override fun read(position: Long, length: Int): ByteArray {
                val end = minOf(size, position + length).toInt()
                return raw.copyOfRange(position.toInt(), end)
            }
            override fun close() { closeCount.incrementAndGet() }
        }
        val shared = PriorityByteSource(delegate, burstBytes = 64 * 1024, yieldMs = 2L, activeWindowMs = 50L)

        // Référence : copie dédiée seule
        val refOut = ByteArrayOutputStream()
        val refReport = DiscCopier().copy(delegate, TitleKeys(emptyMap()), refOut)

        // Copie en fond + lecture concurrente haute priorité (aléatoire + séquentielle)
        val stopPlayback = AtomicBoolean(false)
        val playbackErrors = AtomicInteger()
        val playbackReads = AtomicInteger()
        val pool = Executors.newSingleThreadExecutor()
        val high = shared.highPriority()
        val low = shared.lowPriority()
        val playbackFuture = pool.submit {
            var pos = 0L
            while (!stopPlayback.get()) {
                val len = 32 * 1024
                val got = high.read(pos, len)
                val expected = raw.copyOfRange(pos.toInt(), minOf(raw.size, pos.toInt() + len))
                if (!got.contentEquals(expected)) playbackErrors.incrementAndGet()
                playbackReads.incrementAndGet()
                pos = (pos + 128 * 1024) % (raw.size - len)
                Thread.sleep(2) // cadence lecture ~16 Mo/s (bien supérieure à un DVD-Vidéo ~1 Mo/s)
            }
        }

        val copyOut = ByteArrayOutputStream()
        val copyReport = DiscCopier().copy(low, TitleKeys(emptyMap()), copyOut)
        stopPlayback.set(true)
        playbackFuture.get(10, TimeUnit.SECONDS)
        pool.shutdownNow()

        assertEquals("aucune erreur lecture concurrente", 0, playbackErrors.get())
        assertTrue("des lectures prioritaires ont bien eu lieu", playbackReads.get() > 0)
        assertArrayEquals("ISO identique octet pour octet", refOut.toByteArray(), copyOut.toByteArray())
        assertEquals("index identique", refReport.index, copyReport.index)
        assertEquals("empreinte SHA-256 identique", refReport.sha256, copyReport.sha256)
        assertTrue("la copie a cédé le passage à la lecture", shared.lowYields.get() > 0)

        // Fermer les vues ne ferme pas le delegate ; seul shared.close() le ferme (une fois)
        high.close()
        low.close()
        assertEquals(0, closeCount.get())
        shared.close()
        shared.close()
        assertEquals(1, closeCount.get())
    }

    @Test fun `A1 - une lecture haute priorite bloque la rafale basse suivante`() {
        val data = ByteArray(512 * 1024) { (it % 251).toByte() }
        val inFirstLow = CountDownLatch(1)
        val releaseFirstLow = CountDownLatch(1)
        val order = java.util.Collections.synchronizedList(mutableListOf<String>())
        val firstCall = AtomicBoolean(true)
        val delegate = object : ByteSource {
            override val size = data.size.toLong()
            override fun read(position: Long, length: Int): ByteArray {
                if (position == 0L && firstCall.compareAndSet(true, false)) {
                    order += "low-1"
                    inFirstLow.countDown()
                    releaseFirstLow.await(5, TimeUnit.SECONDS)
                } else if (position >= 256 * 1024) {
                    order += "high"
                } else {
                    order += "low-2"
                }
                return data.copyOfRange(position.toInt(), minOf(data.size, position.toInt() + length))
            }
        }
        val shared = PriorityByteSource(delegate, burstBytes = 64 * 1024, yieldMs = 0L)
        val pool = Executors.newFixedThreadPool(2)
        val lowFuture = pool.submit {
            // 128 Kio = 2 rafales de 64 Kio
            shared.lowPriority().read(0L, 128 * 1024)
        }
        assertTrue(inFirstLow.await(5, TimeUnit.SECONDS))
        val highFuture = pool.submit {
            shared.highPriority().read(256L * 1024, 4096)
        }
        Thread.sleep(30) // laisse la lecture haute priorité s'inscrire dans highCount
        releaseFirstLow.countDown()
        highFuture.get(5, TimeUnit.SECONDS)
        lowFuture.get(5, TimeUnit.SECONDS)
        pool.shutdownNow()

        assertEquals(listOf("low-1", "high", "low-2"), order)
    }
}
