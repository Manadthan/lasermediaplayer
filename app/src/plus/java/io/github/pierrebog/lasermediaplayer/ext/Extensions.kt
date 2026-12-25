package io.github.pierrebog.lasermediaplayer.ext

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import android.content.Context
import android.view.Surface
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface as M3Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Icon
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.window.DialogProperties
import io.github.pierrebog.lasermediaplayer.ui.theme.FocusColors
import io.github.manadthan.lmpplus.session.DVD_ORIGINAL_ID
import io.github.manadthan.lmpplus.cover.LocalCoverStore
import io.github.manadthan.lmpplus.storage.MediaFolder
import androidx.compose.ui.res.stringResource
import io.github.manadthan.lmpplus.storage.SessionLog
import io.github.manadthan.lmpplus.storage.DiagnosticLogs
import android.widget.Toast
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.github.manadthan.lmpplus.storage.UserPrefsStore
import io.github.pierrebog.lasermediaplayer.ui.options.OptionsMetrics
import io.github.pierrebog.lasermediaplayer.ui.options.Rows
import io.github.pierrebog.lasermediaplayer.ui.options.Section
import io.github.pierrebog.lasermediaplayer.ui.options.ValueRow
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserColors
import io.github.manadthan.lmpplus.session.PlusPlaybackController
import io.github.manadthan.lmpplus.session.DiscPlayer
import io.github.manadthan.lmpplus.video.ColorLutMode
import io.github.manadthan.lmpplus.video.CustomVideoProfile
import io.github.manadthan.lmpplus.video.DeinterlaceMode
import io.github.manadthan.lmpplus.video.GamutMode
import io.github.manadthan.lmpplus.video.GlVideoFilterView
import io.github.manadthan.lmpplus.video.UpscaleMode
import io.github.manadthan.lmpplus.video.VideoFilterConfig
import io.github.manadthan.lmpplus.video.VideoFilterPreset
import io.github.manadthan.lmpplus.video.VideoFilterToggles
import io.github.manadthan.lmpplus.video.VideoPrefs
import kotlin.math.roundToInt
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import io.github.pierrebog.lasermediaplayer.ui.player.PillButton

/** Laser Media Player Plus (flavor plus) : la piste FLAC synchronisée des DVD Pony Canyon ; réglages « Avancé ». */
fun playbackExtensions(app: LaserApp): List<PlaybackExtension> =
    listOf(PlusExtension(app), CloudImage.Extension, BackgroundCopyExtension(app), ProgressSyncExtension(app))   // FEAT-020b

/** Options › Avancé : dossier des FLAC et sous-titres, réglages vidéo, piste préférée. */
internal fun optionsSections(): List<@Composable (OptionsMetrics) -> Unit> = listOf { metrics -> PlusOptionsSection(metrics) }

private val DEINT_CHOICES = listOf(
    null to "Comme Laser Media Player",
    DeinterlaceMode.OFF to "Aucun",
    DeinterlaceMode.YADIF to "Yadif",
    DeinterlaceMode.YADIF_2X to "Yadif 2× (60 images/s)",
    DeinterlaceMode.IVTC to "IVTC (télécinéma)",
)

private val TRACK_CHOICES = listOf(
    "fr_vf" to "Français (VF FLAC)",
    "jp_broadcast_tv" to "Japonais Broadcast TV (FLAC)",
    DVD_ORIGINAL_ID to "DVD original (JP)",
)

/** info.txt de l'export : application, appareil, réglages Avancé, dernière lecture. */
private fun advancedInfo(context: Context): String = buildString {
    append(DiagnosticLogs.deviceInfo(context))
    appendLine("GPU : ${SessionLog.gpu(context) ?: "inconnu (aucune lecture avec shader GL)"}")
    val prefs = UserPrefsStore(context); val video = VideoPrefs(context)
    appendLine("filtre de position vidéo : ${if (prefs.videoClockFilter) "activé" else "désactivé"}")
    appendLine("vidéo : ${if (video.lmpDefaults) "comme Laser Media Player" else "désentrelacement ${video.deinterlace}, MPEG-2 logiciel ${video.softwareMpeg2}"}" +
               " · shader GL ${video.glShader} · proportions SMPTE ${video.smpteCrop} · DBZ ${prefs.videoPreset} · autres DVD ${video.genericPreset} · filtres ${video.toggles}")
    appendLine("piste préférée : ${prefs.preferredTrackId} · dossier : ${prefs.flacTreeUri?.let { MediaFolder.displayName(context, it) } ?: "aucun"} · cloud : ${CloudMediaHost.source(context).label}")
    appendLine("dernière lecture : ${SessionLog.summary(context) ?: "aucune"}")
}

/** Bouton « Exporter les journaux » : zip dans Téléchargements/LaserMediaPlayerPlus (Android 10+) et partage. */
@Composable
private fun rememberLogExport(): () -> Unit {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    return {
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { DiagnosticLogs.export(context, advancedInfo(context)) } }
            result.onSuccess { e ->
                Toast.makeText(context, if (e.savedToDownloads) "${e.fileName} : copié dans Téléchargements/LaserMediaPlayerPlus"
                                        else e.fileName, Toast.LENGTH_LONG).show()
                runCatching { context.startActivity(DiagnosticLogs.shareIntent(e).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            }.onFailure { t ->
                SessionLog.e(context, "export des journaux", t)
                Toast.makeText(context, "Export impossible : ${t.message}", Toast.LENGTH_LONG).show()
            }
        }
    }
}

@Composable
private fun PlusOptionsSection(metrics: OptionsMetrics) {
    val context = LocalContext.current
    val prefs = remember { UserPrefsStore(context) }
    var folder by remember { mutableStateOf(prefs.flacTreeUri) }
    var track by remember { mutableStateOf(prefs.preferredTrackId) }
    val video = remember { VideoPrefs(context) }
    /* null = « Comme Laser Media Player ». */
    var deint by remember { mutableStateOf(if (video.lmpDefaults) null else video.deinterlace) }
    var soft by remember { mutableStateOf(video.softwareMpeg2) }
    var gl by remember { mutableStateOf(video.glShader) }
    var smpteCrop by remember { mutableStateOf(video.smpteCrop) }
    var preset by remember { mutableStateOf(prefs.videoPreset) }
    var genericPreset by remember { mutableStateOf(video.genericPreset) }
    var custom by remember { mutableStateOf(video.customProfile) }
    var toggles by remember { mutableStateOf(video.toggles) }
    var clockFilter by remember { mutableStateOf(prefs.videoClockFilter) }
    /* FEAT-015 : copie automatique des DVD dans le cloud pendant la lecture. */
    var autoBgCopy by remember { mutableStateOf(prefs.autoBackgroundCopy) }
    /* Annonces d'avant-menu des ISO cloud (first play du DVD). */
    var discIntros by remember { mutableStateOf(prefs.discIntros) }
    /* FEAT-017 : même préférence que la vérification amont (coupée en Plus), pour la bannière de mise à jour. */
    val appSettings = remember { (context.applicationContext as io.github.pierrebog.lasermediaplayer.LaserApp).settings }
    val checkUpdates by appSettings.checkUpdates.collectAsState()
    /* FEAT-020b : synchro de la progression. */
    var syncOn by remember { mutableStateOf(ProgressSyncHost.isEnabled(context)) }
    val syncStatus by ProgressSyncHost.statusText
    var bgCopyDest by remember { mutableStateOf(prefs.backgroundCopyDestination) }
    var copySubfolder by remember { mutableStateOf(prefs.copySubfolder) }
    var editCopySubfolder by remember { mutableStateOf(false) }
    var cdFolder by remember { mutableStateOf(prefs.cdFolder) }
    var editCdFolder by remember { mutableStateOf(false) }
    /* FEAT-014 : source cloud et sous-dossier pour FLAC, sous-titres et jaquettes. */
    var cloudSource by remember { mutableStateOf(CloudMediaHost.source(context)) }
    var cloudFolder by remember { mutableStateOf(CloudMediaHost.folder(context)) }
    var editCloudFolder by remember { mutableStateOf(false) }
    /* Bibliothèque d'ISO locaux (grille unifiée). */
    var localIsoFolder by remember { mutableStateOf(LocalIsoLibrary.folderUri(context)) }
    val pickLocalIsos = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            runCatching { context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            LocalIsoLibrary.setFolderUri(context, uri)
            localIsoFolder = uri
        }
    }
    val localIsoFolderName = remember(localIsoFolder) {
        localIsoFolder?.let { MediaFolder.displayName(context, it) } ?: "Aucun"
    }
    /* Gestion des caches cloud (ISO + FLAC/médias). */
    val scope = rememberCoroutineScope()
    var isoCacheMaxMb by remember { mutableStateOf(CloudMediaHost.isoCacheMaxMb(context)) }
    var mediaCacheMaxMb by remember { mutableStateOf(CloudMediaHost.mediaCacheMaxMb(context)) }
    var cacheRefresh by remember { mutableStateOf(0) }
    val offlineVersion by OfflineLibrary.version
    var isoCacheUsed by remember { mutableStateOf("…") }
    var mediaCacheUsed by remember { mutableStateOf("…") }
    var offlineUsed by remember { mutableStateOf("…") }
    var partialUsed by remember { mutableStateOf("…") }
    LaunchedEffect(cacheRefresh, offlineVersion) {
        val (isoText, mediaText, offText, partText) = withContext(Dispatchers.IO) {
            val iso = CloudMediaHost.formatBytes(CloudMediaHost.isoCacheBytes(context))
            val mediaBytes = CloudMediaHost.formatBytes(CloudMediaHost.mediaCacheBytes(context))
            val flacs = CloudMediaHost.mediaCacheFlacCount(context)
            val offDiscs = OfflineLibrary.list(context)
            val offBytes = CloudMediaHost.formatBytes(OfflineLibrary.totalBytes(context))
            val off = if (offDiscs.isEmpty()) "Aucun" else "${offDiscs.size} DVD · $offBytes"
            val partials = OfflineLibrary.listPartials(context)
            val partBytes = CloudMediaHost.formatBytes(OfflineLibrary.partialBytes(context))
            val part = if (partials.isEmpty()) "Aucun" else "${partials.size} partiel(s) · $partBytes"
            listOf(iso, if (flacs > 0) "$mediaBytes · $flacs FLAC" else mediaBytes, off, part)
        }
        isoCacheUsed = isoText
        mediaCacheUsed = mediaText
        offlineUsed = offText
        partialUsed = partText
    }
    val exportLogs = rememberLogExport()
    val deintLabel = DEINT_CHOICES.firstOrNull { it.first == deint }?.second ?: "?"
    val updateToggles: (VideoFilterToggles) -> Unit = { next -> toggles = next; video.toggles = next }
    val updateCustom: (CustomVideoProfile) -> Unit = { next -> custom = next; video.customProfile = next }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.flacTreeUri = uri
            folder = uri
        }
    }
    val folderName = remember(folder) {
        folder?.let { MediaFolder.displayName(context, it) } ?: "Aucun"
    }
    /* FEAT-002 : dossier des jaquettes locales. */
    var coverFolder by remember { mutableStateOf(prefs.coverTreeUri) }
    val pickCovers = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.coverTreeUri = uri
            coverFolder = uri
        }
    }
    val coverNone = stringResource(R.string.cover_folder_none)
    val coverInaccessible = stringResource(R.string.cover_folder_inaccessible)
    val coverFolderName = remember(coverFolder) {
        coverFolder?.let { if (LocalCoverStore.inaccessible(context, it)) coverInaccessible
                           else MediaFolder.displayName(context, it) } ?: coverNone
    }
    /* FEAT-024 : Avancé = une ligne par catégorie ; une catégorie ouverte n'affiche que ses réglages. */
    val row: @Composable (AdvancedRow) -> Unit = { r ->
        when (r) {
            AdvancedRow.DEINTERLACE -> ValueRow(r.text, deintLabel, metrics,
                           detail = "Vidéo DVD 480i/576i. « Comme Laser Media Player » : aucun réglage avancé, image identique",
                           onClick = {
                               val i = DEINT_CHOICES.indexOfFirst { it.first == deint }
                               deint = DEINT_CHOICES[(i + 1) % DEINT_CHOICES.size].first
                               deint.let { m -> if (m == null) video.lmpDefaults = true else { video.deinterlace = m; video.lmpDefaults = false } }
                           })
            AdvancedRow.SOFTWARE_MPEG2 -> ValueRow(r.text, if (deint == null && !gl) "Selon Laser Media Player" else if (soft || gl) "Oui" else "Non",
                           metrics, detail = "Nécessaire au désentrelacement de libVLC ; imposé par le shader",
                           onClick = { soft = !soft; video.softwareMpeg2 = soft; video.lmpDefaults = false; deint = video.deinterlace })
            AdvancedRow.GL_SHADER -> ValueRow(r.text, if (gl) "Activé" else "Désactivé", metrics,
                           detail = "Filtres GPU (Anime 90s Léger/Soft/Upscale, TV Series, Personnalisé) sur DBZ et tout autre DVD. Désactivé : image de Laser Media Player",
                           onClick = { gl = !gl; video.glShader = gl })
            AdvancedRow.SMPTE_CROP -> ValueRow(r.text, if (smpteCrop) "Activé" else "Désactivé", metrics,
                           detail = "Rogne les 6 colonnes de bord masquées par les téléviseurs (DVD 720 px) : proportions du master. À la prochaine lecture",
                           onClick = { smpteCrop = !smpteCrop; video.smpteCrop = smpteCrop })
            AdvancedRow.PRESET_DBZ -> ValueRow(r.text, preset.displayName, metrics,
                           detail = "Utilisé pour les DVD Dragon Ball Z ; modifiable à chaud pendant la lecture" +
                               (if (preset == VideoFilterPreset.ANIME_90S_LIGHT) " · Léger : une seule passe GPU, pour les tablettes modestes (Tab S3)" else ""),
                           onClick = {
                               val all = VideoFilterPreset.entries
                               preset = all[(all.indexOf(preset) + 1) % all.size]
                               prefs.videoPreset = preset
                           })
            AdvancedRow.PRESET_GENERIC -> ValueRow(r.text, genericPreset.displayName, metrics,
                           detail = "Utilisé pour tout autre DVD (ex. Spin City, films, séries) ; modifiable à chaud pendant la lecture",
                           onClick = {
                               val all = VideoFilterPreset.entries
                               genericPreset = all[(all.indexOf(genericPreset) + 1) % all.size]
                               video.genericPreset = genericPreset
                           })
            AdvancedRow.CUSTOM_UPSCALE -> ValueRow(r.text, custom.upscaleMode.displayName, metrics,
                           detail = "Utilisé quand le profil « Personnalisé » est choisi",
                           onClick = {
                               val all = UpscaleMode.entries
                               updateCustom(custom.copy(upscaleMode = all[(all.indexOf(custom.upscaleMode) + 1) % all.size]))
                           })
            AdvancedRow.CUSTOM_LUT -> ValueRow(r.text, custom.colorLut.displayName, metrics,
                           detail = "Correction couleur du profil « Personnalisé »",
                           onClick = {
                               val all = ColorLutMode.entries
                               updateCustom(custom.copy(colorLut = all[(all.indexOf(custom.colorLut) + 1) % all.size]))
                           })
            AdvancedRow.CUSTOM_GAMUT -> ValueRow(r.text, custom.gamut.displayName, metrics,
                           detail = "Conversion des primaires SD → sRGB du profil « Personnalisé »",
                           onClick = {
                               val all = GamutMode.entries
                               updateCustom(custom.copy(gamut = all[(all.indexOf(custom.gamut) + 1) % all.size]))
                           })
            AdvancedRow.CUSTOM_CRT -> ValueRow(r.text, if (custom.crtEnabled) "Activé" else "Désactivé", metrics,
                           detail = "Scanlines, masque Aperture Grille et halation dans le profil « Personnalisé »",
                           onClick = { updateCustom(custom.copy(crtEnabled = !custom.crtEnabled)) })
            AdvancedRow.FILTER_UPSCALE -> ValueRow(r.text, if (toggles.upscale) "Activé" else "Désactivé", metrics,
                           detail = "Désactivé : repli en bilinéaire natif",
                           onClick = { updateToggles(toggles.copy(upscale = !toggles.upscale)) })
            AdvancedRow.FILTER_ANTI_RINGING -> ValueRow(r.text, if (toggles.antiRinging) "Activé" else "Désactivé", metrics,
                           detail = "Supprime les halos clairs autour des contours contrastés",
                           onClick = { updateToggles(toggles.copy(antiRinging = !toggles.antiRinging)) })
            AdvancedRow.FILTER_CAS -> ValueRow(r.text, if (toggles.cas) "Activé" else "Désactivé", metrics,
                           detail = "Netteté adaptative sans amplifier le grain",
                           onClick = { updateToggles(toggles.copy(cas = !toggles.cas)) })
            AdvancedRow.FILTER_DEBAND -> ValueRow(r.text, if (toggles.deband) "Activé" else "Désactivé", metrics,
                           detail = "Lisse les marches de couleur MPEG-2 dans les ciels, auras et scènes sombres",
                           onClick = { updateToggles(toggles.copy(deband = !toggles.deband)) })
            AdvancedRow.FILTER_DEBLOCK -> ValueRow(r.text, if (toggles.deblock) "Activé" else "Désactivé", metrics,
                           detail = "Atténue les macroblocs de compression des DVD chargés (séries TV, sitcoms)",
                           onClick = { updateToggles(toggles.copy(deblock = !toggles.deblock)) })
            AdvancedRow.FILTER_CHROMA -> ValueRow(r.text, if (toggles.chromaSharpen) "Activé" else "Désactivé", metrics,
                           detail = "Réduit le débordement des couleurs (rouges/bleus) sur les contours",
                           onClick = { updateToggles(toggles.copy(chromaSharpen = !toggles.chromaSharpen)) })
            AdvancedRow.FILTER_LUT -> ValueRow(r.text, if (toggles.colorLut) "Activé" else "Désactivé", metrics,
                           detail = "Correction Dragon Box Neutral / Broadcast ou profil Cinéma D65",
                           onClick = { updateToggles(toggles.copy(colorLut = !toggles.colorLut)) })
            AdvancedRow.FILTER_GAMUT -> ValueRow(r.text, if (toggles.gamut) "Activé" else "Désactivé", metrics,
                           detail = "Corrige les primaires NTSC (SMPTE-C) et PAL (EBU) sur dalle AMOLED",
                           onClick = { updateToggles(toggles.copy(gamut = !toggles.gamut)) })
            AdvancedRow.FILTER_OVERSCAN -> ValueRow(r.text, if (toggles.overscan) "Activé" else "Désactivé", metrics,
                           detail = "Masque les bords vidéo sales (toujours désactivé dans les menus DVD)",
                           onClick = { updateToggles(toggles.copy(overscan = !toggles.overscan)) })
            AdvancedRow.FILTER_CRT -> ValueRow(r.text, if (toggles.crt) "Activé" else "Désactivé", metrics,
                           detail = "Scanlines, masque Aperture Grille et halation (preset CRT 90s)",
                           onClick = { updateToggles(toggles.copy(crt = !toggles.crt)) })
            AdvancedRow.FLAC_FOLDER -> ValueRow(r.text, folderName, metrics, onClick = { pick.launch(folder) })
            AdvancedRow.COVER_FOLDER -> ValueRow(stringResource(R.string.cover_folder), coverFolderName, metrics,
                           detail = stringResource(R.string.cover_folder_detail),
                           onClick = { pickCovers.launch(coverFolder) })
            AdvancedRow.LOCAL_ISO_FOLDER -> ValueRow(r.text, localIsoFolderName, metrics,
                           detail = "Affiche vos ISO locaux avec jaquettes dans la grille de la bibliothèque (même hors-ligne)",
                           onClick = { pickLocalIsos.launch(localIsoFolder) })
            AdvancedRow.CLOUD_SOURCE -> ValueRow(r.text, cloudSource.label, metrics,
                           detail = "FLAC, sous-titres et jaquettes sur S3 ou Google Drive (utilisés même avec un ISO local ou un disque physique ; le local reste prioritaire)",
                           onClick = {
                               val all = CloudMediaHost.Source.entries
                               cloudSource = all[(all.indexOf(cloudSource) + 1) % all.size]
                               CloudMediaHost.setSource(context, cloudSource)
                           })
            AdvancedRow.CLOUD_FOLDER -> ValueRow(r.text,
                           if (cloudSource == CloudMediaHost.Source.NONE) "Désactivé" else cloudFolder.ifBlank { "Racine de la source" },
                           metrics,
                           detail = "Sous-dossier ou préfixe dans la source cloud choisie (ex. Flac) ; laisser vide pour la racine",
                           onClick = { if (cloudSource != CloudMediaHost.Source.NONE) editCloudFolder = true })
            AdvancedRow.ISO_CACHE_MAX -> ValueRow(r.text, CloudMediaHost.formatMaxMb(isoCacheMaxMb), metrics,
                           detail = "Plafond LRU des blocs d'ISO cloud en cache sur l'appareil (appliqué à la prochaine ouverture)",
                           onClick = {
                               val all = CloudMediaHost.ISO_CACHE_CHOICES_MB
                               isoCacheMaxMb = all[(all.indexOf(isoCacheMaxMb) + 1) % all.size]
                               CloudMediaHost.setIsoCacheMaxMb(context, isoCacheMaxMb)
                           })
            AdvancedRow.ISO_CACHE_CLEAR -> ValueRow(r.text, isoCacheUsed, metrics,
                           detail = "Supprime les blocs et index d'ISO cloud en cache local",
                           onClick = {
                               scope.launch {
                                   withContext(Dispatchers.IO) { CloudMediaHost.clearIsoCache(context) }
                                   cacheRefresh++
                                   Toast.makeText(context, "Cache ISO vidé", Toast.LENGTH_SHORT).show()
                               }
                           })
            AdvancedRow.MEDIA_CACHE_MAX -> ValueRow(r.text, CloudMediaHost.formatMaxMb(mediaCacheMaxMb), metrics,
                           detail = "Plafond LRU des FLAC, sous-titres et jaquettes cloud conservés hors-ligne",
                           onClick = {
                               val all = CloudMediaHost.MEDIA_CACHE_CHOICES_MB
                               mediaCacheMaxMb = all[(all.indexOf(mediaCacheMaxMb) + 1) % all.size]
                               CloudMediaHost.setMediaCacheMaxMb(context, mediaCacheMaxMb)
                           })
            AdvancedRow.MEDIA_CACHE_CLEAR -> ValueRow(r.text, mediaCacheUsed, metrics,
                           detail = "Supprime les FLAC, sous-titres et jaquettes téléchargés depuis le cloud",
                           onClick = {
                               scope.launch {
                                   withContext(Dispatchers.IO) { CloudMediaHost.clearMediaCache(context) }
                                   cacheRefresh++
                                   Toast.makeText(context, "Cache FLAC / médias vidé", Toast.LENGTH_SHORT).show()
                               }
                           })
            AdvancedRow.OFFLINE_LOCATION -> ValueRow(r.text,
                           remember(cacheRefresh, offlineVersion) { OfflineLibrary.storageSummary(context) },
                           metrics,
                           detail = "Stockage interne ou carte microSD amovible pour les volumes téléchargés hors-ligne",
                           onClick = {
                               if (!OfflineLibrary.hasSdCard(context)) {
                                   Toast.makeText(context, "Aucune carte microSD détectée", Toast.LENGTH_SHORT).show()
                               } else {
                                   val next = if (OfflineLibrary.storageLocation(context) == OfflineLibrary.StorageLocation.SDCARD) {
                                       OfflineLibrary.StorageLocation.INTERNAL
                                   } else OfflineLibrary.StorageLocation.SDCARD
                                   OfflineLibrary.setStorageLocation(context, next)
                                   cacheRefresh++
                               }
                           })
            AdvancedRow.OFFLINE_DOWNLOADS -> ValueRow(r.text, offlineUsed, metrics,
                           detail = "Volumes téléchargés depuis la bibliothèque cloud pour une lecture 100 % hors-ligne (cliquer pour tout supprimer)",
                           onClick = {
                               if (offlineUsed != "Aucun") {
                                   scope.launch {
                                       withContext(Dispatchers.IO) { OfflineLibrary.deleteAll(context) }
                                       cacheRefresh++
                                       Toast.makeText(context, "Téléchargements hors-ligne supprimés", Toast.LENGTH_SHORT).show()
                                   }
                               }
                           })
            AdvancedRow.OFFLINE_PARTIALS -> ValueRow(r.text, partialUsed, metrics,
                           detail = "Supprime uniquement les fichiers .iso.part interrompus ou annulés sans toucher aux DVD complets",
                           onClick = {
                               if (partialUsed != "Aucun") {
                                   scope.launch {
                                       val n = withContext(Dispatchers.IO) { OfflineLibrary.purgePartials(context) }
                                       cacheRefresh++
                                       Toast.makeText(context, "$n téléchargement(s) partiel(s) supprimé(s)", Toast.LENGTH_SHORT).show()
                                   }
                               }
                           })
            AdvancedRow.CHECK_UPDATES -> ValueRow(r.text, if (checkUpdates) "Activé" else "Désactivé", metrics,
                           detail = "Bannière « Version N disponible » à l'accueil ; mise à jour en deux clics " +
                                    "(téléchargement vérifié, installation par-dessus sans perdre les réglages)",
                           onClick = { appSettings.setCheckUpdates(!checkUpdates) })
            AdvancedRow.PROGRESS_SYNC -> ValueRow(r.text, syncStatus, metrics,
                           detail = "Reprises, épisodes en cours et déjà vus partagés entre vos appareils par la source cloud " +
                                    "(fichier de progression dans S3 ou Google Drive)",
                           onClick = { syncOn = !syncOn; ProgressSyncHost.setEnabled(context, syncOn) })
            AdvancedRow.PROGRESS_SYNC_NOW -> ValueRow(r.text, if (syncOn) "Lancer" else "Synchro désactivée", metrics,
                           detail = "Envoie et reçoit la progression tout de suite",
                           onClick = { if (syncOn) ProgressSyncHost.syncNow(context) })
            AdvancedRow.DISC_INTROS -> ValueRow(r.text, if (discIntros) "Activé" else "Désactivé", metrics,
                           detail = "Un ISO de la bibliothèque cloud lancé depuis le début joue ses avertissements et annonces " +
                                    "comme une platine ; désactivé, il s'ouvre directement sur le menu (jamais lors d'une reprise)",
                           onClick = { discIntros = !discIntros; prefs.discIntros = discIntros })
            AdvancedRow.AUTO_BG_COPY -> ValueRow(r.text, if (autoBgCopy) "Activé" else "Désactivé", metrics,
                           detail = "Lance automatiquement la copie déchiffrée du DVD vers la bibliothèque cloud pendant le visionnage " +
                                    "(également activable depuis l'OSD du lecteur)",
                           onClick = { autoBgCopy = !autoBgCopy; prefs.autoBackgroundCopy = autoBgCopy })
            AdvancedRow.BG_COPY_DESTINATION -> ValueRow(r.text, BackgroundCopyExtension.destinationLabel(context, bgCopyDest), metrics,
                           detail = "Source cloud utilisée pour la copie pendant la lecture (si S3 et Google Drive sont configurés)",
                           onClick = {
                               val avail = BackgroundCopyExtension.availableDestinations()
                               if (avail.size > 1) {
                                   val cur = BackgroundCopyExtension.resolveDestination(bgCopyDest, avail)
                                   val next = avail[(avail.indexOf(cur) + 1) % avail.size]
                                   bgCopyDest = next.name
                                   prefs.backgroundCopyDestination = bgCopyDest
                               }
                           })
            AdvancedRow.COPY_SUBFOLDER -> ValueRow(r.text,
                           copySubfolder.ifBlank { "Racine de la source" },
                           metrics,
                           detail = "Sous-dossier dans Google Drive ou S3 où enregistrer les DVD copiés (ex. iso) ; laisser vide pour la racine",
                           onClick = { editCopySubfolder = true })
            AdvancedRow.CD_FOLDER -> ValueRow(r.text,
                           if (cdFolder.isBlank()) "« CD » dans la bibliothèque" else if ("://" in cdFolder) "Lien Google Drive" else cdFolder,
                           metrics,
                           detail = "Dossier Google Drive « CD », ou celui qui le contient, où enregistrer les CD audio copiés",
                           onClick = { editCdFolder = true })
            AdvancedRow.PREFERRED_TRACK -> ValueRow(r.text, TRACK_CHOICES.firstOrNull { it.first == track }?.second ?: track, metrics,
                           detail = "Choisie automatiquement dans un épisode quand le fichier existe",
                           onClick = {
                               val i = TRACK_CHOICES.indexOfFirst { it.first == track }
                               track = TRACK_CHOICES[(i + 1) % TRACK_CHOICES.size].first
                               prefs.preferredTrackId = track
                           })
            AdvancedRow.VIDEO_CLOCK_FILTER -> ValueRow(r.text, if (clockFilter) "Activé" else "Désactivé", metrics,
                           detail = "Ignore les positions figées ou aberrantes du lecteur USB (moins de corrections de vitesse). " +
                                    "Désactivé : comportement FlacSync V2.1 d'origine, pour comparer",
                           onClick = { clockFilter = !clockFilter; prefs.videoClockFilter = clockFilter })
            AdvancedRow.LAST_SESSION -> ValueRow(r.text, "", metrics,
                           detail = remember { SessionLog.summary(context) } ?: "Aucune lecture d'un DVD reconnu pour l'instant",
                           onClick = {})
            AdvancedRow.EXPORT_LOGS -> ValueRow(r.text, "Partager", metrics,
                           detail = "dbz.log, sync.log, version et réglages dans un zip : Téléchargements/LaserMediaPlayerPlus, " +
                                    "puis partage (Drive, messagerie…)",
                           onClick = exportLogs)
        }
    }
    AdvancedCategories(metrics, row) { c ->
        when (c) {
            AdvancedCategory.AUDIO -> "${TRACK_CHOICES.firstOrNull { it.first == track }?.second ?: track} · $folderName"
            AdvancedCategory.VIDEO -> if (gl) "Shader activé · ${preset.displayName}" else "Shader désactivé · $deintLabel"
            AdvancedCategory.LIBRARY -> if (cloudSource == CloudMediaHost.Source.NONE) "Cloud désactivé" else cloudSource.label
            AdvancedCategory.STORAGE -> "Hors-ligne : $offlineUsed"
            AdvancedCategory.APP -> if (checkUpdates) "Mises à jour activées" else "Mises à jour désactivées"
            AdvancedCategory.DEBUG -> "Journaux"
        }
    }
    if (editCloudFolder) {
        var draft by remember(cloudFolder) { mutableStateOf(cloudFolder) }
        Dialog(onDismissRequest = { editCloudFolder = false }) {
            M3Surface(shape = RoundedCornerShape(18.dp), color = LaserColors.Surface, contentColor = LaserColors.Text) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Dossier cloud (FLAC, sous-titres, jaquettes)", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Note("Sous-dossier ou préfixe dans la source ${cloudSource.label} (ex. Flac). Laisser vide pour la racine.")
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = true,
                        label = { Text("Sous-dossier") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                        PanelButton("Annuler") { editCloudFolder = false }
                        PanelButton("Enregistrer") {
                            CloudMediaHost.setFolder(context, draft)
                            cloudFolder = CloudMediaHost.folder(context)
                            editCloudFolder = false
                        }
                    }
                }
            }
        }
    }
    if (editCdFolder) {
        var draft by remember(cdFolder) { mutableStateOf(cdFolder) }
        Dialog(onDismissRequest = { editCdFolder = false }) {
            M3Surface(shape = RoundedCornerShape(18.dp), color = LaserColors.Surface, contentColor = LaserColors.Text) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Dossier de copie des CD audio", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Note("Lien Google Drive du dossier « CD » ou de celui qui le contient, ou son chemin depuis « Mon Drive ». " +
                         "Laisser vide pour « CD » dans le dossier de la bibliothèque.")
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = true,
                        label = { Text("Lien ou chemin") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                        PanelButton("Annuler") { editCdFolder = false }
                        PanelButton("Enregistrer") {
                            prefs.cdFolder = draft
                            cdFolder = prefs.cdFolder
                            editCdFolder = false
                        }
                    }
                }
            }
        }
    }
    if (editCopySubfolder) {
        var draft by remember(copySubfolder) { mutableStateOf(copySubfolder) }
        Dialog(onDismissRequest = { editCopySubfolder = false }) {
            M3Surface(shape = RoundedCornerShape(18.dp), color = LaserColors.Surface, contentColor = LaserColors.Text) {
                Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Sous-dossier de copie des DVD", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                    Note("Sous-dossier dans Google Drive ou S3 où enregistrer les ISO copiés (ex. iso). Laisser vide pour la racine.")
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        singleLine = true,
                        label = { Text("Sous-dossier") },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End)) {
                        PanelButton("Annuler") { editCopySubfolder = false }
                        PanelButton("Enregistrer") {
                            prefs.copySubfolder = draft
                            copySubfolder = prefs.copySubfolder
                            editCopySubfolder = false
                        }
                    }
                }
            }
        }
    }
}

private class PlusExtension(private val app: LaserApp) : PlaybackExtension {
    /** Son du DVD coupé par le volume pendant un FLAC : sortie AudioTrack là où AAudio l'ignore (Tab S3). */
    private fun forceReliableAudioOutput(player: PlayerAccess) {
        val aout = try { io.github.manadthan.lmpplus.session.AudioOutputChoice.choose(app) } catch (e: Exception) { null }
        val applied = aout != null && try { player.setAudioOutput(aout) } catch (e: Exception) { false }
        SessionLog.i(app, "sortie audio : ${aout ?: "choix de libVLC"} (Android ${android.os.Build.VERSION.SDK_INT}" +
            (if (aout != null) ", appliquée=$applied" else "") + ")")
    }

    override fun open(request: PlaybackRequest, player: PlayerAccess): PlaybackSession? {
        if (request.row.kind != DiscKind.DVD_VIDEO) return null
        val controller = try { PlusPlaybackController.open(
            context = app,
            discLabel = request.disc.title,
            discId = request.disc.discId,
            // Avec les menus, dvdnav numérote les titres comme le disque (0 = menus) ; sans, dvdread depuis 0.
            menusNumbering = request.row.mode == PlayMode.MENUS,
            player = object : DiscPlayer {
                override val title get() = player.title
                override val timeMs get() = player.timeMs
                override val isPlaying get() = player.isPlaying
                override val chapterStartsMs get() = player.chapterStartsMs
                override fun setVolume(volume: Int) { player.volume = volume }
                override fun addSubtitle(file: java.io.File) = player.addSubtitle(file, select = true)
                override fun hideSubtitles() = player.hideSubtitles()
                override fun setSubtitleDelayMs(ms: Long) { player.subtitleDelayMs = ms }
            },
            cloudMedia = CloudMediaHost.bridge(app),
        ) } catch (e: Exception) {
            SessionLog.e(app, "ouverture de la session DBZ (${request.disc.title})", e)
            SessionLog.saveSummary(app, "Erreur à l'ouverture de la session Avancé : ${e.javaClass.simpleName}: ${e.message}")
            null
        }
        if (controller != null) {
            forceReliableAudioOutput(player)
            return PlaybackStatsProbe(PlusSession(controller), player, app)
        }

        // Tout autre DVD (ex. Spin City, films, séries) : actif uniquement si le shader GL ou un réglage
        // vidéo personnalisé est activé ; sinon chemin 100 % stock de Laser Media Player.
        val videoPrefs = VideoPrefs(app)
        if (videoPrefs.lmpDefaults && !videoPrefs.glShader) return null
        return PlaybackStatsProbe(GenericDvdVideoSession(videoPrefs, request.disc.title), player, app)
    }
}

/**
 * Ligne `Lecture bilan` toutes les ~25 s de lecture continue : images décodées, affichées et perdues selon libVLC,
 * avec **ou sans** shader (les `Rendu bilan` ne mesurent que le shader). Délègue tout le reste à la session.
 */
private class PlaybackStatsProbe(
    private val inner: PlaybackSession,
    private val player: PlayerAccess,
    private val app: LaserApp,
) : PlaybackSession by inner {
    private val window = io.github.manadthan.lmpplus.video.PlaybackStatsWindow()
    private val shader = inner.videoOutput != null
    private val deinterlace = io.github.manadthan.lmpplus.video.PlaybackStatsWindow.deinterlaceLabel(inner.mediaOptions)
    private var playing = false

    private fun sample() {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!playing || !window.wantsSample(now)) return
        val s = try { player.stats() } catch (e: Exception) { null } ?: return
        window.sample(now, io.github.manadthan.lmpplus.video.VlcCounters(
            s.decodedVideo, s.displayedPictures, s.lostPictures, s.lostAudioBuffers))
            ?.let { SessionLog.i(app, it.line(shader, deinterlace)) }
    }

    private fun interrupted() { window.reset() }

    override fun onPlaying() { inner.onPlaying(); playing = true; interrupted() }
    override fun onPaused() { inner.onPaused(); playing = false; interrupted() }
    override fun onTime(timeMs: Long) { inner.onTime(timeMs); sample() }
    override fun onTitle(title: Int, inMenu: Boolean) { inner.onTitle(title, inMenu); interrupted() }
    override fun onJump(timeMs: Long) { inner.onJump(timeMs); interrupted() }
    override fun onEnded() { logTotal(); inner.onEnded() }
    override fun close() { logTotal(); inner.close() }

    private var totalLogged = false
    private fun logTotal() {
        if (totalLogged) return
        totalLogged = true
        window.total()?.let { SessionLog.i(app, "Lecture bilan total " + it.line(shader, deinterlace).removePrefix("Lecture bilan ")) }
    }
}

private class PlusSession(private val c: PlusPlaybackController) : PlaybackSession {
    override fun onPlaying() = c.onPlaying()
    override fun onPaused() = c.onPaused()
    override fun onBuffering(percent: Float) = c.onBuffering(percent)
    override fun onTime(timeMs: Long) = c.onTime(timeMs)
    override fun onTitle(title: Int, inMenu: Boolean) = c.onTitle(inMenu)
    override fun onJump(timeMs: Long) = c.onJump(timeMs)
    override fun onEnded() = c.onEnded()
    override fun close() = c.close()
    override val mediaOptions get() = c.mediaOptions
    /* Shader GL activé pour cette lecture ; sinon la surface vidéo de Laser Media Player, intacte. */
    override val videoOutput: VideoOutput? = if (c.glShaderActive) GlFilterOutput(
        onAttachSink = { sink -> c.filterSink = sink },
        onDetachSink = { c.filterSink = null },
    ) else null

    /* Le panneau est ouvert par le bouton, mais affiché hors de la barre de commandes (qui se masque seule). */
    /* Le sélecteur de dossier aussi : enregistré dans la barre, son résultat était perdu si elle se masquait pendant
     * que le sélecteur Android était ouvert. */
    private val panelOpen = mutableStateOf(false)
    private val pickFolderRequested = mutableStateOf(false)

    override val controls: @Composable (Dp, TextUnit) -> Unit = { height, fontSize ->
        PlusControls(c, height, fontSize, onOpenPanel = { panelOpen.value = true },
                    onPickFolder = { pickFolderRequested.value = true })
    }
    override val screen: @Composable () -> Unit = {
        val pickFolder = rememberFolderPicker(c)
        if (pickFolderRequested.value) {
            LaunchedEffect(Unit) { pickFolderRequested.value = false; pickFolder.launch(null) }
        }
        if (panelOpen.value)
            PlusPanel(c, onPickFolder = { pickFolder.launch(null) }, onDismiss = { panelOpen.value = false })
    }
}

/**
 * Session vidéo générique pour tout DVD hors DBZ (ex. Spin City, films, séries PAL/NTSC) :
 * applique les options libVLC (désentrelacement, MPEG-2 logiciel) et le shader GLES 3.0 multi-passes
 * avec préréglage neutre et interrupteurs individuels modifiables à chaud.
 */
private class GenericDvdVideoSession(
    private val videoPrefs: VideoPrefs,
    private val discLabel: String,
) : PlaybackSession {
    private val glActive: Boolean = videoPrefs.glShader
    private val presetState = mutableStateOf(videoPrefs.genericPreset)
    private val customState = mutableStateOf(videoPrefs.customProfile)
    private val togglesState = mutableStateOf(videoPrefs.toggles)
    private val inMenuState = mutableStateOf(true)
    private val panelOpen = mutableStateOf(false)
    private val compareSplitState = mutableStateOf(false)  // FEAT-022 : non mémorisé
    private var filterSink: ((VideoFilterConfig) -> Unit)? = null

    override val mediaOptions: List<String> = run {
        val cfg = videoPrefs.buildConfig(presetState.value)
        val base = if (videoPrefs.lmpDefaults) emptyList() else cfg.toVlcMediaOptions(limitDriveSpeed2x = false)
        if (glActive && base.none { it.startsWith(":mediacodec-exclude=") && "mpgv" in it }) base + ":mediacodec-exclude=mpgv" else base
    }

    override val videoOutput: VideoOutput? = if (glActive) GlFilterOutput(
        onAttachSink = { sink -> filterSink = sink; pushConfig() },
        onDetachSink = { filterSink = null },
    ) else null

    private fun pushConfig() {
        val cfg = videoPrefs.buildConfig(presetState.value).copy(compareSplit = compareSplitState.value)
        filterSink?.invoke(if (inMenuState.value) cfg.forDvdMenu() else cfg)
    }

    override fun onTitle(title: Int, inMenu: Boolean) {
        if (inMenuState.value != inMenu) {
            inMenuState.value = inMenu
            pushConfig()
        }
    }

    override val controls: (@Composable (Dp, TextUnit) -> Unit)? = if (glActive) { height, fontSize ->
        if (!inMenuState.value) {
            val active = presetState.value != VideoFilterPreset.PURIST
            PillButton(
                R.drawable.ic_audio, "Image", "Filtres vidéo ($discLabel)",
                height, fontSize, onClick = { panelOpen.value = true }, translucent = true, selected = active,
            )
        }
    } else null

    override val screen: (@Composable () -> Unit)? = if (glActive) {
        {
            if (panelOpen.value) {
                GenericVideoPanel(
                    discLabel = discLabel,
                    preset = presetState.value,
                    custom = customState.value,
                    toggles = togglesState.value,
                    onSelectPreset = { p ->
                        presetState.value = p
                        videoPrefs.genericPreset = p
                        pushConfig()
                    },
                    onUpdateCustom = { cp ->
                        customState.value = cp
                        videoPrefs.customProfile = cp
                        pushConfig()
                    },
                    onUpdateToggles = { t ->
                        togglesState.value = t
                        videoPrefs.toggles = t
                        pushConfig()
                    },
                    compareSplit = compareSplitState.value,
                    onCompareSplit = { on -> compareSplitState.value = on; pushConfig() },
                    onDismiss = { panelOpen.value = false },
                )
            }
        }
    } else null
}

/**
 * Sortie vidéo GL (M7 + v2) : GlVideoFilterView (SurfaceTexture dynamique PAL/NTSC + pipeline GLES 3.0 multi-passes).
 * Les touches dans les menus sont rapportées aux dimensions réelles de la source vidéo.
 */
private class GlFilterOutput(
    private val onAttachSink: ((VideoFilterConfig) -> Unit) -> Unit,
    private val onDetachSink: () -> Unit,
) : VideoOutput {
    private var view: GlVideoFilterView? = null
    private var surface: Surface? = null
    private var host: VideoOutputHost? = null
    /* FEAT-022 : mentions de l'écran partagé, au-dessus des moitiés gauche et droite de l'image. */
    private var labels: Pair<TextView, TextView>? = null

    override fun createView(context: Context, host: VideoOutputHost): View {
        lateinit var gl: GlVideoFilterView
        gl = GlVideoFilterView(
            context,
            onSurfaceReady = { s -> surface = s; host.surfaceReady(s) },
            onSurfaceDestroyed = { surface?.let { host.surfaceGone(it) }; surface = null },
        )
        gl.updateSourceSize(720, 480, 4f / 3f)
        // libVLC remplit le tampon 720×480 sans le recadrer : le shader seul donne les proportions (ronds ovales sinon)
        host.surfaceSize(720, 480)
        this.host = host
        view = gl
        val container = FrameLayout(context)
        container.addView(gl, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        fun label(text: String) = TextView(context).apply {
            this.text = text
            setTextColor(android.graphics.Color.WHITE)
            textSize = 14f
            setShadowLayer(4f, 0f, 1f, android.graphics.Color.BLACK)
            setBackgroundColor(0x80000000.toInt())
            val pad = (6 * resources.displayMetrics.density).roundToInt()
            setPadding(pad * 2, pad, pad * 2, pad)
            visibility = View.GONE
            isClickable = false
            isFocusable = false
        }
        val left = label("Sans Anime4K")
        val right = label("Avec Anime4K")
        val wrap = FrameLayout.LayoutParams.WRAP_CONTENT
        container.addView(left, FrameLayout.LayoutParams(wrap, wrap))
        container.addView(right, FrameLayout.LayoutParams(wrap, wrap))
        labels = left to right
        gl.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeLabels() }
        right.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> placeLabels() }
        onAttachSink { cfg ->
            view?.updateFilterConfig(cfg)
            container.post {
                val v = if (cfg.showsCompareSplit) View.VISIBLE else View.GONE
                labels?.let { (l, r) -> l.visibility = v; r.visibility = v }
                placeLabels()
            }
        }
        return container
    }

    /** Place les mentions en haut de chaque moitié de l'image (rectangle vidéo dans la vue GL). */
    private fun placeLabels() {
        val gl = view ?: return
        val (l, r) = labels ?: return
        val rect = gl.currentVideoRect()
        if (rect.width() <= 0) return
        val margin = 12 * gl.resources.displayMetrics.density
        l.translationX = rect.left + margin
        l.translationY = rect.top + margin
        r.translationX = rect.right - margin - r.width
        r.translationY = rect.top + margin
    }

    override fun releaseView(view: View) {
        onDetachSink()
        this.view?.releaseSurface()
        this.view = null
        host = null
        labels = null
    }

    override fun onVideoSize(width: Int, height: Int, aspectRatio: Float) {
        view?.updateSourceSize(width, height, aspectRatio)
        host?.surfaceSize(width, height)
    }

    override fun menuPoint(windowX: Float, windowY: Float): Pair<Int, Int>? {
        val v = view ?: return null
        val at = IntArray(2).also { v.getLocationInWindow(it) }
        val x = (windowX - at[0]).roundToInt()
        val y = (windowY - at[1]).roundToInt()
        val rect = v.currentVideoRect()
        if (rect.width() <= 0 || rect.height() <= 0 || !rect.contains(x, y)) return null
        val (srcW, srcH) = v.currentSourceSize()
        return ((x - rect.left).toFloat() / rect.width() * srcW.toFloat()).roundToInt().coerceIn(0, (srcW - 1).coerceAtLeast(0)) to
            ((y - rect.top).toFloat() / rect.height() * srcH.toFloat()).roundToInt().coerceIn(0, (srcH - 1).coerceAtLeast(0))
    }
}

/** Bouton Avancé du lecteur : choix du dossier tant qu'il n'est pas fait, puis panneau Avancé (M5, M8). */
@Composable
private fun PlusControls(c: PlusPlaybackController, height: Dp, fontSize: TextUnit, onOpenPanel: () -> Unit,
                        onPickFolder: () -> Unit) {
    val state by c.state.collectAsState()
    if (!state.flacFolderSet) {
        PillButton(R.drawable.ic_audio, "Avancé · dossier", "Choisir le dossier des pistes FLAC et des sous-titres",
                   height, fontSize, onClick = onPickFolder, translucent = true)
        return
    }
    val episode = state.episode ?: state.subtitleEpisode
    // Visible hors menus même sans épisode identifié (« Avancé · ? ») : le panneau dit pourquoi.
    if (state.inMenu) return
    val audio = state.options.firstOrNull { it.id == state.selectedId }
    // « Avancé · VF », « Avancé · JP TV », « Avancé · DVD JP » (+ « · ST » avec des sous-titres).
    val text = if (episode == null) "Avancé · ?" else buildString {
        append("Avancé · ")
        append(when (audio?.id) { "fr_vf" -> "VF"; "jp_broadcast_tv" -> "JP TV"; else -> "DVD JP" })
        if (state.selectedSubtitleId != null) append(" · ST")
    }
    PillButton(R.drawable.ic_audio, text, "Épisode $episode : $text (réglages avancés)", height, fontSize,
               onClick = onOpenPanel, translucent = true, selected = state.flacActive || state.selectedSubtitleId != null)
}

@Composable
private fun rememberFolderPicker(c: PlusPlaybackController) = LocalContext.current.let { context ->
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                c.setFlacFolder(uri)
            } catch (e: Exception) {
                SessionLog.e(context, "dossier Avancé $uri", e)
            }
        } else SessionLog.i(context, "choix du dossier Avancé annulé")
    }
}

/**
 * Panneau Avancé : piste audio, décalage, sous-titres, dossier, télémétrie de synchro.
 * M8 (RP6 16:9 à la manette, tablette 4:3) : lignes au style de Laser Media Player (focus = ligne pleine, lisible à
 * la manette), focus initial sur la piste choisie, deux colonnes défilant séparément en paysage large (RP6,
 * tablette 4:3 en paysage), une seule en portrait ; hauteur limitée à l'écran.
 */
@Composable
private fun PlusPanel(c: PlusPlaybackController, onPickFolder: () -> Unit, onDismiss: () -> Unit) {
    val state by c.state.collectAsState()
    val t by c.telemetry.collectAsState()
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }
    val exportLogs = rememberLogExport()

    val audioColumn: @Composable () -> Unit = {
        Header("Piste audio")
        val focusIndex = state.options.indexOfFirst { it.id == state.selectedId }.coerceAtLeast(0)
        state.options.forEachIndexed { i, o ->
            PanelRow(o.label + if (!o.available) " — fichier introuvable" else "", o.id == state.selectedId,
                     enabled = o.available, modifier = if (i == focusIndex) Modifier.focusRequester(firstFocus) else Modifier) {
                c.selectAudioTrack(o.id)
            }
        }
        if (state.options.isEmpty())
            PanelButton("Fermer", Modifier.focusRequester(firstFocus), onClick = onDismiss)
        state.cloudStatus?.let { Note(it) }
        if (state.flacActive) Nudges("Décalage audio", state.userOffsetMs, listOf(-50L, -10L, 10L, 50L)) { c.nudgeOffsetMs(it) }

        Header("Sous-titres")
        PanelRow("Aucun", state.selectedSubtitleId == null) { c.selectSubtitle(null) }
        state.subtitles.forEach { sub -> PanelRow(sub.label, sub.id == state.selectedSubtitleId) { c.selectSubtitle(sub.id) } }
        if (state.subtitles.isEmpty())
            Note("Aucun fichier .srt / .ass / .ssa / .vtt portant le numéro de l'épisode dans le dossier.")
        if (state.selectedSubtitleId != null)
            Nudges("Décalage sous-titres", state.subtitleOffsetMs, listOf(-500L, -100L, 100L, 500L)) { c.nudgeSubtitleOffsetMs(it) }
    }
    val infoColumn: @Composable () -> Unit = {
        if (state.glShaderActive) {
            Header("Profil vidéo (shader, immédiat)")
            VideoFilterPreset.entries.forEach { p -> PanelRow(p.displayName, state.videoPreset == p) { c.setVideoPreset(p) } }
            CompareSplitRow(state.videoPreset, state.customProfile, state.filterToggles, state.compareSplit) { c.setCompareSplit(it) }
            if (state.videoPreset == VideoFilterPreset.CUSTOM) {
                Header("Réglages du profil Personnalisé")
                CustomProfileControls(state.customProfile) { c.setCustomProfile(it) }
            }
            Header("Filtres individuels (désactivables)")
            val applicable = remember(state.videoPreset, state.customProfile) {
                VideoFilterConfig.fromPreset(state.videoPreset, state.customProfile).applicableToggles()
            }
            FilterTogglesList(state.filterToggles, applicable, light = state.videoPreset == VideoFilterPreset.ANIME_90S_LIGHT) {
                c.setFilterToggles(it)
            }
        }
        // Autres réglages vidéo : Options › Avancé (appliqués à la lecture suivante).

        Header("Dossier (FLAC et sous-titres)")
        PanelButton("Changer de dossier… (${state.folderName ?: "aucun"})", onClick = onPickFolder)
        state.cloudMediaLabel?.let { label ->
            Note("Cloud : $label")
            state.volumeNumber?.let { vol ->
                PanelButton(
                    if (state.preloadingVolume) "Préchargement en cours…" else "Précharger les FLAC de ce volume (Vol. $vol)",
                    onClick = { c.preloadVolumeFlacs() },
                )
            }
        }

        if (state.flacActive) {
            Header("Synchro FLAC")
            Note("drift ${t.driftMs} ms · lissé ${t.smoothedDriftMs} ms · vitesse ${"%.3f".format(t.playbackSpeed)}\n" +
                     "recalages ${t.hardSeekCount} · latence de seek ${t.seekLatencyMs} ms\n" +
                         (c.clockFilterStats?.let { (r, j) -> "filtre de position vidéo : $r positions ignorées, $j sauts acceptés" }
                             ?: "filtre de position vidéo : désactivé") + (t.error?.let { "\n$it" } ?: ""))
        }

        Header("Diagnostic")
        Note("Disque « ${state.discLabel} » · volume ${state.volumeNumber ?: "?"} · " +
                 (if (state.inCatalog) "au catalogue" else "hors catalogue") + "\n" +
                 "titre libVLC ${state.libvlcTitle} → titre DVD ${state.dvdTitle ?: "?"} " +
                 "(${if (state.menusNumbering) "avec menus" else "sans menus"}" +
                 when (state.dvdTitle) { 1 -> ", Play All"; 2 -> ", Marathon : non pris en charge"; else -> "" } + ") · épisode " +
                 "${state.episode ?: state.subtitleEpisode ?: "non identifié"}\n" +
                 "dossier : ${state.folderName ?: "aucun"} · FLAC trouvés : ${state.flacFound} · sous-titres : ${state.subtitles.size}" +
                 (state.lastError?.let { "\nErreur : $it" } ?: "") +
                 "\nJournaux : Android/data/<app>/files (dbz.log, sync.log)")
        PanelButton("Exporter les journaux", onClick = exportLogs)
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val screen = LocalConfiguration.current
        val wide = screen.screenWidthDp >= 600 && screen.screenWidthDp > screen.screenHeightDp
        M3Surface(Modifier.padding(16.dp).widthIn(max = if (wide) 960.dp else 560.dp)
                      .heightIn(max = (screen.screenHeightDp - 32).coerceAtLeast(200).dp),
                  shape = RoundedCornerShape(20.dp), color = LaserColors.Surface, contentColor = LaserColors.Text) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Avancé — épisode ${state.episode ?: state.subtitleEpisode ?: "?"}" +
                             (state.volumeNumber?.let { " (Vol. $it)" } ?: ""),
                         Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    PanelButton("Fermer", onClick = onDismiss)
                }
                if (wide) Row(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    PanelColumn(Modifier.weight(1f), audioColumn)
                    PanelColumn(Modifier.weight(1f), infoColumn)
                } else PanelColumn(Modifier.weight(1f, fill = false)) { audioColumn(); infoColumn() }
            }
        }
    }
}

@Composable
private fun PanelColumn(modifier: Modifier, content: @Composable () -> Unit) =
    Column(modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) { content() }

@Composable
private fun Header(title: String) =
    Text(title, Modifier.padding(top = 8.dp), color = LaserColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Note(text: String) = Text(text, color = LaserColors.Muted, fontSize = 13.sp)

/** Ligne à choix unique, au style des feuilles de Laser Media Player (TrackSheet) : focus = ligne pleine. */
@Composable
private fun PanelRow(label: String, selected: Boolean, enabled: Boolean = true, modifier: Modifier = Modifier,
                     onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp).clip(shape)
            .background(when { focused -> LaserColors.Text; selected -> LaserColors.AccentSurface; else -> Color.Transparent })
            .border(1.dp, when { focused -> Color.Transparent; selected -> LaserColors.Accent; !enabled -> LaserColors.Track.copy(alpha = 0.4f); else -> LaserColors.Track }, shape)
            .selectable(selected = selected, enabled = enabled, interactionSource = interaction, indication = null,
                        role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        FocusColors(focused) {
            Box(Modifier.size(20.dp)) {
                if (selected) Icon(painterResource(R.drawable.ic_check), contentDescription = null, tint = LaserColors.Accent)
            }
            Text(label, color = if (enabled) LaserColors.Text else LaserColors.Muted,
                 fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
        }
    }
}

/** Bouton texte focalisable à la manette (même rendu de focus que les PillButton de Laser Media Player). */
@Composable
private fun PanelButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val shape = RoundedCornerShape(10.dp)
    Box(modifier.heightIn(min = 40.dp).clip(shape)
            .background(if (focused) LaserColors.Text else Color.Transparent)
            .border(1.dp, if (focused) LaserColors.Text else LaserColors.Border, shape)
            .clickable(interactionSource = interaction, indication = null, role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center) {
        FocusColors(focused) { Text(text, color = LaserColors.Text, fontSize = 14.sp) }
    }
}

@Composable
private fun Nudges(title: String, valueMs: Long, steps: List<Long>, onNudge: (Long) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("$title : ${if (valueMs > 0) "+" else ""}$valueMs ms", fontSize = 14.sp)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            steps.forEach { step -> PanelButton(if (step > 0) "+$step" else "$step") { onNudge(step) } }
        }
    }
}

/**
 * Panneau d'image à chaud pour tout DVD hors DBZ (ex. Spin City, films, séries) :
 * choix du préréglage + activation/désactivation individuelle de chaque filtre.
 */
@Composable
private fun GenericVideoPanel(
    discLabel: String,
    preset: VideoFilterPreset,
    custom: CustomVideoProfile,
    toggles: VideoFilterToggles,
    onSelectPreset: (VideoFilterPreset) -> Unit,
    onUpdateCustom: (CustomVideoProfile) -> Unit,
    onUpdateToggles: (VideoFilterToggles) -> Unit,
    compareSplit: Boolean,
    onCompareSplit: (Boolean) -> Unit,
    onDismiss: () -> Unit,
) {
    val firstFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { firstFocus.requestFocus() } }

    val presetColumn: @Composable () -> Unit = {
        Header("Profil vidéo (immédiat)")
        val focusIndex = VideoFilterPreset.entries.indexOf(preset).coerceAtLeast(0)
        VideoFilterPreset.entries.forEachIndexed { i, p ->
            PanelRow(
                p.displayName, preset == p,
                modifier = if (i == focusIndex) Modifier.focusRequester(firstFocus) else Modifier,
            ) { onSelectPreset(p) }
        }
        CompareSplitRow(preset, custom, toggles, compareSplit, onCompareSplit)
        if (preset == VideoFilterPreset.CUSTOM) {
            Header("Réglages du profil Personnalisé")
            CustomProfileControls(custom, onUpdateCustom)
        }
    }
    val togglesColumn: @Composable () -> Unit = {
        Header("Filtres individuels (désactivables)")
        val applicable = remember(preset, custom) {
            VideoFilterConfig.fromPreset(preset, custom).applicableToggles()
        }
        FilterTogglesList(toggles, applicable, light = preset == VideoFilterPreset.ANIME_90S_LIGHT, onChange = onUpdateToggles)
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        val screen = LocalConfiguration.current
        val wide = screen.screenWidthDp >= 600 && screen.screenWidthDp > screen.screenHeightDp
        M3Surface(
            Modifier.padding(16.dp).widthIn(max = if (wide) 960.dp else 560.dp)
                .heightIn(max = (screen.screenHeightDp - 32).coerceAtLeast(200).dp),
            shape = RoundedCornerShape(20.dp), color = LaserColors.Surface, contentColor = LaserColors.Text,
        ) {
            Column(Modifier.padding(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Image — $discLabel", Modifier.weight(1f), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
                    PanelButton("Fermer", onClick = onDismiss)
                }
                if (wide) Row(Modifier.weight(1f, fill = false), horizontalArrangement = Arrangement.spacedBy(20.dp)) {
                    PanelColumn(Modifier.weight(1f), presetColumn)
                    PanelColumn(Modifier.weight(1f), togglesColumn)
                } else PanelColumn(Modifier.weight(1f, fill = false)) { presetColumn(); togglesColumn() }
            }
        }
    }
}

/**
 * FEAT-022 : « Comparer avant/après (écran partagé) », proposé seulement si le profil utilise Anime4K.
 * Moitié gauche sans Anime4K (Bicubic Anti-Ringing), moitié droite avec ; non mémorisé.
 */
@Composable
private fun CompareSplitRow(
    preset: VideoFilterPreset,
    custom: CustomVideoProfile,
    toggles: VideoFilterToggles,
    on: Boolean,
    onChange: (Boolean) -> Unit,
) {
    val anime4k = remember(preset, custom, toggles) {
        VideoFilterConfig.fromPreset(preset, custom).applyToggles(toggles).upscaleMode.isAnime4k
    }
    if (!anime4k) return
    PanelRow("Comparer avant/après (écran partagé)", on) { onChange(!on) }
}

/** Réglages à chaud du profil Personnalisé (cycle en 1 clic, focalisable à la manette). */
@Composable
private fun CustomProfileControls(custom: CustomVideoProfile, onChange: (CustomVideoProfile) -> Unit) {
    PanelRow("Upscaling : ${custom.upscaleMode.displayName}", custom.upscaleMode != UpscaleMode.BILINEAR) {
        val all = UpscaleMode.entries
        onChange(custom.copy(upscaleMode = all[(all.indexOf(custom.upscaleMode) + 1) % all.size]))
    }
    PanelRow("Table 3D LUT : ${custom.colorLut.displayName}", custom.colorLut != ColorLutMode.OFF) {
        val all = ColorLutMode.entries
        onChange(custom.copy(colorLut = all[(all.indexOf(custom.colorLut) + 1) % all.size]))
    }
    PanelRow("Gamut : ${custom.gamut.displayName}", custom.gamut != GamutMode.OFF) {
        val all = GamutMode.entries
        onChange(custom.copy(gamut = all[(all.indexOf(custom.gamut) + 1) % all.size]))
    }
    PanelRow("Effet CRT 90s (scanlines, masque, halation)", custom.crtEnabled) {
        onChange(custom.copy(crtEnabled = !custom.crtEnabled))
    }
}

/**
 * Liste d'interrupteurs individuels (chacun désactivable à chaud, focalisable à la manette).
 * Les filtres non utilisés par le profil actif sont grisés et non sélectionnables.
 */
@Composable
private fun FilterTogglesList(
    toggles: VideoFilterToggles,
    applicable: VideoFilterToggles,
    /** FEAT-029 : profil Léger (une passe) : netteté légère de la luminance et couleur sans LUT 3D. */
    light: Boolean = false,
    onChange: (VideoFilterToggles) -> Unit,
) {
    val antiRingingApplicable = applicable.antiRinging && toggles.upscale
    PanelRow("Upscaling (FSR / Anime4K / Bicubic)", applicable.upscale && toggles.upscale, enabled = applicable.upscale) {
        onChange(toggles.copy(upscale = !toggles.upscale))
    }
    PanelRow("Anti-Ringing (Bicubic)", antiRingingApplicable && toggles.antiRinging, enabled = antiRingingApplicable) {
        onChange(toggles.copy(antiRinging = !toggles.antiRinging))
    }
    PanelRow(if (light) "Netteté légère (luminance)" else "Netteté adaptative (CAS / RCAS)", applicable.cas && toggles.cas, enabled = applicable.cas) {
        onChange(toggles.copy(cas = !toggles.cas))
    }
    PanelRow("Debanding spatial + dithering", applicable.deband && toggles.deband, enabled = applicable.deband) {
        onChange(toggles.copy(deband = !toggles.deband))
    }
    PanelRow("Deblocking MPEG-2 (grille 8×8)", applicable.deblock && toggles.deblock, enabled = applicable.deblock) {
        onChange(toggles.copy(deblock = !toggles.deblock))
    }
    PanelRow("Netteté Chroma 4:2:0", applicable.chromaSharpen && toggles.chromaSharpen, enabled = applicable.chromaSharpen) {
        onChange(toggles.copy(chromaSharpen = !toggles.chromaSharpen))
    }
    PanelRow(if (light) "Couleur (noirs, gamma, saturation)" else "Table couleur 3D LUT", applicable.colorLut && toggles.colorLut, enabled = applicable.colorLut) {
        onChange(toggles.copy(colorLut = !toggles.colorLut))
    }
    PanelRow("Conversion Gamut (SD → sRGB)", applicable.gamut && toggles.gamut, enabled = applicable.gamut) {
        onChange(toggles.copy(gamut = !toggles.gamut))
    }
    PanelRow("Recadrage Overscan (H/V)", applicable.overscan && toggles.overscan, enabled = applicable.overscan) {
        onChange(toggles.copy(overscan = !toggles.overscan))
    }
    PanelRow("Effets CRT (scanlines, masque, halation)", applicable.crt && toggles.crt, enabled = applicable.crt) {
        onChange(toggles.copy(crt = !toggles.crt))
    }
}
