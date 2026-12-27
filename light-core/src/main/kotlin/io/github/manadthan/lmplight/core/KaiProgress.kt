package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.catalog.PonyCanyonLayout
import io.github.manadthan.lmpplus.progress.ProgressKeys

/**
 * FEAT-066 — reprises et « Vu » des disques Kai ouverts quand ils étaient pris pour un volume DBZ : « Épisode 16 » du
 * faux Vol. 3 était le titre 6 du DVD. Ils reprennent le n° de titre, comme tout DVD hors catalogue. Une seule fois par
 * disque : le volume gardé (`disc|<identifiant Drive>`) est effacé avec.
 */
object KaiProgress {
    private const val DISC = "disc|"

    fun convert(store: KeyValueStore) {
        for (k in store.keys().filter { it.startsWith(DISC) }) {
            val known = KnownDisc.decode(store.get(k)) ?: continue
            val volume = known.volume?.takeIf { LightLibrary.isKai(known.label) } ?: continue
            val first = PonyCanyonLayout.firstEpisode(volume)
            val titles = (0 until PonyCanyonLayout.episodesInVolume(volume)).associate { first + it to PonyCanyonLayout.FIRST_EPISODE_TITLE + it }
            known.discId?.let { id ->
                val disc = ProgressKeys.dvd(id)
                for (kind in listOf("resume", "watched")) move(store, "$kind|$disc|", titles)
                val last = "last_resume|$disc"
                store.get(last)?.toIntOrNull()?.let(titles::get)?.let { store.put(last, "$it") }
            }
            LastPlayedStore(store).convert(k.removePrefix(DISC)) { p ->
                val t = titles[p.episode]
                if (p.volume == null || t == null) p else p.copy(volume = null, episode = t, title = EpisodeRef(t, t, generic = true).label)
            }
            store.put(k, known.copy(volume = null).encode())
        }
    }

    /** Tout lire, tout retirer, puis tout écrire : les anciens et les nouveaux numéros se chevauchent (Vol. 1). */
    private fun move(store: KeyValueStore, prefix: String, titles: Map<Int, Int>) {
        val old = titles.keys.mapNotNull { e -> store.get("$prefix$e")?.let { e to it } }
        old.forEach { (e, _) -> store.remove("$prefix$e") }
        old.forEach { (e, v) -> store.put("$prefix${titles.getValue(e)}", v) }
    }
}
