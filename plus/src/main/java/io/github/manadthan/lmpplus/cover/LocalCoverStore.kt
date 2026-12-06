package io.github.manadthan.lmpplus.cover

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import io.github.manadthan.lmpplus.storage.UserPrefsStore
import java.io.File

/**
 * FEAT-002 — le dossier des jaquettes (SAF, choisi dans les options) : l'image d'un disque, copiée dans le cache
 * de l'application (`local-covers/`) pour être affichée comme une affiche TMDB (un `File`). La copie porte la date
 * et la taille du fichier source : une image remplacée est recopiée à la prochaine insertion (S4).
 *
 * Jamais d'exception : dossier non choisi, inaccessible (S6) ou image illisible (S5) → null.
 */
object LocalCoverStore {

    private const val TAG = "LmpPlus/Covers"
    private const val CACHE_DIR = "local-covers"

    /** L'image du disque [label]/[discId] dans le dossier des jaquettes, prête à afficher ; null sinon. */
    fun find(context: Context, label: String?, discId: String?): File? {
        val tree = UserPrefsStore(context).coverTreeUri ?: return null
        var files: Map<String, DocumentFile> = emptyMap()
        val cover = LocalCovers.resolve({
            val dir = DocumentFile.fromTreeUri(context, tree)?.takeIf { it.canRead() } ?: return@resolve null
            files = dir.listFiles().filter { it.isFile }.mapNotNull { f -> f.name?.let { it to f } }.toMap()
            files.keys
        }, label, discId) { name -> copy(context, files.getValue(name), name) }
        Log.i(TAG, "FEAT-002: ${label ?: "?"} / ${discId ?: "?"} -> ${cover?.name ?: "aucune image"}")
        return cover
    }

    /** Le dossier est choisi mais n'est plus lisible (supprimé, autorisation perdue, carte retirée). */
    fun inaccessible(context: Context, tree: Uri): Boolean =
        runCatching { DocumentFile.fromTreeUri(context, tree)?.let { !it.exists() || !it.canRead() } ?: true }
            .getOrDefault(true)

    private fun copy(context: Context, source: DocumentFile, name: String): File? {
        val dir = File(context.cacheDir, CACHE_DIR).apply { mkdirs() }
        val target = File(dir, LocalCovers.cacheName(name, source.lastModified(), source.length()))
        if (!target.isFile || target.length() == 0L) {
            val prefix = LocalCovers.cachePrefix(name)
            dir.listFiles()?.filter { it.name.startsWith(prefix) }?.forEach { it.delete() }
            val tmp = File(dir, target.name + ".tmp")
            context.contentResolver.openInputStream(source.uri)?.use { input ->
                tmp.outputStream().use { input.copyTo(it) }
            } ?: return null
            if (!tmp.renameTo(target)) { tmp.delete(); return null }
        }
        /* Une image que le système ne sait pas décoder n'est pas une jaquette (S5). */
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(target.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            Log.w(TAG, "FEAT-002: $name illisible, ignorée")
            target.delete()
            return null
        }
        return target
    }
}
