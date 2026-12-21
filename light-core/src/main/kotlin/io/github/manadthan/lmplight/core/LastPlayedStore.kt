package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudIso

/**
 * FEAT-039 S4 / S6 / A1 — dernier épisode en cours de lecture sur l'appareil, pour la carte « Reprendre la lecture »
 * en 1 tap tout en haut de la bibliothèque.
 */
data class LastPlayed(
    val isoKey: String,
    val isoName: String,
    val volume: Int?,
    val discId: String,
    val episode: Int,
    val title: String,
    val positionMs: Long,
    val durationMs: Long,
    val trackId: String?,
    val updatedAtMs: Long,
) {
    val progressFraction: Float
        get() = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    val subtitle: String
        get() {
            val vol = volume?.let { "Vol. $it · " } ?: ""
            val pos = Jumps.clock(positionMs)
            val dur = if (durationMs > 0L) " / ${Jumps.clock(durationMs)}" else ""
            return "$vol$title · $pos$dur"
        }

    fun encode(): String = listOf(
        isoKey,
        isoName,
        volume?.toString() ?: "",
        discId,
        episode.toString(),
        title,
        positionMs.toString(),
        durationMs.toString(),
        trackId ?: "",
        updatedAtMs.toString(),
    ).joinToString(SEP)

    companion object {
        private const val SEP = "\u0001"

        fun decode(raw: String?): LastPlayed? {
            val p = raw?.split(SEP) ?: return null
            if (p.size != 10) return null
            val ep = p[4].toIntOrNull() ?: return null
            val pos = p[6].toLongOrNull() ?: return null
            val dur = p[7].toLongOrNull() ?: return null
            val upd = p[9].toLongOrNull() ?: return null
            if (p[0].isEmpty() || p[5].isEmpty()) return null
            return LastPlayed(
                isoKey = p[0],
                isoName = p[1],
                volume = p[2].toIntOrNull(),
                discId = p[3],
                episode = ep,
                title = p[5],
                positionMs = pos,
                durationMs = dur,
                trackId = p[8].ifEmpty { null },
                updatedAtMs = upd,
            )
        }
    }
}

class LastPlayedStore(private val store: KeyValueStore) {
    fun get(): LastPlayed? = LastPlayed.decode(store.get(KEY))

    fun save(item: LastPlayed) {
        if (item.positionMs < ResumeStore.MIN_MS) return
        store.put(KEY, item.encode())
    }

    fun clear() = store.remove(KEY)

    /** S6 — retrouve l'ISO correspondant parmi les volumes disponibles (en ligne ou hors-ligne), ou null si absent. */
    fun match(available: List<CloudIso>): Pair<LastPlayed, CloudIso>? {
        val lp = get() ?: return null
        val iso = available.firstOrNull { it.key == lp.isoKey } ?: return null
        return lp to iso
    }

    companion object {
        const val KEY = "last_played_v1"
    }
}
