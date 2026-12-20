package io.github.manadthan.lmpplus.stream

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.SecureRandom

/**
 * FEAT-006b — connexion Google OAuth 2.0 par navigateur (RFC 8252 : PKCE S256 + redirection loopback IPv4 `127.0.0.1`),
 * sans Google Play Services : permet la connexion sur tout appareil Android sans GMS certifié (ex. consoles portables,
 * microG). Le jeton d'accès (1 h) et le `refresh_token` ne sont jamais journalisés.
 */
object GoogleOAuth {
    const val AUTH_URL = "https://accounts.google.com/o/oauth2/v2/auth"
    const val TOKEN_URL = "https://oauth2.googleapis.com/token"
    private val LOOPBACK_V4: InetAddress = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1))
    private val json = Json { ignoreUnknownKeys = true }
    private val rng = SecureRandom()

    data class TokenResponse(val accessToken: String, val refreshToken: String?, val expiresInSec: Long)

    /** Génère une paire PKCE (`code_verifier`, `code_challenge` S256) conforme RFC 7636. */
    fun pkce(): Pair<String, String> {
        val raw = ByteArray(32).also { rng.nextBytes(it) }
        val verifier = base64Url(raw)
        val challenge = base64Url(SigV4.sha256(verifier.toByteArray(Charsets.US_ASCII)))
        return verifier to challenge
    }

    fun randomState(): String = base64Url(ByteArray(18).also { rng.nextBytes(it) })

    fun authUrl(
        clientId: String,
        redirectUri: String,
        scope: String,
        codeChallenge: String,
        state: String,
        authEndpoint: String = AUTH_URL,
    ): String {
        val params = listOf(
            "client_id" to clientId.trim(),
            "redirect_uri" to redirectUri,
            "response_type" to "code",
            "scope" to scope,
            "code_challenge" to codeChallenge,
            "code_challenge_method" to "S256",
            "access_type" to "offline",
            "prompt" to "consent",
            "state" to state,
        )
        return authEndpoint + "?" + formEncode(params)
    }

    /**
     * Serveur loopback `http://127.0.0.1:<port>/callback` qui attend le retour du navigateur après l'écran Google,
     * puis échange le code d'autorisation contre un jeton d'accès + `refresh_token`. [close] annule l'attente.
     */
    class LoopbackAuth(
        private val clientId: String,
        private val clientSecret: String = "",
        scope: String = DriveClient.SCOPE,
        private val tokenEndpoint: String = TOKEN_URL,
        authEndpoint: String = AUTH_URL,
        private val timeoutMs: Int = 180_000,
    ) : Closeable {
        private val server = ServerSocket(0, 4, LOOPBACK_V4).apply { soTimeout = timeoutMs }
        private val verifier: String
        private val state: String = randomState()

        val port: Int get() = server.localPort
        val redirectUri: String = "http://127.0.0.1:$port/callback"
        val authorizeUrl: String

        init {
            val (v, challenge) = pkce()
            verifier = v
            authorizeUrl = authUrl(clientId, redirectUri, scope, challenge, state, authEndpoint)
        }

        /** Bloque jusqu'à la redirection du navigateur (ou [close] / expiration) puis échange le code. */
        fun awaitToken(): TokenResponse {
            val code = waitForCode()
            return exchangeCode(clientId, clientSecret, code, redirectUri, verifier, tokenEndpoint)
        }

        private fun waitForCode(): String {
            val deadline = System.currentTimeMillis() + timeoutMs
            while (true) {
                val left = (deadline - System.currentTimeMillis()).toInt()
                if (left <= 0) throw DriveException(DriveException.Kind.AUTH, null, "timeout", "délai de connexion Google dépassé")
                server.soTimeout = left
                val sock = try {
                    server.accept()
                } catch (e: SocketTimeoutException) {
                    throw DriveException(DriveException.Kind.AUTH, null, "timeout", "délai de connexion Google dépassé", e)
                } catch (e: IOException) {
                    throw DriveException(DriveException.Kind.AUTH, null, "12501", "connexion Google annulée", e)
                }
                val result = sock.use { handleCallback(it) }
                if (result != null) return result
            }
        }

        /** Lit une requête sur le loopback ; renvoie le code si c'est `/callback`, null si c'est une requête annexe (favicon). */
        private fun handleCallback(s: Socket): String? {
            s.soTimeout = 5_000
            val reqLine = readRequestLine(BufferedInputStream(s.getInputStream())) ?: return null
            val target = reqLine.split(' ').getOrNull(1) ?: return null
            val path = target.substringBefore('?')
            if (path != "/callback") {
                respondHtml(s, "404 Not Found", "Introuvable")
                return null
            }
            val query = parseQuery(target.substringAfter('?', ""))
            val err = query["error"]
            if (err != null) {
                respondHtml(s, "200 OK", "Connexion annulée ($err). Tu peux revenir à Laser Media Player Plus.")
                val code = if (err == "access_denied") "12501" else err
                throw DriveException(DriveException.Kind.AUTH, null, code, "connexion Google refusée ($err)")
            }
            val code = query["code"]
            if (code.isNullOrEmpty() || query["state"] != state) {
                respondHtml(s, "400 Bad Request", "Réponse OAuth invalide. Réessaie depuis Laser Media Player Plus.")
                throw DriveException(DriveException.Kind.AUTH, null, "state", "réponse OAuth invalide")
            }
            respondHtml(s, "200 OK", "Connexion Google réussie ! Tu peux revenir à Laser Media Player Plus.")
            return code
        }

        override fun close() {
            runCatching { server.close() }
        }
    }

    fun exchangeCode(
        clientId: String,
        clientSecret: String,
        code: String,
        redirectUri: String,
        codeVerifier: String,
        tokenEndpoint: String = TOKEN_URL,
    ): TokenResponse {
        val params = buildList {
            add("grant_type" to "authorization_code")
            add("code" to code)
            add("redirect_uri" to redirectUri)
            add("client_id" to clientId.trim())
            add("code_verifier" to codeVerifier)
            if (clientSecret.isNotBlank()) add("client_secret" to clientSecret.trim())
        }
        return postToken(tokenEndpoint, params)
    }

    fun refreshAccessToken(
        clientId: String,
        clientSecret: String,
        refreshToken: String,
        tokenEndpoint: String = TOKEN_URL,
        /** FEAT-030d (Light) : délai de connexion court + nouveaux essais ; défauts = Plus (15 s, 1 essai). */
        connectTimeoutMs: Int = 15_000,
        connectAttempts: Int = 1,
    ): TokenResponse {
        val params = buildList {
            add("grant_type" to "refresh_token")
            add("refresh_token" to refreshToken)
            add("client_id" to clientId.trim())
            if (clientSecret.isNotBlank()) add("client_secret" to clientSecret.trim())
        }
        return postToken(tokenEndpoint, params, connectTimeoutMs, connectAttempts)
    }

    private fun postToken(tokenEndpoint: String, params: List<Pair<String, String>>, connectTimeoutMs: Int = 15_000,
                          connectAttempts: Int = 1): TokenResponse {
        val body = formEncode(params).toByteArray(Charsets.UTF_8)
        val c = try {
            HttpConnect.open(connectAttempts) {
                (URL(tokenEndpoint).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = connectTimeoutMs
                    readTimeout = 15_000
                    doOutput = true
                    setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    setFixedLengthStreamingMode(body.size)
                }
            }
        } catch (e: IOException) {
            throw networkError(e)
        }
        try {
            try {
                c.outputStream.use { it.write(body) }
            } catch (e: IOException) {
                throw networkError(e)
            }
            val code = try { c.responseCode } catch (e: IOException) { throw networkError(e) }
            val respBytes = runCatching {
                (if (code in 200..299) c.inputStream else c.errorStream)?.use { readUpTo(it, 64 * 1024) }
            }.getOrNull() ?: ByteArray(0)
            val text = respBytes.toString(Charsets.UTF_8)
            val obj = runCatching { json.parseToJsonElement(text).jsonObject }.getOrNull()
            if (code !in 200..299) {
                val err = obj?.get("error")?.jsonPrimitive?.contentOrNull
                val desc = obj?.get("error_description")?.jsonPrimitive?.contentOrNull
                val reason = listOfNotNull(err, desc).joinToString(": ").ifEmpty { "HTTP $code" }
                val kind = if (code == 400 || code == 401 || code == 403) DriveException.Kind.AUTH else DriveException.Kind.OTHER
                throw DriveException(kind, code, reason, "jeton Google refusé ($reason)")
            }
            val access = obj?.get("access_token")?.jsonPrimitive?.contentOrNull
                ?: throw DriveException(DriveException.Kind.AUTH, code, "token", "access_token absent")
            val refresh = obj["refresh_token"]?.jsonPrimitive?.contentOrNull
            val expires = obj["expires_in"]?.jsonPrimitive?.contentOrNull?.toLongOrNull() ?: 3600L
            return TokenResponse(access, refresh, expires)
        } finally {
            c.disconnect()
        }
    }

    private fun networkError(e: IOException) = DriveException(
        DriveException.Kind.NETWORK,
        null,
        null,
        when (e) {
            is UnknownHostException -> "hôte inconnu"
            is SocketTimeoutException -> "pas de réponse"
            else -> e.javaClass.simpleName
        },
        e,
    )

    private fun base64Url(b: ByteArray): String =
        Base64Compat.encode(b).replace('+', '-').replace('/', '_').trimEnd('=')

    private fun formEncode(params: List<Pair<String, String>>): String =
        params.joinToString("&") { (k, v) -> "${URLEncoder.encode(k, "UTF-8")}=${URLEncoder.encode(v, "UTF-8")}" }

    private fun parseQuery(q: String): Map<String, String> =
        q.split('&').filter { it.isNotEmpty() }.associate { part ->
            val i = part.indexOf('=')
            if (i < 0) URLDecoder.decode(part, "UTF-8") to ""
            else URLDecoder.decode(part.substring(0, i), "UTF-8") to URLDecoder.decode(part.substring(i + 1), "UTF-8")
        }

    private fun readRequestLine(input: BufferedInputStream): String? {
        val buf = ByteArrayOutputStream()
        var last = 0
        while (buf.size() < 8192) {
            val c = input.read()
            if (c < 0) break
            buf.write(c)
            if (last == '\r'.code && c == '\n'.code) break
            last = c
        }
        return buf.toByteArray().toString(Charsets.ISO_8859_1).trim().takeIf { it.isNotEmpty() }
    }

    private fun respondHtml(s: Socket, status: String, message: String) {
        val html = "<!doctype html><meta charset=utf-8><meta name=viewport content='width=device-width,initial-scale=1'>" +
            "<body style='font-family:sans-serif;background:#111;color:#eee;padding:2em;text-align:center'>" +
            "<h2>Laser Media Player Plus</h2><p>$message</p></body>"
        val body = html.toByteArray(Charsets.UTF_8)
        val headers = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
            "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n"
        val out = s.getOutputStream()
        out.write(headers.toByteArray(Charsets.ISO_8859_1))
        out.write(body)
        out.flush()
    }
}
