package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.subtitles.SubtitleNames
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset
import java.nio.charset.CodingErrorAction

/** FEAT-030d — une réplique : début et fin (ms) sur l'axe de l'épisode (vidéo), texte sans balises. */
data class SubtitleCue(val startMs: Long, val endMs: Long, val text: String)

/** FEAT-030d S7 — résultat de la lecture d'un fichier : répliques lisibles, blocs ignorés, encodage reconnu. */
data class SubtitleParse(val cues: List<SubtitleCue>, val ignored: Int, val charset: String)

/**
 * FEAT-030d S3 / S7 / A3 — lecture des sous-titres SRT (et WebVTT, Q3 : texte seul) : UTF-8 (avec ou sans BOM),
 * UTF-16 avec BOM, sinon Windows-1252 (accents corrects) ; une réplique dont la ligne de temps est illisible, dont la
 * fin précède le début ou sans texte est ignorée (comptée dans [SubtitleParse.ignored], une ligne de journal côté
 * appli), les autres sont gardées. Balises `<i>`, `<font …>`, `{\an8}` retirées (pas de style, Q3).
 *
 * Écart à la spec (Journal) : parseur maison plutôt que `SubripParser` de Media3 — celui-ci passe le texte par
 * `android.text.Html`, absent des tests JVM ; le rendu est maison de toute façon (Q1 : pas de `media3-ui`).
 */
object SrtParser {
    private val TIME = """(?:(\d{1,2}):)?(\d{1,2}):(\d{2})[,.](\d{1,3})"""
    private val TIMING = Regex("""^\s*$TIME\s*-->\s*$TIME""")
    private val TAG = Regex("""<[^>]*>|\{\\[^}]*\}""")

    fun parse(bytes: ByteArray): SubtitleParse {
        val (text, charset) = decode(bytes)
        return parseText(text, charset)
    }

    /** Texte et nom de l'encodage : BOM UTF-8 / UTF-16, UTF-8 strict, sinon Windows-1252. */
    fun decode(bytes: ByteArray): Pair<String, String> {
        if (bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte())
            return String(bytes, 3, bytes.size - 3, Charsets.UTF_8) to "UTF-8"
        if (bytes.size >= 2 && bytes[0] == 0xFF.toByte() && bytes[1] == 0xFE.toByte())
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16LE) to "UTF-16LE"
        if (bytes.size >= 2 && bytes[0] == 0xFE.toByte() && bytes[1] == 0xFF.toByte())
            return String(bytes, 2, bytes.size - 2, Charsets.UTF_16BE) to "UTF-16BE"
        return try {
            Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(bytes)).toString() to "UTF-8"
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-1252")) to "windows-1252"
        }
    }

    fun parseText(text: String, charset: String = "UTF-8"): SubtitleParse {
        val cues = ArrayList<SubtitleCue>()
        var ignored = 0
        var start = -1L
        var end = -1L
        val lines = ArrayList<String>()
        var inCue = false
        var garbage = false

        fun flush() {
            if (inCue) {
                // un numéro de réplique collé au bloc suivant (ligne vide manquante) n'est pas du texte
                val body = lines.map { it.replace(TAG, "").trim() }.filter { it.isNotEmpty() }.joinToString("\n")
                if (body.isEmpty()) ignored++ else cues += SubtitleCue(start, end, body)
            } else if (garbage) ignored++
            inCue = false; garbage = false; lines.clear()
        }

        val all = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for ((i, raw) in all.withIndex()) {
            val line = raw.trimEnd()
            val m = TIMING.find(line)
            if (m != null) {
                if (inCue && lines.isNotEmpty() && lines.last().trim().all { it.isDigit() }) lines.removeAt(lines.size - 1)
                flush()
                val g = m.groupValues
                val s = ms(g[1], g[2], g[3], g[4])
                val e = ms(g[5], g[6], g[7], g[8])
                if (e <= s) { garbage = true; continue }
                start = s; end = e; inCue = true
                continue
            }
            if (line.isBlank()) { flush(); continue }
            if (inCue) { lines += line; continue }
            if (garbage) continue
            val t = line.trim()
            if (i == 0 && t.startsWith("WEBVTT")) continue
            if (t.all { it.isDigit() } && all.getOrNull(i + 1)?.let { TIMING.containsMatchIn(it) } == true) continue  // n° de réplique
            garbage = true
        }
        flush()
        return SubtitleParse(cues.sortedBy { it.startMs }, ignored, charset)
    }

    private fun ms(h: String, m: String, s: String, frac: String): Long {
        val f = frac.padEnd(3, '0').take(3).toLong()
        return ((h.ifEmpty { "0" }.toLong() * 60 + m.toLong()) * 60 + s.toLong()) * 1000 + f
    }
}

/**
 * FEAT-030d S3 / A3 — les répliques d'un épisode sur l'axe de la vidéo. L'horloge de lecture est celle du FLAC
 * (FEAT-030b) : la position du lecteur est convertie par [FlacTimeMap.toVideoMs] — la conversion appliquée aux images
 * (`EpisodePlayer.positionMs`) — avant de chercher la réplique ; les temps SRT ne sont jamais modifiés (Q4 : pas de
 * décalage réglable).
 */
class SubtitleTrack(val lang: String, cues: List<SubtitleCue>) {
    val cues: List<SubtitleCue> = cues.sortedBy { it.startMs }
    private val boundaries: LongArray = this.cues.flatMap { listOf(it.startMs, it.endMs) }.distinct().sorted().toLongArray()

    /** Texte affiché à la position [videoMs] (répliques qui se chevauchent : l'une sous l'autre), ou null. */
    fun textAt(videoMs: Long): String? {
        var out: StringBuilder? = null
        for (c in cues) {
            if (c.startMs > videoMs) break
            if (videoMs < c.endMs) { out = (out?.append('\n') ?: StringBuilder()).append(c.text) }
        }
        return out?.toString()
    }

    /** Texte affiché quand le lecteur (horloge FLAC) est à [flacMs], pour la piste de [map]. */
    fun textAtPlayer(flacMs: Long, map: FlacTimeMap): String? = textAt(map.toVideoMs(flacMs))

    /** Prochain changement d'affichage (début ou fin d'une réplique) strictement après [videoMs], ou null. */
    fun nextChangeAfter(videoMs: Long): Long? {
        var lo = 0; var hi = boundaries.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (boundaries[mid] <= videoMs) lo = mid + 1 else hi = mid }
        return boundaries.getOrNull(lo)
    }
}

/** FEAT-030d S2 / S3 — sous-titres d'un épisode trouvés sur Drive : une entrée par langue (FR, EN, JA). */
object EpisodeSubtitles {
    val LANGS = listOf("fr", "en", "ja")
    /** Formats lus (Q3) : SRT, WebVTT (texte seul) ; ASS / SSA ne sont pas proposés. */
    val READABLE = setOf("srt", "vtt")

    /** Fichiers de sous-titres lisibles de la liste [files] d'un dossier. */
    fun readable(files: List<CloudFile>): List<CloudFile> =
        files.filter { it.path.substringAfterLast('.', "").lowercase(java.util.Locale.ROOT) in READABLE }

    /**
     * Sous-titres de l'épisode [episode] parmi [files] (dossier des sous-titres, par défaut celui des FLAC, et ses sous-dossiers) :
     * `SubtitleNames.matchesEpisode` (pas `DBZ_1103_FR.srt` pour le 103), langue d'après le chemin ; pour une langue
     * trouvée deux fois, le `.srt` puis le chemin le plus court.
     */
    fun forEpisode(episode: Int, files: List<CloudFile>): Map<String, CloudFile> =
        byLanguage(files.filter {
            SubtitleNames.matchesEpisode(nameOf(it), episode) && !TITLE_FILE.containsMatchIn(nameOf(it)) && !GtBox.ownsFile(nameOf(it))
        }) { SubtitleNames.languageOf(it.path) }

    /**
     * Sous-titres de [ref] dans l'ISO [isoName] : par titre (autre DVD, [forTitle]), par épisode (DBZ, [forEpisode]) ;
     * FEAT-052 S6 : Dragon Ball GT accepte les deux formes de ses propres fichiers, l'épisode d'abord.
     */
    fun forRef(ref: EpisodeRef, isoName: String, files: List<CloudFile>): Map<String, CloudFile> {
        if (ref.generic) return forTitle(isoName, ref.title, files)
        val gt = ref.gt ?: return forEpisode(ref.episode, files)
        val found = forTitle(isoName, ref.title, files) +
            byLanguage(files.filter { GtBox.fileIsEpisode(nameOf(it), gt) }) { SubtitleNames.languageOf(it.path) }
        return LANGS.filter { it in found }.associateWith { found.getValue(it) }
    }

    /**
     * FEAT-049 — sous-titres du titre [title] d'un DVD hors volumes DBZ : `<ISO>_T<nn>_<LANGUE>.srt`, où `<ISO>` est le nom
     * de l'ISO [isoName] sans son extension (`FILM_T01_FR.srt` pour `FILM.iso`). Majuscules, espaces, tirets et
     * soulignés ne comptent pas ; la langue est lue dans le nom du fichier, pas dans celui de ses dossiers.
     */
    fun forTitle(isoName: String, title: Int, files: List<CloudFile>): Map<String, CloudFile> {
        val disc = isoName.substringAfterLast('/').replace(ISO_EXTENSION, "").replace(SEPARATORS, " ").trim()
        if (disc.isEmpty()) return emptyMap()
        val wanted = Regex("^${Regex.escape(disc)} T0*$title(?![0-9])", RegexOption.IGNORE_CASE)
        return byLanguage(files.filter { wanted.containsMatchIn(nameOf(it).replace(SEPARATORS, " ").trim()) }) { f ->
            // le nom de l'ISO peut contenir un mot de langue (« …_JP ») : seule la suite du numéro de titre compte
            SubtitleNames.languageOf(nameOf(f).replace(SEPARATORS, " ").trim().replace(wanted, ""))
        }
    }

    private val ISO_EXTENSION = Regex("""\.iso$""", RegexOption.IGNORE_CASE)
    private val SEPARATORS = Regex("""[\s_-]+""")
    /** Fichier d'un titre de DVD (`…_T01_FR.srt`) : jamais celui d'un épisode, même si le nom du disque a un numéro. */
    private val TITLE_FILE = Regex("""[\s_-]T\d{1,2}[\s_-][A-Za-z]{2,}\.[^.]+$""", RegexOption.IGNORE_CASE)

    private fun nameOf(f: CloudFile): String = f.path.substringAfterLast('/')

    private fun byLanguage(files: List<CloudFile>, languageOf: (CloudFile) -> String?): Map<String, CloudFile> {
        val found = files.filter { nameOf(it).substringAfterLast('.', "").lowercase() in READABLE }
            .mapNotNull { f -> languageOf(f)?.takeIf { it in LANGS }?.let { it to f } }
        val out = LinkedHashMap<String, CloudFile>()
        for (lang in LANGS) {
            found.filter { it.first == lang }.map { it.second }
                .minWithOrNull(compareBy<CloudFile>({ !it.path.endsWith(".srt", true) }, { it.path.length }, { it.path }))
                ?.let { out[lang] = it }
        }
        return out
    }

    fun label(lang: String?): String = when (lang) { "fr" -> "FR"; "en" -> "EN"; "ja" -> "JA"; null -> "Aucun"; else -> lang.uppercase() }
}
