package io.github.manadthan.lmpplus.storage

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile

/** Le dossier DBZ (FLAC et sous-titres) choisi par l'utilisateur (SAF). */
object MediaFolder {
    /** Nom affichable du dossier, ou null s'il n'est plus lisible. */
    fun displayName(context: Context, treeUri: Uri): String? =
        runCatching { DocumentFile.fromTreeUri(context, treeUri)?.name }.getOrNull() ?: treeUri.lastPathSegment
}
