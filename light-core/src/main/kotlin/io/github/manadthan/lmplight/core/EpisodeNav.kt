package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.progress.ProgressKeys
import java.util.Locale

/**
 * FEAT-030b — les 5 chapitres Pony Canyon d'un épisode (OP, partie A, partie B, ED, aperçu) sur l'axe de la vidéo :
 * début (ms) du 1er de chaque chapitre dans [EpisodeTimeline], d'après le chapitre de chaque cellule
 * ([LightDisc.cellChapters]).
 */
class EpisodeChapters(val startsMs: List<Long>, val durationMs: Long, private val generic: Boolean = false) {
    /** Index (0-based) du chapitre qui contient [positionMs]. */
    fun indexAt(positionMs: Long): Int = startsMs.indexOfLast { positionMs >= it }.coerceAtLeast(0)

    /**
     * Début de l'aperçu (5e chapitre) : à partir de là, l'épisode est « regardé » (Q6). FEAT-083 S3 : un titre quelconque
     * ([generic] : film, autre DVD) de plus de 5 chapitres n'a pas d'aperçu ; il est regardé à 95 % de sa durée.
     */
    val previewStartMs: Long get() = if (generic && startsMs.size > COUNT) durationMs * 95 / 100 else startsMs.getOrElse(COUNT - 1) { durationMs }

    companion object {
        const val COUNT = 5

        fun of(timeline: EpisodeTimeline, cellChapters: List<Int>, generic: Boolean = false): EpisodeChapters {
            require(cellChapters.size == timeline.cells.size) { "chapitres ${cellChapters.size} ≠ cellules ${timeline.cells.size}" }
            val starts = ArrayList<Long>()
            for ((i, c) in cellChapters.withIndex()) {
                if (i == 0 || c != cellChapters[i - 1]) starts += timeline.cells[i].outStart * 100 / 9 / 1000
            }
            return EpisodeChapters(starts, timeline.duration * 100 / 9 / 1000, generic)
        }
    }
}

/** FEAT-030b S3 — un déplacement demandé (journal : type du saut). */
enum class JumpKind(val log: String) { SLIDER("curseur"), BACK10("-10 s"), FORWARD10("+10 s"), PREV_CHAPTER("chapitre précédent"),
    NEXT_CHAPTER("chapitre suivant"), RESUME("reprise"), TRACK("piste") }

/** FEAT-030b S3 / A6 — position cible (axe vidéo, ms) de chaque saut, bornée à [0, fin]. */
object Jumps {
    /** « Chapitre précédent » dans les 3 premières secondes d'un chapitre : début du chapitre d'avant (comme Plus). */
    const val PREVIOUS_CHAPTER_GRACE_MS = 3_000L
    const val STEP_MS = 10_000L

    fun clamp(positionMs: Long, chapters: EpisodeChapters) = positionMs.coerceIn(0, chapters.durationMs)

    fun slider(targetMs: Long, chapters: EpisodeChapters) = clamp(targetMs, chapters)

    fun back10(positionMs: Long, chapters: EpisodeChapters) = clamp(positionMs - STEP_MS, chapters)

    fun forward10(positionMs: Long, chapters: EpisodeChapters) = clamp(positionMs + STEP_MS, chapters)

    fun previousChapter(positionMs: Long, chapters: EpisodeChapters): Long {
        val i = chapters.indexAt(positionMs)
        val start = chapters.startsMs[i]
        return if (positionMs - start < PREVIOUS_CHAPTER_GRACE_MS && i > 0) chapters.startsMs[i - 1] else start
    }

    /** Début du chapitre suivant ; null au dernier chapitre (rien à faire). */
    fun nextChapter(positionMs: Long, chapters: EpisodeChapters): Long? =
        chapters.startsMs.getOrNull(chapters.indexAt(positionMs) + 1)

    fun resume(point: ResumePoint?, chapters: EpisodeChapters): Long = point?.let { clamp(it.positionMs, chapters) } ?: 0L

    /** « m:ss » (ou « h:mm:ss »). */
    fun clock(ms: Long): String {
        val s = (ms.coerceAtLeast(0) / 1000)
        return if (s >= 3600) String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
        else String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60)
    }
}

/** Stockage clé → texte (SharedPreferences sur l'appareil, table en mémoire dans les tests). */
interface KeyValueStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
    /** Toutes les clés connues (FEAT-033 : synchro progression). Vide par défaut pour les faux stores de test. */
    fun keys(): Set<String> = emptySet()
}

/** FEAT-030b S4 — point de reprise d'un épisode : position (axe vidéo, ms) et piste écoutée. */
data class ResumePoint(val episode: Int, val positionMs: Long, val trackId: String?) {
    val label: String get() = "Reprise " + Jumps.clock(positionMs)
}

/**
 * FEAT-030b S4 / A5 — points de reprise locaux d'un disque, clé `DVD_VIDEO|<discId>` (= Plus, pour la progression
 * partagée de FEAT-020) + n° d'épisode. Enregistré à la sortie et toutes les [SAVE_EVERY_MS] ; effacé à partir du début
 * de l'aperçu (épisode regardé, Q6) ; position < [MIN_MS] = pas de point de reprise.
 */
class ResumeStore(private val store: KeyValueStore, discId: String) {
    val discKey: String = ProgressKeys.dvd(discId)

    private fun key(episode: Int) = "resume|$discKey|$episode"

    fun get(episode: Int): ResumePoint? {
        val v = store.get(key(episode)) ?: return null
        val pos = v.substringBefore(';').toLongOrNull() ?: return null
        return ResumePoint(episode, pos, v.substringAfter(';', "").ifEmpty { null })
    }

    /** Enregistre (ou efface) le point de reprise ; renvoie le point gardé. */
    fun save(episode: Int, positionMs: Long, chapters: EpisodeChapters, trackId: String?): ResumePoint? {
        if (!keeps(positionMs, chapters)) { store.remove(key(episode)); return null }
        store.put(key(episode), "$positionMs;${trackId ?: ""}")
        return ResumePoint(episode, positionMs, trackId)
    }

    fun clear(episode: Int) = store.remove(key(episode))

    companion object {
        const val MIN_MS = 10_000L
        const val SAVE_EVERY_MS = 10_000L

        fun keeps(positionMs: Long, chapters: EpisodeChapters) = positionMs >= MIN_MS && positionMs < chapters.previewStartMs

        /** Enregistrement périodique : vrai si [SAVE_EVERY_MS] se sont écoulées depuis [lastSaveMs] (horloge murale). */
        fun due(nowMs: Long, lastSaveMs: Long) = nowMs - lastSaveMs >= SAVE_EVERY_MS
    }
}
