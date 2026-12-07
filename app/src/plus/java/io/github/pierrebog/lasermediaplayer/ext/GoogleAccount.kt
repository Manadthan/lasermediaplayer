package io.github.pierrebog.lasermediaplayer.ext

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.android.gms.auth.GoogleAuthUtil
import com.google.android.gms.auth.api.identity.AuthorizationRequest
import com.google.android.gms.auth.api.identity.AuthorizationResult
import com.google.android.gms.auth.api.identity.Identity
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.Scope
import com.google.android.gms.tasks.Tasks
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.GoogleToken
import java.util.concurrent.TimeUnit

/**
 * FEAT-006b Q1 — le compte Google de l'appareil, par la connexion d'Android (Play services, `AuthorizationClient`),
 * portée `drive.readonly`. Le jeton d'accès (1 h) reste en mémoire : jamais enregistré, journalisé ni mis dans une URL
 * (A4). Renouvelé sans interface tant que l'accès est accordé ; sinon [DriveException] AUTH → « Se reconnecter » (S4).
 *
 * Prérequis côté Google Cloud (docs/dbz/README.md, FEAT-006b) : API Drive activée, écran de consentement en mode
 * « test » avec le compte de l'utilisateur, client OAuth « Android » pour l'applicationId et l'empreinte SHA-1 de la clé
 * de signature. Sans lui, la connexion échoue avec le code 10 (DEVELOPER_ERROR), affiché à l'écran.
 */
internal object GoogleAccount : GoogleToken {
    private const val TAG = "LmpPlus/Cloud"
    @Volatile private var readToken: String? = null
    @Volatile private var writeToken: String? = null
    private lateinit var app: Context

    fun init(context: Context) { app = context.applicationContext }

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

    /** Hors du fil principal : le jeton refusé est oublié (chez Play services aussi), un neuf est demandé sans interface. */
    override fun refresh(): String = refresh(write = false)

    @Synchronized private fun refresh(write: Boolean): String {
        val prev = if (write) writeToken else readToken
        prev?.let { old -> runCatching { @Suppress("DEPRECATION") GoogleAuthUtil.clearToken(app, old) } }
        if (write) writeToken = null else readToken = null
        val r = try {
            Tasks.await(Identity.getAuthorizationClient(app).authorize(request(write)), 30, TimeUnit.SECONDS)
        } catch (e: Exception) {
            val code = errorCode(e)
            Log.w(TAG, "FEAT-006b: Google authorization failed (write=$write, $code)")
            io.github.manadthan.lmpplus.storage.SessionLog.i(app, "Google Drive : échec autorisation ($code)")
            throw DriveException(DriveException.Kind.AUTH, null, code, "connexion Google impossible")
        }
        if (r.hasResolution()) throw DriveException(DriveException.Kind.AUTH, null, "resolution", "connexion Google à refaire")
        return accept(r, write)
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

    /**
     * Connexion interactive (« Se connecter et enregistrer », « Se reconnecter », « Autoriser Google Drive ») depuis
     * l'interface : [launch] ouvre l'écran de Google si nécessaire (son résultat revient par [onResult]) ; [done] reçoit
     * null (connecté) ou le code de l'échec (affiché : 10 = client OAuth absent, 12501 = annulé, 7 = réseau).
     */
    fun signIn(activity: Activity, launch: (android.content.IntentSender) -> Unit, done: (String?) -> Unit, write: Boolean = false) {
        Identity.getAuthorizationClient(activity).authorize(request(write))
            .addOnSuccessListener { r ->
                if (r.hasResolution()) r.pendingIntent?.intentSender?.let(launch) ?: done("resolution")
                else done(runCatching { accept(r, write); null }.getOrElse { "token" })
            }
            .addOnFailureListener { e ->
                val code = errorCode(e)
                Log.w(TAG, "FEAT-006b: Google sign-in failed (write=$write, $code)")
                io.github.manadthan.lmpplus.storage.SessionLog.i(app, "Google Drive : échec connexion ($code)")
                done(code)
            }
    }

    /** Résultat de l'écran de Google lancé par [signIn]. */
    fun onResult(resultCode: Int, data: Intent?, done: (String?) -> Unit, write: Boolean = false) {
        if (resultCode != Activity.RESULT_OK) { done("12501"); return }
        val r = runCatching { Identity.getAuthorizationClient(app).getAuthorizationResultFromIntent(data) }
        r.fold(onSuccess = { done(runCatching { accept(it, write); null }.getOrElse { "token" }) },
               onFailure = { e -> done(errorCode(e as? Exception ?: RuntimeException(e))) })
    }

    /** « Retirer Google Drive » : les jetons (lecture et écriture) sont oubliés. */
    fun forget() {
        val tokens = listOfNotNull(readToken, writeToken).distinct()
        readToken = null
        writeToken = null
        if (tokens.isEmpty()) return
        Thread { tokens.forEach { t -> runCatching { @Suppress("DEPRECATION") GoogleAuthUtil.clearToken(app, t) } } }.start()
    }
}
