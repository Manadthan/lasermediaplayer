package io.github.manadthan.lmpplus.update

import io.github.manadthan.lmpplus.update.UpdateFlow.State
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files

/**
 * FEAT-017 A3 — bout en bout réel (API publique GitHub, aucun secret) : liste des releases du fork, choix de la plus
 * haute pour un `versionCode` de 1, téléchargement de l'APK et du `.sha256`, égalité ; un octet modifié est refusé.
 * Réseau : lancé seulement avec `-Pplus.update.live=true` (≈ 40 Mo) :
 * `./gradlew :plus-stream:test --tests '*UpdateLiveTest' -Pplus.update.live=true`.
 */
class UpdateLiveTest {

    @Test fun realReleaseDownloadedAndVerified() {
        assumeTrue("réseau : -Pplus.update.live=true", System.getProperty("plus.update.live") == "true")
        val http = UpdateHttp()
        val release = http.newestPlusRelease(1)
        assertNotNull("aucune release Plus trouvée", release)
        release!!
        println("FEAT-017 A3: release ${release.tag} (build ${release.build}, ${release.apkSize} octets)")
        val expected = http.expectedSha256(release)
        assertNotNull("fichier .sha256 illisible", expected)
        println("FEAT-017 A3: SHA-256 attendu $expected")

        val dir = Files.createTempDirectory("feat017-live").toFile()
        try {
            val backend = object : UpdateFlow.Backend {
                val installed = mutableListOf<File>()
                override fun busy() = false
                override fun freeBytes() = dir.usableSpace
                override fun apkFile(release: PlusRelease) = File(dir, release.apkName)
                override fun expectedSha256(release: PlusRelease) = http.expectedSha256(release)
                override fun download(release: PlusRelease, dest: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean) =
                    http.download(release.apkUrl, dest, progress, cancelled)
                override fun install(release: PlusRelease, apk: File) { installed += apk }
                override fun log(message: String) = println(message)
            }
            val flow = UpdateFlow(backend, background = { it.run() }, post = { it.run() })
            flow.offer(release)
            val t0 = System.nanoTime()
            flow.click()
            println("FEAT-017 A3: téléchargé et vérifié en ${(System.nanoTime() - t0) / 1_000_000} ms")
            assertEquals(State.Installing(release), flow.state)
            val apk = backend.installed.single()
            assertEquals(release.apkSize, apk.length())
            assertEquals(expected, PlusReleases.sha256(apk))

            // Un octet modifié : refusé par la vérification.
            RandomAccessFile(apk, "rw").use { raf ->
                raf.seek(apk.length() / 2)
                val b = raf.read()
                raf.seek(apk.length() / 2)
                raf.write(b xor 0xFF)
            }
            assertFalse(PlusReleases.matches(apk, expected!!))
            println("FEAT-017 A3: octet modifié refusé (SHA-256 ${PlusReleases.sha256(apk)})")
            assertTrue(true)
        } finally {
            dir.deleteRecursively()
        }
    }
}
