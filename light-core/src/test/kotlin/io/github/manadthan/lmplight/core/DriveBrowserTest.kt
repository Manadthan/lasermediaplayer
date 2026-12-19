package io.github.manadthan.lmplight.core

import com.sun.net.httpserver.HttpServer
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.GoogleToken
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.net.InetSocketAddress

/** FEAT-030a Q4 / S4 — navigation dans les dossiers Drive (faux serveur) et messages d'erreur. */
class DriveBrowserTest {
    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private var status = 200
    private var body = ""
    private val auth = ArrayList<String?>()
    private val queries = ArrayList<String>()

    init {
        server.createContext("/drive/v3/files") { ex ->
            auth += ex.requestHeaders.getFirst("Authorization")
            queries += ex.requestURI.rawQuery ?: ""
            val b = body.toByteArray()
            ex.sendResponseHeaders(status, b.size.toLong())
            ex.responseBody.use { it.write(b) }
        }
        server.start()
    }

    @After fun stop() = server.stop(0)

    private val token = object : GoogleToken {
        var refreshed = 0
        override fun get() = "t0"
        override fun refresh(): String { refreshed++; status = 200; return "t1" }
    }

    private fun browser() = DriveBrowser(token, "http://127.0.0.1:${server.address.port}")

    @Test fun listsFoldersSorted() {
        body = """{"files":[{"id":"b","name":"vol 21"},{"id":"a","name":"Vol 18"}]}"""
        val f = browser().folders("root")
        assertEquals(listOf("Vol 18", "vol 21"), f.map { it.name })
        assertEquals("Bearer t0", auth.single())
        assertTrue(java.net.URLDecoder.decode(queries.single(), "UTF-8").contains("'root' in parents and mimeType = 'application/vnd.google-apps.folder'"))
    }

    @Test fun refreshesOn401() {
        status = 401; body = """{"error":{"status":"UNAUTHENTICATED"}}"""
        // 1re réponse 401 → refresh → 2e réponse (status remis à 200 par le faux jeton)
        body = """{"files":[]}"""
        status = 401
        assertEquals(emptyList<DriveFolder>(), browser().folders("x"))
        assertEquals(1, token.refreshed)
        assertEquals(listOf("Bearer t0", "Bearer t1"), auth)
    }

    @Test fun quotaAndNetworkMessages() {
        status = 403; body = """{"error":{"errors":[{"reason":"downloadQuotaExceeded"}]}}"""
        try { browser().folders(); fail() } catch (e: DriveException) {
            assertEquals(DriveException.Kind.QUOTA, e.kind)
            assertTrue(DriveBrowser.message(e).startsWith("Quota Google Drive atteint"))
            assertFalse(DriveBrowser.message(e).contains("t0"))
        }
        val dead = DriveBrowser(token, "http://127.0.0.1:1", timeoutMs = 2_000)
        try { dead.folders(); fail() } catch (e: DriveException) {
            assertEquals(DriveException.Kind.NETWORK, e.kind)
            assertTrue(DriveBrowser.message(e).startsWith("Réseau indisponible"))
        }
    }
}
