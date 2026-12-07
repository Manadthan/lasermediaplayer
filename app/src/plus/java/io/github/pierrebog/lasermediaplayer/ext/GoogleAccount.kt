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
    @Volatile private var token: String? = null
    private lateinit var app: Context

    fun init(context: Context) { app = context.applicationContext }

    private fun request(): AuthorizationRequest =
        AuthorizationRequest.builder().setRequestedScopes(listOf(Scope(DriveClient.SCOPE))).build()

    /** Hors du fil principal. */
    override fun get(): String = token ?: refresh()

    /** Hors du fil principal : le jeton refusé est oublié (chez Play services aussi), un neuf est demandé sans interface. */
    @Synchronized override fun refresh(): String {
        token?.let { old -> runCatching { @Suppress("DEPRECATION") GoogleAuthUtil.clearToken(app, old) } }
        token = null
        val r = try {
            Tasks.await(Identity.getAuthorizationClient(app).authorize(request()), 30, TimeUnit.SECONDS)
        } catch (e: Exception) {
            val code = ((e.cause as? ApiException) ?: (e as? ApiException))?.statusCode
            Log.w(TAG, "FEAT-006b: Google authorization failed (${code ?: e.javaClass.simpleName})")
            throw DriveException(DriveException.Kind.AUTH, null, code?.toString(), "connexion Google impossible")
        }
        if (r.hasResolution()) throw DriveException(DriveException.Kind.AUTH, null, "resolution", "connexion Google à refaire")
        return accept(r)
    }

    private fun accept(r: AuthorizationResult): String {
        val t = r.accessToken ?: throw DriveException(DriveException.Kind.AUTH, null, null, "pas de jeton Google")
        token = t
        Log.i(TAG, "FEAT-006b: Google access granted")
        return t
    }

    /**
     * Connexion interactive (« Se connecter et enregistrer », « Se reconnecter ») depuis l'interface : [launch] ouvre
     * l'écran de Google si nécessaire (son résultat revient par [onResult]) ; [done] reçoit null (connecté) ou le code
     * de l'échec (affiché : 10 = client OAuth absent, 12501 = annulé, 7 = réseau).
     */
    fun signIn(activity: Activity, launch: (android.content.IntentSender) -> Unit, done: (String?) -> Unit) {
        Identity.getAuthorizationClient(activity).authorize(request())
            .addOnSuccessListener { r ->
                if (r.hasResolution()) r.pendingIntent?.intentSender?.let(launch) ?: done("resolution")
                else done(runCatching { accept(r); null }.getOrElse { "token" })
            }
            .addOnFailureListener { e ->
                val code = (e as? ApiException)?.statusCode?.toString() ?: e.javaClass.simpleName
                Log.w(TAG, "FEAT-006b: Google sign-in failed ($code)")
                done(code)
            }
    }

    /** Résultat de l'écran de Google lancé par [signIn]. */
    fun onResult(resultCode: Int, data: Intent?, done: (String?) -> Unit) {
        if (resultCode != Activity.RESULT_OK) { done("12501"); return }
        val r = runCatching { Identity.getAuthorizationClient(app).getAuthorizationResultFromIntent(data) }
        r.fold(onSuccess = { done(runCatching { accept(it); null }.getOrElse { "token" }) },
               onFailure = { e -> done((e as? ApiException)?.statusCode?.toString() ?: e.javaClass.simpleName) })
    }

    /** « Retirer Google Drive » : le jeton est oublié. */
    fun forget() {
        val t = token ?: return
        token = null
        Thread { runCatching { @Suppress("DEPRECATION") GoogleAuthUtil.clearToken(app, t) } }.start()
    }
}
