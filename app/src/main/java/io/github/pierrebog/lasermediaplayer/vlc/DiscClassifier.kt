package io.github.pierrebog.lasermediaplayer.vlc

import android.net.Uri
import android.util.Log
import io.github.pierrebog.lasermediaplayer.LASER_TAG
import io.github.pierrebog.lasermediaplayer.disc.DataEntry
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.disc.LaserMrl
import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.disc.RegionMismatch
import io.github.pierrebog.lasermediaplayer.disc.TrackLists
import kotlin.time.Duration.Companion.seconds
import org.videolan.libvlc.interfaces.IMedia

/** What a classification found. */
sealed interface Classification {
    data class Disc(val disc: DiscInfo) : Classification
    /** Nothing to play: an empty drive, an open tray, a drive that did not
     * become ready. laser.c does not say which: the drive does
     * ([io.github.pierrebog.lasermediaplayer.drive.LaserDrive.poll]). */
    data object NoDisc : Classification
    /** laser.c could not open the drive: its claim refused, the device gone,
     * or not an optical drive. */
    data object Unopened : Classification
    /** The browse did not end in time. */
    data object TimedOut : Classification
}

/**
 * Classifies the disc behind an opened USB descriptor, by parsing
 * "laser-dir://<fd>" through VLC's laser access module: laser.c identifies
 * the disc with liblaser and lists one item per way of playing it, with the
 * title and, for a video disc, its tracks as extra metadata. See
 * [MediaParser].
 *
 * One classification at a time; the caller (DriveRepository) classifies
 * drives one after the other.
 */
class DiscClassifier(engine: VlcEngine) {

    private val parser = MediaParser(engine, "laser-classifier")

    /**
     * @param fd an opened, permission-granted USB descriptor, owned by the
     *           caller and kept open until this returns
     * @return the disc; or nothing to play; or a drive laser.c could not
     *         open; or a browse that timed out
     */
    suspend fun classify(fd: Int, deviceName: String): Classification =
        when (val parsed = parser.parse(LaserMrl.classification(fd), listOf(METADATA_OPTION),
                                        CLASSIFY_TIMEOUT_MS, SAFETY_TIMEOUT) { discOf(it, deviceName) }) {
            is Parsed.Done -> parsed.value
            /* libVLC's own timeout interrupts the parse and ends it; the
             * safety one only stops waiting for it. */
            Parsed.NeverEnded -> {
                Log.w(LASER_TAG, "classification of $deviceName never ended")
                Classification.TimedOut
            }
            Parsed.TimedOut -> {
                Log.w(LASER_TAG, "classification of $deviceName timed out")
                Classification.TimedOut
            }
            Parsed.Failed -> {
                Log.w(LASER_TAG, "classification of $deviceName failed to open the drive")
                Classification.Unopened
            }
        }

    /**
     * The entries of the data disc's folder [path] (see [DataEntry.path]),
     * folders first, by name, as laser.c sorts them; null if it could not be
     * read. Through the same parser as classification: the caller
     * (DriveRepository) runs one or the other at a time.
     *
     * @param fd the drive's opened descriptor, kept open until this returns
     */
    suspend fun listFolder(fd: Int, path: String, deviceName: String): List<DataEntry>? =
        when (val parsed = parser.parse(LaserMrl.dataFolder(fd, path), emptyList(),
                                        LIST_TIMEOUT_MS, LIST_SAFETY_TIMEOUT, ::entriesOf)) {
            is Parsed.Done -> parsed.value
            else -> {
                Log.w(LASER_TAG, "$deviceName: cannot list '$path' ($parsed)")
                null
            }
        }

    /* Each item is a folder (laser-dir://) or a file (laser://), named as
     * the disc names it, a file with its size. */
    private fun entriesOf(medias: List<IMedia>): List<DataEntry> = medias.mapNotNull { media ->
        val mrl = media.uri?.toString() ?: return@mapNotNull null
        val path = LaserMrl.dataPathOf(mrl)?.takeIf { it.length > 1 } ?: run {
            Log.w(LASER_TAG, "unexpected folder entry '$mrl', ignored")
            return@mapNotNull null
        }
        val name = media.getMeta(IMedia.Meta.Title)?.takeIf { it.isNotEmpty() }
            ?: Uri.decode(path.substringAfterLast('/'))
        DataEntry(name, path, folder = mrl.startsWith("laser-dir://"),
                  size = media.getMetaExtra(SIZE_META)?.toLongOrNull() ?: 0)
    }

    private fun discOf(medias: List<IMedia>, deviceName: String): Classification {
        val rows = medias.mapNotNull { media ->
            val mrl = media.uri?.toString() ?: return@mapNotNull null
            LaserMrl.rowOf(mrl).also {
                if (it == null) Log.w(LASER_TAG, "unexpected row MRL '$mrl', ignored")
            }
        }
        if (rows.isEmpty()) {
            Log.d(LASER_TAG, "$deviceName: nothing to play")
            return Classification.NoDisc
        }

        for (media in medias) {
            Log.d(LASER_TAG, "row ${media.uri}: audio=${media.getMetaExtra(TrackLists.AUDIO_META)
                ?.replace('\n', '|')} spu=${media.getMetaExtra(TrackLists.SPU_META)?.replace('\n', '|')}" +
                " id=${media.getMetaExtra(DISC_ID_META)} length=${media.duration}" +
                " dvda=${media.getMetaExtra(DVDA_TRACKS_META)?.replace('\n', '|')}" +
                " aacs=${media.getMetaExtra(AACS_META)} bdj=${media.getMetaExtra(BDJ_META)}" +
                " decoys=${media.getMetaExtra(DECOYS_META)} region=${media.getMetaExtra(REGION_META)}" +
                " versions=${media.getMetaExtra(TrackLists.VERSIONS_META)?.replace('\n', '|')}" +
                " episodes=${media.getMetaExtra(TrackLists.EPISODES_META)?.replace('\n', '|')}")
        }

        /* Every row carries the disc's title; the video rows carry the tracks. */
        val first = medias.first()
        val video = medias.firstOrNull { it.getMetaExtra(TrackLists.AUDIO_META) != null }
        /* A Blu-ray's versions mark their tracks by PID. */
        val bluray = rows.any { it.kind == DiscKind.BLURAY }
        val audioBase = if (bluray) TrackLists.BLURAY_AUDIO_BASE else 0
        val spuBase = if (bluray) TrackLists.BLURAY_SPU_BASE else 0
        val versions = video?.getMetaExtra(TrackLists.VERSIONS_META)
        return Classification.Disc(DiscInfo(
            deviceName = deviceName,
            title = first.getMeta(IMedia.Meta.Title).orEmpty(),
            rows = rows,
            audioTracks = TrackLists.parseAudio(video?.getMetaExtra(TrackLists.AUDIO_META)),
            subtitleTracks = TrackLists.parseSubtitles(video?.getMetaExtra(TrackLists.SPU_META)),
            versions = TrackLists.parseVersions(versions, audioBase, spuBase),
            variants = TrackLists.parseVariants(versions, audioBase, spuBase),
            episodes = TrackLists.parseEpisodes(video?.getMetaExtra(TrackLists.EPISODES_META)),
            discId = medias.firstNotNullOfOrNull { it.getMetaExtra(DISC_ID_META) },
            mainLengthMs = medias.firstNotNullOfOrNull { media ->
                media.duration.takeIf { it > 0 } } ?: 0,
            /* The "#title" laser.c ends the row without menus with. */
            mainTitle = rows.firstOrNull { it.kind == DiscKind.DVD_VIDEO &&
                                           it.mode == PlayMode.NO_MENUS }
                ?.let { LaserMrl.titleOf(it.mrl) }?.takeIf { it >= 1 },
            dvdaTracks = medias.firstNotNullOfOrNull { it.getMetaExtra(DVDA_TRACKS_META) }
                .orEmpty().lineSequence().mapNotNull { it.trim().toLongOrNull() }.toList(),
            aacs = when (medias.firstNotNullOfOrNull { it.getMetaExtra(AACS_META) }) {
                "1" -> true
                "0" -> false
                else -> null
            },
            bdj = medias.any { it.getMetaExtra(BDJ_META) == "1" },
            decoys = medias.any { it.getMetaExtra(DECOYS_META) == "1" },
            region = RegionMismatch.parse(medias.firstNotNullOfOrNull { it.getMetaExtra(REGION_META) }),
        ))
    }

    private companion object {
        /* laser.c reads what follows only when asked. */
        const val METADATA_OPTION = ":laser-metadata"
        /* A Blu-ray reads every playlist and starts libaacs: generous.
         * libVLC's, in milliseconds. */
        const val CLASSIFY_TIMEOUT_MS = 60_000
        /* In case libVLC never ends the parse: past its own timeout, and
         * past liblaser's longest wait, which no interrupt cuts short. */
        val SAFETY_TIMEOUT = 90.seconds
        /* Set by laser.c: the DVD's, Blu-ray's or Video CD's disc ID. The
         * main title's length is the item's duration. */
        const val DISC_ID_META = "laser-disc-id"
        /* Set by laser.c on a DVD-Audio row: its tracks' lengths in
         * milliseconds, one per line. */
        const val DVDA_TRACKS_META = "laser-dvda-tracks"
        /* Set by laser.c on a Blu-ray row: "1" if AACS-protected, "0" if
         * not. */
        const val AACS_META = "laser-aacs"
        /* Set by laser.c on a Blu-ray row: "1" if its index has titles
         * written in Java (BD-J); absent otherwise. */
        const val BDJ_META = "laser-bdj"
        /* Set by laser.c on a DVD's video rows: "1" if the disc has decoys,
         * "disc,drive" region masks if the drive's region forbids it. */
        const val DECOYS_META = "laser-decoys"
        const val REGION_META = "laser-region"
        /* A data disc's folder: listed within a few reads, but the drive
         * may have to spin up first. libVLC's, in milliseconds. */
        const val LIST_TIMEOUT_MS = 30_000
        val LIST_SAFETY_TIMEOUT = 45.seconds
        /* Set by laser.c on a data disc's file: its size in bytes. */
        const val SIZE_META = "laser-size"
    }
}
