package io.github.manadthan.lmpplus.video

import android.content.Context

/**
 * FEAT-025 S2 : chaîne Anime4K qui a tenu la cadence sur cet appareil, par GPU et mode d'upscaling
 * ([Anime4kStartPolicy.key]), dans les préférences vidéo `dbz_video`. Effacée quand l'utilisateur change de profil
 * ou de mode d'upscaling (§8 Q2) : nouvel essai depuis la chaîne du GPU.
 */
class Anime4kMemory(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("dbz_video", Context.MODE_PRIVATE)

    fun load(key: String): Anime4kChain? = Anime4kChain.fromStorageName(prefs.getString(key, null))

    fun save(key: String, chain: Anime4kChain) = prefs.edit().putString(key, chain.name).apply()

    fun clear() {
        val keys = prefs.all.keys.filter { it.startsWith(PREFIX) }
        if (keys.isEmpty()) return
        prefs.edit().apply { keys.forEach(::remove) }.apply()
    }

    companion object {
        const val PREFIX = "a4k_cap_"
        fun clear(context: Context) = Anime4kMemory(context).clear()
    }
}
