package io.github.manadthan.lmplight

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import io.github.manadthan.lmplight.core.DriveBrowser
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.GoogleOAuth
import io.github.manadthan.lmpplus.stream.GoogleToken

/**
 * FEAT-030a Q6 — connexion Google par navigateur (`GoogleOAuth` de plus-stream : PKCE + retour sur `127.0.0.1`) avec
 * l'ID client « appli de bureau » du PE, portée `drive.readonly`. Sans Play services. Le jeton d'accès (1 h) reste en
 * mémoire ; le `refresh_token` est chiffré ([Secrets]).
 */
class GoogleAuth(context: Context) : GoogleToken {
    private val app = context.applicationContext
    private val secrets = Secrets(app)
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var access: String? = null
    @Volatile private var expiresAt = 0L
    @Volatile private var refreshedAt = 0L
    @Volatile private var flow: GoogleOAuth.LoopbackAuth? = null

    val clientId: String get() = secrets.get(K_ID)
    val connected: Boolean get() = secrets.get(K_REFRESH).isNotEmpty()
    /** FEAT-033 Q1 — vrai si l'utilisateur a accordé la portée d'écriture Drive (`SCOPE_WRITE`). */
    val hasWriteScope: Boolean get() = secrets.get(K_WRITE) == "1"

    fun setClient(id: String, secret: String) { secrets.put(K_ID, id); secrets.put(K_SECRET, secret) }

    fun forget() { secrets.put(K_REFRESH, null); secrets.put(K_WRITE, null); access = null; expiresAt = 0L; refreshedAt = 0L }

    override fun get(): String = access?.takeIf { SystemClock.elapsedRealtime() < expiresAt } ?: refresh()

    @Synchronized override fun refresh(): String {
        val now = SystemClock.elapsedRealtime()
        // Un autre fil vient déjà de renouveler le jeton : le réutiliser au lieu de relancer OAuth
        access?.takeIf { now < expiresAt && now - refreshedAt < REFRESH_COALESCE_MS }?.let { return it }
        val rt = secrets.get(K_REFRESH)
        if (rt.isEmpty()) throw DriveException(DriveException.Kind.AUTH, null, "signin", "compte Google non connecté")
        val t0 = SystemClock.elapsedRealtime()
        // FEAT-030d correction 1 : connexion 4 s + 1 nouvel essai (au lieu de 15 s : 15,7 s sur Tab S3)
        val r = try {
            GoogleOAuth.refreshAccessToken(secrets.get(K_ID), secrets.get(K_SECRET), rt,
                connectTimeoutMs = DriveBrowser.CONNECT_TIMEOUT_MS, connectAttempts = DriveBrowser.CONNECT_ATTEMPTS)
        } catch (e: DriveException) {
            if (e.kind == DriveException.Kind.AUTH &&
                (e.reason?.contains("invalid_grant", ignoreCase = true) == true ||
                    e.message?.contains("invalid_grant", ignoreCase = true) == true)) {
                LightLog.w("Google : jeton révoqué (invalid_grant), déconnexion locale")
                forget()
            }
            throw e
        }
        r.refreshToken?.takeIf { it.isNotBlank() }?.let { secrets.put(K_REFRESH, it) }
        access = r.accessToken
        refreshedAt = SystemClock.elapsedRealtime()
        expiresAt = t0 + (r.expiresInSec - 60).coerceAtLeast(60) * 1000
        LightLog.i("Google : jeton renouvelé en ${refreshedAt - t0} ms")
        return r.accessToken
    }

    /** Ouvre l'écran Google dans le navigateur ; [done] reçoit null (connecté) ou la cause, sur le fil principal. */
    fun signIn(activity: Activity, writeScope: Boolean = false, done: (String?) -> Unit) {
        flow?.close()
        val scope = if (writeScope) DriveClient.SCOPE_WRITE else DriveClient.SCOPE
        val f = try { GoogleOAuth.LoopbackAuth(secrets.get(K_ID), secrets.get(K_SECRET), scope) } catch (e: Exception) {
            done(e.message ?: e.javaClass.simpleName); return
        }
        flow = f
        try { activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(f.authorizeUrl))) } catch (e: Exception) {
            f.close(); flow = null; done("navigateur introuvable"); return
        }
        LightLog.i("Google : connexion par le navigateur ouverte (${if (writeScope) "drive" else "drive.readonly"})")
        Thread({
            val err: String? = try {
                f.use { val r = it.awaitToken()
                    access = r.accessToken
                    expiresAt = SystemClock.elapsedRealtime() + (r.expiresInSec - 60).coerceAtLeast(60) * 1000
                    r.refreshToken?.takeIf { t -> t.isNotBlank() }?.let { t -> secrets.put(K_REFRESH, t) }
                    secrets.put(K_WRITE, if (writeScope) "1" else "0") }
                LightLog.i("Google : connecté (${if (writeScope) "drive" else "drive.readonly"})")
                null
            } catch (e: DriveException) {
                LightLog.w("Google : échec de la connexion (${e.reason ?: e.kind})"); e.reason ?: e.kind.name
            } catch (e: Exception) {
                LightLog.w("Google : échec de la connexion (${e.javaClass.simpleName})"); e.javaClass.simpleName
            }
            flow = null
            main.post {
                if (err == null) runCatching {
                    app.startActivity(Intent(app, MainActivity::class.java)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                }
                done(err)
            }
        }, "LmpLight-oauth").apply { isDaemon = true }.start()
    }

    companion object {
        private const val K_ID = "client_id"
        private const val K_SECRET = "client_secret"
        private const val K_REFRESH = "refresh_token"
        private const val K_WRITE = "write_scope"
        private const val REFRESH_COALESCE_MS = 10_000L
    }
}
