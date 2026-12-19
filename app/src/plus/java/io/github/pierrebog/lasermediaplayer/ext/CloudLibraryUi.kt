package io.github.pierrebog.lasermediaplayer.ext

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextAlign
import io.github.pierrebog.lasermediaplayer.ui.home.CircleIconButton
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import io.github.manadthan.lmpplus.cover.LocalCoverStore
import io.github.manadthan.lmpplus.library.CloudLibrary
import io.github.manadthan.lmpplus.library.CloudLibrary.Problem.Kind
import io.github.manadthan.lmpplus.library.CloudLibrary.Screen
import io.github.manadthan.lmpplus.library.Field
import io.github.manadthan.lmpplus.storage.MediaFolder
import io.github.manadthan.lmpplus.stream.CloudOpener
import io.github.manadthan.lmpplus.stream.CloudPlayback
import io.github.manadthan.lmpplus.stream.S3Config
import io.github.manadthan.lmpplus.library.CloudLibrary.SourceKind
import io.github.manadthan.lmpplus.library.CloudLibrary.Focus
import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.runtime.rememberCoroutineScope
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscImage
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.disc.DiscRow
import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.resume.ResumePoint
import io.github.pierrebog.lasermediaplayer.ui.home.DiscCase
import io.github.pierrebog.lasermediaplayer.ui.home.DiscSpinner
import io.github.pierrebog.lasermediaplayer.ui.home.PhoneMetrics
import io.github.pierrebog.lasermediaplayer.ui.home.PlayButton
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import io.github.pierrebog.lasermediaplayer.ui.home.formatDuration
import io.github.pierrebog.lasermediaplayer.ui.theme.BodyFamily
import io.github.pierrebog.lasermediaplayer.ui.theme.DisplayFamily
import io.github.pierrebog.lasermediaplayer.ui.theme.FocusColors
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserColors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/*
 * FEAT-006a2 — écrans de la bibliothèque cloud (Plus). Toute la logique (écran, focus, messages) est dans
 * CloudLibrary (plus-stream, testée sur JVM) ; ici, seulement l'affichage. Manette : chaque écran donne le focus à
 * l'élément que la logique désigne, Retour = CloudLibrary.back().
 */

/**
 * FEAT-012 — bouton rond « Bibliothèque cloud » de l'en-tête de l'accueil, entre Rafraîchir et Options, lecteur branché
 * ou non (avant : seulement sous « Ouvrir une image ISO », sans lecteur — FEAT-006a2 S1). Il ouvre les écrans de la
 * bibliothèque ; Retour ramène l'accueil avec le focus sur ce bouton (S3).
 */
@Composable
internal fun HeaderExtras(onPlay: (PlaybackRequest) -> Unit, buttonSize: Dp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val library = remember { CloudLibraryHost.get(context) }
    val screen by CloudLibraryHost.screen
    val lastVersion by LocalIsoLibrary.lastPlayedVersion
    val lastPlayed = remember(lastVersion) { LocalIsoLibrary.lastPlayed(context) }
    var quickResumeDialog by remember { mutableStateOf<Triple<LocalIsoLibrary.LastPlayed, PlaybackRequest?, ResumePoint?>?>(null) }
    val focus = remember { FocusRequester() }
    var wasOpen by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { ProgressSyncHost.onHome(context) }   // FEAT-020b : accueil affiché

    PlusUpdateBanner(buttonSize)   // FEAT-017 : « Version N disponible », mise à jour en deux clics

    if (lastPlayed != null) {
        val badge = remember(lastPlayed, lastVersion) {
            LocalIsoLibrary.bookmarkBadge(context, lastPlayed.discId, lastPlayed.title)
        }
        val desc = if (badge != null) "Reprendre ${lastPlayed.title} ($badge)" else "Reprendre ${lastPlayed.title}"
        CircleIconButton(R.drawable.ic_play, desc, buttonSize) {
            scope.launch {
                if (lastPlayed.kind == "CLOUD") {
                    val offline = withContext(Dispatchers.IO) { OfflineLibrary.findByKey(context, lastPlayed.target) }
                    if (offline != null) {
                        val req = withContext(Dispatchers.IO) { DiscImage.request(context, Uri.fromFile(offline.isoFile)) }
                        val pt = req?.let { LocalIsoLibrary.freshResumePoint(context, it) }
                        if (req != null) quickResumeDialog = Triple(lastPlayed, req, pt) else library.start()
                    } else {
                        quickResumeDialog = Triple(lastPlayed, null, null)
                    }
                } else {
                    val req = withContext(Dispatchers.IO) { DiscImage.request(context, Uri.parse(lastPlayed.target)) }
                    val pt = req?.let { LocalIsoLibrary.freshResumePoint(context, it) }
                    if (req != null) quickResumeDialog = Triple(lastPlayed, req, pt)
                    else library.start()
                }
            }
        }
    }

    OpenIsoHeaderButton(onPlay, buttonSize)

    Box(Modifier.focusRequester(focus)) {
        CircleIconButton(R.drawable.ic_library, stringResource(R.string.cloud_library), buttonSize) { library.start() }
    }
    if (screen != Screen.Closed) CloudLibraryDialog(library, screen, onPlay)
    DiscCopyScreens()                  // FEAT-007b : par-dessus l'accueil ou la bibliothèque
    quickResumeDialog?.let { (last, req, pt) ->
        val text = when {
            req != null && pt != null -> LocalIsoLibrary.resumeDialogText(context, last.discId, last.title, pt)
            req != null -> "Lancer « ${last.title} » ?"
            else -> "Ouvrir la bibliothèque pour reprendre « ${last.title} » ?"
        }
        AlertDialog(
            onDismissRequest = { quickResumeDialog = null },
            title = { Text("Reprendre — ${last.title}") },
            text = { Text(text) },
            confirmButton = {
                FocusedTextButton(if (req != null) stringResource(R.string.cloud_resume) else "Ouvrir") {
                    quickResumeDialog = null
                    if (req != null) onPlay(if (pt != null) req.copy(resume = pt) else req)
                    else library.start()
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (req != null && pt != null) {
                        TextButton(onClick = { quickResumeDialog = null; onPlay(req) }) {
                            Text(stringResource(R.string.cloud_from_start))
                        }
                    }
                    TextButton(onClick = { quickResumeDialog = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
    LaunchedEffect(screen == Screen.Closed) {
        if (screen != Screen.Closed) wasOpen = true
        else if (wasOpen) { wasOpen = false; runCatching { focus.requestFocus() } }
    }
}

@Composable
private fun CloudLibraryDialog(library: CloudLibrary, screen: Screen, onPlay: (PlaybackRequest) -> Unit) {
    var localSourceTab by remember { mutableStateOf(false) }
    val inSourceSetup = screen is Screen.Setup || screen is Screen.DriveSetup
    LaunchedEffect(inSourceSetup) { if (!inSourceSetup) localSourceTab = false }
    Dialog(onDismissRequest = { localSourceTab = false; library.back() },
           properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize(), color = LaserColors.Background, contentColor = LaserColors.Text) {
            Box(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 12.dp, vertical = 8.dp)) {
                when (screen) {
                    Screen.Closed -> {}
                    Screen.Loading -> Centered { DiscSpinner(96.dp); Text(stringResource(R.string.cloud_loading), color = LaserColors.Muted) }
                    is Screen.Setup -> if (localSourceTab) {
                        LocalIsoSourceScreen(
                            onSelectCloud = { k -> localSourceTab = false; library.chooseKind(k) },
                            onBack = { localSourceTab = false; library.back() },
                        )
                    } else {
                        SourceScreen(library, screen, onSelectLocal = { localSourceTab = true })
                    }
                    is Screen.DriveSetup -> if (localSourceTab) {
                        LocalIsoSourceScreen(
                            onSelectCloud = { k -> localSourceTab = false; library.chooseKind(k) },
                            onBack = { localSourceTab = false; library.back() },
                        )
                    } else {
                        DriveSourceScreen(library, screen, onSelectLocal = { localSourceTab = true })
                    }
                    is Screen.ChooseSource -> {                                      // FEAT-006b Q3
                        GridBehind(library, onPlay)
                        ChooseSourceDialog(library, screen)
                    }
                    is Screen.Grid -> GridScreen(library, screen, onPlay)
                    is Screen.Failure -> FailureScreen(library, screen, onPlay)
                    is Screen.Opening -> OpeningScreen(library, screen)
                    is Screen.EncryptedNotice -> {
                        GridBehind(library, onPlay)
                        EncryptedDialog(library)
                    }
                    is Screen.Ready -> {
                        GridBehind(library, onPlay)
                        ReadyStep(library, screen, onPlay)
                    }
                }
            }
        }
    }
}

/** La grille reste visible sous un message (chiffré, reprise). */
@Composable
private fun GridBehind(library: CloudLibrary, onPlay: (PlaybackRequest) -> Unit) {
    library.lastGrid?.let { GridScreen(library, it.copy(notice = null), onPlay) }
}

// ---- S2 : écran « Source » --------------------------------------------------------------------------------------

@Composable
private fun SourceScreen(library: CloudLibrary, s: Screen.Setup, onSelectLocal: () -> Unit) {
    val requesters = remember { Field.entries.associateWith { FocusRequester() } }
    val submit = remember { FocusRequester() }
    LaunchedEffect(s.focusField, s.problem) {
        runCatching { (s.focusField?.let(requesters::getValue) ?: submit).requestFocus() }
    }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Title(stringResource(R.string.cloud_source_title))
        SourceTabs(
            current = SourceKind.S3,
            localSelected = false,
            enabled = !s.testing,
            onSelectCloud = { k -> if (k != SourceKind.S3) library.chooseKind(k) },
            onSelectLocal = onSelectLocal,
        )
        Text(stringResource(R.string.cloud_source_hint), color = LaserColors.Muted, fontFamily = BodyFamily, fontSize = 14.sp)
        for (f in Field.entries) {
            if (f == Field.WRITE_KEY_ID)
                Text(stringResource(R.string.cloud_write_hint), color = LaserColors.Muted, fontFamily = BodyFamily, fontSize = 14.sp)
            val label = stringResource(fieldLabel(f)) + if (f.required) "" else " " + stringResource(R.string.cloud_optional)
            val placeholder = when (f) {
                Field.ENDPOINT -> "https://s3.<region>.backblazeb2.com"
                Field.REGION -> s.form.deducedRegion() ?: stringResource(R.string.cloud_region_auto)
                else -> null
            }
            OutlinedTextField(
                value = s.form.value(f),
                onValueChange = { library.edit(f, it) },
                label = { Text(label) },
                placeholder = placeholder?.let { p -> { Text(p, color = LaserColors.Muted) } },
                singleLine = true,
                enabled = !s.testing,
                isError = s.problem?.let { CloudLibrary.fieldOf(it) == f } == true,
                visualTransformation = if (f.secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
                keyboardOptions = KeyboardOptions(
                    keyboardType = when { f == Field.ENDPOINT -> KeyboardType.Uri; f.secret -> KeyboardType.Password; else -> KeyboardType.Ascii },
                    autoCorrectEnabled = false,
                    imeAction = if (f == Field.entries.last()) ImeAction.Done else ImeAction.Next),
                keyboardActions = KeyboardActions(onDone = { library.submit() }),
                colors = OutlinedTextFieldDefaults.colors(
                    focusedTextColor = LaserColors.Text, unfocusedTextColor = LaserColors.Text,
                    focusedBorderColor = LaserColors.Accent, unfocusedBorderColor = LaserColors.Border,
                    focusedLabelColor = LaserColors.Accent, unfocusedLabelColor = LaserColors.Muted),
                modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp).focusRequester(requesters.getValue(f)),
            )
        }
        s.problem?.let { Text(problemText(it), color = LaserColors.Accent, fontFamily = BodyFamily, fontSize = 16.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (s.testing) DiscSpinner(40.dp)
            PlayButton(stringResource(if (s.testing) R.string.cloud_testing else R.string.cloud_test_save), primary = true,
                       metrics = PhoneMetrics, onClick = { library.submit() }, icon = R.drawable.ic_ok,
                       modifier = Modifier.width(300.dp).focusRequester(submit))
            if (library.currentSource != null) {
                PlayButton("Retirer S3", primary = false, metrics = PhoneMetrics,
                           onClick = { library.removeSource() }, icon = R.drawable.ic_settings, modifier = Modifier.width(200.dp))
            }
            PlayButton(stringResource(R.string.cancel), primary = false, metrics = PhoneMetrics,
                       onClick = { library.back() }, icon = R.drawable.ic_chevron_left, modifier = Modifier.width(180.dp))
        }
    }
}

// ---- FEAT-006b : Google Drive & ISO locaux -------------------------------------------------------------------------

/** Onglets de l'écran Source : S3 / Backblaze B2, Google Drive, ISO locaux. */
@Composable
private fun SourceTabs(
    current: SourceKind?,
    localSelected: Boolean,
    enabled: Boolean,
    onSelectCloud: (SourceKind) -> Unit,
    onSelectLocal: () -> Unit,
) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        for (k in SourceKind.entries) {
            PlayButton(stringResource(kindLabel(k)), primary = !localSelected && k == current, metrics = PhoneMetrics,
                       onClick = { if (enabled) onSelectCloud(k) },
                       icon = if (k == SourceKind.DRIVE) R.drawable.ic_download else R.drawable.ic_disc,
                       modifier = Modifier.width(220.dp))
        }
        PlayButton("ISO locaux", primary = localSelected, metrics = PhoneMetrics,
                   onClick = { if (enabled && !localSelected) onSelectLocal() },
                   icon = R.drawable.ic_disc,
                   modifier = Modifier.width(200.dp))
    }
}

/** Onglet ISO locaux dans l'écran Source : choisir ou retirer le dossier d'ISO locaux affiché dans la bibliothèque. */
@Composable
private fun LocalIsoSourceScreen(onSelectCloud: (SourceKind) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val chooseFocus = remember { FocusRequester() }
    var folderUri by remember { mutableStateOf(LocalIsoLibrary.folderUri(context)) }
    val folderName = remember(folderUri) { folderUri?.let { MediaFolder.displayName(context, it) } }
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            LocalIsoLibrary.setFolderUri(context, uri)
            folderUri = uri
        }
    }
    LaunchedEffect(Unit) { runCatching { chooseFocus.requestFocus() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Title(stringResource(R.string.cloud_source_title))
        SourceTabs(
            current = null,
            localSelected = true,
            enabled = true,
            onSelectCloud = onSelectCloud,
            onSelectLocal = {},
        )
        Text(
            "Affiche vos images ISO locales (stockage interne ou carte microSD) avec jaquettes dans la grille de la bibliothèque, même hors-ligne.",
            color = LaserColors.Muted,
            fontFamily = BodyFamily,
            fontSize = 14.sp,
        )
        Text(
            if (folderName != null) "Dossier actuel : $folderName" else "Aucun dossier configuré.",
            color = LaserColors.Text,
            fontFamily = BodyFamily,
            fontSize = 16.sp,
        )
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            PlayButton(
                if (folderUri == null) "Choisir un dossier" else "Changer de dossier",
                primary = true,
                metrics = PhoneMetrics,
                onClick = { pickFolder.launch(folderUri) },
                icon = R.drawable.ic_ok,
                modifier = Modifier.width(280.dp).focusRequester(chooseFocus),
            )
            if (folderUri != null) {
                PlayButton(
                    "Retirer",
                    primary = false,
                    metrics = PhoneMetrics,
                    onClick = {
                        LocalIsoLibrary.setFolderUri(context, null)
                        folderUri = null
                    },
                    icon = R.drawable.ic_settings,
                    modifier = Modifier.width(180.dp),
                )
            }
            PlayButton(
                stringResource(R.string.back),
                primary = false,
                metrics = PhoneMetrics,
                onClick = onBack,
                icon = R.drawable.ic_chevron_left,
                modifier = Modifier.width(180.dp),
            )
        }
    }
}

private fun kindLabel(k: SourceKind) = if (k == SourceKind.DRIVE) R.string.cloud_kind_drive else R.string.cloud_kind_s3

private tailrec fun Context.activity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.activity()
    else -> null
}

/**
 * Connexion Google interactive (Q1) : l'écran de Google s'ouvre si besoin ; connecté → [CloudLibrary.googleConnected]
 * (test du dossier, ou liste relue), sinon → [CloudLibrary.googleSignInFailed] avec le code.
 */
@Composable
private fun rememberGoogleSignIn(library: CloudLibrary, onDone: () -> Unit = {}): () -> Unit {
    val context = LocalContext.current
    val finished by rememberUpdatedState(onDone)
    val done: (String?) -> Unit = { code ->
        finished()
        if (code == null) library.googleConnected() else library.googleSignInFailed(code)
    }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { res ->
        GoogleAccount.onResult(res.resultCode, res.data, done)
    }
    return remember(launcher, library) {
        {
            val activity = context.activity()
            if (activity == null) done("activity")
            else GoogleAccount.signIn(activity, { launcher.launch(IntentSenderRequest.Builder(it).build()) }, done)
        }
    }
}

/** S1 — onglet Google Drive : connexion (navigateur OAuth sans Play Services si ID client renseigné, sinon Play Services) et dossier des ISO. */
@Composable
private fun DriveSourceScreen(library: CloudLibrary, s: Screen.DriveSetup, onSelectLocal: () -> Unit) {
    val submit = remember { FocusRequester() }
    var clientId by remember { mutableStateOf(GoogleAccount.browserClientId()) }
    var clientSecret by remember { mutableStateOf(GoogleAccount.browserClientSecret()) }
    var signingIn by remember { mutableStateOf(false) }
    val busy = s.testing || signingIn
    val signIn = rememberGoogleSignIn(library) { signingIn = false }
    val triggerSignIn = {
        if (!busy) {
            GoogleAccount.setBrowserClient(clientId, clientSecret)
            signingIn = true
            signIn()
        }
    }
    LaunchedEffect(s.problem) { runCatching { submit.requestFocus() } }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Title(stringResource(R.string.cloud_source_title))
        SourceTabs(
            current = SourceKind.DRIVE,
            localSelected = false,
            enabled = !busy,
            onSelectCloud = { k -> if (k != SourceKind.DRIVE) library.chooseKind(k) },
            onSelectLocal = onSelectLocal,
        )
        Text(stringResource(R.string.cloud_drive_hint), color = LaserColors.Muted, fontFamily = BodyFamily, fontSize = 14.sp)
        OutlinedTextField(
            value = s.folder,
            onValueChange = { library.editFolder(it) },
            label = { Text(stringResource(R.string.cloud_field_drive_folder) + " " + stringResource(R.string.cloud_optional)) },
            placeholder = { Text(stringResource(R.string.cloud_drive_folder_placeholder), color = LaserColors.Muted) },
            singleLine = true,
            enabled = !busy,
            isError = s.problem?.kind == Kind.FOLDER_NOT_FOUND,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Next),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = LaserColors.Text, unfocusedTextColor = LaserColors.Text,
                focusedBorderColor = LaserColors.Accent, unfocusedBorderColor = LaserColors.Border,
                focusedLabelColor = LaserColors.Accent, unfocusedLabelColor = LaserColors.Muted),
            modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
        )
        Text(stringResource(R.string.cloud_drive_oauth_hint), color = LaserColors.Muted, fontFamily = BodyFamily, fontSize = 13.sp)
        OutlinedTextField(
            value = clientId,
            onValueChange = { clientId = it },
            label = { Text(stringResource(R.string.cloud_field_drive_client_id) + " " + stringResource(R.string.cloud_optional)) },
            placeholder = { Text("…apps.googleusercontent.com", color = LaserColors.Muted) },
            singleLine = true,
            enabled = !busy,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, autoCorrectEnabled = false, imeAction = ImeAction.Next),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = LaserColors.Text, unfocusedTextColor = LaserColors.Text,
                focusedBorderColor = LaserColors.Accent, unfocusedBorderColor = LaserColors.Border,
                focusedLabelColor = LaserColors.Accent, unfocusedLabelColor = LaserColors.Muted),
            modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
        )
        OutlinedTextField(
            value = clientSecret,
            onValueChange = { clientSecret = it },
            label = { Text(stringResource(R.string.cloud_field_drive_client_secret) + " " + stringResource(R.string.cloud_optional)) },
            singleLine = true,
            enabled = !busy,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { triggerSignIn() }),
            colors = OutlinedTextFieldDefaults.colors(
                focusedTextColor = LaserColors.Text, unfocusedTextColor = LaserColors.Text,
                focusedBorderColor = LaserColors.Accent, unfocusedBorderColor = LaserColors.Border,
                focusedLabelColor = LaserColors.Accent, unfocusedLabelColor = LaserColors.Muted),
            modifier = Modifier.fillMaxWidth().widthIn(max = 720.dp),
        )
        s.problem?.let { Text(problemText(it), color = LaserColors.Accent, fontFamily = BodyFamily, fontSize = 16.sp) }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (busy) DiscSpinner(40.dp)
            PlayButton(stringResource(when {
                           busy -> R.string.cloud_testing
                           s.problem?.kind == Kind.GOOGLE_AUTH -> R.string.cloud_reconnect
                           else -> R.string.cloud_drive_connect
                       }), primary = true, metrics = PhoneMetrics, onClick = triggerSignIn,
                       icon = R.drawable.ic_ok, modifier = Modifier.width(360.dp).focusRequester(submit))
            if (s.saved) PlayButton(stringResource(R.string.cloud_drive_remove), primary = false, metrics = PhoneMetrics,
                                    onClick = { GoogleAccount.cancelSignIn(); library.removeDrive() }, icon = R.drawable.ic_settings, modifier = Modifier.width(280.dp))
            PlayButton(stringResource(R.string.cancel), primary = false, metrics = PhoneMetrics,
                       onClick = { GoogleAccount.cancelSignIn(); signingIn = false; library.back() }, icon = R.drawable.ic_chevron_left, modifier = Modifier.width(200.dp))
        }
    }
}

/** Q3 — ce DVD est sur S3 et sur Drive : choisir d'où le lire (focus sur la dernière source choisie ; Retour : la grille). */
@Composable
private fun ChooseSourceDialog(library: CloudLibrary, c: Screen.ChooseSource) {
    val first = remember { FocusRequester() }
    LaunchedEffect(c) { runCatching { first.requestFocus() } }
    AlertDialog(onDismissRequest = { library.back() },
                title = { Text(c.item.title) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(stringResource(R.string.cloud_choose_source))
                        for (copy in c.item.copies) {
                            PlayButton(stringResource(kindLabel(copy.kind)), primary = copy.kind == c.focusKind, metrics = PhoneMetrics,
                                       onClick = { library.chooseSource(copy.kind) },
                                       icon = if (copy.kind == SourceKind.DRIVE) R.drawable.ic_download else R.drawable.ic_disc,
                                       modifier = Modifier.width(300.dp).then(if (copy.kind == c.focusKind) Modifier.focusRequester(first) else Modifier))
                        }
                    }
                },
                confirmButton = {},
                dismissButton = { TextButton(onClick = { library.back() }) { Text(stringResource(R.string.cancel)) } })
}

private fun fieldLabel(f: Field) = when (f) {
    Field.ENDPOINT -> R.string.cloud_field_endpoint
    Field.REGION -> R.string.cloud_field_region
    Field.BUCKET -> R.string.cloud_field_bucket
    Field.PREFIX -> R.string.cloud_field_prefix
    Field.KEY_ID -> R.string.cloud_field_key_id
    Field.SECRET -> R.string.cloud_field_secret
    Field.WRITE_KEY_ID -> R.string.cloud_field_write_key_id
    Field.WRITE_SECRET -> R.string.cloud_field_write_secret
}

// ---- S3 : grille de jaquettes ------------------------------------------------------------------------------------

private enum class LibraryFilter(val label: String) {
    ALL("Tous"),
    OFFLINE("Hors-ligne"),
    LOCAL("Local"),
    CLOUD("Cloud"),
}

private enum class LibrarySort(val label: String) {
    NATURAL("Tri : Volume"),
    ALPHA("Tri : A–Z"),
    RECENT("Tri : Récents"),
}

@Composable
private fun FilterChip(label: String, selected: Boolean, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Box(
        Modifier.clip(shape)
            .background(when { focused -> LaserColors.Text; selected -> LaserColors.AccentSurface; else -> Color.Transparent })
            .border(1.dp, when { focused -> LaserColors.Text; selected -> LaserColors.Accent; else -> LaserColors.Border }, shape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        FocusColors(focused) {
            Text(label, color = if (selected) LaserColors.Accent else LaserColors.Text,
                 fontFamily = BodyFamily, fontSize = 13.sp,
                 fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
        }
    }
}

@Composable
private fun GridScreen(library: CloudLibrary, g: Screen.Grid, onPlay: (PlaybackRequest) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val state = rememberLazyGridState(initialFirstVisibleItemIndex = g.focusIndex)
    val first = remember { FocusRequester() }
    val focusIndex by rememberUpdatedState(g.focusIndex)
    var localRefresh by remember { mutableStateOf(0) }
    var filter by remember { mutableStateOf(LibraryFilter.ALL) }
    var sort by remember { mutableStateOf(LibrarySort.NATURAL) }
    var searchOpen by remember { mutableStateOf(false) }
    var searchQuery by remember { mutableStateOf("") }
    val offlineVersion by OfflineLibrary.version
    val activeDownload by OfflineLibrary.download
    val queuedKeys by OfflineLibrary.queuedKeys
    val queueCount by OfflineLibrary.queueCount
    val watchedVersion by LocalIsoLibrary.watchedVersion
    val localIsos by produceState<List<LocalIsoItem>>(emptyList(), localRefresh) {
        value = withContext(Dispatchers.IO) { LocalIsoLibrary.list(context) }
    }
    val offlineDiscs by produceState<List<OfflineDisc>>(emptyList(), offlineVersion) {
        value = withContext(Dispatchers.IO) { OfflineLibrary.list(context) }
    }
    val partialDownloads by produceState<List<io.github.manadthan.lmpplus.library.OfflineStore.PartialDownload>>(emptyList(), offlineVersion, activeDownload) {
        value = withContext(Dispatchers.IO) { OfflineLibrary.listPartials(context) }
    }
    val offlineByKey = remember(offlineDiscs) { offlineDiscs.associateBy { it.isoKey } }
    val partialByKey = remember(partialDownloads) { partialDownloads.associateBy { it.isoKey } }
    var pendingLocalResume by remember { mutableStateOf<Triple<PlaybackRequest, ResumePoint, String>?>(null) }
    var offlinePromptForCloud by remember { mutableStateOf<CloudLibrary.Item?>(null) }
    var offlinePromptForDisc by remember { mutableStateOf<OfflineDisc?>(null) }
    fun launchUri(uri: Uri, kind: String) {
        scope.launch {
            val req = withContext(Dispatchers.IO) { DiscImage.request(context, uri) } ?: return@launch
            val point = LocalIsoLibrary.freshResumePoint(context, req)
            if (point != null) {
                pendingLocalResume = Triple(req, point, kind)
            } else {
                LocalIsoLibrary.recordLastPlayed(context, kind, req.disc.title, uri.toString(), req.disc.discId)
                library.back()
                onPlay(req)
            }
        }
    }
    val q = searchQuery.trim().lowercase()
    fun matchesQuery(title: String): Boolean = q.isEmpty() || title.lowercase().contains(q)
    val sortedOffline = remember(offlineDiscs, sort, q, watchedVersion) {
        val base = offlineDiscs.filter { matchesQuery(it.title) }
        when (sort) {
            LibrarySort.NATURAL -> base.sortedBy { LocalIsoLibrary.naturalSortKey(it.title) }
            LibrarySort.ALPHA -> base.sortedBy { it.title.lowercase() }
            LibrarySort.RECENT -> base.sortedByDescending { LocalIsoLibrary.bookmark(context, it.discId, it.title)?.updatedAtMs ?: 0L }
        }
    }
    val sortedLocal = remember(localIsos, sort, q, watchedVersion) {
        val base = localIsos.filter { matchesQuery(it.title) }
        when (sort) {
            LibrarySort.NATURAL -> base.sortedBy { LocalIsoLibrary.naturalSortKey(it.title) }
            LibrarySort.ALPHA -> base.sortedBy { it.title.lowercase() }
            LibrarySort.RECENT -> base.sortedByDescending { LocalIsoLibrary.bookmark(context, null, it.title)?.updatedAtMs ?: 0L }
        }
    }
    val sortedCloud = remember(g.items, sort, q, watchedVersion) {
        val indexed = g.items.mapIndexed { idx, it -> idx to it }.filter { matchesQuery(it.second.title) }
        when (sort) {
            LibrarySort.NATURAL -> indexed.sortedBy { LocalIsoLibrary.naturalSortKey(it.second.title) }
            LibrarySort.ALPHA -> indexed.sortedBy { it.second.title.lowercase() }
            LibrarySort.RECENT -> indexed.sortedByDescending { LocalIsoLibrary.bookmark(context, null, it.second.title)?.updatedAtMs ?: 0L }
        }
    }
    LaunchedEffect(g.items, localIsos.size, offlineDiscs.size) {
        state.scrollToItem(focusIndex)
        // la jaquette n'est composée qu'après le défilement : quelques essais, une image d'écart
        repeat(10) { if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect; delay(32) }
    }
    val focusedCloudItem = g.items.getOrNull(focusIndex)
    val focusedIsOffline = focusedCloudItem != null && offlineByKey.containsKey(focusedCloudItem.iso.key)
    val focusedIsQueued = focusedCloudItem != null && (queuedKeys.contains(focusedCloudItem.iso.key) || activeDownload?.isoKey == focusedCloudItem.iso.key)
    val focusedPartial = focusedCloudItem?.let { partialByKey[it.iso.key] }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // retour à l'accueil à l'écran (tactile) : avant, seulement Retour de la manette ou du système (retour RP6)
            FilterChip("‹ ${stringResource(R.string.back)}", selected = false) { library.back() }
            Title(stringResource(R.string.cloud_library), Modifier.weight(1f))
            if (focusedCloudItem != null) {
                FilterChip(
                    when {
                        focusedIsOffline -> "Hors-ligne ✓"
                        focusedIsQueued -> "En file…"
                        focusedPartial != null -> "Reprendre ${focusedPartial.percent} %"
                        else -> "↓ Télécharger"
                    },
                    selected = focusedIsOffline || focusedIsQueued || focusedPartial != null,
                ) {
                    val existing = offlineByKey[focusedCloudItem.iso.key]
                    if (existing != null) offlinePromptForDisc = existing
                    else offlinePromptForCloud = focusedCloudItem
                }
            }
            CopyDriveDiscButton(Modifier.width(200.dp))   // FEAT-007b (masqué si aucun lecteur USB branché)
            FilterChip("Rafraîchir", selected = false) {
                localRefresh++
                OfflineLibrary.version.intValue++
                library.retry()
            }
            FilterChip("Source", selected = false) { library.editSource() }
        }
        // Barre de filtres, recherche & tri (manette + tactile, défilable horizontalement)
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip("${LibraryFilter.ALL.label} (${offlineDiscs.size + localIsos.size + g.items.size})", filter == LibraryFilter.ALL) {
                filter = LibraryFilter.ALL
            }
            if (offlineDiscs.isNotEmpty()) {
                FilterChip("${LibraryFilter.OFFLINE.label} (${offlineDiscs.size})", filter == LibraryFilter.OFFLINE) {
                    filter = LibraryFilter.OFFLINE
                }
            }
            if (localIsos.isNotEmpty()) {
                FilterChip("${LibraryFilter.LOCAL.label} (${localIsos.size})", filter == LibraryFilter.LOCAL) {
                    filter = LibraryFilter.LOCAL
                }
            }
            FilterChip("${LibraryFilter.CLOUD.label} (${g.items.size})", filter == LibraryFilter.CLOUD) {
                filter = LibraryFilter.CLOUD
            }
            FilterChip(if (searchQuery.isNotBlank()) "Filtre : $searchQuery" else "Rechercher", selected = searchOpen || searchQuery.isNotBlank()) {
                searchOpen = !searchOpen
                if (!searchOpen) searchQuery = ""
            }
            FilterChip(sort.label, selected = sort != LibrarySort.NATURAL) {
                val all = LibrarySort.entries
                sort = all[(all.indexOf(sort) + 1) % all.size]
            }
        }
        if (searchOpen || searchQuery.isNotBlank()) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Rechercher un volume ou un titre (ex. 18, DBZ…)", color = LaserColors.Muted) },
                    singleLine = true,
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = LaserColors.Text, unfocusedTextColor = LaserColors.Text,
                        focusedBorderColor = LaserColors.Accent, unfocusedBorderColor = LaserColors.Border,
                    ),
                    modifier = Modifier.weight(1f),
                )
                if (searchQuery.isNotBlank()) {
                    FilterChip("Effacer", selected = false) { searchQuery = "" }
                }
            }
        }
        activeDownload?.let { dl -> OfflineDownloadBanner(dl, queueCount) }
        val showSourceBadge = offlineDiscs.isNotEmpty() || localIsos.isNotEmpty() || (library.currentDrive != null && library.currentSource != null)
        LazyVerticalGrid(GridCells.Adaptive(180.dp), state = state, modifier = Modifier.weight(1f).fillMaxWidth(),
                         contentPadding = PaddingValues(4.dp),
                         horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (filter == LibraryFilter.ALL || filter == LibraryFilter.OFFLINE) {
                items(sortedOffline, key = { "offline:${it.id}" }) { disc ->
                    OfflineDiscCell(disc, watchedVersion, onClick = { offlinePromptForDisc = disc })
                }
            }
            if (filter == LibraryFilter.ALL || filter == LibraryFilter.LOCAL) {
                items(sortedLocal, key = { "local:${it.uri}" }) { local ->
                    LocalIsoCell(local, watchedVersion, onClick = { launchUri(local.uri, "LOCAL") })
                }
            }
            if (filter == LibraryFilter.ALL || filter == LibraryFilter.CLOUD) {
                items(sortedCloud, key = { (_, it) -> it.iso.key }) { (origIdx, item) ->
                    CoverCell(
                        item,
                        library.currentSource,
                        showSourceBadge,
                        isDownloaded = offlineByKey.containsKey(item.iso.key),
                        isQueued = queuedKeys.contains(item.iso.key) || activeDownload?.isoKey == item.iso.key,
                        partialPercent = partialByKey[item.iso.key]?.percent,
                        watchedVersion = watchedVersion,
                        modifier = Modifier.then(if (origIdx == focusIndex) Modifier.focusRequester(first) else Modifier),
                        onFocus = { library.focused(origIdx) },
                        onClick = {
                            val existing = offlineByKey[item.iso.key]
                            if (existing != null) offlinePromptForDisc = existing
                            else library.open(origIdx)
                        },
                        onLongClick = {
                            library.focused(origIdx)
                            val existing = offlineByKey[item.iso.key]
                            if (existing != null) offlinePromptForDisc = existing
                            else offlinePromptForCloud = item
                        },
                    )
                }
            }
        }
    }
    offlinePromptForCloud?.let { item ->
        val storage = remember(item) { OfflineLibrary.storageSummary(context) }
        val isoSize = CloudMediaHost.formatBytes(item.iso.size)
        val partial = partialByKey[item.iso.key]
        val prog = LocalIsoLibrary.watchedProgress(context, null, item.title)
        val allWatched = prog != null && prog.first >= prog.second
        val busy = activeDownload != null
        AlertDialog(
            onDismissRequest = { offlinePromptForCloud = null },
            title = { Text(item.title) },
            text = {
                val prompt = if (partial != null) {
                    val doneText = CloudMediaHost.formatBytes(partial.bytesDone)
                    "Téléchargement partiel à ${partial.percent} % ($doneText / $isoSize). Reprendre là où il s'est arrêté ?\nEmplacement : $storage."
                } else {
                    (if (busy) "Ajouter ce DVD à la file de téléchargement hors-ligne" else "Télécharger ce DVD pour le lire hors-ligne") +
                        " (ISO $isoSize + FLAC + sous-titres + jaquette) ?\nEmplacement : $storage."
                }
                Text(prompt)
            },
            confirmButton = {
                val confirmLabel = when {
                    partial != null -> if (busy) "Reprendre (file)" else "Reprendre (${partial.percent} %)"
                    busy -> "Ajouter à la file"
                    else -> "Télécharger"
                }
                FocusedTextButton(confirmLabel) {
                    offlinePromptForCloud = null
                    item.copies.firstOrNull()?.let { copy -> OfflineLibrary.startDownload(context, item, copy) }
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (partial != null) {
                        TextButton(onClick = {
                            offlinePromptForCloud = null
                            scope.launch(Dispatchers.IO) { OfflineLibrary.deletePartial(context, partial.id) }
                        }) { Text("Supprimer partiel") }
                    } else {
                        TextButton(onClick = {
                            LocalIsoLibrary.toggleVolumeWatched(context, null, item.title)
                            offlinePromptForCloud = null
                        }) { Text(if (allWatched) "Marquer non vu" else "Marquer vu") }
                    }
                    TextButton(onClick = { offlinePromptForCloud = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
    offlinePromptForDisc?.let { disc ->
        val sizeText = CloudMediaHost.formatBytes(disc.totalBytes)
        val prog = LocalIsoLibrary.watchedProgress(context, disc.discId, disc.title)
        val allWatched = prog != null && prog.first >= prog.second
        val details = buildString {
            append("Stocké hors-ligne ($sizeText")
            if (disc.flacCount > 0) append(" · ${disc.flacCount} FLAC")
            if (disc.subCount > 0) append(" · ${disc.subCount} sous-titres")
            append(").")
        }
        AlertDialog(
            onDismissRequest = { offlinePromptForDisc = null },
            title = { Text(disc.title) },
            text = { Text(details) },
            confirmButton = {
                FocusedTextButton("Lire hors-ligne") {
                    offlinePromptForDisc = null
                    launchUri(Uri.fromFile(disc.isoFile), "OFFLINE")
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        LocalIsoLibrary.toggleVolumeWatched(context, disc.discId, disc.title)
                        offlinePromptForDisc = null
                    }) { Text(if (allWatched) "Non vu" else "Vu ✓") }
                    TextButton(onClick = {
                        offlinePromptForDisc = null
                        scope.launch(Dispatchers.IO) { OfflineLibrary.delete(context, disc.id) }
                    }) { Text("Supprimer ($sizeText)") }
                    TextButton(onClick = { offlinePromptForDisc = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
    pendingLocalResume?.let { (req, point, kind) ->
        AlertDialog(
            onDismissRequest = { pendingLocalResume = null },
            title = { Text(req.disc.title) },
            text = { Text(LocalIsoLibrary.resumeDialogText(context, req.disc.discId, req.disc.title, point)) },
            confirmButton = {
                FocusedTextButton(stringResource(R.string.cloud_resume)) {
                    pendingLocalResume = null
                    req.image?.let { LocalIsoLibrary.recordLastPlayed(context, kind, req.disc.title, it.toString(), req.disc.discId) }
                    library.back()
                    onPlay(req.copy(resume = point))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingLocalResume = null
                    req.image?.let { LocalIsoLibrary.recordLastPlayed(context, kind, req.disc.title, it.toString(), req.disc.discId) }
                    library.back()
                    onPlay(req)
                }) { Text(stringResource(R.string.cloud_from_start)) }
            },
        )
    }
    val signIn = rememberGoogleSignIn(library)
    g.notice?.let { p ->
        if (p.kind == Kind.GOOGLE_AUTH)                                   // FEAT-006b S4 : l'autre source reste affichée
            AlertDialog(onDismissRequest = { library.dismissNotice() },
                        text = { Text(problemText(p)) },
                        confirmButton = { FocusedTextButton(stringResource(R.string.cloud_reconnect)) { signIn() } },
                        dismissButton = { TextButton(onClick = { library.dismissNotice() }) { Text(stringResource(android.R.string.ok)) } })
        else AlertDialog(onDismissRequest = { library.dismissNotice() },
                    text = { Text(problemText(p)) },
                    confirmButton = { FocusedTextButton(stringResource(android.R.string.ok)) { library.dismissNotice() } })
    }
}

/** Barre fine d'avancement « déjà vu » sous une jaquette. */
@Composable
private fun WatchedBar(progress: Pair<Int, Int>) {
    val fraction = (progress.first.toFloat() / progress.second.coerceAtLeast(1).toFloat()).coerceIn(0f, 1f)
    Box(Modifier.width(128.dp).height(3.dp).clip(RoundedCornerShape(2.dp)).background(LaserColors.Track)) {
        Box(Modifier.fillMaxWidth(fraction).height(3.dp).background(LaserColors.Accent))
    }
}

/** Bandeau de progression d'un téléchargement hors-ligne en cours (avec file d'attente ou erreur). */
@Composable
private fun OfflineDownloadBanner(dl: OfflineDownloadState, queueCount: Int) {
    val pct = if (dl.bytesTotal > 0L) ((dl.bytesDone * 100L) / dl.bytesTotal).toInt().coerceIn(0, 100) else 0
    val qSuffix = if (queueCount > 0) " (+$queueCount en attente)" else ""
    val msg = if (dl.error != null) {
        "${dl.title} — erreur : ${dl.error}$qSuffix"
    } else if (dl.bytesTotal > 0L && dl.bytesDone < dl.bytesTotal) {
        "${dl.title} — ${dl.phase} $pct % (${CloudMediaHost.formatBytes(dl.bytesDone)} / ${CloudMediaHost.formatBytes(dl.bytesTotal)})$qSuffix"
    } else {
        "${dl.title} — ${dl.phase}$qSuffix"
    }
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LaserColors.Surface)
            .border(1.dp, LaserColors.Accent, RoundedCornerShape(12.dp)).padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (dl.error == null) DiscSpinner(24.dp)
        Text(msg, Modifier.weight(1f), color = LaserColors.Text, fontFamily = BodyFamily, fontSize = 14.sp,
             maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (dl.error != null) {
            TextButton(onClick = { OfflineLibrary.dismissError() }) { Text(stringResource(android.R.string.ok)) }
        } else {
            TextButton(onClick = { OfflineLibrary.cancelDownload() }) { Text(stringResource(R.string.cancel)) }
            if (queueCount > 0) {
                TextButton(onClick = { OfflineLibrary.cancelAllDownloads() }) { Text("Tout annuler") }
            }
        }
    }
}

/** Badge coche verte en haut à droite de la jaquette lorsque l'ISO est téléchargé hors-ligne. */
@Composable
private fun OfflineCheckBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(26.dp)
            .clip(CircleShape)
            .background(Color(0xFF22C55E))
            .border(1.5.dp, Color(0xCC000000), CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.ic_check),
            contentDescription = "Téléchargé hors-ligne",
            tint = Color.White,
            modifier = Modifier.size(16.dp),
        )
    }
}

/** Une carte de DVD téléchargé hors-ligne (ISO + FLAC + sous-titres + jaquette). */
@Composable
private fun OfflineDiscCell(disc: OfflineDisc, watchedVersion: Int = 0, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    val badge = remember(disc.discId, disc.title) { LocalIsoLibrary.bookmarkBadge(context, disc.discId, disc.title) }
    val progress = remember(disc.discId, disc.title, watchedVersion) { LocalIsoLibrary.watchedProgress(context, disc.discId, disc.title) }
    val info = remember(disc) {
        DiscInfo(
            deviceName = "",
            title = disc.title,
            rows = listOf(DiscRow("dvd://", DiscKind.DVD_VIDEO, PlayMode.MENUS)),
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            discId = disc.discId,
            lookupDone = true,
            localCover = disc.coverFile,
        )
    }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (focused) LaserColors.Text else Color.Transparent)
            .border(2.dp, if (focused) LaserColors.Accent else Color.Transparent, shape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            DiscCase(info, maxWidth)
            OfflineCheckBadge(Modifier.align(Alignment.TopEnd).padding(6.dp))
        }
        progress?.let { WatchedBar(it) }
        FocusColors(focused) {
            Text(disc.title, color = LaserColors.Text, fontFamily = BodyFamily, fontSize = 14.sp,
                 maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            val watchedLabel = progress?.let { if (it.first >= it.second) "Vu ✓" else "${it.first}/${it.second} vus" }
            val sub = listOfNotNull("Hors-ligne", watchedLabel ?: badge ?: CloudMediaHost.formatBytes(disc.totalBytes)).joinToString(" · ")
            Text(sub, color = LaserColors.Accent, fontFamily = BodyFamily, fontSize = 12.sp,
                 maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Une carte d'ISO local dans la grille unifiée (jaquette locale FEAT-002 ou cloud FEAT-014 + marque-page). */
@Composable
private fun LocalIsoCell(item: LocalIsoItem, watchedVersion: Int = 0, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val context = LocalContext.current
    val cover by produceState<File?>(null, item.uri) {
        value = withContext(Dispatchers.IO) { LocalIsoLibrary.findCover(context, item.title) }
    }
    val badge = remember(item.title) { LocalIsoLibrary.bookmarkBadge(context, null, item.title) }
    val progress = remember(item.title, watchedVersion) { LocalIsoLibrary.watchedProgress(context, null, item.title) }
    val disc = remember(item, cover) {
        DiscInfo(
            deviceName = "",
            title = item.title,
            rows = listOf(DiscRow("dvd://", DiscKind.DVD_VIDEO, PlayMode.MENUS)),
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
            lookupDone = true,
            localCover = cover,
        )
    }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (focused) LaserColors.Text else Color.Transparent)
            .border(2.dp, if (focused) LaserColors.Accent else Color.Transparent, shape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            DiscCase(disc, maxWidth)
        }
        progress?.let { WatchedBar(it) }
        FocusColors(focused) {
            Text(item.title, color = LaserColors.Text, fontFamily = BodyFamily, fontSize = 14.sp,
                 maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            val watchedLabel = progress?.let { if (it.first >= it.second) "Vu ✓" else "${it.first}/${it.second} vus" }
            val sub = listOfNotNull("Local", watchedLabel ?: badge).joinToString(" · ")
            Text(sub, color = LaserColors.Accent, fontFamily = BodyFamily, fontSize = 12.sp,
                 maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Une jaquette (S3/Q9) : à côté de l'ISO, sinon dossier FEAT-002, sinon générée ; emplacement générique en attendant. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CoverCell(item: CloudLibrary.Item, source: S3Config?, twoSources: Boolean, isDownloaded: Boolean,
                      isQueued: Boolean = false, partialPercent: Int? = null, watchedVersion: Int = 0, modifier: Modifier,
                      onFocus: () -> Unit, onClick: () -> Unit, onLongClick: () -> Unit = {}) {
    val context = LocalContext.current
    val loaded by produceState<Triple<CloudLibrary.Cover<File>?, String?, Pair<Int, Int>?>?>(null, item, source, watchedVersion) {
        value = withContext(Dispatchers.IO) {
            val lib = CloudLibraryHost
            // FEAT-006b : la jaquette posée à côté de l'ISO sur l'une de ses sources ; l'identité, sur la 1re qui la connaît
            val known = item.copies.firstNotNullOfOrNull { c ->
                lib.storeOf(c.kind)?.let { s -> runCatching { lib.openerOf(s).knownIdentity(c.iso) }.getOrNull() }
            }
            val withCover = item.copies.firstOrNull { it.iso.cover != null }
            val cover = CloudLibrary.chooseCover(item.copy(iso = withCover?.iso ?: item.iso), known,
                beside = { iso -> withCover?.let { c -> lib.storeOf(c.kind)?.fetchCover(iso, lib.coversDir()) } },
                folder = { label, id -> LocalCoverStore.find(context, label, id) ?: label?.let { CloudMediaHost.findCover(context, it, id) } })
            val badge = LocalIsoLibrary.bookmarkBadge(context, known?.second, item.title)
            val prog = LocalIsoLibrary.watchedProgress(context, known?.second, item.title)
            Triple(cover, badge, prog)
        }
    }
    val cover = loaded?.first
    val badge = loaded?.second
    val progress = loaded?.third
    val disc = remember(item, cover) {
        DiscInfo(deviceName = "", title = item.title, rows = listOf(DiscRow("dvd://", DiscKind.DVD_VIDEO, PlayMode.MENUS)),
                 audioTracks = emptyList(), subtitleTracks = emptyList(),
                 lookupDone = cover != null, localCover = cover?.image)
    }
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Column(
        modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (focused) LaserColors.Text else Color.Transparent)
            .border(2.dp, if (focused) LaserColors.Accent else Color.Transparent, shape)
            .onFocusChanged { if (it.isFocused) onFocus() }
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
                onLongClick = onLongClick,
            )
            .padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            DiscCase(disc, maxWidth)
            if (isDownloaded) {
                OfflineCheckBadge(Modifier.align(Alignment.TopEnd).padding(6.dp))
            }
        }
        progress?.let { WatchedBar(it) }
        FocusColors(focused) {
            Text(item.title, color = LaserColors.Text, fontFamily = BodyFamily, fontSize = 14.sp,
                 maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
            val watchedLabel = progress?.let { if (it.first >= it.second) "Vu ✓" else "${it.first}/${it.second} vus" }
            if (twoSources || badge != null || isDownloaded || isQueued || partialPercent != null || watchedLabel != null) {
                val s3 = stringResource(R.string.cloud_short_s3)
                val drive = stringResource(R.string.cloud_short_drive)
                val srcLabel = if (twoSources) item.copies.joinToString(" + ") { if (it.kind == SourceKind.DRIVE) drive else s3 } else null
                val dlLabel = when {
                    isDownloaded -> "Hors-ligne ✓"
                    isQueued -> "En file…"
                    partialPercent != null -> "Partiel $partialPercent %"
                    else -> null
                }
                val sub = listOfNotNull(dlLabel, watchedLabel, srcLabel, badge).joinToString(" · ")
                Text(sub, color = if (isDownloaded || isQueued || partialPercent != null) LaserColors.Accent else LaserColors.Muted, fontFamily = BodyFamily, fontSize = 12.sp,
                     maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// ---- S6 : erreurs --------------------------------------------------------------------------------------------------

@Composable
private fun FailureScreen(library: CloudLibrary, f: Screen.Failure, onPlay: (PlaybackRequest) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val edit = remember { FocusRequester() }
    val reconnect = remember { FocusRequester() }
    val signIn = rememberGoogleSignIn(library)
    val offlineVersion by OfflineLibrary.version
    val offlineDiscs by produceState<List<OfflineDisc>>(emptyList(), offlineVersion) {
        value = withContext(Dispatchers.IO) { OfflineLibrary.list(context) }
    }
    val localIsos by produceState<List<LocalIsoItem>>(emptyList()) {
        value = withContext(Dispatchers.IO) { LocalIsoLibrary.list(context) }
    }
    var pendingLocalResume by remember { mutableStateOf<Pair<PlaybackRequest, ResumePoint>?>(null) }
    var offlinePromptForDisc by remember { mutableStateOf<OfflineDisc?>(null) }
    fun launchUri(uri: Uri) {
        scope.launch {
            val req = withContext(Dispatchers.IO) { DiscImage.request(context, uri) } ?: return@launch
            val point = LocalIsoLibrary.freshResumePoint(context, req)
            if (point != null) pendingLocalResume = req to point
            else { library.back(); onPlay(req) }
        }
    }
    val hasLocalOrOffline = offlineDiscs.isNotEmpty() || localIsos.isNotEmpty()
    LaunchedEffect(f) { runCatching { (if (f.focus == Focus.RECONNECT) reconnect else edit).requestFocus() } }
    Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip("‹ ${stringResource(R.string.back)}", selected = false) { library.back() }
            Text(problemText(f.problem), Modifier.weight(1f), color = LaserColors.Text, fontFamily = BodyFamily,
                 fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (f.problem.kind == Kind.GOOGLE_AUTH) {
                Box(Modifier.focusRequester(reconnect)) {
                    FilterChip(stringResource(R.string.cloud_reconnect), selected = true) { signIn() }
                }
            }
            Box(Modifier.focusRequester(edit)) {
                FilterChip("Source", selected = !hasLocalOrOffline) { library.editSource() }
            }
            FilterChip(stringResource(R.string.cloud_retry), selected = false) { library.retry() }
        }
        if (hasLocalOrOffline) {
            LazyVerticalGrid(GridCells.Adaptive(180.dp), modifier = Modifier.weight(1f).fillMaxWidth(),
                             contentPadding = PaddingValues(4.dp),
                             horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(offlineDiscs, key = { "offline:${it.id}" }) { disc ->
                    OfflineDiscCell(disc, onClick = { offlinePromptForDisc = disc })
                }
                items(localIsos, key = { "local:${it.uri}" }) { local ->
                    LocalIsoCell(local, onClick = { launchUri(local.uri) })
                }
            }
        }
    }
    offlinePromptForDisc?.let { disc ->
        val sizeText = CloudMediaHost.formatBytes(disc.totalBytes)
        AlertDialog(
            onDismissRequest = { offlinePromptForDisc = null },
            title = { Text(disc.title) },
            text = { Text("Stocké hors-ligne ($sizeText).") },
            confirmButton = {
                FocusedTextButton("Lire hors-ligne") {
                    offlinePromptForDisc = null
                    launchUri(Uri.fromFile(disc.isoFile))
                }
            },
            dismissButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = {
                        offlinePromptForDisc = null
                        scope.launch(Dispatchers.IO) { OfflineLibrary.delete(context, disc.id) }
                    }) { Text("Supprimer ($sizeText)") }
                    TextButton(onClick = { offlinePromptForDisc = null }) { Text(stringResource(R.string.cancel)) }
                }
            },
        )
    }
    pendingLocalResume?.let { (req, point) ->
        AlertDialog(
            onDismissRequest = { pendingLocalResume = null },
            title = { Text(req.disc.title) },
            text = { Text(LocalIsoLibrary.resumeDialogText(context, req.disc.discId, req.disc.title, point)) },
            confirmButton = {
                FocusedTextButton(stringResource(R.string.cloud_resume)) {
                    pendingLocalResume = null
                    library.back()
                    onPlay(req.copy(resume = point))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingLocalResume = null
                    library.back()
                    onPlay(req)
                }) { Text(stringResource(R.string.cloud_from_start)) }
            },
        )
    }
}

@Composable
private fun problemText(p: CloudLibrary.Problem): String = when (p.kind) {
    Kind.MISSING_FIELD -> stringResource(R.string.cloud_err_missing, stringResource(fieldLabel(p.field ?: Field.ENDPOINT)))
    Kind.INVALID_FIELD -> stringResource(R.string.cloud_err_invalid, stringResource(fieldLabel(p.field ?: Field.ENDPOINT)))
    Kind.CREDENTIALS -> stringResource(R.string.cloud_err_credentials)
    Kind.WRITE_CREDENTIALS -> stringResource(R.string.cloud_err_write_credentials)
    Kind.BUCKET_NOT_FOUND -> stringResource(R.string.cloud_err_bucket)
    Kind.NETWORK -> stringResource(R.string.cloud_err_network)
    Kind.OTHER -> stringResource(R.string.cloud_err_other, p.code ?: "?")
    Kind.EMPTY -> stringResource(R.string.cloud_err_empty)
    Kind.NOT_DVD -> stringResource(R.string.cloud_err_not_dvd)
    Kind.NETWORK_LOST -> stringResource(R.string.cloud_err_network_lost)
    Kind.CAP_EXCEEDED -> stringResource(if (p.code == "TransactionCapExceeded") R.string.cloud_err_cap_transactions else R.string.cloud_err_cap_download)
    Kind.GOOGLE_AUTH -> when (p.code) {
        "10" -> stringResource(R.string.cloud_err_google_client)            // pas de client OAuth Android pour l'appli
        null, "401", "403", "resolution", "12501" -> stringResource(R.string.cloud_err_google_auth)
        else -> stringResource(R.string.cloud_err_google_auth) + " (" + p.code + ")"
    }
    Kind.DRIVE_QUOTA -> stringResource(R.string.cloud_err_drive_quota)
    Kind.FOLDER_NOT_FOUND -> stringResource(R.string.cloud_err_folder)
}

// ---- S4 : ouverture ---------------------------------------------------------------------------------------------

@Composable
private fun OpeningScreen(library: CloudLibrary, o: Screen.Opening) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(o.sinceMs) { while (true) { now = System.currentTimeMillis(); delay(100) } }
    if (!o.waitShown(now)) return                    // < 1 s : pas d'attente affichée (Retour annule quand même)
    val cancel = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { cancel.requestFocus() } }
    Centered {
        DiscSpinner(112.dp)
        Text(o.item.title, color = LaserColors.Text, fontFamily = DisplayFamily, fontSize = 26.sp)
        Text(stringResource(when (o.step) {
            CloudOpener.Step.INDEXING -> R.string.cloud_step_indexing
            CloudOpener.Step.INDEX_DOWNLOAD -> R.string.cloud_step_index_download
            else -> R.string.cloud_step_preparing
        }), color = LaserColors.Muted, fontFamily = BodyFamily, fontSize = 16.sp)
        PlayButton(stringResource(R.string.cancel), primary = false, metrics = PhoneMetrics,
                   onClick = { library.back() }, icon = R.drawable.ic_chevron_left, modifier = Modifier.width(240.dp).focusRequester(cancel))
    }
}

/** Q8 — ISO chiffré : 1re ouverture longue (libdvdcss cherche les clés), « Continuer » a le focus. */
@Composable
private fun EncryptedDialog(library: CloudLibrary) {
    AlertDialog(onDismissRequest = { library.back() },
                text = { Text(stringResource(R.string.cloud_encrypted)) },
                confirmButton = { FocusedTextButton(stringResource(R.string.cloud_continue)) { library.confirmEncrypted() } },
                dismissButton = { TextButton(onClick = { library.back() }) { Text(stringResource(R.string.cancel)) } })
}

/** S5 — une reprise existe pour ce disque (même `discId` que le disque physique) : la proposer, sinon lire. */
@Composable
private fun ReadyStep(library: CloudLibrary, r: Screen.Ready, onPlay: (PlaybackRequest) -> Unit) {
    val context = LocalContext.current
    val playback = r.opened as CloudPlayback
    val point: ResumePoint? = remember(playback) { CloudImage.resumePoint(context, playback) }
    val play by rememberUpdatedState(onPlay)
    fun go(resume: ResumePoint?) {
        LocalIsoLibrary.recordLastPlayed(context, "CLOUD", r.item.title, r.item.iso.key, playback.discId)
        val request = CloudImage.request(playback, resume)
        library.handedOff()
        play(request)
    }
    if (point == null) { LaunchedEffect(playback) { go(null) }; return }
    var asked by remember { mutableStateOf(true) }
    if (asked) AlertDialog(
        onDismissRequest = { asked = false; runCatching { playback.close() }; library.handedOff() },
        title = { Text(r.item.title) },
        text = { Text(LocalIsoLibrary.resumeDialogText(context, playback.discId, r.item.title, point)) },
        confirmButton = { FocusedTextButton(stringResource(R.string.cloud_resume)) { asked = false; go(point) } },
        dismissButton = { TextButton(onClick = { asked = false; go(null) }) { Text(stringResource(R.string.cloud_from_start)) } },
    )
}

// ---- S7 : réseau perdu pendant la lecture ---------------------------------------------------------------------------

/** « Connexion perdue, nouvel essai… » en haut du lecteur, tant que le réseau ne répond pas. */
@Composable
internal fun RetryBanner() {
    Box(Modifier.fillMaxSize().padding(top = 32.dp), contentAlignment = Alignment.TopCenter) {
        Row(Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xE0101418)).padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DiscSpinner(28.dp)
            Text(stringResource(R.string.cloud_retrying), color = Color.White, fontFamily = BodyFamily, fontSize = 16.sp)
        }
    }
}

/** Préchargement au lancement d'un ISO du cloud (~10 s au plus), par-dessus le lecteur. */
@Composable
internal fun PreloadBanner() {
    Box(Modifier.fillMaxSize().padding(top = 32.dp), contentAlignment = Alignment.TopCenter) {
        Row(Modifier.clip(RoundedCornerShape(12.dp)).background(Color(0xE0101418)).padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            DiscSpinner(28.dp)
            Text(stringResource(R.string.cloud_preloading), color = Color.White, fontFamily = BodyFamily, fontSize = 16.sp)
        }
    }
}

// ---- commun ---------------------------------------------------------------------------------------------------------

@Composable
private fun Title(text: String, modifier: Modifier = Modifier) =
    Text(
        text,
        modifier,
        color = LaserColors.Text,
        fontFamily = DisplayFamily,
        fontSize = 24.sp,
        fontWeight = FontWeight.Normal,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
    )

@Composable
private fun Centered(content: @Composable () -> Unit) =
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally,
           verticalArrangement = Arrangement.spacedBy(16.dp, Alignment.CenterVertically)) { content() }

/** Bouton de dialogue qui prend le focus à l'arrivée (manette). */
@Composable
private fun FocusedTextButton(text: String, onClick: () -> Unit) {
    val r = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { r.requestFocus() } }
    TextButton(onClick = onClick, modifier = Modifier.focusRequester(r)) { Text(text) }
}
