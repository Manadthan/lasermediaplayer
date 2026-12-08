package io.github.manadthan.lmpplus.storage

import android.content.Context

/**
 * Marque-page d'épisode par disque (`discId` ou étiquette) : retient le dernier épisode DBZ lu et sa position,
 * afin d'enrichir la reprise de lecture (ex. « Épisode 104 · 12:34 ») et l'affichage sur la grille.
 */
data class EpisodeBookmark(
    val episode: Int,
    val dvdTitle: Int,
    val timeMs: Long,
    val updatedAtMs: Long,
)

class EpisodeBookmarkStore(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun get(discKey: String): EpisodeBookmark? {
        val ep = prefs.getInt("$discKey|ep", -1)
        val time = prefs.getLong("$discKey|time", -1L)
        if (ep <= 0 || time < 0L) return null
        val title = prefs.getInt("$discKey|title", -1)
        val updated = prefs.getLong("$discKey|at", 0L)
        return EpisodeBookmark(episode = ep, dvdTitle = title, timeMs = time, updatedAtMs = updated)
    }

    fun save(discKey: String, episode: Int, dvdTitle: Int, timeMs: Long) {
        if (episode <= 0 || timeMs < MIN_SAVE_MS) return
        prefs.edit()
            .putInt("$discKey|ep", episode)
            .putInt("$discKey|title", dvdTitle)
            .putLong("$discKey|time", timeMs)
            .putLong("$discKey|at", System.currentTimeMillis())
            .apply()
    }

    fun clear(discKey: String) {
        prefs.edit()
            .remove("$discKey|ep")
            .remove("$discKey|title")
            .remove("$discKey|time")
            .remove("$discKey|at")
            .apply()
    }

    companion object {
        private const val PREFS = "plus_episode_bookmarks"
        /** En dessous de 10 s, on ne remplace pas un éventuel marque-page précédent. */
        const val MIN_SAVE_MS = 10_000L

        fun formatTime(ms: Long): String {
            val totalSec = (ms / 1000L).coerceAtLeast(0L)
            val h = totalSec / 3600L
            val m = (totalSec % 3600L) / 60L
            val s = totalSec % 60L
            return if (h > 0L) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
        }
    }
}
