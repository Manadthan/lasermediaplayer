package io.github.pierrebog.lasermediaplayer.disc

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import android.util.Log
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import io.github.pierrebog.lasermediaplayer.resume.TrackChoice
import io.github.pierrebog.lasermediaplayer.ui.home.PlaybackRequest
import java.io.File

/**
 * A DVD-Video disc image (ISO) opened as a file - from the Files app ("open
 * with"), or `adb shell am start -a android.intent.action.VIEW` - played as
 * the disc would be, with its menus, without a drive. For tests without the
 * drive (docs/dbz/SOCLE-PATCHES.md, M4).
 *
 * libdvdnav takes a path: the image is opened here, and its descriptor given
 * as /proc/self/fd/<fd>, which reopens the same file - a content:// URI has no
 * path of its own.
 */
object DiscImage {

    /** The row an image plays through: dvdnav, the disc's menus. */
    private const val MENUS_MRL = "dvd://"

    /** The playback of [uri], or null if it cannot be read. */
    fun request(context: Context, uri: Uri): PlaybackRequest? {
        val name = displayName(context, uri) ?: return null
        val title = name.substringBeforeLast('.').takeIf { name.endsWith(".iso", ignoreCase = true) } ?: name
        val disc = DiscInfo(
            deviceName = "",
            title = title,
            rows = listOf(DiscRow(MENUS_MRL, DiscKind.DVD_VIDEO, PlayMode.MENUS)),
            audioTracks = emptyList(),
            subtitleTracks = emptyList(),
        )
        return PlaybackRequest(disc, disc.rows.first(), emptyList(), resume = null,
                               tracks = TrackChoice(audioId = null, subtitleId = null), image = uri)
    }

    /** Opens the image for reading: the descriptor to close after playback. */
    fun open(context: Context, uri: Uri): ParcelFileDescriptor? = try {
        if (uri.scheme == "file") ParcelFileDescriptor.open(File(uri.path ?: return null), ParcelFileDescriptor.MODE_READ_ONLY)
        else context.contentResolver.openFileDescriptor(uri, "r")
    } catch (e: Exception) {
        Log.w(LASER_TAG, "cannot open the disc image $uri", e)
        null
    }

    /** An image streamed by Plus's local server (FEAT-006a1, `http://127.0.0.1:…`): played as it is, no file to
     * open; null for a file. */
    fun streamMrl(uri: Uri): String? =
        uri.toString().takeIf { uri.scheme == "http" && uri.host == "127.0.0.1" }

    /** The MRL of [row] on the opened image. */
    fun mrl(row: DiscRow, image: ParcelFileDescriptor): String = row.mrl + "/proc/self/fd/" + image.fd

    private fun displayName(context: Context, uri: Uri): String? = try {
        if (uri.scheme == "file") uri.lastPathSegment
        else context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: uri.lastPathSegment
    } catch (e: Exception) {
        Log.w(LASER_TAG, "cannot read the name of $uri", e)
        null
    }
}
