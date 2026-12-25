package io.github.pierrebog.lasermediaplayer.disc

import android.content.Context
import android.util.Log
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** A CD track as the lookup names it; null where nothing is known. */
data class AlbumTrack(val title: String?, val artist: String?)

/**
 * What the disc lookup found for an audio CD - its CD-Text, or MusicBrainz -
 * or for a DVD-Audio - MusicBrainz.
 *
 * @param tracks in disc order; may be shorter than the disc
 * @param cover the downloaded front cover, if there is one
 * @param discNumber this disc's position in a release of [discCount] discs,
 *   and its own title [discTitle] if it has one; null for a single disc
 */
data class AlbumInfo(
    val title: String?,
    val artist: String?,
    val year: String?,
    val tracks: List<AlbumTrack>,
    val cover: File?,
    val discNumber: Int? = null,
    val discCount: Int? = null,
    val discTitle: String? = null,
)

/**
 * Identifies a CD by its table of contents: the length of each track, as
 * the cdda module computes it from the sectors. Not MusicBrainz's disc ID,
 * which a VLC without the cdda module's table of contents (see
 * [MusicBrainz.TOC_META]) does not give, but stable for a given pressing -
 * and the key of the albums kept since the first versions.
 */
fun tocId(lengthsMs: List<Long>): String = shortHash(lengthsMs.joinToString(","))

/** Identifies a DVD-Audio by its tracks' lengths, as laser.c reads them;
 * apart from the CDs' ids. */
fun dvdaId(lengthsMs: List<Long>): String = "dvda-" + tocId(lengthsMs)

/**
 * What was found for each CD or DVD-Audio, so that a disc seen before needs
 * no network: albums/<id>.json, and its cover in albums/<id>.jpg.
 *
 * In the app's cache: Android may empty it, and the disc is then looked up
 * again.
 */
class AlbumStore(context: Context) {

    private val dir = movedToCache(context, "albums")

    fun coverFile(id: String): File = File(dir.apply { mkdirs() }, "$id.jpg")

    fun load(id: String): AlbumInfo? {
        val file = File(dir, "$id.json")
        if (!file.isFile) return null
        return try {
            val o = JSONObject(file.readText())
            val array = o.optJSONArray("tracks") ?: JSONArray()
            val tracks = (0 until array.length()).map { i ->
                val t = array.getJSONObject(i)
                AlbumTrack(t.stringOrNull("title"), t.stringOrNull("artist"))
            }
            AlbumInfo(o.stringOrNull("title"), o.stringOrNull("artist"), o.stringOrNull("year"),
                      tracks, coverFile(id).takeIf { it.isFile },
                      o.optInt("discNumber").takeIf { it > 0 }, o.optInt("discCount").takeIf { it > 0 },
                      o.stringOrNull("discTitle"))
        } catch (e: Exception) {
            Log.w(LASER_TAG, "unreadable album $id", e)
            null
        }
    }

    fun save(id: String, album: AlbumInfo) {
        val o = JSONObject()
            .put("title", album.title ?: JSONObject.NULL)
            .put("artist", album.artist ?: JSONObject.NULL)
            .put("year", album.year ?: JSONObject.NULL)
            .putOpt("discNumber", album.discNumber)
            .putOpt("discCount", album.discCount)
            .putOpt("discTitle", album.discTitle)
            .put("tracks", JSONArray().apply {
                album.tracks.forEach {
                    put(JSONObject().put("title", it.title ?: JSONObject.NULL)
                                    .put("artist", it.artist ?: JSONObject.NULL))
                }
            })
        try {
            /* The cache may have been emptied since the folder was made. */
            dir.mkdirs()
            writeAtomically(File(dir, "$id.json"), o.toString())
        } catch (e: Exception) {
            Log.w(LASER_TAG, "cannot save album $id", e)
        }
    }

    private fun JSONObject.stringOrNull(key: String): String? =
        if (isNull(key)) null else optString(key).takeIf { it.isNotEmpty() }
}

/**
 * The folder [name] of the app's cache, where the lookups keep what they
 * found. Earlier versions kept it in the app's files: moved, once - else
 * dropped, should the move fail - rather than left there for good.
 */
fun movedToCache(context: Context, name: String): File {
    val dir = File(context.cacheDir, name)
    val old = File(context.filesDir, name)
    if (old.exists()) {
        if (dir.exists() || !old.renameTo(dir)) old.deleteRecursively()
    }
    return dir
}
