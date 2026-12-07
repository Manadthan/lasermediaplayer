package io.github.manadthan.lmpplus.video

import android.content.Context

/**
 * Réglages vidéo libVLC et shader GL (M6/M7 + filtres v2) :
 * - désentrelacement et décodage logiciel MPEG-2
 * - préréglage par défaut distinct pour les DVD génériques (ex. Spin City)
 * - interrupteurs individuels pour chaque filtre (tout reste désactivable)
 */
class VideoPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("dbz_video", Context.MODE_PRIVATE)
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
     * Shader d'image GL : désactivé par défaut (surface vidéo de Laser Media Player intacte, image identique).
     * Fixé pour une lecture ; impose le MPEG-2 logiciel.
     */
    var glShader: Boolean
        get() = prefs.getBoolean("gl_shader", false)
        set(value) = prefs.edit().putBoolean("gl_shader", value).apply()

    var softwareMpeg2: Boolean
        get() = prefs.getBoolean("software_mpeg2", defaults.softwareMpeg2)
        set(value) = prefs.edit().putBoolean("software_mpeg2", value).apply()

    /** Préréglage d'image par défaut pour tout DVD hors DBZ (ex. Spin City, films, séries). */
    var genericPreset: VideoFilterPreset
        get() = prefs.getString("generic_preset", null)
            ?.let { raw -> VideoFilterPreset.entries.firstOrNull { it.name == raw } }
            ?: VideoFilterPreset.DVD_LIVE_ACTION
        set(value) = prefs.edit().putString("generic_preset", value.name).apply()

    /** Interrupteurs individuels (chacun désactivable indépendamment du préréglage). */
    var toggles: VideoFilterToggles
        get() = VideoFilterToggles(
            upscale = prefs.getBoolean("toggle_upscale", true),
            antiRinging = prefs.getBoolean("toggle_anti_ringing", true),
            cas = prefs.getBoolean("toggle_cas", true),
            deband = prefs.getBoolean("toggle_deband", true),
            deblock = prefs.getBoolean("toggle_deblock", true),
            chromaSharpen = prefs.getBoolean("toggle_chroma_sharpen", true),
            colorLut = prefs.getBoolean("toggle_color_lut", true),
            gamut = prefs.getBoolean("toggle_gamut", true),
            overscan = prefs.getBoolean("toggle_overscan", true),
            crt = prefs.getBoolean("toggle_crt", true),
        )
        set(value) {
            prefs.edit()
                .putBoolean("toggle_upscale", value.upscale)
                .putBoolean("toggle_anti_ringing", value.antiRinging)
                .putBoolean("toggle_cas", value.cas)
                .putBoolean("toggle_deband", value.deband)
                .putBoolean("toggle_deblock", value.deblock)
                .putBoolean("toggle_chroma_sharpen", value.chromaSharpen)
                .putBoolean("toggle_color_lut", value.colorLut)
                .putBoolean("toggle_gamut", value.gamut)
                .putBoolean("toggle_overscan", value.overscan)
                .putBoolean("toggle_crt", value.crt)
                .apply()
        }

    /** Construit la configuration effective (préréglage + désentrelacement + interrupteurs). */
    fun buildConfig(preset: VideoFilterPreset): VideoFilterConfig =
        VideoFilterConfig.fromPreset(preset)
            .copy(deinterlace = deinterlace, softwareMpeg2 = softwareMpeg2)
            .applyToggles(toggles)
}
