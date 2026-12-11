package io.github.manadthan.lmpplus.session

import io.github.manadthan.lmpplus.catalog.DiscEntry
import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.catalog.PonyCanyonLayout

/**
 * FEAT-011 — Reconnaissance d'un DVD décrit par un catalogue (disque physique, ISO local, ISO cloud ou hors-ligne) :
 * 1. Correspondance directe dans le catalogue fusionné par `disc_id`, puis par `volume_id` (tout DVD, pas seulement DBZ).
 * 2. Repli DBZ Pony Canyon : label évoquant DBZ dont on lit un n° de volume (`DBZ_VOL_18`, `DRAGONBALL_Z_18`…).
 */
object CatalogDiscMatch {
    private val DBZ_LABEL = Regex("""(?i)(dbz|dragon[\s_]*ball)""")

    /**
     * [entry] : le disque du catalogue s'il y est ; [volume] : son n° de volume (catalogue, sinon label pour DBZ) ;
     * [isPonyCanyon] : vrai uniquement si la disposition Pony Canyon (Play All, 6 épisodes/volume) s'applique.
     */
    data class Match(
        val entry: DiscEntry?,
        val volume: Int?,
        val isPonyCanyon: Boolean = true,
    )

    /** Le disque reconnu, ou null s'il n'est dans aucun catalogue et n'évoque pas DBZ. */
    fun find(catalog: DvdCatalog, discLabel: String, discId: String?): Match? {
        val direct = catalog.findDisc(discId, discLabel)
        if (direct != null) {
            val pony = direct.isPonyCanyon
            val vol = direct.volumeNumber ?: if (pony) labelVolume(discLabel) else null
            return Match(direct, vol, isPonyCanyon = pony)
        }
        val volume = labelVolume(discLabel)
        if (volume != null && DBZ_LABEL.containsMatchIn(discLabel)) {
            val byVol = catalog.findDiscByVolume(volume)
            return Match(byVol, byVol?.volumeNumber ?: volume, isPonyCanyon = true)
        }
        return null
    }

    fun labelVolume(discLabel: String): Int? = PonyCanyonLayout.parseVolumeNumber(discLabel)
}
