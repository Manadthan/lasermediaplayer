package io.github.pierrebog.lasermediaplayer.ext

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.manadthan.lmpplus.library.DiscCopyFlow
import io.github.manadthan.lmpplus.update.PlusRelease
import io.github.manadthan.lmpplus.update.UpdateFlow
import io.github.manadthan.lmpplus.update.UpdateFlow.InstallResult
import io.github.manadthan.lmpplus.update.UpdateFlow.Problem
import io.github.manadthan.lmpplus.update.UpdateFlow.State
import io.github.manadthan.lmpplus.update.UpdateHttp
import io.github.manadthan.lmpplus.update.expectedSha256
import io.github.manadthan.lmpplus.update.newestPlusRelease
import io.github.pierrebog.lasermediaplayer.BuildConfig
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.ui.theme.BodyFamily
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserColors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.days

/**
 * FEAT-017 — mise à jour de Laser Media Player Plus depuis l'accueil, en deux clics : bannière « Version N
 * disponible » (release Plus la plus récente de la CI, [io.github.manadthan.lmpplus.update.PlusReleases]), puis
 * téléchargement, vérification du SHA-256 et installation par-dessus (même clé de signature : données gardées).
 *
 * Vérification : au démarrage puis une fois par jour, tant que « Vérifier les mises à jour » (Options › Avancé,
 * même préférence que l'amont) est activé. La vérification amont (`BuildConfig.UPDATE_CHECK`) reste coupée en Plus.
 */
internal object PlusUpdateHost {
    private const val TAG = "LmpPlus/Update"
    private const val ARM64 = "arm64-v8a"

    val state = mutableStateOf<State>(State.Hidden)

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "LmpPlus-update").apply { isDaemon = true } }
    private val http = UpdateHttp("LaserMediaPlayerPlus/${BuildConfig.VERSION_NAME}")
    private var started = false
    private lateinit var app: Context

    val flow: UpdateFlow by lazy {
        UpdateFlow(Backend, background = { io.execute(it) }, post = { main.post(it) }).also { f ->
            f.listener = { state.value = it }
        }
    }

    /** Lance la boucle de vérification (une seule fois par processus). */
    fun ensureStarted(context: Context) {
        if (started) return
        started = true
        app = context.applicationContext
        /* Q3 : seul l'APK arm64 est publié ; un appareil x86_64 (émulateur) n'a pas de bannière. */
        val abi = Build.SUPPORTED_ABIS.firstOrNull()
        if (abi != ARM64) {
            Log.i(TAG, "FEAT-017: pas de vérification, ABI principale $abi")
            return
        }
        val settings = (app as? LaserApp)?.settings ?: return
        CoroutineScope(SupervisorJob() + Dispatchers.Main).launch {
            settings.checkUpdates.collectLatest { on ->
                if (!on) flow.offer(null)
                while (on) {
                    val newest = withContext(Dispatchers.IO) {
                        runCatching { http.newestPlusRelease(BuildConfig.VERSION_CODE) }
                            .onFailure { Log.d(TAG, "FEAT-017: vérification impossible : $it") }
                    }
                    newest.onSuccess { flow.offer(it) }
                    delay(1.days)
                }
            }
        }
    }

    fun click() = flow.click()

    private object Backend : UpdateFlow.Backend {
        override fun busy(): Boolean {
            val copying = when (DiscCopyHost.screen.value) {
                is DiscCopyFlow.Screen.Preparing, is DiscCopyFlow.Screen.Copying -> true
                else -> false
            }
            return copying || OfflineLibrary.download.value != null
        }

        override fun freeBytes(): Long = dir().usableSpace

        override fun apkFile(release: PlusRelease): File = File(dir(), release.apkName)

        override fun expectedSha256(release: PlusRelease): String? = http.expectedSha256(release)

        override fun download(release: PlusRelease, dest: File, progress: (Long, Long) -> Unit, cancelled: () -> Boolean) =
            http.download(release.apkUrl, dest, progress, cancelled)

        override fun install(release: PlusRelease, apk: File) {
            io.execute {
                val result = runCatching { startInstall(apk) }.getOrElse { e ->
                    Log.w(TAG, "FEAT-017: installation impossible : $e")
                    InstallResult.FAILED
                }
                if (result != null) main.post { flow.onInstallResult(result) }
            }
        }

        override fun log(message: String) { Log.i(TAG, message) }

        private fun dir() = File(app.cacheDir, "update").apply { mkdirs() }
    }

    /**
     * Ouvre l'installation de [apk] par une session [PackageInstaller] (Android 5+) ; null si le résultat viendra
     * par [PlusUpdateReceiver]. Contrôles préalables : même paquet, même certificat (Q5), autorisation « Installer
     * des applis inconnues » (Android 8+, Q4).
     */
    private fun startInstall(apk: File): InstallResult? {
        val pm = app.packageManager
        if (!sameSigner(pm, apk)) return InstallResult.SIGNATURE
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !pm.canRequestPackageInstalls()) {
            Log.i(TAG, "FEAT-017: autorisation « applis inconnues » demandée")
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            main.post { runCatching { app.startActivity(intent) } }
            return InstallResult.PERMISSION_NEEDED
        }
        val installer = pm.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(app.packageName)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("base.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out, 64 * 1024) }
                session.fsync(out)
            }
            var flags = PendingIntent.FLAG_UPDATE_CURRENT
            /* Android 12+ : l'installateur remplit l'intention (statut) → PendingIntent modifiable. */
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) flags = flags or PendingIntent.FLAG_MUTABLE
            val callback = PendingIntent.getBroadcast(app, id, Intent(app, PlusUpdateReceiver::class.java), flags)
            session.commit(callback.intentSender)
        }
        Log.i(TAG, "FEAT-017: session d'installation $id envoyée (${apk.length()} octets)")
        return null
    }

    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    private fun sameSigner(pm: PackageManager, apk: File): Boolean {
        val archive = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_SIGNATURES) ?: run {
            Log.w(TAG, "FEAT-017: APK illisible par le gestionnaire de paquets")
            return false
        }
        if (archive.packageName != app.packageName) {
            Log.w(TAG, "FEAT-017: paquet ${archive.packageName} ≠ ${app.packageName}")
            return false
        }
        val mine = pm.getPackageInfo(app.packageName, PackageManager.GET_SIGNATURES).signatures?.toSet().orEmpty()
        val theirs = archive.signatures?.toSet().orEmpty()
        val same = mine.isNotEmpty() && mine == theirs
        if (!same) Log.w(TAG, "FEAT-017: certificat de l'APK différent de celui de l'appli installée")
        return same
    }

    internal fun onInstallerStatus(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
        Log.i(TAG, "FEAT-017: statut de l'installateur $status ($message)")
        val result = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                if (confirm != null) {
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { Log.w(TAG, "FEAT-017: écran d'installation impossible : $it") }
                        .onSuccess { return }
                }
                InstallResult.FAILED
            }
            PackageInstaller.STATUS_SUCCESS -> InstallResult.SUCCESS
            PackageInstaller.STATUS_FAILURE_ABORTED -> InstallResult.CANCELLED
            PackageInstaller.STATUS_FAILURE_CONFLICT -> InstallResult.SIGNATURE
            else -> InstallResult.FAILED
        }
        main.post { flow.onInstallResult(result) }
    }
}

/** FEAT-017 — reçoit le statut de la session d'installation (intention explicite, non exportée). */
class PlusUpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = PlusUpdateHost.onInstallerStatus(context, intent)
}

/** Texte de la bannière ; [full] faux : forme courte (téléphone en portrait). */
@Composable
private fun bannerText(state: State, full: Boolean): String = when (state) {
    State.Hidden -> ""
    is State.Available ->
        if (full) stringResource(R.string.update_available, state.release.build.toString()) else state.release.build.toString()
    is State.Downloading -> if (full) "Téléchargement ${state.percent} %" else "${state.percent} %"
    is State.Verifying -> "Vérification…"
    is State.Installing -> "Installation…"
    is State.Failed -> when (state.problem) {
        Problem.NETWORK -> "Échec du téléchargement — réessayer"
        Problem.CORRUPT -> "Mise à jour refusée : fichier corrompu"
        Problem.BUSY -> "Copie en cours : mettez à jour à la fin"
        Problem.SPACE -> "Espace insuffisant — réessayer"
        Problem.INSTALL -> "Installation impossible — réessayer"
        Problem.SIGNATURE -> "Mise à jour refusée : signature différente"
        Problem.PERMISSION -> "Autorisez l'installation puis réessayez"
    }
}

/**
 * FEAT-017 — bannière de l'en-tête de l'accueil, même apparence que celle de Laser Media Player (`UpdateButton`) :
 * pilule accentuée, icône téléchargement, focus manette inversé. Clic : télécharger / annuler / réessayer.
 */
@Composable
internal fun PlusUpdateBanner(height: Dp) {
    val context = LocalContext.current
    LaunchedEffect(Unit) { PlusUpdateHost.ensureStarted(context) }
    val state by PlusUpdateHost.state
    if (state == State.Hidden) return
    val tv = height >= 56.dp
    val full = LocalConfiguration.current.screenWidthDp >= 600 || tv
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val focus = remember { FocusRequester() }
    val wantsFocus = (state as? State.Available)?.focus == true || (state as? State.Failed)?.focus == true
    LaunchedEffect(wantsFocus) {
        if (wantsFocus) {
            runCatching { focus.requestFocus() }
            PlusUpdateHost.flow.focusConsumed()
        }
    }
    val shape = RoundedCornerShape(height / 2)
    val text = bannerText(state, full)
    val description = bannerText(state, full = true)
    Row(
        Modifier
            .height(height)
            .focusRequester(focus)
            .clip(shape)
            .background(if (focused) LaserColors.Text else LaserColors.Accent.copy(alpha = 0.12f))
            .border(1.dp, if (focused) Color.Transparent else LaserColors.Accent.copy(alpha = 0.6f), shape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button) {
                PlusUpdateHost.click()
            }
            .semantics { contentDescription = description }
            .padding(start = if (tv) 18.dp else 12.dp, end = if (tv) 22.dp else 14.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(if (tv) 10.dp else 6.dp),
    ) {
        val color = if (focused) LaserColors.Background else LaserColors.Accent
        Icon(painterResource(R.drawable.ic_download), contentDescription = null, tint = color,
             modifier = Modifier.size(if (tv) 22.dp else 20.dp))
        Text(text, color = color, fontFamily = BodyFamily,
             fontSize = if (tv) 18.sp else 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}
