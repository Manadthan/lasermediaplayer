package io.github.manadthan.lmpplus.stream

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.util.concurrent.Executors

class FileByteSourceTest {
    /** LMP Light lit la chronologie d'un épisode par plusieurs fils à la fois : chacun doit recevoir ses octets. */
    @Test fun parallelReadsDoNotMix() {
        val block = 2048
        val blocks = 256
        val f = File.createTempFile("source", ".iso")
        val pool = Executors.newFixedThreadPool(8)
        try {
            f.outputStream().use { o -> for (b in 0 until blocks) o.write(ByteArray(block) { b.toByte() }) }
            FileByteSource(f).use { src ->
                val wrong = (0 until 8).map { t ->
                    pool.submit<Int> {
                        (0 until 4000).count { i ->
                            val b = (i * 37 + t * 31) % blocks
                            runCatching { src.read(b.toLong() * block, block).all { it == b.toByte() } }.getOrDefault(false).not()
                        }
                    }
                }.sumOf { it.get() }
                assertEquals("lectures mélangées", 0, wrong)
            }
        } finally { pool.shutdownNow(); f.delete() }
    }
}
