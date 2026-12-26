package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.progress.BookmarkData
import io.github.manadthan.lmpplus.progress.DiscProgress
import io.github.manadthan.lmpplus.progress.ProgressDoc
import io.github.manadthan.lmpplus.progress.ProgressKeys
import io.github.manadthan.lmpplus.progress.ResumeData
import io.github.manadthan.lmpplus.progress.Stamped
import io.github.manadthan.lmpplus.progress.WatchMark

/** Ce que Light garde d'un disque : reprise (position, piste) et « Vu », par épisode. */
data class DiscPoints(val points: Map<Int, Pair<Long, String>> = emptyMap(), val seen: Set<Int> = emptySet())

/**
 * FEAT-085 — la progression de Light dans le fichier partagé avec Plus (`ep<N>` par épisode). La page web (`light-web/src/core/sync.ts`)
 * suit les mêmes règles ; `WebReferenceTest` les compare.
 */
object LightProgressRules {
    private val SLOT = Regex("""^ep(\d+)$""")
    private fun episodeOf(slot: String): Int? = SLOT.matchEntire(slot)?.groupValues?.get(1)?.toIntOrNull()

    /**
     * [local] daté : ce qui n'a pas changé depuis [base] garde sa date ; ce qui a changé ou disparu prend [now]. Les points de Plus (disque,
     * version de film) sont rendus tels quels. Le marque-page, seul lu par Plus, suit la reprise la plus récente.
     */
    fun stamp(base: ProgressDoc, local: Map<String, DiscPoints>, now: Long, device: String, name: String): ProgressDoc {
        val discs = (base.discs.keys + local.keys).filter(ProgressKeys::isSynced).toSortedSet().associateWith { k ->
            val old = base.discs[k] ?: DiscProgress(); val cur = local[k] ?: DiscPoints()
            val resume = (old.resume.keys + cur.points.keys.map { "ep$it" }).toSortedSet().associateWith { slot ->
                val was = old.resume[slot]; val ep = episodeOf(slot)
                val want = ep?.let { cur.points[it] }
                when {
                    was != null && (ep == null || was.value?.let { it.timeMs to it.mode } == want) -> was
                    else -> Stamped(want?.let { ResumeData(ep!!, it.first, 0L, it.second) }, now, device)
                }
            }
            val watched = (old.watched.keys + cur.seen.map { "$it" }).toSortedSet().associateWith { e ->
                val seen = e.toIntOrNull() in cur.seen
                old.watched[e]?.takeIf { it.watched == seen } ?: WatchMark(seen, now, device)
            }
            DiscProgress(resume, bookmark(resume, old.bookmark, now, device), watched)
        }
        return ProgressDoc(ProgressDoc.VERSION, (base.devices + (device to name)).toSortedMap(), discs)
    }

    private fun bookmark(resume: Map<String, Stamped<ResumeData>>, was: Stamped<BookmarkData>?, now: Long, device: String): Stamped<BookmarkData>? {
        val last = resume.entries.mapNotNull { (s, st) -> episodeOf(s)?.let { ep -> st.value?.let { Triple(st.at, ep, it.timeMs) } } }
            .maxWithOrNull(compareBy({ it.first }, { it.second }))
        val value = last?.let { BookmarkData(it.second, 0, it.third) }
        if (was == null) return value?.let { Stamped(it, now, device) }
        val cleared = was.value?.let { v -> resume["ep${v.episode}"]?.let { it.value == null && it.at > was.at } } ?: false
        val moved = last != null && last.first > was.at && (was.value?.episode != last.second || was.value?.timeMs != last.third)
        return if (cleared || moved) Stamped(value, now, device) else was
    }

    /**
     * Le document fusionné, complété pour Light : le marque-page de Plus (`dvdTitle` ≠ 0 : il n'est pas de Light) devient la reprise de son
     * épisode s'il est plus récent qu'elle et que le « Vu » ; un « Vu » d'un autre appareil, plus récent que la reprise, l'enlève.
     */
    fun settle(doc: ProgressDoc): ProgressDoc = doc.copy(discs = doc.discs.mapValues { (_, d) ->
        val resume = d.resume.toSortedMap()
        fun markOf(ep: Int) = d.watched["$ep"]?.takeIf { it.watched }
        d.bookmark?.let { b ->
            val v = b.value ?: return@let
            val slot = "ep${v.episode}"; val was = resume[slot]
            if (v.dvdTitle != 0 && b.at > (was?.at ?: Long.MIN_VALUE) && b.at > (markOf(v.episode)?.at ?: Long.MIN_VALUE))
                resume[slot] = Stamped(ResumeData(v.episode, v.timeMs, 0L, was?.value?.mode ?: ""), b.at, "")   // sans appareil : le « Vu » de Plus, plus tard, l'enlève aussi
        }
        for ((slot, st) in resume.toMap()) {
            val mark = episodeOf(slot)?.let(::markOf) ?: continue
            if (st.value != null && mark.at > st.at && mark.device != st.device) resume[slot] = Stamped(null, mark.at, mark.device)
        }
        d.copy(resume = resume)
    })

    /** Ce que Light garde de [doc]. */
    fun local(doc: ProgressDoc): Map<String, DiscPoints> = doc.discs.filterKeys(ProgressKeys::isSynced).mapValues { (_, d) ->
        DiscPoints(
            d.resume.mapNotNull { (s, st) -> episodeOf(s)?.let { ep -> st.value?.takeIf { it.timeMs >= ResumeStore.MIN_MS }?.let { ep to (it.timeMs to it.mode) } } }.toMap(),
            d.watched.filterValues { it.watched }.keys.mapNotNull { it.toIntOrNull() }.toSet(),
        )
    }
}
