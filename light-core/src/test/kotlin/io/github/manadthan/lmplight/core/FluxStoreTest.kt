package io.github.manadthan.lmplight.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** FEAT-092 A2 — robustesse de DiskStorage : .map atomique, reprise sur échec renameTo dans finish(). */
class FluxStoreTest {

    @Test
    fun feat092AtomicMapWriteAndReload() {
        val dir = Files.createTempDirectory("lmp-fluxstore-map").toFile()
        try {
            val cache = FlacDiskCache(dir, maxBytes = 10L * 1024 * 1024)
            val block = 4096
            val data0 = ByteArray(block) { (it and 0xFF).toByte() }
            val store = cache.open("file-a", size = (block * 2).toLong(), block = block)
            store.put(0L, data0)
            store.close()
            assertFalse("aucun fichier .map.tmp résiduel", File(dir, "${store.key}.map.tmp").exists())
            assertTrue("fichier .map présent", File(dir, "${store.key}.map").isFile)

            val reopened = cache.open("file-a", size = (block * 2).toLong(), block = block)
            try {
                assertTrue("bloc 0 retrouvé après réouverture", reopened.has(0L))
                assertFalse("bloc 1 toujours absent", reopened.has(1L))
                val out = ByteArray(block)
                reopened.read(0L, 0, out, 0, block)
                assertArrayEquals(data0, out)
            } finally {
                reopened.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun feat092FinishSurvivesRenameFailureAndStaysReadable() {
        val dir = Files.createTempDirectory("lmp-fluxstore-rename").toFile()
        try {
            val cache = FlacDiskCache(dir, maxBytes = 10L * 1024 * 1024)
            val block = 4096
            val data = ByteArray(block) { ((it * 7) and 0xFF).toByte() }
            val store = cache.open("file-b", size = block.toLong(), block = block)
            try {
                // Créer un répertoire non vide à l'emplacement cible <key>.flac pour forcer l'échec de part.renameTo(done)
                val blocker = File(dir, "${store.key}.flac").apply { mkdirs() }
                File(blocker, "keep").writeText("x")

                store.put(0L, data)
                val out = ByteArray(block)
                store.read(0L, 0, out, 0, block)
                assertArrayEquals("read() doit rester fonctionnel même si renameTo échoue dans finish()", data, out)
            } finally {
                store.close()
            }
        } finally {
            dir.deleteRecursively()
        }
    }
}
