package io.github.pierrebog.lasermediaplayer.ext

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.os.ConfigurationCompat
import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.library.DiscCopyFlow
import io.github.manadthan.lmpplus.library.DiscCopyFlow.Kind
import io.github.manadthan.lmpplus.library.DiscCopyFlow.Screen
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.drive.DriveConnections
import io.github.pierrebog.lasermediaplayer.drive.DriveStatus
import io.github.pierrebog.lasermediaplayer.ui.home.DiscSpinner
import io.github.pierrebog.lasermediaplayer.ui.home.PhoneMetrics
import io.github.pierrebog.lasermediaplayer.ui.home.PlayButton
import io.github.pierrebog.lasermediaplayer.ui.home.formatDuration
import io.github.pierrebog.lasermediaplayer.ui.theme.BodyFamily
import io.github.pierrebog.lasermediaplayer.ui.theme.DisplayFamily
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale

/*
 * FEAT-007b — écrans « Copier ce disque dans la bibliothèque » (Plus). Toute la logique (écran, focus, messages) est
 * dans DiscCopyFlow (plus-stream, testée sur JVM) ; ici, seulement l'affichage. Manette : chaque écran donne le focus à
 * l'élément que la logique désigne ; Retour = DiscCopyFlow.back() (pendant la copie : « Annuler la copie ? », Non).
 */

/**
 * Entrée sous le titre du disque de l'accueil (à côté de l'indication de jaquette FEAT-002) : un DVD-Video dans un
 * lecteur, et une source cloud (S3 ou Google Drive) enregistrée.
 */
@Composable
internal fun CopyDiscEntry(disc: DiscInfo, textSize: TextUnit) {
    if (!disc.copyable || DriveConnections.fd(disc.deviceName) == null) return
    val context = LocalContext.current
    remember { CloudLibraryHost.get(context) }
    val cd = disc.kind == DiscKind.CD_AUDIO
    val hasSource by produceState(false, disc.deviceName, cd) {
        value = withContext(Dispatchers.IO) {
            runCatching { if (cd) CloudLibraryHost.drive() != null else CloudLibraryHost.hasAnySource() }.getOrDefault(false)
        }
    }
    if (!hasSource) return
    val flow = remember { DiscCopyHost.get(context) }
    TextButton(onClick = { flow.start(disc.deviceName, disc.title) }) {
        Text(stringResource(R.string.copy_disc), color = LaserColors.Accent, fontFamily = BodyFamily, fontSize = textSize)
    }
}

/** Disques que Plus sait copier : DVD-Video, et CD audio vers Google Drive (FEAT-060). */
private val DiscInfo.copyable get() = kind == DiscKind.DVD_VIDEO || kind == DiscKind.CD_AUDIO

/** Entrée de la bibliothèque (en-tête de la grille) : le 1er lecteur qui contient un disque à copier. */
@Composable
internal fun CopyDriveDiscButton(modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val drives by (context.applicationContext as LaserApp).drives.drives.collectAsState()
    val disc = drives.firstNotNullOfOrNull { d -> ((d.status as? DriveStatus.Ready)?.disc)?.takeIf { it.copyable } }
        ?: return
    if (disc.kind == DiscKind.CD_AUDIO && remember(disc) { CloudLibraryHost.drive() } == null) return   // CD : Google Drive seulement
    val flow = remember { DiscCopyHost.get(context) }
    PlayButton(stringResource(R.string.copy_drive_disc), primary = false, metrics = PhoneMetrics,
               onClick = { flow.start(disc.deviceName, disc.title) }, icon = R.drawable.ic_download, modifier = modifier)
}

private tailrec fun Context.copyActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.copyActivity()
    else -> null
}

/** Autorisation interactive Google Drive en écriture (`drive`) pour la copie d'un disque. */
@Composable
private fun rememberGoogleWriteSignIn(flow: DiscCopyFlow): () -> Unit {
    val context = LocalContext.current
    val done: (String?) -> Unit = { code -> if (code == null) flow.googleAuthorized() else flow.googleAuthFailed(code) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        GoogleAccount.onResult(res.resultCode, res.data, done, write = true)
    }
    return remember(launcher, flow) {
        {
            val activity = context.copyActivity()
            if (activity == null) done("activity")
            else GoogleAccount.signIn(activity, { launcher.launch(IntentSenderRequest.Builder(it).build()) }, done, write = true)
        }
    }
}

/** Les écrans de copie, par-dessus l'accueil ou la bibliothèque, tant que la copie n'est pas fermée. */
@Composable
internal fun DiscCopyScreens() {
    val context = LocalContext.current
    val screen by DiscCopyHost.screen
    if (screen == Screen.Closed) return
    val flow = remember { DiscCopyHost.get(context) }
    val authorizeDrive = rememberGoogleWriteSignIn(flow)
    Dialog(onDismissRequest = { flow.back() },
           properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = LaserColors.Background, contentColor = LaserColors.Text) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 24.dp, vertical = 16.dp)) {
                when (val s = screen) {
                    Screen.Closed -> {}
                    is Screen.ChooseDestination -> Centered(s.title) {
                        Message(stringResource(R.string.copy_choose_destination))
                        for (dest in s.destinations) {
                            val label = if (dest == CloudLibrary.SourceKind.DRIVE) R.string.cloud_kind_drive else R.string.cloud_kind_s3
                            Button(label, primary = dest == s.focusKind, focus = dest == s.focusKind) { flow.chooseDestination(dest) }
                        }
                        Button(R.string.cancel, primary = false) { flow.back() }
                    }
                    is Screen.Preparing -> Centered(s.title) {
                        DiscSpinner(96.dp)
                        Muted(stringResource(R.string.copy_preparing))
                        Button(R.string.cancel, primary = false, focus = true) { flow.back() }
                    }
                    is Screen.ResumeOffer -> Centered(s.title) {
                        Message(stringResource(R.string.copy_resume_text, s.percent))
                        Button(R.string.copy_resume, primary = true, focus = true) { flow.resume() }
                        Button(R.string.copy_restart, primary = false) { flow.restart() }
                        Button(R.string.cancel, primary = false) { flow.back() }
                    }
                    is Screen.AlreadyCopied -> Centered(s.title) {
                        Message(stringResource(R.string.copy_already))
                        Button(R.string.copy_do_nothing, primary = true, focus = true) { flow.doNothing() }
                        Button(R.string.copy_recopy, primary = false) { flow.recopy() }
                    }
                    is Screen.Copying -> CopyingScreen(flow, s)
                    is Screen.Done -> if (s.audioCd) CdDone(flow, s) else Centered(s.title) {
                        Message(if (s.unreadableSectors > 0) stringResource(R.string.copy_done_unreadable, s.unreadableSectors.toInt())
                                else stringResource(R.string.copy_done))
                        Button(R.string.copy_see_library, primary = true, focus = true) {
                            val key = flow.acknowledge() ?: return@Button
                            CloudLibraryHost.get(context).apply { copied(key); start() }
                        }
                    }
                    is Screen.Failed -> Centered(s.title) {
                        Message(problemText(s.problem))
                        if (s.problem.kind == Kind.GOOGLE_AUTH) {
                            Button(R.string.copy_google_authorize, primary = true, focus = true) { authorizeDrive() }
                            Button(android.R.string.ok, primary = false) { flow.acknowledge() }
                        } else {
                            Button(android.R.string.ok, primary = true, focus = true) { flow.acknowledge() }
                            if (s.problem.kind == Kind.NO_WRITE_KEY || s.problem.kind == Kind.WRITE_DENIED || s.problem.kind == Kind.FOLDER_NOT_FOUND)
                                Button(R.string.cloud_edit_source, primary = false) {
                                    flow.acknowledge()
                                    CloudLibraryHost.get(context).apply { start(); editSource() }
                                }
                        }
                    }
                }
            }
        }
    }
}

/** FEAT-060 — fin de la copie d'un CD : la bibliothèque de Plus ne montre pas les CD, OK ferme l'écran. */
@Composable
private fun CdDone(flow: DiscCopyFlow, s: Screen.Done) = Centered(s.title) {
    Message(if (s.unreadableSectors > 0) stringResource(R.string.copy_cd_done_unreadable, s.unreadableSectors.toInt())
            else stringResource(R.string.copy_cd_done))
    if (s.dataSkipped) Muted(stringResource(R.string.copy_cd_data_skipped))
    Button(android.R.string.ok, primary = true, focus = true) { flow.acknowledge() }
}

@Composable
private fun CopyingScreen(flow: DiscCopyFlow, s: Screen.Copying) {
    // pas de mise en veille pendant une copie de plusieurs dizaines de minutes
    val view = LocalView.current
    DisposableEffect(view) { view.keepScreenOn = true; onDispose { view.keepScreenOn = false } }
    Centered(stringResource(R.string.copy_title)) {
        Muted(s.title)
        s.track?.takeIf { it.first > 0 }?.let { (n, count) -> Muted(stringResource(R.string.copy_cd_track, n, count)) }
        Text(stringResource(R.string.copy_progress, s.percent), color = LaserColors.Text, fontFamily = DisplayFamily, fontSize = 56.sp)
        LinearProgressIndicator(progress = { s.percent / 100f }, color = LaserColors.Accent, trackColor = LaserColors.Border,
                                modifier = Modifier.fillMaxWidth().widthIn(max = 640.dp).height(8.dp))
        val speed = s.bytesPerSecond
        val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0] ?: Locale.ROOT
        Muted(when {
            s.cancelling -> stringResource(R.string.copy_cancelling)
            s.pausing -> stringResource(R.string.copy_pausing)
            s.networkLost -> stringResource(R.string.copy_network_lost)
            speed == null -> stringResource(R.string.copy_measuring)
            else -> stringResource(R.string.copy_speed, String.format(locale, "%.1f", speed / 1e6),
                                   formatDuration(s.remainingMs ?: 0))
        })
        if (s.unreadable > 0) Muted(stringResource(R.string.copy_unreadable, s.unreadable.toInt()))
        if (!s.cancelling && !s.pausing) {
            Button(R.string.copy_pause, primary = false, focus = !s.askCancel && !s.askContinue, icon = R.drawable.ic_pause) { flow.pause() }
            Button(R.string.cancel, primary = false) { flow.askCancel() }
        }
    }
    if (s.askContinue) {
        // FEAT-059 : la copie attend ; Retour ne répond pas (« Arrêter » jette tout ce qui est déjà envoyé)
        val go = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { go.requestFocus() } }
        AlertDialog(onDismissRequest = {},
                    text = { Text(stringResource(R.string.copy_ask_continue, s.percent)) },
                    confirmButton = { TextButton(onClick = { flow.answerContinue(true) }, modifier = Modifier.focusRequester(go)) {
                        Text(stringResource(R.string.copy_continue_anyway)) } },
                    dismissButton = { TextButton(onClick = { flow.answerContinue(false) }) { Text(stringResource(R.string.copy_stop)) } })
    }
    if (s.askCancel) {
        val no = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { no.requestFocus() } }
        AlertDialog(onDismissRequest = { flow.answerCancel(false) },
                    text = { Text(stringResource(R.string.copy_ask_cancel)) },
                    confirmButton = { TextButton(onClick = { flow.answerCancel(false) }, modifier = Modifier.focusRequester(no)) {
                        Text(stringResource(R.string.no)) } },
                    dismissButton = { TextButton(onClick = { flow.answerCancel(true) }) { Text(stringResource(R.string.yes)) } })
    }
}

@Composable
private fun problemText(p: DiscCopyFlow.Problem): String = when (p.kind) {
    Kind.NO_WRITE_KEY -> stringResource(R.string.copy_err_no_write_key)
    Kind.WRITE_DENIED -> stringResource(R.string.copy_err_write_denied)
    Kind.GOOGLE_AUTH -> if (p.code == "10") stringResource(R.string.cloud_err_google_client) else stringResource(R.string.copy_err_google_auth)
    Kind.DRIVE_QUOTA -> stringResource(R.string.copy_err_drive_quota)
    Kind.FOLDER_NOT_FOUND -> stringResource(R.string.cloud_err_folder)
    Kind.NO_SPACE -> stringResource(R.string.copy_err_no_space)
    Kind.CSS_KEY -> stringResource(R.string.copy_err_css_key)
    Kind.UNREADABLE -> stringResource(R.string.copy_err_unreadable)
    Kind.DISC_GONE -> stringResource(R.string.copy_err_disc_gone)
    Kind.NETWORK -> stringResource(R.string.copy_err_network)
    Kind.NOT_DVD -> stringResource(R.string.copy_err_not_dvd)
    Kind.OTHER -> stringResource(R.string.copy_err_other, p.code ?: "?")
}

// ---- commun ---------------------------------------------------------------------------------------------------------

@Composable
private fun Centered(title: String, content: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
           verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) {
        Text(title, color = LaserColors.Text, fontFamily = DisplayFamily, fontSize = 28.sp, textAlign = TextAlign.Center)
        content()
    }

@Composable
private fun Message(text: String) =
    Text(text, color = LaserColors.Text, fontFamily = BodyFamily, fontSize = 20.sp, textAlign = TextAlign.Center,
         modifier = Modifier.widthIn(max = 720.dp))

@Composable
private fun Muted(text: String) = Text(text, color = LaserColors.Muted, fontFamily = BodyFamily, fontSize = 16.sp, textAlign = TextAlign.Center)

/** Bouton d'écran ; [focus] : il prend le focus à l'arrivée (manette). */
@Composable
private fun Button(text: Int, primary: Boolean, focus: Boolean = false, icon: Int? = null, onClick: () -> Unit) {
    val r = remember { FocusRequester() }
    if (focus) LaunchedEffect(Unit) { runCatching { r.requestFocus() } }
    Row {
        PlayButton(stringResource(text), primary = primary, metrics = PhoneMetrics, onClick = onClick,
                   icon = icon ?: if (primary) R.drawable.ic_ok else R.drawable.ic_chevron_left,
                   modifier = Modifier.width(340.dp).focusRequester(r))
    }
}
