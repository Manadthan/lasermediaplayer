package io.github.manadthan.lmplight.core

/**
 * FEAT-062 — « Dragon Box US » : coffrets Dragon Ball Z de Funimation (2009-2011), 7 coffrets de 6 disques, 291 épisodes.
 * Répartition : kanzenshuu.com/home-video/na/dbz-tv/dbox. Mesuré sur le coffret 1, disque 1 : pas de titre par épisode ; des
 * dizaines de longs titres **leurres** rejouent les mêmes cellules en double ou dans le désordre (protection anti-copie), et le
 * titre complet enchaîne les épisodes, 5 chapitres chacun. Les n° de titre changent d'un disque à l'autre : jamais écrits ici.
 *
 * Clé de progression ([EpisodeRef.episode]) : [KEY_BASE] + n° d'épisode, hors des n° de titre DVD (1 à 99) : la reprise d'un
 * ancien « Titre 3 » ne tombe jamais sur l'épisode 3.
 */
object UsBox {
    const val NAME = "Dragon Box US"
    const val KEY_BASE = 1000
    const val LONG_MS = 60 * 60_000L
    private const val DISCS_PER_BOX = 6
    private const val PER_DISC = 7
    private val FIRST_EPISODES = listOf(1, 43, 85, 127, 169, 210, 251)
    private const val LAST_EPISODE = 291

    private const val CHAPTERS = 5
    private val OPENING_MS = 105_000L..115_000L
    private const val MIN_PART_MS = 5 * 60_000L
    private val ENDING_MS = 90_000L..105_000L
    private val PREVIEW_MS = 25_000L..35_000L
    private val EPISODE_MS = 23 * 60_000L..27 * 60_000L
    /** Cellules courtes avant le générique (5,5 s sur le disque 1). */
    private const val MAX_LEAD_MS = 30_000L

    private val LABEL = Regex("""(?i)(?<![a-z0-9])dragon[\s_.-]*box[\s_.-]*s0*([1-7])[\s_.-]*d0*([1-6])(?!\d)""")

    data class Disc(val box: Int, val disc: Int) {
        /** Rang dans la collection, 1 à 42. */
        val number: Int get() = (box - 1) * DISCS_PER_BOX + disc
        val episodes: IntRange get() {
            val first = FIRST_EPISODES[box - 1] + (disc - 1) * PER_DISC
            val boxEnd = FIRST_EPISODES.getOrNull(box)?.minus(1) ?: LAST_EPISODE
            return first..minOf(first + PER_DISC - 1, boxEnd)
        }
        val keys: IntRange get() = KEY_BASE + episodes.first..KEY_BASE + episodes.last
        val label: String get() = "Coffret $box, disque $disc"
    }

    /** Disque nommé par une étiquette ou un nom d'ISO (`DRAGON_BOX_S1_D1`, « Dragon Box S1 D1 »), ou null. */
    fun find(text: String?): Disc? = text?.let { LABEL.find(it) }?.destructured?.let { (b, d) -> Disc(b.toInt(), d.toInt()) }

    /** Épisode de clé [key], sans sa place sur le disque (accueil). */
    fun refOf(key: Int) = EpisodeRef(episode = key, title = 0, us = key - KEY_BASE)

    /** Un titre du DVD : les cellules de chacun de ses chapitres. */
    class TitleCells(val title: Int, val chapters: List<List<CellPlayback>>) {
        val cells: List<CellPlayback> = chapters.flatten()
        val isLong: Boolean = cells.sumOf { it.durationMs } > LONG_MS
        /** Long, sans cellule répétée, dans l'ordre du disque ; un titre long qui ne l'est pas est un leurre. */
        val isComplete: Boolean = isLong && cells.zipWithNext().all { (a, b) -> b.firstSector > a.lastSector }
    }

    /** Titre complet qui a le plus de chapitres (celui des aperçus). */
    fun reference(titles: List<TitleCells>): TitleCells? = titles.filter { it.isComplete }.maxByOrNull { it.chapters.size }

    /** [refs] vide et [problem] renseigné : le disque s'ouvre en liste de titres. */
    class Layout(val refs: List<EpisodeRef>, val problem: String?)

    /** Épisodes de [disc] dans le titre de référence, si sa disposition est celle attendue. */
    fun layout(disc: Disc, titles: List<TitleCells>): Layout {
        fun no(why: String) = Layout(emptyList(), why)
        val t = reference(titles) ?: return no("aucun titre complet (${titles.count { it.isLong }} titres de plus d'une heure)")
        val refs = disc.episodes.mapIndexed { k, n ->
            val lead = episodeAt(t, k).getOrElse { return no("titre ${t.title}, épisode $n : ${it.message}") }
            EpisodeRef(episode = KEY_BASE + n, title = t.title, chapters = k * CHAPTERS + 1..(k + 1) * CHAPTERS, us = n, skipCells = lead)
        }
        if (episodeAt(t, refs.size).isSuccess) return no("titre ${t.title} : plus de ${refs.size} épisodes")
        return Layout(refs, null)
    }

    /** Contrôle le [k]-ième épisode (à partir de 0) de [t] ; rend le nombre de cellules avant le générique. */
    private fun episodeAt(t: TitleCells, k: Int): Result<Int> = runCatching {
        val ch = (k * CHAPTERS until (k + 1) * CHAPTERS).map { t.chapters.getOrNull(it) ?: throw IllegalArgumentException("chapitre ${it + 1} absent") }
        fun check(what: String, ms: Long, wanted: LongRange) = require(ms in wanted) { "$what de ${ms / 1000} s" }
        val lead = ch[0].indexOfFirst { it.durationMs in OPENING_MS }
        require(lead >= 0) { "pas de générique" }
        require(ch[0].take(lead).sumOf { it.durationMs } <= MAX_LEAD_MS) { "générique trop loin" }
        val ms = listOf(ch[0].drop(lead)).plus(ch.drop(1)).map { c -> c.sumOf { it.durationMs } }
        check("générique", ms[0], OPENING_MS)
        check("partie A", ms[1], MIN_PART_MS..Long.MAX_VALUE)
        check("partie B", ms[2], MIN_PART_MS..Long.MAX_VALUE)
        check("fin", ms[3], ENDING_MS)
        check("aperçu", ms[4], PREVIEW_MS)
        check("durée", ms.sum(), EPISODE_MS)
        lead
    }
}
