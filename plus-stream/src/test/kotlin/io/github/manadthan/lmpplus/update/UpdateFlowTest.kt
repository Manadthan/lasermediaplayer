package io.github.manadthan.lmpplus.update

import io.github.manadthan.lmpplus.update.UpdateFlow.InstallResult
import io.github.manadthan.lmpplus.update.UpdateFlow.Problem
import io.github.manadthan.lmpplus.update.UpdateFlow.State
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketException
import java.nio.file.Files

/** FEAT-017 A5 — états de la bannière : disponible, %, vérification, échec, corrompu, annulé, copie en cours. */
class UpdateFlowTest {

    private val dir: File = Files.createTempDirectory("feat017-flow").toFile()
    private val payload = ByteArray(300_000) { (it * 31 % 251).toByte() }
    private val goodSha = PlusReleases.sha256(payload.inputStream())

    @After fun cleanup() { dir.deleteRecursively() }

    private fun rel(build: Int) = PlusRelease(
        "plus-0.2.2-plus.$build-abcdef0-debug", build, "", "p$build.apk", "https://x/p$build.apk",
        payload.size.toLong(), "https://x/p$build.apk.sha256",
    )

    private inner class Fake : UpdateFlow.Backend {
        var busy = false
        var free = Long.MAX_VALUE
        var sha: String? = goodSha
        var shaError: IOException? = null
        var body = payload
        var failAfter = -1
        var downloads = 0
        var onProgress: (Long) -> Unit = {}
        val installs = mutableListOf<File>()
        override fun busy() = busy
        override fun freeBytes() = free
        override fun apkFile(release: PlusRelease) = File(dir, release.apkName)
        override fun expectedSha256(release: PlusRelease): String? { shaError?.let { throw it }; return sha }
        override fun download(release: PlusRelease, dest: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean) {
            downloads++
            dest.outputStream().use { out ->
                var done = 0
                while (done < body.size) {
                    if (cancelled()) { dest.delete(); throw UpdateHttp.Cancelled() }
                    if (failAfter in 0..done) { dest.delete(); throw SocketException("réseau coupé") }
                    val n = minOf(65_536, body.size - done)
                    out.write(body, done, n)
                    done += n
                    progress(done.toLong(), body.size.toLong())
                    onProgress(done.toLong())
                }
            }
        }
        override fun install(release: PlusRelease, apk: File) { installs += apk }
    }

    private val fake = Fake()
    private val flow = UpdateFlow(fake, background = { it.run() }, post = { it.run() })
    private val seen = mutableListOf<State>().also { list -> flow.listener = { list += it } }

    @Test fun nominalDownloadVerifyInstall() {
        flow.offer(rel(212))
        assertEquals(State.Available(rel(212)), flow.state)
        flow.click()
        assertTrue(seen.any { it is State.Downloading && it.percent in 1..99 })
        assertTrue(seen.any { it is State.Downloading && it.percent == 100 })
        assertTrue(seen.any { it is State.Verifying })
        assertEquals(State.Installing(rel(212)), flow.state)
        assertEquals(1, fake.installs.size)
        assertEquals(goodSha, PlusReleases.sha256(fake.installs.single()))
        flow.onInstallResult(InstallResult.SUCCESS)
        assertEquals(State.Hidden, flow.state)
        assertFalse(File(dir, "p212.apk").exists())
    }

    @Test fun upToDateHidesBanner() {
        flow.offer(null)
        assertEquals(State.Hidden, flow.state)
        flow.offer(rel(210))
        flow.offer(null)
        assertEquals(State.Hidden, flow.state)
        flow.click()
        assertEquals(0, fake.downloads)
    }

    @Test fun newerReleaseReplacesOfferButNotRunningDownload() {
        flow.offer(rel(210))
        flow.offer(rel(212))
        assertEquals(State.Available(rel(212)), flow.state)
        fake.onProgress = { if (it > 100_000) flow.offer(rel(213)) }
        flow.click()
        assertEquals(State.Installing(rel(212)), flow.state)
    }

    @Test fun corruptApkRefusedAndDeleted() {
        fake.sha = "0".repeat(64)
        flow.offer(rel(212))
        flow.click()
        assertEquals(State.Failed(rel(212), Problem.CORRUPT), flow.state)
        assertTrue(fake.installs.isEmpty())
        assertFalse(File(dir, "p212.apk").exists())
        // un nouveau clic recommence le téléchargement
        fake.sha = goodSha
        flow.click()
        assertEquals(2, fake.downloads)
        assertEquals(State.Installing(rel(212)), flow.state)
    }

    @Test fun missingSha256FileIsCorrupt() {
        fake.sha = null
        flow.offer(rel(212))
        flow.click()
        assertEquals(State.Failed(rel(212), Problem.CORRUPT), flow.state)
        assertEquals(0, fake.downloads)
    }

    @Test fun networkCutDuringDownload() {
        fake.failAfter = 150_000
        flow.offer(rel(212))
        flow.click()
        assertEquals(State.Failed(rel(212), Problem.NETWORK), flow.state)
        assertFalse(File(dir, "p212.apk").exists())
        fake.failAfter = -1
        flow.click()
        assertEquals(State.Installing(rel(212)), flow.state)
        assertEquals(2, fake.downloads)
    }

    @Test fun sha256FileUnreachableIsNetwork() {
        fake.shaError = IOException("HTTP 503")
        flow.offer(rel(212))
        flow.click()
        assertEquals(State.Failed(rel(212), Problem.NETWORK), flow.state)
    }

    @Test fun clickDuringDownloadCancels() {
        fake.onProgress = { if (it in 65_536..131_071) flow.click() }
        flow.offer(rel(212))
        flow.click()
        assertEquals(State.Available(rel(212)), flow.state)
        assertTrue(fake.installs.isEmpty())
        assertFalse(File(dir, "p212.apk").exists())
    }

    @Test fun busyRefuses() {
        fake.busy = true
        flow.offer(rel(212))
        flow.click()
        assertEquals(State.Failed(rel(212), Problem.BUSY), flow.state)
        assertEquals(0, fake.downloads)
        fake.busy = false
        flow.click()
        assertEquals(State.Installing(rel(212)), flow.state)
    }

    @Test fun notEnoughSpace() {
        fake.free = payload.size * 2L - 1
        flow.offer(rel(212))
        flow.click()
        assertEquals(State.Failed(rel(212), Problem.SPACE), flow.state)
        assertEquals(0, fake.downloads)
    }

    @Test fun installCancelledKeepsVerifiedApk() {
        flow.offer(rel(212))
        flow.click()
        flow.onInstallResult(InstallResult.CANCELLED)
        assertEquals(State.Available(rel(212), focus = true), flow.state)
        flow.focusConsumed()
        assertEquals(State.Available(rel(212)), flow.state)
        assertTrue(File(dir, "p212.apk").exists())
        flow.click()                       // pas de re-téléchargement : SHA-256 toujours bon
        assertEquals(1, fake.downloads)
        assertEquals(State.Installing(rel(212)), flow.state)
        assertEquals(2, fake.installs.size)
    }

    @Test fun keptApkAlteredIsDownloadedAgain() {
        flow.offer(rel(212))
        flow.click()
        flow.onInstallResult(InstallResult.CANCELLED)
        File(dir, "p212.apk").appendBytes(byteArrayOf(1))
        flow.click()
        assertEquals(2, fake.downloads)
        assertEquals(State.Installing(rel(212)), flow.state)
    }

    @Test fun permissionNeededThenRetry() {
        flow.offer(rel(212))
        flow.click()
        flow.onInstallResult(InstallResult.PERMISSION_NEEDED)
        assertEquals(State.Failed(rel(212), Problem.PERMISSION, focus = true), flow.state)
        flow.click()
        assertEquals(1, fake.downloads)
        assertEquals(State.Installing(rel(212)), flow.state)
    }

    @Test fun signatureMismatchDeletesApk() {
        flow.offer(rel(212))
        flow.click()
        flow.onInstallResult(InstallResult.SIGNATURE)
        assertEquals(State.Failed(rel(212), Problem.SIGNATURE, focus = true), flow.state)
        assertFalse(File(dir, "p212.apk").exists())
    }

    @Test fun installFailureCanBeRetried() {
        flow.offer(rel(212))
        flow.click()
        flow.onInstallResult(InstallResult.FAILED)
        assertEquals(State.Failed(rel(212), Problem.INSTALL, focus = true), flow.state)
        flow.click()
        assertEquals(State.Installing(rel(212)), flow.state)
    }

    @Test fun installResultIgnoredWhenNotInstalling() {
        flow.offer(rel(212))
        flow.onInstallResult(InstallResult.SUCCESS)
        assertEquals(State.Available(rel(212)), flow.state)
    }

    @Test fun clickWhileInstallingRelaunchesWithoutDownload() {
        flow.offer(rel(212))
        flow.click()
        flow.click()
        assertEquals(1, fake.downloads)
        assertEquals(2, fake.installs.size)
        assertEquals(State.Installing(rel(212)), flow.state)
    }
}
