package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.DriveException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/** FEAT-093 A1 — messages d'erreur français clairs, sans trace technique brute. */
class LightErrorsTest {

    @Test
    fun feat093UserMessagesAreClearFrench() {
        val space = LightErrors.userMessage(InsufficientSpaceException(500L shl 20, 100L shl 20), "fallback")
        assertTrue(space.contains("100 Mo libres") && space.contains("500 Mo requis"))

        val auth = LightErrors.userMessage(DriveException(DriveException.Kind.AUTH, 401, "invalid_grant", "bad"), "fallback")
        assertTrue(auth.contains("Session Google expirée"))
        assertFalse(auth.contains("invalid_grant"))

        val quota = LightErrors.userMessage(DriveException(DriveException.Kind.QUOTA, 403, "rateLimitExceeded", "bad"), "fallback")
        assertTrue(quota.contains("Limite Google Drive"))

        val net = LightErrors.userMessage(RuntimeException(UnknownHostException("www.googleapis.com")), "fallback")
        assertTrue(net.contains("Wi-Fi"))
        assertFalse(net.contains("UnknownHostException"))

        val timeout = LightErrors.userMessage(SocketTimeoutException("read timed out"), "fallback")
        assertTrue(timeout.contains("Délai dépassé"))

        val generic = LightErrors.userMessage(IOException("ECONNRESET"), "Impossible de lire les décodeurs.")
        assertTrue(generic == "Impossible de lire les décodeurs.")
    }

    @Test
    fun feat093OfflineFinishedMessagesCoverSuccessCancelAndError() {
        val vol = PinnedVolume("id", "k", "Vol. 18", File("v.iso"), File("media"), 4096L shl 20)
        val ok = LightErrors.offlineFinishedMessage("Vol. 18", Result.success(vol))
        assertTrue(ok.contains("Vol. 18") && ok.contains("4096 Mo"))

        val cancel = LightErrors.offlineFinishedMessage("Vol. 18", Result.failure(DownloadCancelledException()))
        assertTrue(cancel.contains("annulé") && cancel.contains("reprise gardée"))

        val err = LightErrors.offlineFinishedMessage("Vol. 18", Result.failure(InsufficientSpaceException(2000L shl 20, 300L shl 20)))
        assertTrue(err.contains("Vol. 18") && err.contains("300 Mo libres"))
    }
}
