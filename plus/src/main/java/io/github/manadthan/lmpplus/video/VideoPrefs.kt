package io.github.manadthan.lmpplus.video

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

    /**
     * Vidéo « comme Laser Media Player » (défaut) : aucune option transmise à libVLC, image identique à celle de
     * LMP (décodage matériel selon ses options, désentrelacement automatique de libVLC). Désactivé dès qu'un
     * désentrelacement ou le MPEG-2 logiciel est choisi.
     */
    var lmpDefaults: Boolean
        get() = prefs.getBoolean("lmp_defaults", true)
        set(value) = prefs.edit().putBoolean("lmp_defaults", value).apply()

    /**
     * Shader d'image GL (M7) : désactivé par défaut (surface vidéo de Laser Media Player intacte, image identique).
     * Fixé pour une lecture ; impose le MPEG-2 logiciel. (UserPrefsStore.useGlShader de v4.0.2 valait true : non repris.)
     */
    var glShader: Boolean
        get() = prefs.getBoolean("gl_shader", false)
        set(value) = prefs.edit().putBoolean("gl_shader", value).apply()

    var softwareMpeg2: Boolean
        get() = prefs.getBoolean("software_mpeg2", defaults.softwareMpeg2)
        set(value) = prefs.edit().putBoolean("software_mpeg2", value).apply()
}
