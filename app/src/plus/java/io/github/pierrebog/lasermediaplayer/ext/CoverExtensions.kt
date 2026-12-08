package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.util.Log
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.TextUnit
import io.github.manadthan.lmpplus.cover.LocalCoverStore
import io.github.manadthan.lmpplus.cover.LocalCovers
import io.github.manadthan.lmpplus.storage.UserPrefsStore
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.ui.theme.BodyFamily
import io.github.pierrebog.lasermediaplayer.ui.theme.LaserColors
import java.io.File

/**
 * FEAT-002 — l'image du DVD-Video [disc] dans le dossier des jaquettes, nommée d'après son identifiant ou son
 * étiquette de volume ; null pour les autres disques (Q1), sans dossier, ou sans image lisible. Appelée hors du
 * fil principal (DriveRepository.nameFilm) ; ne lève jamais d'exception.
 */
internal fun localCover(context: Context, disc: DiscInfo): File? {
    if (disc.kind != DiscKind.DVD_VIDEO) return null
    val local = try {
        LocalCoverStore.find(context, disc.title, disc.discId)
    } catch (e: Exception) {
        Log.w(LASER_TAG, "FEAT-002: local cover lookup failed", e)
        null
    }
    if (local != null) return local
    return try {
        CloudMediaHost.findCover(context, disc.title, disc.discId)
    } catch (e: Exception) {
        Log.w(LASER_TAG, "FEAT-014: cloud cover lookup failed", e)
        null
    }
}

/**
 * FEAT-002, S7/Q4 — sous le titre du disque, le nom à donner à son image : seulement pour un DVD-Video, le
 * dossier des jaquettes choisi, et une fois la recherche finie sans image locale.
 */
@Composable
internal fun DiscCoverHint(disc: DiscInfo, textSize: TextUnit) {
    CoverHint(disc, textSize)
    CopyDiscEntry(disc, textSize)   // FEAT-007b : « Copier ce disque dans la bibliothèque », sous le titre du disque
}

@Composable
private fun CoverHint(disc: DiscInfo, textSize: TextUnit) {
    if (disc.kind != DiscKind.DVD_VIDEO || !disc.lookupDone || disc.localCover != null) return
    val context = LocalContext.current
    /* Préférences en mémoire (SharedPreferences) : lecture immédiate, à jour au retour des options. */
    UserPrefsStore(context).coverTreeUri ?: return
    val name = LocalCovers.expectedName(disc.title, disc.discId) ?: return
    val text = stringResource(R.string.cover_expected, name)
    Text(text, color = LaserColors.Muted, fontFamily = BodyFamily, fontSize = textSize)
}
