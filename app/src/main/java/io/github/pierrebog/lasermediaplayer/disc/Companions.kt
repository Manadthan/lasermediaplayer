package io.github.pierrebog.lasermediaplayer.disc

import io.github.pierrebog.lasermediaplayer.settings.languageCode
import java.util.Locale

/**
 * A subtitle or audio file accompanying a data disc's video file: in its
 * folder, named as the video - "episode_8.srt" - or starting with its name
 * - "episode_8-en.srt", "episode_8.forced.en.srt" for "episode_8.avi".
 * libVLC plays it as a slave of the video.
 *
 * @param audio an audio track rather than subtitles
 * @param language the language its name ends with, as an ISO 639 code; null
 *                 when it names none
 */
data class CompanionFile(val entry: DataEntry, val audio: Boolean, val language: String?) {
    /** A text subtitle file - not a VobSub, which carries its tracks'
     * languages: its language is its name's alone. */
    val textSubtitles: Boolean
        get() = !audio && !entry.name.endsWith(".idx", ignoreCase = true)
}

object Companions {
    /* What libVLC reads as a slave: its subtitle demuxers (subtitle, vobsub
     * and webvtt), and the audio formats a separate track comes in. */
    private val SUBTITLE_EXTENSIONS = setOf("srt", "ass", "ssa", "vtt", "sub", "idx")
    private val AUDIO_EXTENSIONS = setOf(
        "mka", "ac3", "eac3", "dts", "aac", "m4a", "mp3", "flac", "ogg", "opus", "wav")

    /* What may follow the video's name in a companion's: a separator. */
    private const val SEPARATORS = ".-_ ([])"

    /* Words ending a name that are not its language, though Android would
     * take them for one: "SDH" is Southern Kurdish to it. */
    private val NOT_LANGUAGES = setOf("sdh", "cc")

    /**
     * The companions of [video] among [entries], its folder's: subtitles
     * first, then audio, each by name. A file another video's name fits
     * better - "episode_80.srt" for "episode_80.avi" rather than for
     * "episode_8.avi" - is that one's. Case is ignored. A VobSub's .sub is
     * read through its .idx, which is offered in its place.
     */
    fun of(video: DataEntry, entries: List<DataEntry>): List<CompanionFile> {
        if (video.media != MediaType.VIDEO) return emptyList()
        val videos = entries.filter { it.media == MediaType.VIDEO }.map { baseOf(it.name) }
        val own = baseOf(video.name)
        val files = entries.filter { !it.folder && extensionOf(it.name) in SUBTITLE_EXTENSIONS + AUDIO_EXTENSIONS }
        val idx = files.filter { extensionOf(it.name) == "idx" }.map { baseOf(it.name) }.toSet()

        return files.mapNotNull { file ->
            val base = baseOf(file.name)
            val extension = extensionOf(file.name)
            if (extension == "sub" && base in idx) return@mapNotNull null
            /* The longest video name it starts with is its video's. */
            val owner = videos.filter { fits(base, it) }.maxByOrNull { it.length } ?: return@mapNotNull null
            if (owner != own) return@mapNotNull null
            CompanionFile(file, audio = extension in AUDIO_EXTENSIONS, language = languageOf(base.substring(own.length)))
        }.sortedWith(compareBy<CompanionFile> { it.audio }.thenBy { it.entry.name.lowercase(Locale.ROOT) })
    }

    /* [base] is [video]'s name, or starts with it and a separator. */
    private fun fits(base: String, video: String): Boolean =
        base == video || (base.startsWith(video) && base[video.length] in SEPARATORS)

    /* The language the last word of [suffix] names - a code, ISO 639-1 or
     * 639-2, or a name, in English or the interface's language - or null. */
    private fun languageOf(suffix: String): String? {
        val word = suffix.split(*SEPARATORS.toCharArray()).lastOrNull { it.isNotEmpty() } ?: return null
        if (word.length < 2 || word.lowercase(Locale.ROOT) in NOT_LANGUAGES) return null
        return languageCode(word)
    }

    /* The name without its extension, in lower case. */
    private fun baseOf(name: String): String =
        name.substringBeforeLast('.', name).lowercase(Locale.ROOT)

    private fun extensionOf(name: String): String =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT)
}
