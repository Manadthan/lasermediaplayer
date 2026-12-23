package io.github.pierrebog.lasermediaplayer.ui.home

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.runtime.Composable
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.res.stringResource
import io.github.pierrebog.lasermediaplayer.R
import io.github.pierrebog.lasermediaplayer.disc.DiscInfo
import io.github.pierrebog.lasermediaplayer.disc.DiscKind
import io.github.pierrebog.lasermediaplayer.disc.VersionInfo
import io.github.pierrebog.lasermediaplayer.resume.AudioChannel
import io.github.pierrebog.lasermediaplayer.resume.TrackChoice
import io.github.pierrebog.lasermediaplayer.settings.languageCode
import io.github.pierrebog.lasermediaplayer.settings.languageName
import io.github.pierrebog.lasermediaplayer.ui.FormFactor
import io.github.pierrebog.lasermediaplayer.ui.player.FileTrack
import io.github.pierrebog.lasermediaplayer.ui.player.FileTracks

/* The track sheets, shared by the disc screen and the player. */

/** The track sheets a disc's buttons open. */
enum class TrackSheetKind { AUDIO, SUBTITLES }

/**
 * The audio sheet - a Video CD's channels - or the subtitle sheet, showing
 * [choice]. A pick gives the new choice, which the caller applies and saves,
 * then closes the sheet.
 */
@Composable
fun BoxScope.TrackSheets(
    disc: DiscInfo, choice: TrackChoice, sheet: TrackSheetKind, form: FormFactor,
    onChoice: (TrackChoice) -> Unit, onDismiss: () -> Unit,
) {
    when (sheet) {
        TrackSheetKind.AUDIO -> if (disc.kind == DiscKind.VIDEO_CD)
            ChannelSheet(choice, form, onPick = { onChoice(choice.copy(channel = it)) },
                         onDismiss = onDismiss)
        else
            AudioSheet(disc, choice, form, onPick = { onChoice(choice.copy(audioId = it)) },
                       onDismiss = onDismiss)
        TrackSheetKind.SUBTITLES -> SubtitleSheet(disc, choice, form,
            onPick = { onChoice(choice.copy(subtitleId = it, subtitlesOff = it == null)) },
            onDismiss = onDismiss)
    }
}

/**
 * What the audio and subtitle buttons say for [choice]: the audio track -
 * "Français · 5.1", or a Video CD's channel - and the subtitles, or "None".
 * Null for a button the disc has nothing to choose with.
 */
@Composable
fun trackButtonTexts(disc: DiscInfo, choice: TrackChoice): Pair<String?, String?> {
    if (disc.kind == DiscKind.VIDEO_CD) return channelLabel(choice.channel) to null
    /* A new disc plays its first track, as the disc orders them. */
    val audio = if (disc.audioTracks.isEmpty()) null else
        audioTrackShorts(disc.audioTracks)[
            disc.audioTracks.indexOfFirst { it.id == choice.audioId }.coerceAtLeast(0)]
    val subtitles = if (disc.subtitleTracks.isEmpty()) null else {
        val i = disc.subtitleTracks.indexOfFirst { it.id == choice.subtitleId }
        if (i >= 0) subtitleLabels(disc.subtitleTracks)[i] else stringResource(R.string.subtitles_off)
    }
    return audio to subtitles
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun BoxScope.AudioSheet(
    disc: DiscInfo, choice: TrackChoice, form: FormFactor,
    onPick: (Int?) -> Unit, onDismiss: () -> Unit,
) {
    val labels = audioTrackLabels(disc.audioTracks)
    val tracks = disc.audioTracks.mapIndexed { i, t ->
        LabelledTrack(t, labels[i], languageName(t.language) != null, audioTrackLabel(t, i))
    }.alphabetical()
    val options = tracks.map { TrackOption(it.label, audioTrackDetail(it.track)) }
    val selected = tracks.indexOfFirst { it.track.id == choice.audioId }
    TrackSheet(
        title = stringResource(R.string.audio_track),
        options = options, selected = selected, form = form,
        onPick = { i -> onPick(tracks[i].track.id) },
        onDismiss = onDismiss,
    )
}

@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun BoxScope.SubtitleSheet(
    disc: DiscInfo, choice: TrackChoice, form: FormFactor,
    onPick: (Int?) -> Unit, onDismiss: () -> Unit,
) {
    val labels = subtitleLabels(disc.subtitleTracks)
    val tracks = disc.subtitleTracks.mapIndexed { i, t ->
        LabelledTrack(t, labels[i], languageName(t.language) != null, subtitleLabel(t, i))
    }.alphabetical()
    val options = listOf(TrackOption(stringResource(R.string.subtitles_off), null)) +
        tracks.map { TrackOption(it.label, null) }
    val selected = tracks.indexOfFirst { it.track.id == choice.subtitleId } + 1
    TrackSheet(
        title = stringResource(R.string.subtitles),
        options = options, selected = selected, form = form,
        onPick = { i -> onPick(if (i == 0) null else tracks[i - 1].track.id) },
        onDismiss = onDismiss,
    )
}

/* ---- a data disc's file ----------------------------------------------------- */

/**
 * The audio or subtitle sheet of a data disc's file: its own tracks, then
 * the files accompanying it. A pick applies at once, and is not remembered.
 */
@Composable
fun BoxScope.FileTrackSheets(
    tracks: FileTracks, sheet: TrackSheetKind, form: FormFactor,
    onAudio: (String) -> Unit, onSubtitles: (String?) -> Unit, onDismiss: () -> Unit,
) {
    when (sheet) {
        TrackSheetKind.AUDIO -> {
            val labels = fileTrackLabels(tracks.audio)
            TrackSheet(
                title = stringResource(R.string.audio_track),
                options = labels.map { TrackOption(it, null) },
                selected = tracks.audio.indexOfFirst { it.id == tracks.audioSelected },
                form = form,
                onPick = { i -> onAudio(tracks.audio[i].id) },
                onDismiss = onDismiss,
            )
        }
        TrackSheetKind.SUBTITLES -> {
            val labels = fileTrackLabels(tracks.subtitles)
            TrackSheet(
                title = stringResource(R.string.subtitles),
                options = listOf(TrackOption(stringResource(R.string.subtitles_off), null)) +
                    labels.map { TrackOption(it, null) },
                selected = tracks.subtitles.indexOfFirst { it.id == tracks.subtitleSelected } + 1,
                form = form,
                onPick = { i -> onSubtitles(if (i == 0) null else tracks.subtitles[i - 1].id) },
                onDismiss = onDismiss,
            )
        }
    }
}

/** What the audio and subtitle buttons say for a data disc's file: the
 * tracks playing, subtitles "None"; null for a button with nothing to
 * choose - a file without audio, or without subtitles. */
@Composable
fun fileTrackButtonTexts(tracks: FileTracks): Pair<String?, String?> {
    val audio = if (tracks.audio.isEmpty()) null else {
        val i = tracks.audio.indexOfFirst { it.id == tracks.audioSelected }
        fileTrackLabels(tracks.audio)[i.coerceAtLeast(0)]
    }
    val subtitles = if (tracks.subtitles.isEmpty()) null else {
        val i = tracks.subtitles.indexOfFirst { it.id == tracks.subtitleSelected }
        if (i >= 0) fileTrackLabels(tracks.subtitles)[i] else stringResource(R.string.subtitles_off)
    }
    return audio to subtitles
}

/**
 * A data disc's file's tracks' labels: the language's name, in the
 * interface's language - from a code or a name, as libVLC or the
 * accompanying file's name gives it - and the track's title, if any:
 * "Japanese", "English · Signs & Songs". Without a language, "Unknown",
 * numbered when there are several: "Unknown 1", "Unknown 2".
 */
@Composable
fun fileTrackLabels(tracks: List<FileTrack>): List<String> {
    val names = tracks.map { track ->
        track.language?.let { languageCode(it)?.let(::languageName) ?: it.replaceFirstChar(Char::titlecase) }
    }
    val unknowns = names.count { it == null }
    var unknown = 0
    val unknownLabel = stringResource(R.string.file_track_unknown)
    val numbered = (1..unknowns).map { stringResource(R.string.file_track_unknown_n, it) }
    return tracks.mapIndexed { i, track ->
        val name = names[i] ?: if (unknowns > 1) numbered[unknown++] else unknownLabel
        track.title?.let { "$name · $it" } ?: name
    }
}

/** A version's name, its length shown beside it: "Theatrical" for the
 * [theatrical] cut, which TMDB's running time tells; else short or long -
 * shorter or longer than the theatrical cut, or, if none is known, the
 * shortest short and the others long. */
@Composable
fun versionLabel(version: VersionInfo, versions: List<VersionInfo>, theatrical: VersionInfo?): String {
    if (version == theatrical) return stringResource(R.string.version_theatrical)
    val short = if (theatrical != null) version.lengthMs < theatrical.lengthMs
                else version == versions.minByOrNull { it.lengthMs }
    return stringResource(if (short) R.string.version_short else R.string.version_long)
}

/** The versions of the film, the shortest first, with their lengths. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun BoxScope.VersionSheet(
    disc: DiscInfo, version: VersionInfo?, form: FormFactor,
    onPick: (VersionInfo) -> Unit, onDismiss: () -> Unit,
) {
    val versions = disc.versions
    val theatrical = disc.theatrical
    TrackSheet(
        title = stringResource(R.string.version),
        options = versions.map {
            TrackOption(versionLabel(it, versions, theatrical), formatTime(it.lengthMs))
        },
        selected = versions.indexOf(version), form = form,
        onPick = { i -> onPick(versions[i]) },
        onDismiss = onDismiss,
    )
}

@Composable
fun channelLabel(channel: AudioChannel): String = stringResource(
    when (channel) {
        AudioChannel.STEREO -> R.string.channel_stereo
        AudioChannel.LEFT -> R.string.channel_left
        AudioChannel.RIGHT -> R.string.channel_right
    }
)

/** VCD: some discs carry one language per channel. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun BoxScope.ChannelSheet(
    choice: TrackChoice, form: FormFactor,
    onPick: (AudioChannel) -> Unit, onDismiss: () -> Unit,
) {
    val channels = AudioChannel.entries
    val both = stringResource(R.string.channel_all_speakers)
    TrackSheet(
        title = stringResource(R.string.audio_track),
        options = channels.map {
            TrackOption(channelLabel(it), if (it == AudioChannel.STEREO) null else both)
        },
        selected = channels.indexOf(choice.channel), form = form,
        onPick = { i -> onPick(channels[i]) },
        onDismiss = onDismiss,
    )
}
