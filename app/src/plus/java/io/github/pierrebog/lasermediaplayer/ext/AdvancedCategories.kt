package io.github.pierrebog.lasermediaplayer.ext

/**
 * FEAT-024 : Options › Avancé rangé par catégories. Avancé n'affiche plus qu'une ligne par catégorie ; chaque
 * catégorie s'ouvre sur ses seuls réglages (Retour revient à la liste). Logique pure, testée en JVM
 * (`AdvancedCategoriesTest`) : chaque réglage est dans exactement une catégorie, aucune catégorie n'est vide.
 */
internal enum class AdvancedCategory(val title: String, val contents: String) {
    AUDIO("Audio et sous-titres", "Piste préférée, dossier des FLAC et sous-titres"),
    VIDEO("Vidéo", "Désentrelacement, shader, profils, filtres"),
    LIBRARY("Bibliothèque et cloud", "Dossiers, médias cloud, copie des DVD"),
    STORAGE("Stockage et hors-ligne", "Caches cloud, téléchargements hors-ligne"),
    APP("Application", "Mises à jour, synchronisation de la progression"),
    DEBUG("Débogage", "Filtre de position vidéo, dernière lecture, journaux");

    /** Réglages de la catégorie, dans l'ordre d'affichage. */
    val rows: List<AdvancedRow> get() = AdvancedRow.entries.filter { it.category == this }
}

/**
 * Les réglages d'Avancé (libellés inchangés depuis avant FEAT-024), chacun dans une catégorie. L'ordre des entrées
 * est l'ordre d'affichage dans la catégorie. `label` = null : libellé tiré d'une ressource (dossier des jaquettes).
 */
internal enum class AdvancedRow(val category: AdvancedCategory, val label: String?) {
    PREFERRED_TRACK(AdvancedCategory.AUDIO, "Piste audio préférée"),
    FLAC_FOLDER(AdvancedCategory.AUDIO, "Dossier des FLAC et sous-titres"),

    DEINTERLACE(AdvancedCategory.VIDEO, "Désentrelacement"),
    SOFTWARE_MPEG2(AdvancedCategory.VIDEO, "Décodage MPEG-2 logiciel"),
    GL_SHADER(AdvancedCategory.VIDEO, "Shader d'image GL"),
    SMPTE_CROP(AdvancedCategory.VIDEO, "Proportions exactes (SMPTE)"),  // FEAT-027
    PRESET_DBZ(AdvancedCategory.VIDEO, "Profil vidéo (DBZ)"),
    PRESET_GENERIC(AdvancedCategory.VIDEO, "Profil vidéo (autres DVD)"),
    CUSTOM_UPSCALE(AdvancedCategory.VIDEO, "Personnalisé · Upscaling"),
    CUSTOM_LUT(AdvancedCategory.VIDEO, "Personnalisé · Table 3D LUT"),
    CUSTOM_GAMUT(AdvancedCategory.VIDEO, "Personnalisé · Gamut"),
    CUSTOM_CRT(AdvancedCategory.VIDEO, "Personnalisé · Effet CRT 90s"),
    FILTER_UPSCALE(AdvancedCategory.VIDEO, "Filtre · Upscaling (FSR / Anime4K / Bicubic)"),
    FILTER_ANTI_RINGING(AdvancedCategory.VIDEO, "Filtre · Anti-Ringing (Bicubic)"),
    FILTER_CAS(AdvancedCategory.VIDEO, "Filtre · Netteté CAS / RCAS"),
    FILTER_DEBAND(AdvancedCategory.VIDEO, "Filtre · Debanding spatial + dithering"),
    FILTER_DEBLOCK(AdvancedCategory.VIDEO, "Filtre · Deblocking MPEG-2 (8×8)"),
    FILTER_CHROMA(AdvancedCategory.VIDEO, "Filtre · Netteté Chroma 4:2:0"),
    FILTER_LUT(AdvancedCategory.VIDEO, "Filtre · Table couleur 3D LUT"),
    FILTER_GAMUT(AdvancedCategory.VIDEO, "Filtre · Conversion Gamut (SD → sRGB)"),
    FILTER_OVERSCAN(AdvancedCategory.VIDEO, "Filtre · Recadrage Overscan (H/V)"),
    FILTER_CRT(AdvancedCategory.VIDEO, "Filtre · Effets CRT"),

    COVER_FOLDER(AdvancedCategory.LIBRARY, null),
    LOCAL_ISO_FOLDER(AdvancedCategory.LIBRARY, "Dossier des ISO locaux (bibliothèque)"),
    CLOUD_SOURCE(AdvancedCategory.LIBRARY, "Médias auxiliaires dans le cloud"),
    CLOUD_FOLDER(AdvancedCategory.LIBRARY, "Dossier cloud (FLAC, sous-titres, jaquettes)"),
    DISC_INTROS(AdvancedCategory.LIBRARY, "Annonces avant le menu (ISO cloud)"),
    AUTO_BG_COPY(AdvancedCategory.LIBRARY, "Copier les DVD dans le cloud pendant la lecture"),
    BG_COPY_DESTINATION(AdvancedCategory.LIBRARY, "Destination de la copie en fond"),
    COPY_SUBFOLDER(AdvancedCategory.LIBRARY, "Sous-dossier de copie des DVD"),
    CD_FOLDER(AdvancedCategory.LIBRARY, "Dossier de copie des CD audio"),

    ISO_CACHE_MAX(AdvancedCategory.STORAGE, "Taille max du cache ISO cloud"),
    ISO_CACHE_CLEAR(AdvancedCategory.STORAGE, "Vider le cache ISO cloud"),
    MEDIA_CACHE_MAX(AdvancedCategory.STORAGE, "Taille max du cache FLAC / médias cloud"),
    MEDIA_CACHE_CLEAR(AdvancedCategory.STORAGE, "Vider le cache FLAC / médias cloud"),
    OFFLINE_LOCATION(AdvancedCategory.STORAGE, "Emplacement des téléchargements hors-ligne"),
    OFFLINE_DOWNLOADS(AdvancedCategory.STORAGE, "Téléchargements hors-ligne (ISO + FLAC)"),
    OFFLINE_PARTIALS(AdvancedCategory.STORAGE, "Nettoyer les téléchargements partiels"),

    CHECK_UPDATES(AdvancedCategory.APP, "Vérifier les mises à jour"),
    PROGRESS_SYNC(AdvancedCategory.APP, "Synchroniser la progression"),
    PROGRESS_SYNC_NOW(AdvancedCategory.APP, "Synchroniser maintenant"),

    VIDEO_CLOCK_FILTER(AdvancedCategory.DEBUG, "Filtre de la position vidéo (synchro FLAC)"),
    LAST_SESSION(AdvancedCategory.DEBUG, "Dernière lecture Avancé"),
    EXPORT_LOGS(AdvancedCategory.DEBUG, "Exporter les journaux");

    /** Libellé affiché (le dossier des jaquettes prend le sien dans les ressources). */
    val text: String get() = label ?: ""
}

/** Titre de la page d'une catégorie ouverte (S1) : « Avancé › Vidéo ». */
internal fun AdvancedCategory.pageTitle(): String = "Avancé › $title"

/** Note en bas d'une catégorie ouverte (l'ancienne note d'Avancé, là où elle sert). */
internal fun AdvancedCategory.footer(): String? = when (this) {
    AdvancedCategory.AUDIO -> "FLAC et sous-titres (.srt, .ass, .ssa, .vtt) reconnus au numéro d'épisode dans le nom du fichier ; " +
                              "sous-dossiers lus sur 2 niveaux. Réglages pris en compte à la prochaine lecture."
    AdvancedCategory.VIDEO -> "Réglages pris en compte à la prochaine lecture (les profils se changent aussi à chaud pendant la lecture)."
    else -> null
}
