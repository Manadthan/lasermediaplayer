package io.github.manadthan.lmpplus.progress

/**
 * FEAT-020b — lecture et écriture de la progression dans les préférences de l'appli, sans Android (maps et éditeur
 * fournis par l'hôte, testable sur JVM) :
 * - préférences `discs` de LMP (`ResumeStore`, amont, non modifié) : `<clé>|time|title|length|mode|options`, la clé
 *   étant `DiscInfo.key` (`DVD_VIDEO|<discId>`) ou `<DiscInfo.key>|v<n>` pour la version n d'un film ;
 * - préférences `plus_episode_bookmarks` (`EpisodeBookmarkStore`) : `<discId>|ep|title|time|at` et `<discId>|watched`
 *   (le marque-page est rangé sous le `discId` brut, ou sous l'étiquette — celle-ci n'est pas synchronisée).
 * Les autres valeurs de ces préférences (pistes choisies, caches, décalages) ne sont jamais touchées.
 */
object ProgressPrefs {
    /** Éditeur de préférences (SharedPreferences.Editor sur Android, une map dans les tests). */
    interface Editor {
        fun putInt(key: String, value: Int)
        fun putLong(key: String, value: Long)
        fun putString(key: String, value: String)
        fun remove(key: String)
    }

    private val RESUME_KEY = Regex("""^(DVD_VIDEO\|[0-9a-fA-F]+)(?:\|(v\d+))?\|time$""")
    private val HEX_ID = Regex("""^[0-9a-fA-F]{8,}$""")
    private val RESUME_FIELDS = listOf("title", "time", "length", "mode", "options")
    private const val PREFIX = "DVD_VIDEO|"

    private val SLOT = Regex("""^(?:v\d+)?$""")

    /** FEAT-085 — [current] complété des reprises de [baseline] que Plus ne garde pas (celles de LMP Light, par épisode) : ni perdues ni redatées. */
    fun keepForeign(baseline: ProgressDoc, current: Map<String, DiscValues>): Map<String, DiscValues> =
        (baseline.discs.keys + current.keys).associateWith { disc ->
            val others = baseline.discs[disc]?.resume.orEmpty().filterKeys { !SLOT.matches(it) }.mapNotNull { (s, st) -> st.value?.let { s to it } }
            (current[disc] ?: DiscValues()).let { it.copy(resume = it.resume + others) }
        }

    /** La progression lue dans les préférences `discs` ([resume]) et `plus_episode_bookmarks` ([bookmarks]). */
    fun read(resume: Map<String, *>, bookmarks: Map<String, *>): Map<String, DiscValues> {
        val out = HashMap<String, DiscValues>()
        fun edit(k: String, f: (DiscValues) -> DiscValues) { out[k] = f(out[k] ?: DiscValues()) }
        for ((key, v) in resume) {
            val m = RESUME_KEY.matchEntire(key) ?: continue
            val time = (v as? Number)?.toLong() ?: continue
            if (time < 0) continue
            val base = key.removeSuffix("|time")
            val data = ResumeData(
                title = (resume["$base|title"] as? Number)?.toInt() ?: -1,
                timeMs = time,
                lengthMs = (resume["$base|length"] as? Number)?.toLong() ?: 0L,
                mode = resume["$base|mode"] as? String ?: "DIRECT",
                options = (resume["$base|options"] as? String)?.split('\n')?.filter { it.isNotEmpty() }.orEmpty(),
            )
            val slot = m.groupValues[2]
            edit(m.groupValues[1]) { it.copy(resume = it.resume + (slot to data)) }
        }
        for ((key, v) in bookmarks) {
            val id = key.substringBefore('|')
            if (!HEX_ID.matches(id)) continue
            val disc = PREFIX + id
            when (key.substringAfter('|', "")) {
                "ep" -> {
                    val ep = (v as? Number)?.toInt() ?: continue
                    val time = (bookmarks["$id|time"] as? Number)?.toLong() ?: continue
                    if (ep <= 0 || time < 0) continue
                    val title = (bookmarks["$id|title"] as? Number)?.toInt() ?: -1
                    edit(disc) { it.copy(bookmark = BookmarkData(ep, title, time)) }
                }
                "watched" -> {
                    val eps = (v as? String)?.split(',')?.mapNotNull { it.trim().toIntOrNull() }?.filter { it > 0 }?.toSet().orEmpty()
                    if (eps.isNotEmpty()) edit(disc) { it.copy(watched = eps) }
                }
            }
        }
        return out.filterValues { !it.isEmpty }
    }

    /**
     * Écrit [target] (la progression fusionnée, [ProgressMerge.values]) à la place de [current] (lue par [read]) :
     * seuls les disques synchronisés et les valeurs qui changent sont réécrits. [nowMs] date un marque-page reçu
     * (`|at`, ordre d'affichage local).
     */
    fun write(
        current: Map<String, DiscValues>,
        target: Map<String, DiscValues>,
        resume: Editor,
        bookmarks: Editor,
        nowMs: Long,
    ): Int {
        var changes = 0
        for (disc in (current.keys + target.keys).filter(ProgressKeys::isSynced).toSortedSet()) {
            val cur = current[disc] ?: DiscValues()
            val want = target[disc] ?: DiscValues()
            for (slot in (cur.resume.keys + want.resume.keys).filter(SLOT::matches).toSortedSet()) {
                val a = cur.resume[slot]
                val b = want.resume[slot]
                if (a == b) continue
                changes++
                val base = if (slot.isEmpty()) disc else "$disc|$slot"
                if (b == null) {
                    RESUME_FIELDS.forEach { resume.remove("$base|$it") }
                } else {
                    resume.putInt("$base|title", b.title)
                    resume.putLong("$base|time", b.timeMs)
                    resume.putLong("$base|length", b.lengthMs)
                    resume.putString("$base|mode", b.mode)
                    resume.putString("$base|options", b.options.joinToString("\n"))
                }
            }
            val id = disc.removePrefix(PREFIX)
            if (cur.bookmark != want.bookmark) {
                changes++
                val bm = want.bookmark
                if (bm == null) {
                    listOf("ep", "title", "time", "at").forEach { bookmarks.remove("$id|$it") }
                } else {
                    bookmarks.putInt("$id|ep", bm.episode)
                    bookmarks.putInt("$id|title", bm.dvdTitle)
                    bookmarks.putLong("$id|time", bm.timeMs)
                    bookmarks.putLong("$id|at", nowMs)
                }
            }
            if (cur.watched != want.watched) {
                changes++
                if (want.watched.isEmpty()) bookmarks.remove("$id|watched")
                else bookmarks.putString("$id|watched", want.watched.sorted().joinToString(","))
            }
        }
        return changes
    }
}
