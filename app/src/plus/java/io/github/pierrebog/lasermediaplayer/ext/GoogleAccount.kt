package io.github.pierrebog.lasermediaplayer.ext

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.CommonStatusCodes
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import io.github.manadthan.lmpplus.storage.SessionLog
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.GoogleOAuth
import io.github.manadthan.lmpplus.stream.GoogleToken
import io.github.pierrebog.lasermediaplayer.MainActivity
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * FEAT-006b Q1 — le compte Google pour Drive :
 * - si un **ID client OAuth (navigateur)** est renseigné : flux OAuth 2.0 PKCE + redirection loopback `127.0.0.1`
 *   ([GoogleOAuth]), **sans Google Play Services** (marche sur consoles portables sans GMS certifié, microG…). Le
 *   `refresh_token` et le secret client sont chiffrés dans l'Android Keystore (`CloudLibraryHost.KeystoreCipher`) ;
 * - sinon : connexion native Android via Play Services (`AuthorizationClient`).
 *
 * Les jetons d'accès (1 h) restent en mémoire : jamais journalisés ni mis dans une URL (A4).
 */
internal object GoogleAccount : GoogleToken {
    private const val TAG = "LmpPlus/Cloud"
    private const val PREFS = "cloud_library"
    private const val KEY_CLIENT_ID = "cloud_drive_oauth_cid_v1"
    private const val KEY_CLIENT_SECRET = "cloud_drive_oauth_csec_v1"
    private const val KEY_REFRESH_READ = "cloud_drive_oauth_r_v1"
    private const val KEY_REFRESH_WRITE = "cloud_drive_oauth_w_v1"

    private val main = Handler(Looper.getMainLooper())
    @Volatile private var readToken: String? = null
    @Volatile private var writeToken: String? = null
    @Volatile private var activeFlow: GoogleOAuth.LoopbackAuth? = null
    private lateinit var app: Context

    fun init(context: Context) { app = context.applicationContext }

    private fun prefs() = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun putSecret(key: String, plain: String?) {
        val p = prefs().edit()
        if (plain.isNullOrBlank()) p.remove(key)
        else {
            val sealed = CloudLibraryHost.KeystoreCipher.encrypt(plain.trim().toByteArray(Charsets.UTF_8))
            p.putString(key, Base64.encodeToString(sealed, Base64.NO_WRAP))
        }
        p.apply()
    }

    private fun getSecret(key: String): String {
        val raw = prefs().getString(key, null) ?: return ""
        return runCatching {
            val sealed = Base64.decode(raw, Base64.DEFAULT)
            String(CloudLibraryHost.KeystoreCipher.decrypt(sealed), Charsets.UTF_8)
        }.getOrDefault("")
    }

    /** ID client OAuth (navigateur) enregistré, ou vide si mode Play Services. */
    fun browserClientId(): String = getSecret(KEY_CLIENT_ID)

    /** Code secret client OAuth (navigateur) enregistré (facultatif). */
    fun browserClientSecret(): String = getSecret(KEY_CLIENT_SECRET)

    /** Enregistre (chiffrés au Keystore) les identifiants du client OAuth navigateur ; vide = repli Play Services. */
    fun setBrowserClient(clientId: String, clientSecret: String) {
        val prevId = browserClientId()
        val cid = clientId.trim()
        val csec = clientSecret.trim()
        putSecret(KEY_CLIENT_ID, cid.ifEmpty { null })
        putSecret(KEY_CLIENT_SECRET, csec.ifEmpty { null })
        if (cid != prevId) {
            readToken = null
            writeToken = null
            putSecret(KEY_REFRESH_READ, null)
            putSecret(KEY_REFRESH_WRITE, null)
        }
    }

    /** Jeton avec portée écriture (`drive`) pour la copie d'un DVD vers Google Drive. */
    val writer: GoogleToken = object : GoogleToken {
        override fun get(): String = writeToken ?: refresh(write = true)
        override fun refresh(): String = refresh(write = true)
    }

    private fun request(write: Boolean): AuthorizationRequest =
        AuthorizationRequest.builder()
            .setRequestedScopes(listOf(Scope(if (write) DriveClient.SCOPE_WRITE else DriveClient.SCOPE)))
            .build()

    /** Hors du fil principal (lecture seule). */
    override fun get(): String = readToken ?: refresh(write = false)

    /** Hors du fil principal : renouvelle le jeton sans interface (OAuth refresh_token ou Play Services). */
    override fun refresh(): String = refresh(write = false)

    @Synchronized private fun refresh(write: Boolean): String {
        val cid = browserClientId()
        if (cid.isNotEmpty()) return refreshBrowser(cid, browserClientSecret(), write)
        val prev = if (write) writeToken else readToken
        prev?.let { old -> runCatching { @Suppress("DEPRECATION") GoogleAuthUtil.clearToken(app, old) } }
        if (write) writeToken = null else readToken = null
        val r = try {
            Tasks.await(Identity.getAuthorizationClient(app).authorize(request(write)), 30, TimeUnit.SECONDS)
        } catch (e: Exception) {
            val code = errorCode(e)
            Log.w(TAG, "FEAT-006b: Google authorization failed (write=$write, $code)")
            SessionLog.i(app, "Google Drive : échec autorisation ($code)")
            // FEAT-063 : une coupure n'est pas un refus d'accès, la copie doit réessayer
            val kind = if (offline(e)) DriveException.Kind.NETWORK else DriveException.Kind.AUTH
            throw DriveException(kind, null, code, "connexion Google impossible")
        }
        if (r.hasResolution()) throw DriveException(DriveException.Kind.AUTH, null, "resolution", "connexion Google à refaire")
        return accept(r, write)
    }

    private fun refreshBrowser(clientId: String, clientSecret: String, write: Boolean): String {
        if (write) writeToken = null else readToken = null
        val refreshKey = if (write) KEY_REFRESH_WRITE else KEY_REFRESH_READ
        val rt = getSecret(refreshKey).ifEmpty {
            // Un jeton d'écriture (`drive`) couvre aussi la lecture (`drive.readonly`).
            if (!write) getSecret(KEY_REFRESH_WRITE) else ""
        }
        if (rt.isEmpty()) throw DriveException(DriveException.Kind.AUTH, null, "resolution", "connexion Google à refaire")
        val res = try {
            GoogleOAuth.refreshAccessToken(clientId, clientSecret, rt)
        } catch (e: DriveException) {
            Log.w(TAG, "FEAT-006b: Google OAuth refresh failed (write=$write, ${e.reason ?: e.kind})")
            SessionLog.i(app, "Google Drive : échec renouvellement OAuth (${e.reason ?: e.kind})")
            throw e
        }
        if (write) writeToken = res.accessToken else readToken = res.accessToken
        res.refreshToken?.takeIf { it.isNotBlank() }?.let { putSecret(refreshKey, it) }
        Log.i(TAG, "FEAT-006b: Google OAuth access refreshed (write=$write)")
        return res.accessToken
    }

    private fun offline(e: Exception): Boolean {
        val api = (e.cause as? ApiException) ?: (e as? ApiException)
        return e is TimeoutException || api?.statusCode == CommonStatusCodes.NETWORK_ERROR || api?.statusCode == CommonStatusCodes.TIMEOUT
    }

    private fun errorCode(e: Exception): String {
        val api = (e.cause as? ApiException) ?: (e as? ApiException)
        if (api != null) {
            if (api.statusCode == 10) return "10"
            return api.message?.trim()?.takeIf { it.isNotEmpty() } ?: api.statusCode.toString()
        }
        return e.javaClass.simpleName
    }

    private fun accept(r: AuthorizationResult, write: Boolean): String {
        val t = r.accessToken ?: throw DriveException(DriveException.Kind.AUTH, null, null, "pas de jeton Google")
        if (write) writeToken = t else readToken = t
        Log.i(TAG, "FEAT-006b: Google access granted (write=$write)")
        return t
    }

    /** Annule une connexion OAuth par navigateur en cours (ex. appui sur Annuler / Retour). */
    fun cancelSignIn() {
        activeFlow?.close()
        activeFlow = null
    }

    /**
     * Connexion interactive (« Se connecter et enregistrer », « Se reconnecter », « Autoriser Google Drive ») :
     * - si un ID client OAuth (navigateur) est renseigné : ouvre le navigateur système et attend la redirection
     *   `http://127.0.0.1:<port>/callback` (sans Google Play Services) ;
     * - sinon : Play Services `AuthorizationClient`.
     */
    fun signIn(activity: Activity, launch: (android.content.IntentSender) -> Unit, done: (String?) -> Unit, write: Boolean = false) {
        val cid = browserClientId()
        if (cid.isNotEmpty()) {
            signInBrowser(activity, cid, browserClientSecret(), done, write)
            return
        }
        Identity.getAuthorizationClient(activity).authorize(request(write))
            .addOnSuccessListener { r ->
                if (r.hasResolution()) r.pendingIntent?.intentSender?.let(launch) ?: done("resolution")
                else done(runCatching { accept(r, write); null }.getOrElse { "token" })
            }
            .addOnFailureListener { e ->
                val code = errorCode(e)
                Log.w(TAG, "FEAT-006b: Google sign-in failed (write=$write, $code)")
                SessionLog.i(app, "Google Drive : échec connexion ($code)")
                done(code)
            }
    }

    private fun signInBrowser(
        activity: Activity,
        clientId: String,
        clientSecret: String,
        done: (String?) -> Unit,
        write: Boolean,
    ) {
        cancelSignIn()
        val scope = if (write) DriveClient.SCOPE_WRITE else DriveClient.SCOPE
        val flow = try {
            GoogleOAuth.LoopbackAuth(clientId, clientSecret, scope)
        } catch (e: Exception) {
            Log.w(TAG, "FEAT-006b: loopback auth server failed (${e.javaClass.simpleName})")
            done(e.message ?: e.javaClass.simpleName)
            return
        }
        activeFlow = flow
        try {
            activity.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(flow.authorizeUrl)))
        } catch (e: Exception) {
            flow.close()
            activeFlow = null
            Log.w(TAG, "FEAT-006b: cannot open browser for Google sign-in (${e.javaClass.simpleName})")
            SessionLog.i(app, "Google Drive : impossible d'ouvrir le navigateur (${e.javaClass.simpleName})")
            done("navigateur introuvable")
            return
        }
        Thread({
            try {
                flow.use { f ->
                    val res = f.awaitToken()
                    if (write) writeToken = res.accessToken else readToken = res.accessToken
                    val refreshKey = if (write) KEY_REFRESH_WRITE else KEY_REFRESH_READ
                    res.refreshToken?.takeIf { it.isNotBlank() }?.let { putSecret(refreshKey, it) }
                    Log.i(TAG, "FEAT-006b: Google OAuth browser sign-in succeeded (write=$write)")
                    SessionLog.i(app, "Google Drive : connexion navigateur réussie (write=$write)")
                }
                activeFlow = null
                main.post {
                    runCatching {
                        app.startActivity(Intent(app, MainActivity::class.java).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
                        })
                    }
                    done(null)
                }
            } catch (e: DriveException) {
                activeFlow = null
                val reason = e.reason ?: e.kind.name
                Log.w(TAG, "FEAT-006b: Google OAuth browser sign-in failed (write=$write, $reason)")
                SessionLog.i(app, "Google Drive : échec connexion navigateur ($reason)")
                main.post { done(reason) }
            } catch (e: Exception) {
                activeFlow = null
                val reason = e.message ?: e.javaClass.simpleName
                Log.w(TAG, "FEAT-006b: Google OAuth browser sign-in failed (write=$write, $reason)")
                main.post { done(reason) }
            }
        }, "LmpPlus-google-oauth").apply { isDaemon = true }.start()
    }

    /** Résultat de l'écran de Google lancé par [signIn] (mode Play Services). */
    fun onResult(resultCode: Int, data: Intent?, done: (String?) -> Unit, write: Boolean = false) {
        if (resultCode != Activity.RESULT_OK) { done("12501"); return }
        val r = runCatching { Identity.getAuthorizationClient(app).getAuthorizationResultFromIntent(data) }
        r.fold(onSuccess = { done(runCatching { accept(it, write); null }.getOrElse { "token" }) },
               onFailure = { e -> done(errorCode(e as? Exception ?: RuntimeException(e))) })
    }

    /** « Retirer Google Drive » : les jetons (lecture et écriture) sont oubliés. */
    fun forget() {
        cancelSignIn()
        val tokens = listOfNotNull(readToken, writeToken).distinct()
        readToken = null
        writeToken = null
        putSecret(KEY_REFRESH_READ, null)
        putSecret(KEY_REFRESH_WRITE, null)
        if (tokens.isEmpty() || browserClientId().isNotEmpty()) return
        Thread { tokens.forEach { t -> runCatching { @Suppress("DEPRECATION") GoogleAuthUtil.clearToken(app, t) } } }.start()
    }
}
