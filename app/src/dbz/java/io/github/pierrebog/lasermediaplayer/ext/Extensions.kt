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
import androidx.compose.material3.RadioButton
import android.content.Context
import android.view.Surface
import android.view.View
import androidx.compose.material3.Surface as M3Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import io.github.manadthan.dbzdvd.session.DVD_ORIGINAL_ID
import io.github.manadthan.dbzdvd.storage.DbzFolder
import io.github.manadthan.dbzdvd.storage.DbzLog
import io.github.manadthan.dbzdvd.storage.UserPrefsStore
import io.github.pierrebog.lasermediaplayer.ui.options.OptionsMetrics
import io.github.pierrebog.lasermediaplayer.ui.options.Rows
import io.github.pierrebog.lasermediaplayer.ui.options.Section
import io.github.pierrebog.lasermediaplayer.ui.options.ValueRow
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserColors
import io.github.manadthan.dbzdvd.session.DbzPlaybackController
import io.github.manadthan.dbzdvd.session.DiscPlayer
import io.github.manadthan.dbzdvd.video.DeinterlaceMode
import io.github.manadthan.dbzdvd.video.GlVideoFilterView
import io.github.manadthan.dbzdvd.video.VideoPrefs
import kotlin.math.roundToInt
import io.github.manadthan.dbzdvd.video.VideoFilterPreset
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import io.github.pierrebog.lasermediaplayer.ui.player.PillButton

/** Édition DBZ : la piste FLAC synchronisée des DVD Dragon Ball Z Pony Canyon. */
fun playbackExtensions(app: LaserApp): List<PlaybackExtension> = listOf(DbzExtension(app))

/** Options › Dragon Ball Z : dossier des FLAC et sous-titres, réglages vidéo, piste préférée. */
internal fun optionsSections(): List<@Composable (OptionsMetrics) -> Unit> = listOf { metrics -> DbzOptionsSection(metrics) }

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

@Composable
private fun DbzOptionsSection(metrics: OptionsMetrics) {
    val context = LocalContext.current
    val prefs = remember { UserPrefsStore(context) }
    var folder by remember { mutableStateOf(prefs.flacTreeUri) }
    var track by remember { mutableStateOf(prefs.preferredTrackId) }
    val video = remember { VideoPrefs(context) }
    /* null = « Comme Laser Media Player ». */
    var deint by remember { mutableStateOf(if (video.lmpDefaults) null else video.deinterlace) }
    var soft by remember { mutableStateOf(video.softwareMpeg2) }
    var gl by remember { mutableStateOf(video.glShader) }
    var preset by remember { mutableStateOf(prefs.videoPreset) }
    val deintLabel = DEINT_CHOICES.firstOrNull { it.first == deint }?.second ?: "?"
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            prefs.flacTreeUri = uri
            folder = uri
        }
    }
    val folderName = remember(folder) {
        folder?.let { DbzFolder.displayName(context, it) } ?: "Aucun"
    }
    Section("Dragon Ball Z", metrics,
            footer = "FLAC et sous-titres (.srt, .ass, .ssa, .vtt) reconnus au numéro d'épisode dans le nom du fichier ; " +
                     "sous-dossiers lus sur 2 niveaux. Réglages pris en compte à la prochaine lecture.") {
        Rows(
            { ValueRow("Désentrelacement", deintLabel, metrics,
                       detail = "Vidéo NTSC 480i. « Comme Laser Media Player » : aucun réglage DBZ, image identique",
                       onClick = {
                           val i = DEINT_CHOICES.indexOfFirst { it.first == deint }
                           deint = DEINT_CHOICES[(i + 1) % DEINT_CHOICES.size].first
                           deint.let { m -> if (m == null) video.lmpDefaults = true else { video.deinterlace = m; video.lmpDefaults = false } }
                       }) },
            { ValueRow("Décodage MPEG-2 logiciel", if (deint == null && !gl) "Selon Laser Media Player" else if (soft || gl) "Oui" else "Non",
                       metrics, detail = "Nécessaire au désentrelacement de libVLC ; imposé par le shader",
                       onClick = { soft = !soft; video.softwareMpeg2 = soft; video.lmpDefaults = false; deint = video.deinterlace }) },
            { ValueRow("Shader d'image GL", if (gl) "Activé" else "Désactivé", metrics,
                       detail = "Couleurs Dragon Box, netteté, deband, overscan, CRT. Désactivé : image de Laser Media Player",
                       onClick = { gl = !gl; video.glShader = gl }) },
            { ValueRow("Préréglage d'image", preset.displayName, metrics,
                       detail = "Pour le shader ; modifiable aussi pendant la lecture (bouton DBZ)",
                       onClick = {
                           val all = VideoFilterPreset.entries
                           preset = all[(all.indexOf(preset) + 1) % all.size]
                           prefs.videoPreset = preset
                       }) },
            { ValueRow("Dossier des FLAC et sous-titres", folderName, metrics, onClick = { pick.launch(folder) }) },
            { ValueRow("Piste audio préférée", TRACK_CHOICES.firstOrNull { it.first == track }?.second ?: track, metrics,
                       detail = "Choisie automatiquement dans un épisode quand le fichier existe",
                       onClick = {
                           val i = TRACK_CHOICES.indexOfFirst { it.first == track }
                           track = TRACK_CHOICES[(i + 1) % TRACK_CHOICES.size].first
                           prefs.preferredTrackId = track
                       }) },
            { ValueRow("Dernière lecture DBZ", "", metrics,
                       detail = remember { DbzLog.summary(context) } ?: "Aucune lecture d'un DVD DBZ pour l'instant",
                       onClick = {}) },
        )
    }
}

private class DbzExtension(private val app: LaserApp) : PlaybackExtension {
    override fun open(request: PlaybackRequest, player: PlayerAccess): PlaybackSession? {
        if (request.row.kind != DiscKind.DVD_VIDEO) return null
        val controller = try { DbzPlaybackController.open(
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
        ) } catch (e: Exception) {
            DbzLog.e(app, "ouverture de la session DBZ (${request.disc.title})", e)
            DbzLog.saveSummary(app, "Erreur à l'ouverture de la session DBZ : ${e.javaClass.simpleName}: ${e.message}")
            null
        } ?: return null
        return DbzSession(controller)
    }
}

private class DbzSession(private val c: DbzPlaybackController) : PlaybackSession {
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
    override val videoOutput: VideoOutput? = if (c.glShaderActive) DbzGlOutput(c) else null

    /* Le panneau est ouvert par le bouton, mais affiché hors de la barre de commandes (qui se masque seule). */
    /* Le sélecteur de dossier aussi : enregistré dans la barre, son résultat était perdu si elle se masquait pendant
     * que le sélecteur Android était ouvert. */
    private val panelOpen = mutableStateOf(false)
    private val pickFolderRequested = mutableStateOf(false)

    override val controls: @Composable (Dp, TextUnit) -> Unit = { height, fontSize ->
        DbzControls(c, height, fontSize, onOpenPanel = { panelOpen.value = true },
                    onPickFolder = { pickFolderRequested.value = true })
    }
    override val screen: @Composable () -> Unit = {
        val pickFolder = rememberFolderPicker(c)
        if (pickFolderRequested.value) {
            LaunchedEffect(Unit) { pickFolderRequested.value = false; pickFolder.launch(null) }
        }
        if (panelOpen.value)
            DbzPanel(c, onPickFolder = { pickFolder.launch(null) }, onDismiss = { panelOpen.value = false })
    }
}

/**
 * Sortie vidéo GL (M7) : GlVideoFilterView de v4.0.2 (SurfaceTexture 720x480 + shader dbz_enhance.frag). Les touches
 * dans les menus sont rapportées à l'image 720x480, comme DvdPlayerController.tapMenu de v4.0.2.
 */
private class DbzGlOutput(private val c: DbzPlaybackController) : VideoOutput {
    private var view: GlVideoFilterView? = null
    private var surface: Surface? = null

    override fun createView(context: Context, host: VideoOutputHost): View {
        lateinit var gl: GlVideoFilterView
        gl = GlVideoFilterView(
            context,
            onSurfaceReady = { s -> surface = s; host.surfaceReady(s) },
            onSurfaceDestroyed = { surface?.let { host.surfaceGone(it) }; surface = null },
        )
        gl.updateSourceSize(720, 480, 4f / 3f)
        view = gl
        c.filterSink = { cfg -> view?.updateFilterConfig(cfg) }
        return gl
    }

    override fun releaseView(view: View) {
        c.filterSink = null
        (view as? GlVideoFilterView)?.releaseSurface()
        this.view = null
    }

    override fun menuPoint(windowX: Float, windowY: Float): Pair<Int, Int>? {
        val v = view ?: return null
        val at = IntArray(2).also { v.getLocationInWindow(it) }
        val x = (windowX - at[0]).roundToInt()
        val y = (windowY - at[1]).roundToInt()
        val rect = v.currentVideoRect()
        if (rect.width() <= 0 || rect.height() <= 0 || !rect.contains(x, y)) return null
        return ((x - rect.left).toFloat() / rect.width() * 720f).roundToInt().coerceIn(0, 719) to
            ((y - rect.top).toFloat() / rect.height() * 480f).roundToInt().coerceIn(0, 479)
    }
}

/** Bouton DBZ du lecteur : choix du dossier tant qu'il n'est pas fait, puis panneau DBZ (M5). */
@Composable
private fun DbzControls(c: DbzPlaybackController, height: Dp, fontSize: TextUnit, onOpenPanel: () -> Unit,
                        onPickFolder: () -> Unit) {
    val state by c.state.collectAsState()
    if (!state.flacFolderSet) {
        PillButton(R.drawable.ic_audio, "Dossier DBZ", "Choisir le dossier des pistes FLAC et des sous-titres DBZ",
                   height, fontSize, onClick = onPickFolder, translucent = true)
        return
    }
    val episode = state.episode ?: state.subtitleEpisode
    // Visible hors menus même sans épisode identifié (« DBZ · ? ») : le panneau dit pourquoi.
    if (state.inMenu) return
    val audio = state.options.firstOrNull { it.id == state.selectedId }
    // « DBZ · VF », « DBZ · JP TV », « DBZ · DVD JP » (+ « · ST » avec des sous-titres) : bouton reconnaissable.
    val text = if (episode == null) "DBZ · ?" else buildString {
        append("DBZ · ")
        append(when (audio?.id) { "fr_vf" -> "VF"; "jp_broadcast_tv" -> "JP TV"; else -> "DVD JP" })
        if (state.selectedSubtitleId != null) append(" · ST")
    }
    PillButton(R.drawable.ic_audio, text, "DBZ épisode $episode : $text (réglages)", height, fontSize,
               onClick = onOpenPanel, translucent = true, selected = state.flacActive || state.selectedSubtitleId != null)
}

@Composable
private fun rememberFolderPicker(c: DbzPlaybackController) = LocalContext.current.let { context ->
    rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                c.setFlacFolder(uri)
            } catch (e: Exception) {
                DbzLog.e(context, "dossier DBZ $uri", e)
            }
        } else DbzLog.i(context, "choix du dossier DBZ annulé")
    }
}

/** Panneau DBZ : piste audio, décalage, sous-titres, dossier, télémétrie de synchro. */
@Composable
private fun DbzPanel(c: DbzPlaybackController, onPickFolder: () -> Unit, onDismiss: () -> Unit) {
    val state by c.state.collectAsState()
    val t by c.telemetry.collectAsState()
    Dialog(onDismissRequest = onDismiss) {
        M3Surface(shape = RoundedCornerShape(20.dp), color = LaserColors.Surface, contentColor = LaserColors.Text) {
            Column(Modifier.widthIn(max = 560.dp).verticalScroll(rememberScrollState()).padding(20.dp),
                   verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Dragon Ball Z — épisode ${state.episode ?: state.subtitleEpisode ?: "?"}" +
                         (state.volumeNumber?.let { " (Vol. $it)" } ?: ""),
                     fontSize = 20.sp, fontWeight = FontWeight.SemiBold)

                Section("Piste audio")
                state.options.forEach { o ->
                    Choice(o.label + if (!o.available) " — fichier introuvable" else "", o.id == state.selectedId,
                           enabled = o.available) { c.selectAudioTrack(o.id) }
                }
                if (state.flacActive) Nudges("Décalage audio", state.userOffsetMs, listOf(-50L, -10L, 10L, 50L)) { c.nudgeOffsetMs(it) }

                Section("Sous-titres")
                Choice("Aucun", state.selectedSubtitleId == null) { c.selectSubtitle(null) }
                state.subtitles.forEach { sub -> Choice(sub.label, sub.id == state.selectedSubtitleId) { c.selectSubtitle(sub.id) } }
                if (state.subtitles.isEmpty())
                    Text("Aucun fichier .srt / .ass / .ssa / .vtt portant le numéro de l'épisode dans le dossier DBZ.",
                         color = LaserColors.Muted, fontSize = 13.sp)
                if (state.selectedSubtitleId != null)
                    Nudges("Décalage sous-titres", state.subtitleOffsetMs, listOf(-500L, -100L, 100L, 500L)) { c.nudgeSubtitleOffsetMs(it) }

                if (state.glShaderActive) {
                    Section("Préréglage d'image (shader, immédiat)")
                    VideoFilterPreset.entries.forEach { p -> Choice(p.displayName, state.videoPreset == p) { c.setVideoPreset(p) } }
                }
                // Autres réglages vidéo : Options › Dragon Ball Z (appliqués à la lecture suivante).

                Section("Diagnostic")
                Text("Disque « ${state.discLabel} » · volume ${state.volumeNumber ?: "?"} · " +
                         (if (state.inCatalog) "au catalogue" else "hors catalogue") + "\n" +
                         "titre libVLC ${state.libvlcTitle} → titre DVD ${state.dvdTitle ?: "?"} " +
                         "(${if (state.menusNumbering) "avec menus" else "sans menus"}" +
                         when (state.dvdTitle) { 1 -> ", Play All"; 2 -> ", Marathon : non pris en charge"; else -> "" } + ") · épisode " +
                         "${state.episode ?: state.subtitleEpisode ?: "non identifié"}\n" +
                         "dossier : ${state.folderName ?: "aucun"} · FLAC trouvés : ${state.flacFound} · sous-titres : ${state.subtitles.size}" +
                         (state.lastError?.let { "\nErreur : $it" } ?: "") +
                         "\nJournal : Android/data/<app>/files/dbz.log",
                     color = LaserColors.Muted, fontSize = 13.sp)

                Section("Dossier DBZ (FLAC et sous-titres)")
                TextButton(onClick = onPickFolder) { Text("Changer de dossier…") }

                if (state.flacActive) {
                    Section("Synchro FLAC")
                    Text("drift ${t.driftMs} ms · lissé ${t.smoothedDriftMs} ms · vitesse ${"%.3f".format(t.playbackSpeed)}\n" +
                             "recalages ${t.hardSeekCount} · latence de seek ${t.seekLatencyMs} ms" + (t.error?.let { "\n$it" } ?: ""),
                         color = LaserColors.Muted, fontSize = 13.sp)
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    TextButton(onClick = onDismiss) { Text("Fermer") }
                }
            }
        }
    }
}

@Composable
private fun Section(title: String) =
    Text(title, Modifier.padding(top = 10.dp), color = LaserColors.Accent, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)

@Composable
private fun Choice(label: String, selected: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClick = onClick).padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        RadioButton(selected = selected, onClick = onClick, enabled = enabled)
        Text(label, color = if (enabled) LaserColors.Text else LaserColors.Muted)
    }
}

@Composable
private fun Nudges(title: String, valueMs: Long, steps: List<Long>, onNudge: (Long) -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        Text("$title : ${if (valueMs > 0) "+" else ""}$valueMs ms", Modifier.weight(1f), fontSize = 14.sp)
        steps.forEach { step -> TextButton(onClick = { onNudge(step) }) { Text(if (step > 0) "+$step" else "$step") } }
    }
}
