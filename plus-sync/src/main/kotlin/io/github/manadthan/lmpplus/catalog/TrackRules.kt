package io.github.manadthan.lmpplus.catalog

/**
 * Règles pures des pistes FLAC d'un épisode : reconnaissance du numéro d'épisode et du type de piste d'après le nom du
 * fichier, fusion des pistes du catalogue et des pistes trouvées par leur nom. Déplacées de `CatalogRepository` (module
 * Android `plus`, qui les garde en délégation, API inchangée) pour être partagées avec LMP Light (FEAT-030b A4).
 */
object TrackRules {
    /**
     * Pistes d'un épisode : celles du catalogue d'abord (noms et décalages calibrés), puis celles trouvées dans le
     * dossier local puis dans le cloud dont le type ([ExternalAudioTrack.id]) manque au catalogue. Un catalogue qui ne
     * déclare que la VF (Vol. 21, 42) ne masque donc plus la piste JP présente à côté (retour Tab S3, ép. 246).
     */
    fun mergeTracks(
        catalog: List<ExternalAudioTrack>,
        local: List<ExternalAudioTrack>,
        cloud: List<ExternalAudioTrack>,
    ): List<ExternalAudioTrack> {
        val out = catalog.toMutableList()
        for (t in local + cloud) if (out.none { it.id == t.id }) out += t
        return out
    }

    /** "DBZ_103_..." ou "DBZ 103 - ..." : numéro isolé (pas 1103, ni le "2" de R2J). */
    fun matchesEpisode(fileName: String, episodeNumber: Int): Boolean {
        val re = Regex("""(?<![0-9A-Za-z])0*$episodeNumber(?![0-9])""")
        return re.containsMatchIn(fileName.substringBeforeLast('.'))
    }

    /**
     * Classe une piste d'après son chemin relatif ; null si indéterminée.
     * Marqueurs JP forts d'abord (« R2J », « jp », « broadcast »…) : les pistes JP portent aussi le nom de l'équipe
     * qui les a synchronisées (« Team Mirolo », comme la VF), qui ne doit donc pas suffire à classer en VF.
     * Ex. JP : "DBZ 104 - Ishikawa - R2J DVD video synced - Team Mirolo.flac" ; VF : "DBZ_104_FR_dragon_box_synced_Team_Mirolo.flac".
     */
    fun classifyTrack(relativePath: String): String? {
        val tokens = relativePath.lowercase().split(Regex("""[^a-z0-9]+""")).filter { it.isNotEmpty() }.toSet()
        val jpStrong = setOf("jp", "jap", "japanese", "japonais", "broadcast", "r2j")
        val frKeys = setOf("fr", "vf", "french", "francais")
        val jpWeak = setOf("fuji", "hkb", "tv", "ishikawa", "tokai", "nbs")
        return when {
            tokens.any { it in jpStrong } -> "jp_broadcast_tv"
            tokens.any { it in frKeys } || ("dragon" in tokens && "box" in tokens) -> "fr_vf"
            tokens.any { it in jpWeak } -> "jp_broadcast_tv"
            else -> null
        }
    }
}
