package io.github.manadthan.lmpplus.video

import android.content.Context

/**
 * Réglages vidéo libVLC et shader GL (M6/M7 + filtres v2) :
 * - désentrelacement et décodage logiciel MPEG-2
 * - profil par défaut distinct pour les DVD génériques (TV_SERIES)
 * - composition du profil Personnalisé ([CustomVideoProfile])
 * - interrupteurs individuels pour chaque filtre (tout reste désactivable)
 */
class VideoPrefs(context: Context) {
    private val appContext = context.applicationContext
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

    /**
     * FEAT-027 : proportions exactes des DVD (rognage SMPTE des 6 colonnes de bord, [SmpteCrop]) ; activé par défaut
     * (§8 Q1 : c'est la proportion du master, pas un filtre). Avec le shader : appliqué par la matrice de texture ;
     * sans : option libVLC fixée à l'ouverture.
     */
    var smpteCrop: Boolean
        get() = prefs.getBoolean("smpte_crop", true)
        set(value) = prefs.edit().putBoolean("smpte_crop", value).apply()

    var softwareMpeg2: Boolean
        get() = prefs.getBoolean("software_mpeg2", defaults.softwareMpeg2)
        set(value) = prefs.edit().putBoolean("software_mpeg2", value).apply()

    /** Profil d'image par défaut pour tout DVD hors DBZ (ex. Spin City, films, séries). */
    var genericPreset: VideoFilterPreset
        get() = VideoFilterPreset.fromStorageName(prefs.getString("generic_preset", null))
            ?: VideoFilterPreset.TV_SERIES
        set(value) = prefs.edit().putString("generic_preset", value.name).apply()

    /** Composition libre du profil [VideoFilterPreset.CUSTOM]. */
    var customProfile: CustomVideoProfile
        get() = CustomVideoProfile(
            upscaleMode = UpscaleMode.fromStorageName(prefs.getString("custom_upscale", null))
                ?: UpscaleMode.BICUBIC_AR,
            colorLut = prefs.getString("custom_lut", null)
                ?.let { runCatching { ColorLutMode.valueOf(it) }.getOrNull() }
                ?: ColorLutMode.OFF,
            gamut = prefs.getString("custom_gamut", null)
                ?.let { runCatching { GamutMode.valueOf(it) }.getOrNull() }
                ?: GamutMode.OFF,
            crtEnabled = prefs.getBoolean("custom_crt", false),
        )
        set(value) {
            // FEAT-025 (§8 Q2) : un autre mode d'upscaling choisi par l'utilisateur efface la chaîne Anime4K mémorisée
            if (value.upscaleMode != customProfile.upscaleMode) Anime4kMemory.clear(appContext)
            prefs.edit()
                .putString("custom_upscale", value.upscaleMode.name)
                .putString("custom_lut", value.colorLut.name)
                .putString("custom_gamut", value.gamut.name)
                .putBoolean("custom_crt", value.crtEnabled)
                .apply()
        }

    /** Interrupteurs individuels (chacun désactivable indépendamment du profil). */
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

    /** Construit la configuration effective (profil + custom + désentrelacement + interrupteurs). */
    fun buildConfig(preset: VideoFilterPreset): VideoFilterConfig =
        VideoFilterConfig.fromPreset(preset, customProfile)
            .copy(deinterlace = deinterlace, softwareMpeg2 = softwareMpeg2, smpteCrop = smpteCrop)
            .applyToggles(toggles)
}
