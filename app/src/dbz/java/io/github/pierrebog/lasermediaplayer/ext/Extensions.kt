package io.github.pierrebog.lasermediaplayer.ext

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import io.github.manadthan.dbzdvd.session.DbzPlaybackController
import io.github.manadthan.dbzdvd.session.DiscPlayer
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import io.github.pierrebog.lasermediaplayer.ui.player.PillButton

/** Édition DBZ : la piste FLAC synchronisée des DVD Dragon Ball Z Pony Canyon. */
fun playbackExtensions(app: LaserApp): List<PlaybackExtension> = listOf(DbzExtension(app))

private class DbzExtension(private val app: LaserApp) : PlaybackExtension {
    override fun open(request: PlaybackRequest, player: PlayerAccess): PlaybackSession? {
        if (request.row.kind != DiscKind.DVD_VIDEO) return null
        val controller = DbzPlaybackController.open(
            context = app,
            discLabel = request.disc.title,
            discId = request.disc.discId,
            // Avec les menus, dvdnav numérote les titres comme le disque (0 = menus) ; sans, dvdread depuis 0.
            menusNumbering = request.row.mode == PlayMode.MENUS,
            player = object : DiscPlayer {
                override val title get() = player.title
                override val timeMs get() = player.timeMs
                override val isPlaying get() = player.isPlaying
                override fun setVolume(volume: Int) { player.volume = volume }
            },
        ) ?: return null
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

    override val controls: @Composable (Dp, TextUnit) -> Unit = { height, fontSize -> DbzControls(c, height, fontSize) }
}

/** Contrôles minimaux (M3) : dossier des FLAC, piste audio, décalage ±50 ms. L'interface complète vient en M5. */
@Composable
private fun DbzControls(c: DbzPlaybackController, height: Dp, fontSize: TextUnit) {
    val state by c.state.collectAsState()
    val context = LocalContext.current
    val pickFolder = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            context.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            c.setFlacFolder(uri)
        }
    }
    if (!state.flacFolderSet) {
        PillButton(R.drawable.ic_audio, "Dossier FLAC", "Choisir le dossier des pistes FLAC DBZ", height, fontSize,
                   onClick = { pickFolder.launch(null) }, translucent = true)
        return
    }
    if (state.inMenu || state.episode == null) return
    val label = state.options.firstOrNull { it.id == state.selectedId }?.label ?: "DVD"
    PillButton(R.drawable.ic_audio, label, "Piste DBZ : $label (changer)", height, fontSize,
               onClick = c::cycleAudioTrack, translucent = true, selected = state.flacActive)
    if (state.flacActive) {
        PillButton(R.drawable.ic_audio, "−50", "Décalage FLAC −50 ms (${state.userOffsetMs} ms)", height, fontSize,
                   onClick = { c.nudgeOffsetMs(-50) }, translucent = true)
        PillButton(R.drawable.ic_audio, "+50", "Décalage FLAC +50 ms (${state.userOffsetMs} ms)", height, fontSize,
                   onClick = { c.nudgeOffsetMs(50) }, translucent = true)
    }
}
