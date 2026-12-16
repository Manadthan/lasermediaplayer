package io.github.manadthan.lmpplus.video

/**
 * Modes de désentrelacement libVLC (Étage 1 CPU — 720×480 NTSC / 720×576 PAL).
 */
enum class DeinterlaceMode(val vlcMode: String?) {
    OFF(null),
    YADIF("yadif"),
    YADIF_2X("yadif2x"),
    IVTC("ivtc"),
}

/**
 * Méthodes de mise à l'échelle / restauration GPU (Étage 2 OpenGL ES 3.0).
 */
enum class UpscaleMode(val displayName: String) {
    BILINEAR("Bilinéaire (natif)"),
    BICUBIC("Bicubic Catmull-Rom"),
    BICUBIC_AR("Bicubic Anti-Ringing"),
    FSR("AMD FSR 1.0 (Live-Action)"),
    ANIME4K_AUTO("Anime4K ×2 (Auto GPU)"),
    ANIME4K_FAST("Anime4K léger ×2 (GPU modeste)"),
    ANIME4K_CNN("Anime4K CNN ×2"),
    ANIME4K_RESTORE_CNN("Anime4K Restore + CNN ×2 (HQ)");  // FEAT-022

    /** Vrai pour tous les modes Anime4K (Auto, léger, CNN, Restore + CNN). */
    val isAnime4k: Boolean
        get() = this == ANIME4K_AUTO || this == ANIME4K_FAST || this == ANIME4K_CNN || this == ANIME4K_RESTORE_CNN

    companion object {
        fun fromStorageName(raw: String?): UpscaleMode? = when (raw) {
            null -> null
            "ANIME4K" -> ANIME4K_AUTO
            else -> entries.firstOrNull { it.name == raw }
        }
    }
}

/**
 * Conversion de primaires SD (DVD NTSC/PAL) vers sRGB / Rec.709 (matrice 3×3).
 */
enum class GamutMode(val displayName: String) {
    OFF("Désactivé"),
    NTSC_SMPTE_C("NTSC (SMPTE-C → sRGB)"),
    PAL_EBU("PAL (EBU → sRGB)");

    /** Matrice 3×3 en ordre colonne-majeur pour GLES30.glUniformMatrix3fv. */
    fun matrix3x3ColumnMajor(): FloatArray = when (this) {
        OFF -> floatArrayOf(
            1f, 0f, 0f,
            0f, 1f, 0f,
            0f, 0f, 1f,
        )
        // SMPTE-C (NTSC 1987) → Rec.709 / sRGB (adapté D65)
        NTSC_SMPTE_C -> floatArrayOf(
            0.9395f, 0.0178f, -0.0016f,
            0.0502f, 0.9658f, -0.0044f,
            0.0103f, 0.0164f, 1.0060f,
        )
        // EBU Tech 3213 (PAL) → Rec.709 / sRGB (D65)
        PAL_EBU -> floatArrayOf(
            1.0440f, 0.0000f, 0.0000f,
            -0.0440f, 1.0000f, 0.0118f,
            0.0000f, 0.0000f, 0.9882f,
        )
    }
}

/**
 * Profils de table 3D LUT (17×17×17, GL_TEXTURE_3D).
 */
enum class ColorLutMode(val displayName: String) {
    OFF("Désactivée"),
    DRAGON_BOX_NEUTRAL("Dragon Box Neutral"),
    DRAGON_BOX_BROADCAST("Dragon Box Broadcast 90s"),
    CINEMA_WARM("Cinéma D65 (Neutre)"),
}

/**
 * Interrupteurs individuels permettant de désactiver chaque filtre indépendamment du profil.
 * Tout est activé par défaut (le profil pilote alors l'intensité) ; passer un interrupteur à false
 * désactive immédiatement l'étage correspondant, même en cours de lecture.
 */
data class VideoFilterToggles(
    val upscale: Boolean = true,
    val antiRinging: Boolean = true,
    val cas: Boolean = true,
    val deband: Boolean = true,
    val deblock: Boolean = true,
    val chromaSharpen: Boolean = true,
    val colorLut: Boolean = true,
    val gamut: Boolean = true,
    val overscan: Boolean = true,
    val crt: Boolean = true,
) {
    companion object {
        val ALL_ON = VideoFilterToggles()
        val ALL_OFF = VideoFilterToggles(
            upscale = false,
            antiRinging = false,
            cas = false,
            deband = false,
            deblock = false,
            chromaSharpen = false,
            colorLut = false,
            gamut = false,
            overscan = false,
            crt = false,
        )
    }
}

/**
 * Réglages utilisateur du profil [VideoFilterPreset.CUSTOM] :
 * permet de composer librement chaque étage du pipeline (upscaling, 3D LUT, gamut, CRT).
 */
data class CustomVideoProfile(
    val upscaleMode: UpscaleMode = UpscaleMode.BICUBIC_AR,
    val colorLut: ColorLutMode = ColorLutMode.OFF,
    val gamut: GamutMode = GamutMode.OFF,
    val casStrength: Float = 0.30f,
    val debandStrength: Float = 0.45f,
    val deblockStrength: Float = 0.25f,
    val chromaSharpen: Float = 0.25f,
    val overscanX: Float = 0.02f,
    val overscanY: Float = 0.02f,
    val crtEnabled: Boolean = false,
)

/**
 * Profils vidéo cohérents à la volée (Étage 1 libVLC + Étage 2 shader GLSL) :
 * - [PURIST] : aucun filtre (passthrough direct)
 * - [ANIME_90S_LIGHT] : FEAT-029, une seule passe GPU sans FBO (netteté légère de la luminance, couleur, gamut, overscan)
 *   pour les GPU modestes (Galaxy Tab S3, Adreno 530)
 * - [ANIME_90S_SOFT] : fidèle 16 mm (grain préservé, Bicubic Anti-Ringing, deband spatial, LUT Dragon Box)
 * - [ANIME_90S_UPSCALE] : traits restaurés haute définition (Anime4K léger + Bicubic AR, LUT Dragon Box)
 * - [TV_SERIES] : live-action & sitcoms 90s/2000s (ex. Spin City : neutre, YADIF 2×, AMD FSR 1.0, deblock 8×8)
 * - [CUSTOM] : composition libre par l'utilisateur ([CustomVideoProfile])
 */
enum class VideoFilterPreset(val displayName: String, val isDbzSpecific: Boolean = false) {
    PURIST("Puriste (Original)"),
    ANIME_90S_LIGHT("Anime 90s Léger", isDbzSpecific = true),  // FEAT-029
    ANIME_90S_SOFT("Anime 90s Soft", isDbzSpecific = true),
    ANIME_90S_UPSCALE("Anime 90s Upscale", isDbzSpecific = true),
    TV_SERIES("TV Series"),
    CUSTOM("Personnalisé");

    companion object {
        /** Profil par défaut tant que l'utilisateur n'en a pas choisi : DBZ = Puriste (FEAT-025, demande du PE). */
        fun defaultFor(isDbz: Boolean): VideoFilterPreset =
            if (isDbz) PURIST else TV_SERIES

        /** Résout un nom stocké en SharedPreferences avec migration douce des anciens profils. */
        fun fromStorageName(raw: String?): VideoFilterPreset? = when (raw) {
            null -> null
            "DRAGON_BOX_BALANCED" -> ANIME_90S_SOFT
            "DRAGON_BOX_ANIME4K" -> ANIME_90S_UPSCALE
            "DVD_LIVE_ACTION", "DVD_TV_SITCOM" -> TV_SERIES
            "AMOLED_VIVID", "CRT_90S" -> CUSTOM
            else -> entries.firstOrNull { it.name == raw }
        }
    }
}

/**
 * Paramètres envoyés à libVLC et au pipeline shader OpenGL ES 3.0.
 */
data class VideoFilterConfig(
    val preset: VideoFilterPreset = VideoFilterPreset.ANIME_90S_SOFT,
    val softwareMpeg2: Boolean = true,
    val deinterlace: DeinterlaceMode = DeinterlaceMode.YADIF,
    val upscaleMode: UpscaleMode = UpscaleMode.BICUBIC_AR,
    val overscanX: Float = 0.02f,        // Recadrage horizontal (0..0.05 — forcé à 0 dans les menus DVD)
    val overscanY: Float = 0.02f,        // Recadrage vertical (0..0.05 — forcé à 0 dans les menus DVD)
    val casStrength: Float = 0.25f,      // Netteté adaptative AMD CAS / RCAS (0..1)
    val redGain: Float = 1.0f,           // Gain RGB neutre (correction couleur via 3D LUT dédiée)
    val greenGain: Float = 1.0f,
    val blueGain: Float = 1.0f,
    val gamma: Float = 1.02f,
    val blackLift: Float = -0.01f,       // Noirs propres sur Super AMOLED
    val saturation: Float = 1.02f,
    val debandStrength: Float = 0.45f,   // Debanding spatial + dithering triangulaire (0..1)
    val deblockStrength: Float = 0.15f,  // Deblocking MPEG-2 sur grille 8×8 (0..1)
    val chromaSharpen: Float = 0.20f,    // Netteté chroma 4:2:0 guidée par la luminance (0..1)
    val gamut: GamutMode = GamutMode.NTSC_SMPTE_C,
    val colorLut: ColorLutMode = ColorLutMode.DRAGON_BOX_NEUTRAL,
    val scanlineStrength: Float = 0.0f,  // Scanlines CRT (0..0.40)
    val crtMaskStrength: Float = 0.0f,   // Masque Aperture Grille CRT (0..0.35)
    val crtHalation: Float = 0.0f,       // Halation / bloom doux CRT (0..0.30)
    /** FEAT-022 : écran partagé avant/après (moitié gauche = [compareBaseline], droite = cette config). Non mémorisé. */
    val compareSplit: Boolean = false,
    /** FEAT-027 : rognage SMPTE (6 colonnes de chaque côté d'une source de 720, [SmpteCrop]) ; coupé dans les menus. */
    val smpteCrop: Boolean = false,
) {
    /** Compatibilité ascendante : vrai si un upscaling supérieur au bilinéaire est actif. */
    val useBicubic: Boolean get() = upscaleMode != UpscaleMode.BILINEAR

    /** Compatibilité ascendante : overscan maximal sur les deux axes. */
    val overscan: Float get() = maxOf(overscanX, overscanY)

    /** Vrai si la passe de prétraitement (deblock / deband spatial / chroma sharpen) a au moins un effet actif. */
    val needsPreprocessPass: Boolean
        get() = deblockStrength > 0.001f || debandStrength > 0.001f || chromaSharpen > 0.001f

    /** Vrai si le mode d'upscaling nécessite une passe intermédiaire FBO (FSR EASU ou Anime4K ×2). */
    val needsMultiPassUpscale: Boolean
        get() = upscaleMode == UpscaleMode.FSR || upscaleMode.isAnime4k

    /** FEAT-022 : vrai si l'écran partagé a un sens (un mode Anime4K est actif) et est demandé. */
    val showsCompareSplit: Boolean
        get() = compareSplit && upscaleMode.isAnime4k

    /**
     * FEAT-022 : configuration de la moitié gauche de l'écran partagé : même profil, upscaling Anime4K remplacé par
     * Bicubic Anti-Ringing, tous les autres filtres identiques.
     */
    fun compareBaseline(): VideoFilterConfig = copy(
        upscaleMode = if (upscaleMode.isAnime4k) UpscaleMode.BICUBIC_AR else upscaleMode,
        compareSplit = false,
    )

    /**
     * FEAT-029 : profil rendu en **une seule passe** (texture de libVLC → écran, sans FBO) par `light.frag` : netteté
     * légère de la luminance ([casStrength]), point noir, gain RVB, gamma, saturation, gamut, overscan (matrice de
     * texture) et dithering calculé. Les autres filtres (deband, deblock, chroma, LUT 3D, CRT, upscaling) y sont absents.
     */
    val isSinglePass: Boolean get() = preset == VideoFilterPreset.ANIME_90S_LIGHT

    /** FEAT-029 : réglages de couleur sans LUT (point noir, gamma, saturation) différents du neutre. */
    private val hasColorAdjust: Boolean
        get() = gamma != 1.0f || blackLift != 0.0f || saturation != 1.0f

    /** Vrai si aucun traitement visuel n'est actif (rendu identique au flux brut). */
    val isPassthrough: Boolean
        get() = upscaleMode == UpscaleMode.BILINEAR &&
            overscanX <= 0.0001f && overscanY <= 0.0001f &&
            casStrength <= 0.001f &&
            redGain == 1.0f && greenGain == 1.0f && blueGain == 1.0f &&
            gamma == 1.0f && blackLift == 0.0f && saturation == 1.0f &&
            debandStrength <= 0.001f && deblockStrength <= 0.001f && chromaSharpen <= 0.001f &&
            gamut == GamutMode.OFF && colorLut == ColorLutMode.OFF &&
            scanlineStrength <= 0.001f && crtMaskStrength <= 0.001f && crtHalation <= 0.001f

    /**
     * Indique quels interrupteurs individuels ont un effet réel sur cette configuration
     * (calculée avant application des interrupteurs, ex. via [fromPreset]).
     */
    fun applicableToggles(): VideoFilterToggles = VideoFilterToggles(
        upscale = upscaleMode != UpscaleMode.BILINEAR,
        antiRinging = upscaleMode == UpscaleMode.BICUBIC_AR,
        cas = casStrength > 0.001f,
        deband = debandStrength > 0.001f,
        deblock = deblockStrength > 0.001f,
        chromaSharpen = chromaSharpen > 0.001f,
        // FEAT-029 S4 : en Léger, l'interrupteur « couleur » porte aussi point noir, gamma et saturation (pas de LUT 3D)
        colorLut = colorLut != ColorLutMode.OFF || redGain != 1.0f || greenGain != 1.0f || blueGain != 1.0f ||
            (isSinglePass && hasColorAdjust),
        gamut = gamut != GamutMode.OFF,
        overscan = overscanX > 0.0001f || overscanY > 0.0001f,
        crt = scanlineStrength > 0.001f || crtMaskStrength > 0.001f || crtHalation > 0.001f,
    )

    /**
     * Applique les interrupteurs individuels : chaque filtre désactivé est mis à zéro / OFF
     * sans altérer les autres filtres.
     */
    fun applyToggles(toggles: VideoFilterToggles): VideoFilterConfig {
        val effectiveUpscale = when {
            !toggles.upscale -> UpscaleMode.BILINEAR
            !toggles.antiRinging && upscaleMode == UpscaleMode.BICUBIC_AR -> UpscaleMode.BICUBIC
            else -> upscaleMode
        }
        // FEAT-029 S4 : Léger avec la couleur coupée -> point noir, gamma, saturation neutres (tout coupé = Puriste)
        val neutralColor = isSinglePass && !toggles.colorLut
        return copy(
            upscaleMode = effectiveUpscale,
            casStrength = if (toggles.cas) casStrength else 0f,
            debandStrength = if (toggles.deband) debandStrength else 0f,
            deblockStrength = if (toggles.deblock) deblockStrength else 0f,
            chromaSharpen = if (toggles.chromaSharpen) chromaSharpen else 0f,
            colorLut = if (toggles.colorLut) colorLut else ColorLutMode.OFF,
            redGain = if (toggles.colorLut) redGain else 1f,
            greenGain = if (toggles.colorLut) greenGain else 1f,
            blueGain = if (toggles.colorLut) blueGain else 1f,
            gamma = if (neutralColor) 1f else gamma,
            blackLift = if (neutralColor) 0f else blackLift,
            saturation = if (neutralColor) 1f else saturation,
            gamut = if (toggles.gamut) gamut else GamutMode.OFF,
            overscanX = if (toggles.overscan) overscanX else 0f,
            overscanY = if (toggles.overscan) overscanY else 0f,
            scanlineStrength = if (toggles.crt) scanlineStrength else 0f,
            crtMaskStrength = if (toggles.crt) crtMaskStrength else 0f,
            crtHalation = if (toggles.crt) crtHalation else 0f,
        )
    }

    /**
     * Génère les options libVLC 4 correspondantes pour l'ouverture du média DVD.
     */
    fun toVlcMediaOptions(limitDriveSpeed2x: Boolean = true): List<String> = buildList {
        if (softwareMpeg2) {
            add(":mediacodec-exclude=mpgv")
        }
        if (deinterlace.vlcMode != null) {
            add(":deinterlace=1")
            add(":deinterlace-mode=${deinterlace.vlcMode}")
        } else {
            add(":deinterlace=0")
        }
        if (limitDriveSpeed2x) {
            add(":laser-speed=2")
        }
    }

    /**
     * Retourne une configuration sécurisée pendant la navigation dans les menus DVD
     * (overscan et effets CRT coupés pour préserver la correspondance exacte des clics tactiles).
     */
    fun forDvdMenu(): VideoFilterConfig = copy(
        overscanX = 0.0f,
        overscanY = 0.0f,
        scanlineStrength = 0.0f,
        crtMaskStrength = 0.0f,
        crtHalation = 0.0f,
        compareSplit = false,  // FEAT-022 : clics tactiles exacts dans les menus
        smpteCrop = false,     // FEAT-027 S3 : menus entiers, toucher inchangé
    )

    companion object {
        fun fromPreset(
            preset: VideoFilterPreset,
            custom: CustomVideoProfile = CustomVideoProfile(),
        ): VideoFilterConfig = when (preset) {
            VideoFilterPreset.PURIST -> VideoFilterConfig(
                preset = preset,
                upscaleMode = UpscaleMode.BILINEAR,
                overscanX = 0.0f,
                overscanY = 0.0f,
                casStrength = 0.0f,
                redGain = 1.0f,
                greenGain = 1.0f,
                blueGain = 1.0f,
                gamma = 1.0f,
                blackLift = 0.0f,
                saturation = 1.0f,
                debandStrength = 0.0f,
                deblockStrength = 0.0f,
                chromaSharpen = 0.0f,
                gamut = GamutMode.OFF,
                colorLut = ColorLutMode.OFF,
                scanlineStrength = 0.0f,
                crtMaskStrength = 0.0f,
                crtHalation = 0.0f,
            )
            // FEAT-029 : une seule passe (Tab S3) — netteté légère de la luminance, couleur proche d'Anime 90s Soft sans
            // LUT 3D, gamut SMPTE-C, overscan ; DVD DBZ en télécinéma logiciel (images progressives) : pas de
            // désentrelacement (le réglage de l'utilisateur, appliqué par VideoPrefs.buildConfig, reste prioritaire)
            VideoFilterPreset.ANIME_90S_LIGHT -> VideoFilterConfig(
                preset = preset,
                deinterlace = DeinterlaceMode.OFF,
                upscaleMode = UpscaleMode.BILINEAR,
                overscanX = 0.02f,
                overscanY = 0.02f,
                // Netteté 0,40 (spec : départ 0,25) : au banc, 0,25 ne change que 0,7 % des composantes (seuil Q5 : 1 %),
                // 0,40 en change 1,9 %, sans halo (bornage à l'enveloppe des 5 échantillons)
                casStrength = 0.40f,
                gamma = 1.02f,
                blackLift = -0.01f,
                saturation = 1.03f,
                debandStrength = 0.0f,
                deblockStrength = 0.0f,
                chromaSharpen = 0.0f,
                gamut = GamutMode.NTSC_SMPTE_C,
                colorLut = ColorLutMode.OFF,
                scanlineStrength = 0.0f,
                crtMaskStrength = 0.0f,
                crtHalation = 0.0f,
            )
            // Fidèle au 16 mm : grain préservé, Bicubic Anti-Ringing doux, deband spatial, LUT Dragon Box Neutral
            VideoFilterPreset.ANIME_90S_SOFT -> VideoFilterConfig(
                preset = preset,
                deinterlace = DeinterlaceMode.YADIF,
                upscaleMode = UpscaleMode.BICUBIC_AR,
                overscanX = 0.02f,
                overscanY = 0.02f,
                casStrength = 0.25f,
                gamma = 1.02f,
                blackLift = -0.01f,
                saturation = 1.02f,
                debandStrength = 0.45f,
                deblockStrength = 0.15f,
                chromaSharpen = 0.20f,
                gamut = GamutMode.NTSC_SMPTE_C,
                colorLut = ColorLutMode.DRAGON_BOX_NEUTRAL,
            )
            // Restauration & upscale ×2 : Anime4K Auto (Restore + CNN ×2 si le GPU suit, repli CNN puis léger — FEAT-022)
            VideoFilterPreset.ANIME_90S_UPSCALE -> VideoFilterConfig(
                preset = preset,
                deinterlace = DeinterlaceMode.YADIF,
                upscaleMode = UpscaleMode.ANIME4K_AUTO,
                overscanX = 0.02f,
                overscanY = 0.02f,
                casStrength = 0.35f,
                gamma = 1.03f,
                blackLift = -0.012f,
                saturation = 1.04f,
                debandStrength = 0.55f,
                deblockStrength = 0.25f,
                chromaSharpen = 0.35f,
                gamut = GamutMode.NTSC_SMPTE_C,
                colorLut = ColorLutMode.DRAGON_BOX_NEUTRAL,
            )
            // Séries TV / sitcoms live-action (ex. Spin City) : neutre, YADIF 2×, AMD FSR 1.0, deblock 8×8
            VideoFilterPreset.TV_SERIES -> VideoFilterConfig(
                preset = preset,
                deinterlace = DeinterlaceMode.YADIF_2X,
                upscaleMode = UpscaleMode.FSR,
                overscanX = 0.02f,
                overscanY = 0.012f,
                casStrength = 0.28f,
                gamma = 1.01f,
                blackLift = -0.005f,
                saturation = 1.01f,
                debandStrength = 0.50f,
                deblockStrength = 0.45f,
                chromaSharpen = 0.40f,
                gamut = GamutMode.PAL_EBU,
                colorLut = ColorLutMode.OFF,
            )
            // Composition libre par l'utilisateur (CustomVideoProfile)
            VideoFilterPreset.CUSTOM -> VideoFilterConfig(
                preset = preset,
                upscaleMode = custom.upscaleMode,
                overscanX = custom.overscanX,
                overscanY = custom.overscanY,
                casStrength = custom.casStrength,
                gamma = 1.02f,
                blackLift = -0.008f,
                saturation = 1.02f,
                debandStrength = custom.debandStrength,
                deblockStrength = custom.deblockStrength,
                chromaSharpen = custom.chromaSharpen,
                gamut = custom.gamut,
                colorLut = custom.colorLut,
                scanlineStrength = if (custom.crtEnabled) 0.25f else 0.0f,
                crtMaskStrength = if (custom.crtEnabled) 0.15f else 0.0f,
                crtHalation = if (custom.crtEnabled) 0.14f else 0.0f,
            )
        }
    }
}
