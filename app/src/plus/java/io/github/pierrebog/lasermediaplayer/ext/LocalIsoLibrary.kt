package io.github.pierrebog.lasermediaplayer.ext

import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.util.Log
import io.github.manadthan.lmpplus.cover.LocalCoverStore
import io.github.manadthan.lmpplus.storage.EpisodeBookmark
import io.github.manadthan.lmpplus.storage.EpisodeBookmarkStore
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import io.github.pierrebog.lasermediaplayer.LaserApp
import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.resume.ResumePoint
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import io.github.pierrebog.lasermediaplayer.ui.home.formatDuration
import java.io.File

internal data class LocalIsoItem(
    val uri: Uri,
    val name: String,
    val title: String,
    val sizeBytes: Long,
)

/**
 * Bibliothèque d'images ISO locales (dossier SAF) unifiée avec la grille cloud,
 * avec jaquettes locales (FEAT-002) ou cloud (FEAT-014) et reprise enrichie par épisode.
 */
internal object LocalIsoLibrary {
    private const val PREFS = "local_iso_library"
    private const val KEY_TREE_URI = "tree_uri"

    fun folderUri(context: Context): Uri? =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_TREE_URI, null)?.let(Uri::parse)

    fun setFolderUri(context: Context, uri: Uri?) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().apply {
                if (uri == null) remove(KEY_TREE_URI) else putString(KEY_TREE_URI, uri.toString())
            }.apply()
    }

    /** Liste les fichiers `.iso` dans le dossier SAF configuré (jusqu'à 2 niveaux). Fil IO. */
    fun list(context: Context): List<LocalIsoItem> {
        val tree = folderUri(context) ?: return emptyList()
        val rootDocId = try { DocumentsContract.getTreeDocumentId(tree) } catch (e: Exception) {
            Log.w(LASER_TAG, "local ISO folder unreadable", e)
            return emptyList()
        }
        val projection = arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_SIZE,
        )
        val out = mutableListOf<LocalIsoItem>()
        fun scan(parentDocId: String, depth: Int) {
            val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(tree, parentDocId)
            context.contentResolver.query(childrenUri, projection, null, null, null)?.use { c ->
                while (c.moveToNext()) {
                    val docId = c.getString(0) ?: continue
                    val name = c.getString(1) ?: continue
                    val mime = c.getString(2)
                    val size = if (c.isNull(3)) 0L else c.getLong(3)
                    if (mime == DocumentsContract.Document.MIME_TYPE_DIR) {
                        if (depth < 2) scan(docId, depth + 1)
                    } else if (name.endsWith(".iso", ignoreCase = true)) {
                        val docUri = DocumentsContract.buildDocumentUriUsingTree(tree, docId)
                        out += LocalIsoItem(docUri, name, name.substringBeforeLast('.'), size)
                    }
                }
            }
        }
        try { scan(rootDocId, 0) } catch (e: Exception) { Log.w(LASER_TAG, "local ISO scan failed", e) }
        return out.sortedBy { it.title.lowercase() }
    }

    /** Jaquette d'un ISO local : dossier local FEAT-002 d'abord, puis repli cloud FEAT-014. Fil IO. */
    fun findCover(context: Context, title: String): File? =
        runCatching { LocalCoverStore.find(context, title, null) }.getOrNull()
            ?: runCatching { CloudMediaHost.findCover(context, title, null) }.getOrNull()

    /** Point de reprise natif Laser Media Player pour un ISO local (menus DVD). */
    fun resumePoint(context: Context, request: PlaybackRequest): ResumePoint? =
        (context.applicationContext as LaserApp).resume.resumePoint(request.disc)
            ?.takeIf { it.mode == PlayMode.MENUS && it.title >= 0 && it.timeMs >= EpisodeBookmarkStore.MIN_SAVE_MS }

    /** FEAT-020b — [resumePoint] après une synchro de la progression attendue au plus 2 s (si elle est activée). */
    suspend fun freshResumePoint(context: Context, request: PlaybackRequest): ResumePoint? {
        ProgressSyncHost.awaitFresh(context)
        return resumePoint(context, request)
    }

    /** Marque-page d'épisode DBZ enregistré pour un disque (`discId` prioritaire, sinon `title`). */
    fun bookmark(context: Context, discId: String?, title: String): EpisodeBookmark? {
        val store = EpisodeBookmarkStore(context)
        return discId?.let { store.get(it) } ?: store.get(title)
    }

    /** Étiquette courte pour la grille (ex. « Ép. 104 · 12:34 »), ou null si aucun marque-page. */
    fun bookmarkBadge(context: Context, discId: String?, title: String): String? {
        val bm = bookmark(context, discId, title) ?: return null
        return "Ép. ${bm.episode} · ${EpisodeBookmarkStore.formatTime(bm.timeMs)}"
    }

    /** Texte du dialogue de reprise, enrichi avec le numéro d'épisode s'il est connu. */
    fun resumeDialogText(context: Context, discId: String?, title: String, point: ResumePoint): String {
        val bm = bookmark(context, discId, title)
        val timeText = formatDuration(point.timeMs)
        return if (bm != null) "Épisode ${bm.episode} — reprendre à $timeText ?"
        else "Reprendre la lecture à $timeText ?"
    }

    /** Clé de tri naturel (ex. « Vol. 2 » avant « Vol. 10 »). */
    fun naturalSortKey(title: String): String =
        Regex("""\d+""").replace(title.lowercase()) { m -> m.value.padStart(6, '0') }

    /* ---- Dernier volume lu (bouton « Reprendre » sur l'accueil) ---- */

    data class LastPlayed(
        val kind: String, // "OFFLINE", "LOCAL", "CLOUD"
        val title: String,
        val target: String,
        val discId: String?,
    )

    private const val KEY_LAST_KIND = "last_kind"
    private const val KEY_LAST_TITLE = "last_title"
    private const val KEY_LAST_TARGET = "last_target"
    private const val KEY_LAST_DISC_ID = "last_disc_id"

    val lastPlayedVersion = androidx.compose.runtime.mutableIntStateOf(0)

    fun recordLastPlayed(context: Context, kind: String, title: String, target: String, discId: String? = null) {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LAST_KIND, kind)
            .putString(KEY_LAST_TITLE, title)
            .putString(KEY_LAST_TARGET, target)
            .putString(KEY_LAST_DISC_ID, discId)
            .apply()
        lastPlayedVersion.intValue++
    }

    fun lastPlayed(context: Context): LastPlayed? {
        val p = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val kind = p.getString(KEY_LAST_KIND, null) ?: return null
        val title = p.getString(KEY_LAST_TITLE, null) ?: return null
        val target = p.getString(KEY_LAST_TARGET, null) ?: return null
        return LastPlayed(kind, title, target, p.getString(KEY_LAST_DISC_ID, null))
    }

    /* ---- Avancement « Déjà vu » par volume ---- */

    val watchedVersion = androidx.compose.runtime.mutableIntStateOf(0)

    private fun episodesForTitle(title: String): List<Int> {
        val vol = io.github.manadthan.lmpplus.session.CatalogDiscMatch.labelVolume(title) ?: return listOf(1)
        val eps = (3..8).mapNotNull { io.github.manadthan.lmpplus.catalog.PonyCanyonLayout.episodeNumber(vol, it) }
        return if (eps.isEmpty()) listOf(1) else eps
    }

    /** Renvoie (épisodes vus, total) pour un disque, ou null si aucun épisode n'est encore vu. */
    fun watchedProgress(context: Context, discId: String?, title: String): Pair<Int, Int>? {
        val store = EpisodeBookmarkStore(context)
        val watched = (discId?.let { store.watchedEpisodes(it) }.orEmpty() + store.watchedEpisodes(title))
        if (watched.isEmpty()) return null
        val expected = episodesForTitle(title)
        val count = if (expected.size == 1 && expected[0] == 1) watched.size.coerceAtMost(1)
        else watched.count { it in expected }.coerceAtLeast(watched.size.coerceAtMost(expected.size))
        return count.coerceAtMost(expected.size) to expected.size
    }

    /** Bascule tout le volume entre « Vu » et « Non vu ». */
    fun toggleVolumeWatched(context: Context, discId: String?, title: String) {
        val store = EpisodeBookmarkStore(context)
        val expected = episodesForTitle(title)
        val progress = watchedProgress(context, discId, title)
        val allWatched = progress != null && progress.first >= progress.second
        if (allWatched) {
            discId?.let { store.clearWatched(it) }
            store.clearWatched(title)
        } else {
            discId?.let { store.markVolumeWatched(it, expected) }
            store.markVolumeWatched(title, expected)
        }
        watchedVersion.intValue++
    }
}
