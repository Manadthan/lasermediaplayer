package io.github.manadthan.dbzdvd.video

import android.content.Context

/**
 * Réglages vidéo libVLC DBZ (M6) : désentrelacement et décodage logiciel du MPEG-2. Valeurs par défaut =
 * celles de VideoFilterConfig (v4.0.2 : yadif, MPEG-2 logiciel). Le préréglage reste dans UserPrefsStore.
 * Fichier à part : UserPrefsStore reste la copie de v4.0.2.
 */
class VideoPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("dbz_video", Context.MODE_PRIVATE)
    private val defaults = VideoFilterConfig()

    var deinterlace: DeinterlaceMode
        get() = prefs.getString("deinterlace", null)?.let { runCatching { DeinterlaceMode.valueOf(it) }.getOrNull() }
            ?: defaults.deinterlace
        set(value) = prefs.edit().putString("deinterlace", value.name).apply()

    var softwareMpeg2: Boolean
        get() = prefs.getBoolean("software_mpeg2", defaults.softwareMpeg2)
        set(value) = prefs.edit().putBoolean("software_mpeg2", value).apply()
}
