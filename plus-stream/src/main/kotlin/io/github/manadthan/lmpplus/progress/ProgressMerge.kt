package io.github.manadthan.lmpplus.progress

/**
 * FEAT-020a — datation des valeurs locales et fusion de deux fichiers de progression.
 *
 * Règle : par disque et par information (chaque point de reprise, le marque-page, chaque « déjà vu »), la valeur au
 * [Stamped.at] le plus grand gagne, effacement compris ; à égalité, l'identifiant d'appareil le plus grand, puis la
 * valeur (ordre texte), pour que tous les appareils obtiennent le même résultat. Les horloges des appareils sont
 * supposées justes à ± 5 min près : deux changements plus rapprochés que l'écart des horloges peuvent être départagés
 * à l'envers (défaut accepté, FEAT-020 Q⚠️12).
 */
object ProgressMerge {

    /** Fusion commutative, associative et idempotente de [a] et [b]. */
    fun merge(a: ProgressDoc, b: ProgressDoc): ProgressDoc {
        val keys = (a.discs.keys + b.discs.keys).filter(ProgressKeys::isSynced).toSortedSet()
        val discs = keys.associateWith { k ->
            val x = a.discs[k] ?: DiscProgress()
            val y = b.discs[k] ?: DiscProgress()
            DiscProgress(
                resume = (x.resume.keys + y.resume.keys).toSortedSet()
                    .associateWith { s -> newer(x.resume[s], y.resume[s])!! },
                bookmark = newer(x.bookmark, y.bookmark),
                watched = (x.watched.keys + y.watched.keys).toSortedSet()
                    .associateWith { e -> newerMark(x.watched[e], y.watched[e])!! },
            )
        }
        return ProgressDoc(ProgressDoc.VERSION, (b.devices + a.devices).toSortedMap(), discs)
    }

    /**
     * Date les valeurs locales [current] d'un appareil : une valeur égale à celle de [baseline] (le dernier état
     * synchronisé, daté) garde sa date ; une valeur nouvelle, changée ou disparue est datée [now] par [device].
     * Les disques absents de [current] mais présents dans [baseline] ont vu toutes leurs valeurs effacées.
     */
    fun stamp(
        baseline: ProgressDoc,
        current: Map<String, DiscValues>,
        now: Long,
        device: String,
        deviceName: String? = null,
    ): ProgressDoc {
        val keys = (baseline.discs.keys + current.keys).filter(ProgressKeys::isSynced).toSortedSet()
        val discs = keys.associateWith { k ->
            val old = baseline.discs[k] ?: DiscProgress()
            val cur = current[k] ?: DiscValues()
            val resume = (old.resume.keys + cur.resume.keys).toSortedSet().associateWith { s ->
                restamp(old.resume[s], cur.resume[s], now, device)
            }
            val bookmark = if (old.bookmark == null && cur.bookmark == null) null
                           else restamp(old.bookmark, cur.bookmark, now, device)
            val episodes = old.watched.keys + cur.watched.map { it.toString() }
            val watched = episodes.toSortedSet().associateWith { e ->
                val mark = old.watched[e]
                val isWatched = e.toIntOrNull()?.let { it in cur.watched } ?: false
                if (mark != null && mark.watched == isWatched) mark else WatchMark(isWatched, now, device)
            }
            DiscProgress(resume, bookmark, watched)
        }
        val devices = if (deviceName != null) baseline.devices + (device to deviceName) else baseline.devices
        return ProgressDoc(ProgressDoc.VERSION, devices.toSortedMap(), discs)
    }

    /** Les valeurs effectives à appliquer sur l'appareil (sans les effacements ni les retraits). */
    fun values(doc: ProgressDoc): Map<String, DiscValues> =
        doc.discs.filterKeys(ProgressKeys::isSynced).mapValues { (_, d) ->
            DiscValues(
                resume = d.resume.mapNotNull { (s, st) -> st.value?.let { s to it } }.toMap(),
                bookmark = d.bookmark?.value,
                watched = d.watched.filterValues { it.watched }.keys.mapNotNull { it.toIntOrNull() }.toSet(),
            )
        }.filterValues { !it.isEmpty }

    /** Vrai si [a] et [b] portent la même progression (les noms d'appareils ne comptent pas). */
    fun sameProgress(a: ProgressDoc, b: ProgressDoc): Boolean = a.discs == b.discs

    private fun <T> restamp(old: Stamped<T>?, cur: T?, now: Long, device: String): Stamped<T> =
        if (old != null && old.value == cur) old else Stamped(cur, now, device)

    internal fun <T> newer(x: Stamped<T>?, y: Stamped<T>?): Stamped<T>? = when {
        x == null -> y
        y == null -> x
        x.at != y.at -> if (x.at > y.at) x else y
        x.device != y.device -> if (x.device > y.device) x else y
        else -> if (x.value.toString() >= y.value.toString()) x else y
    }

    private fun newerMark(x: WatchMark?, y: WatchMark?): WatchMark? = when {
        x == null -> y
        y == null -> x
        x.at != y.at -> if (x.at > y.at) x else y
        x.device != y.device -> if (x.device > y.device) x else y
        else -> if (x.watched) x else y
    }
}
