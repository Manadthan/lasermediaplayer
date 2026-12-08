package io.github.manadthan.lmpplus.stream

import com.sun.net.httpserver.HttpServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class GoogleOAuthTest {

    @Test fun `pkce genere verifier et challenge S256 sans padding`() {
        val (v1, c1) = GoogleOAuth.pkce()
        val (v2, _) = GoogleOAuth.pkce()
        assertNotEquals(v1, v2)
        assertTrue(v1.length in 43..128)
        assertTrue(c1.length == 43)
        assertTrue('=' !in v1 && '+' !in v1 && '/' !in v1)
        assertTrue('=' !in c1 && '+' !in c1 && '/' !in c1)
    }

    @Test fun `loopback recoit le code apres favicon et echange contre access et refresh token`() {
        var receivedParams = emptyMap<String, String>()
        val tokenServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/token") { ex ->
                val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
                receivedParams = body.split('&').associate {
                    val i = it.indexOf('=')
                    URLDecoder.decode(it.substring(0, i), "UTF-8") to URLDecoder.decode(it.substring(i + 1), "UTF-8")
                }
                val resp = """{"access_token":"acc-123","refresh_token":"ref-456","expires_in":3600}""".toByteArray()
                ex.sendResponseHeaders(200, resp.size.toLong())
                ex.responseBody.use { it.write(resp) }
            }
            start()
        }
        val exec = Executors.newSingleThreadExecutor()
        try {
            val endpoint = "http://127.0.0.1:${tokenServer.address.port}/token"
            GoogleOAuth.LoopbackAuth("cid-test", "csec-test", DriveClient.SCOPE, tokenEndpoint = endpoint, timeoutMs = 10_000).use { flow ->
                assertTrue(flow.redirectUri.startsWith("http://127.0.0.1:"))
                val state = Regex("state=([^&]+)").find(flow.authorizeUrl)!!.groupValues[1]
                val future = exec.submit<GoogleOAuth.TokenResponse> { flow.awaitToken() }

                // Une requête /favicon.ico ne doit pas interrompre l'attente du /callback
                val fav = URL("http://127.0.0.1:${flow.port}/favicon.ico").openConnection() as HttpURLConnection
                assertEquals(404, fav.responseCode)
                fav.disconnect()

                val cb = URL("http://127.0.0.1:${flow.port}/callback?code=auth-code-99&state=$state").openConnection() as HttpURLConnection
                assertEquals(200, cb.responseCode)
                cb.inputStream.use { it.readBytes() }
                cb.disconnect()

                val tok = future.get(5, TimeUnit.SECONDS)
                assertEquals("acc-123", tok.accessToken)
                assertEquals("ref-456", tok.refreshToken)
                assertEquals("authorization_code", receivedParams["grant_type"])
                assertEquals("auth-code-99", receivedParams["code"])
                assertEquals("cid-test", receivedParams["client_id"])
                assertEquals("csec-test", receivedParams["client_secret"])
                assertTrue(!receivedParams["code_verifier"].isNullOrEmpty())
            }
        } finally {
            exec.shutdownNow()
            tokenServer.stop(0)
        }
    }

    @Test fun `refreshAccessToken renouvelle ou leve AUTH sur invalid_grant`() {
        var nextStatus = 200
        var nextBody = """{"access_token":"acc-new","expires_in":3600}"""
        val tokenServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
            createContext("/token") { ex ->
                val resp = nextBody.toByteArray()
                ex.sendResponseHeaders(nextStatus, resp.size.toLong())
                ex.responseBody.use { it.write(resp) }
            }
            start()
        }
        try {
            val endpoint = "http://127.0.0.1:${tokenServer.address.port}/token"
            val ok = GoogleOAuth.refreshAccessToken("cid", "csec", "ref-1", tokenEndpoint = endpoint)
            assertEquals("acc-new", ok.accessToken)

            nextStatus = 400
            nextBody = """{"error":"invalid_grant","error_description":"Token has been expired or revoked."}"""
            val err = try {
                GoogleOAuth.refreshAccessToken("cid", "csec", "ref-1", tokenEndpoint = endpoint)
                null
            } catch (e: DriveException) { e }
            assertEquals(DriveException.Kind.AUTH, err?.kind)
            assertTrue(err?.reason?.contains("invalid_grant") == true)
        } finally {
            tokenServer.stop(0)
        }
    }
}
