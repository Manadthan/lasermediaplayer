package io.github.manadthan.lmplight

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.provider.Settings
import io.github.manadthan.lmpplus.update.PlusRelease
import io.github.manadthan.lmpplus.update.PlusReleases
import io.github.manadthan.lmpplus.update.UpdateFlow
import io.github.manadthan.lmpplus.update.UpdateHttp
import io.github.manadthan.lmpplus.update.expectedSha256
import io.github.manadthan.lmpplus.update.newestLightRelease
import java.io.File
import java.util.concurrent.Executor

/**
 * FEAT-032 — pont Android autour de [UpdateFlow] (`plus-stream`) pour la mise à jour en 2 clics de LMP Light.
 * Suit la variante installée (`-debug` si [BuildConfig.DEBUG], sinon release) et vérifie le SHA-256 avant installation.
 */
class LightUpdater(
    private val activity: Activity,
    private val io: Executor,
    private val main: Handler,
    private val busy: () -> Boolean = { false },
) {
    private val http = UpdateHttp()
    private val dir: File get() = UpdateProvider.dir(activity)

    val flow: UpdateFlow = UpdateFlow(
        backend = object : UpdateFlow.Backend {
            override fun busy(): Boolean = this@LightUpdater.busy()
            override fun freeBytes(): Long = dir.usableSpace
            override fun apkFile(release: PlusRelease): File = File(dir, release.apkName)
            override fun expectedSha256(release: PlusRelease): String? = http.expectedSha256(release)
            override fun download(release: PlusRelease, dest: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean) =
                http.download(release.apkUrl, dest, progress, cancelled)
            override fun install(release: PlusRelease, apk: File) = openInstaller(apk)
            override fun log(message: String) = LightLog.i(message.replace("FEAT-017:", "Mise à jour :"))
        },
        background = { r -> io.execute(r) },
        post = { r -> main.post(r) },
    )

    init {
        // Nettoie les anciens APK restés en cache après une mise à jour réussie
        io.execute {
            runCatching {
                dir.listFiles()?.forEach { f ->
                    val b = PlusReleases.lightBuildOf("light-" + f.nameWithoutExtension.removePrefix("LMPLight-"))
                    if (b == null || b <= BuildConfig.VERSION_CODE) f.delete()
                }
            }
        }
    }

    /** Vérifie GitHub en arrière-plan ; appelle [onResult] sur le fil principal (null = déjà à jour, message d'erreur sinon). */
    fun check(onResult: ((PlusRelease?, String?) -> Unit)? = null) {
        io.execute {
            val r = runCatching { http.newestLightRelease(BuildConfig.VERSION_CODE, BuildConfig.DEBUG) }
            main.post {
                r.onSuccess { rel ->
                    flow.offer(rel)
                    if (rel == null) LightLog.i("Mise à jour : déjà à jour (v${BuildConfig.VERSION_CODE})")
                    onResult?.invoke(rel, null)
                }.onFailure { e ->
                    LightLog.w("Mise à jour : vérification impossible (${e.javaClass.simpleName}: ${e.message})")
                    onResult?.invoke(null, e.message ?: e.javaClass.simpleName)
                }
            }
        }
    }

    private fun openInstaller(apk: File) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            LightLog.i("Mise à jour : autorisation « sources inconnues » demandée")
            flow.onInstallResult(UpdateFlow.InstallResult.PERMISSION_NEEDED)
            runCatching {
                activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
            }
            return
        }
        runCatching {
            activity.startActivity(UpdateProvider.installIntent(activity, apk))
        }.onFailure { e ->
            LightLog.e("Mise à jour : installateur impossible", e)
            flow.onInstallResult(UpdateFlow.InstallResult.FAILED)
        }
    }

    companion object {
        /** Libellé affiché sur la bannière d'accueil pour chaque état de [UpdateFlow]. */
        fun label(state: UpdateFlow.State): String? = when (state) {
            UpdateFlow.State.Hidden -> null
            is UpdateFlow.State.Available -> "Mise à jour v${state.release.build} disponible — installer"
            is UpdateFlow.State.Downloading -> "Téléchargement v${state.release.build} : ${state.percent} % (toucher pour annuler)"
            is UpdateFlow.State.Verifying -> "Vérification SHA-256…"
            is UpdateFlow.State.Installing -> "Installation v${state.release.build}… (toucher pour relancer)"
            is UpdateFlow.State.Failed -> when (state.problem) {
                UpdateFlow.Problem.CORRUPT -> "Mise à jour refusée : fichier corrompu — réessayer"
                UpdateFlow.Problem.NETWORK -> "Échec du téléchargement — réessayer"
                UpdateFlow.Problem.BUSY -> "Téléchargement en cours : mettez à jour à la fin"
                UpdateFlow.Problem.SPACE -> "Espace libre insuffisant pour la mise à jour"
                UpdateFlow.Problem.PERMISSION -> "Autorisez les sources inconnues puis touchez ici"
                UpdateFlow.Problem.SIGNATURE -> "Signature incompatible — réinstallation manuelle requise"
                UpdateFlow.Problem.INSTALL -> "Échec de l'installation — réessayer"
            }
        }
    }
}
