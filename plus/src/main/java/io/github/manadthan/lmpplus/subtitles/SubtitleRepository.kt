package io.github.manadthan.lmpplus.subtitles

import io.github.manadthan.lmpplus.cd.CdFiles
import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.documentfile.provider.DocumentFile
import java.io.File

private const val TAG = "LmpPlus/Subtitles"

/**
 * Sous-titres externes (.srt, .ass, .ssa, .vtt) rangés avec les FLAC, dans le dossier choisi par l'utilisateur
 * (sous-dossiers sur 2 niveaux, comme CatalogRepository.discoverTracksForEpisode). Un fichier choisi est copié
 * dans le cache de l'app : libVLC n'ouvre pas les adresses content:// du SAF.
 */
class SubtitleRepository(private val context: Context) {

    /** Les sous-titres de l'épisode, triés (français d'abord), avec leur adresse SAF. */
    fun discover(treeUri: Uri?, episodeNumber: Int): List<Pair<ExternalSubtitle, Uri>> {
        treeUri ?: return emptyList()
        val root = DocumentFile.fromTreeUri(context, treeUri) ?: return emptyList()
        val found = mutableListOf<Pair<ExternalSubtitle, Uri>>()
        fun scan(dir: DocumentFile, prefix: String, depth: Int) {
            for (child in dir.listFiles()) {
                val name = child.name ?: continue
                if (child.isDirectory) {
                    if (depth < 2 && name != CdFiles.ROOT) scan(child, "$prefix$name/", depth + 1)
                    continue
                }
                if (SubtitleNames.isSubtitle(name) && SubtitleNames.matchesEpisode(name, episodeNumber))
                    found += SubtitleNames.subtitleOf(prefix + name) to child.uri
            }
        }
        try { scan(root, "", 0) } catch (e: Exception) { Log.w(TAG, "recherche des sous-titres", e) }
        return found.sortedWith(compareBy({ if (it.first.lang == "fr") 0 else 1 }, { it.first.id }))
    }

    /** Copie locale du fichier, lisible par libVLC ; null en cas d'échec. */
    fun localCopy(subtitle: ExternalSubtitle, uri: Uri): File? = try {
        val dir = File(context.cacheDir, "dbz-subtitles").apply { mkdirs() }
        val safe = subtitle.id.replace(Regex("""[^A-Za-z0-9._-]"""), "_")
        File(dir, safe).also { out ->
            context.contentResolver.openInputStream(uri)?.use { input -> out.outputStream().use { input.copyTo(it) } }
                ?: return null
        }
    } catch (e: Exception) {
        Log.w(TAG, "copie de ${subtitle.id}", e)
        null
    }
}

/** Préférences des sous-titres DBZ (fichier à part : UserPrefsStore reste la copie de v4.0.2). */
class SubtitlePrefs(context: Context) {
    private val prefs = context.getSharedPreferences("dbz_subtitles", Context.MODE_PRIVATE)

    /** Langue choisie en dernier ("" = un fichier sans langue reconnue), null = aucun sous-titre. */
    var preferredLang: String?
        get() = prefs.getString("preferred_lang", null)
        set(value) = prefs.edit().putString("preferred_lang", value).apply()

    fun offsetMs(discKey: String, episode: Int, subtitleId: String): Long =
        prefs.getLong("offset|$discKey|$episode|$subtitleId", 0L)

    fun saveOffsetMs(discKey: String, episode: Int, subtitleId: String, offsetMs: Long) =
        prefs.edit().putLong("offset|$discKey|$episode|$subtitleId", offsetMs).apply()
}
