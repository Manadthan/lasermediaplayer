package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import io.github.manadthan.lmpplus.image.IsoImage
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscImage
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * FEAT-001 — « Ouvrir une image ISO » sous « Aucun lecteur détecté » : le sélecteur de fichiers d'Android, puis
 * la lecture de l'image sur le menu du DVD, par le même chemin que « Ouvrir avec » (`DiscImage.request`).
 * Annuler le sélecteur ne fait rien (S4) ; un fichier qui n'est pas une image lisible donne un message (S5).
 */
@Composable
internal fun rememberNoDriveAction(onPlay: (PlaybackRequest) -> Unit): HomeAction? {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val play by rememberUpdatedState(onPlay)
    var notAnImage by remember { mutableStateOf(false) }
    var pendingResume by remember { mutableStateOf<Pair<PlaybackRequest, io.github.pierrebog.lasermediaplayer.resume.ResumePoint>?>(null) }
    /* Le type MIME d'un .iso varie selon les appareils : tous les fichiers, puis extension et en-tête vérifiés. */
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            when (val choice = withContext(Dispatchers.IO) { choose(context, uri) }) {
                is IsoImage.Choice.Play -> {
                    val point = LocalIsoLibrary.resumePoint(context, choice.request)
                    if (point != null) pendingResume = choice.request to point
                    else {
                        LocalIsoLibrary.recordLastPlayed(context, "LOCAL", choice.request.disc.title, uri.toString(), choice.request.disc.discId)
                        play(choice.request)
                    }
                }
                IsoImage.Choice.NotAnImage -> notAnImage = true
            }
        }
    }

    if (notAnImage) AlertDialog(
        onDismissRequest = { notAnImage = false },
        text = { Text(stringResource(R.string.iso_not_readable)) },
        confirmButton = {
            TextButton(onClick = { notAnImage = false }) { Text(stringResource(android.R.string.ok)) }
        },
    )

    pendingResume?.let { (req, point) ->
        AlertDialog(
            onDismissRequest = { pendingResume = null },
            title = { Text(req.disc.title) },
            text = { Text(LocalIsoLibrary.resumeDialogText(context, req.disc.discId, req.disc.title, point)) },
            confirmButton = {
                TextButton(onClick = {
                    pendingResume = null
                    req.image?.let { LocalIsoLibrary.recordLastPlayed(context, "LOCAL", req.disc.title, it.toString(), req.disc.discId) }
                    play(req.copy(resume = point))
                }) {
                    Text(stringResource(R.string.cloud_resume))
                }
            },
            dismissButton = {
                TextButton(onClick = {
                    pendingResume = null
                    req.image?.let { LocalIsoLibrary.recordLastPlayed(context, "LOCAL", req.disc.title, it.toString(), req.disc.discId) }
                    play(req)
                }) {
                    Text(stringResource(R.string.cloud_from_start))
                }
            },
        )
    }

    val label = stringResource(R.string.open_iso_image)
    return remember(label, picker) { HomeAction(label, R.drawable.ic_disc) { picker.launch(arrayOf("*/*")) } }
}

private fun choose(context: Context, uri: Uri): IsoImage.Choice<PlaybackRequest> {
    val header = try {
        context.contentResolver.openInputStream(uri)?.use(IsoImage::readHeader)
    } catch (e: Exception) {
        Log.w(LASER_TAG, "FEAT-001: cannot read the chosen file", e)
        null
    }
    return IsoImage.decide(displayName(context, uri), header) { DiscImage.request(context, uri) }
        .also { if (it == IsoImage.Choice.NotAnImage) Log.i(LASER_TAG, "FEAT-001: not a DVD ISO image") }
}

private fun displayName(context: Context, uri: Uri): String? = try {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    } ?: uri.lastPathSegment
} catch (e: Exception) {
    null
}
