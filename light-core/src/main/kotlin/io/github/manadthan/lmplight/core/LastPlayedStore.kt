package io.github.manadthan.lmplight.core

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

/**
 * FEAT-047 S3 — en plus du dernier épisode lu ([get]), un historique local d'une lecture par disque
 * (`last_played|<isoKey>`) et la date de dernière lecture (`played_at|<isoKey>`, gardée quand l'épisode est fini : ordre
 * des séries). Rien de cela n'est synchronisé (format de FEAT-033 inchangé).
 */
class LastPlayedStore(private val store: KeyValueStore) {
    fun get(): LastPlayed? = LastPlayed.decode(store.get(KEY))

    /** Dernière lecture du disque [isoKey] ; à défaut l'unique lecture gardée avant FEAT-047. */
    fun get(isoKey: String): LastPlayed? = LastPlayed.decode(store.get(DISC + isoKey)) ?: get()?.takeIf { it.isoKey == isoKey }

    fun playedAt(isoKey: String): Long = store.get(PLAYED_AT + isoKey)?.toLongOrNull() ?: get(isoKey)?.updatedAtMs ?: 0L

    fun save(item: LastPlayed) {
        if (item.positionMs < ResumeStore.MIN_MS) return
        store.put(KEY, item.encode())
        store.put(DISC + item.isoKey, item.encode())
        store.put(PLAYED_AT + item.isoKey, item.updatedAtMs.toString())
    }

    /** Épisode fini ou reprise effacée : plus rien à reprendre sur [isoKey]. */
    fun clear(isoKey: String) {
        if (get()?.isoKey == isoKey) store.remove(KEY)
        store.remove(DISC + isoKey)
    }

    /** Remplace la lecture gardée de [isoKey] sans toucher à l'ordre ni aux dates. */
    internal fun convert(isoKey: String, change: (LastPlayed) -> LastPlayed) {
        for (k in listOf(KEY, DISC + isoKey)) {
            val old = LastPlayed.decode(store.get(k))?.takeIf { it.isoKey == isoKey } ?: continue
            store.put(k, change(old).encode())
        }
    }

    companion object {
        const val KEY = "last_played_v1"
        private const val DISC = "last_played|"
        private const val PLAYED_AT = "played_at|"
    }
}
