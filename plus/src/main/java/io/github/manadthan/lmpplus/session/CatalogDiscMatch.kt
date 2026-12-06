package io.github.manadthan.lmpplus.session

import io.github.manadthan.lmpplus.catalog.DiscEntry
import io.github.manadthan.lmpplus.catalog.DvdCatalog
import io.github.manadthan.lmpplus.catalog.PonyCanyonLayout

/**
 * Reconnaissance d'un DVD Dragon Ball Z Pony Canyon (sortie de [PlusPlaybackController.open] pour être testée sans
 * Android, FEAT-006a1 A4) : disque du catalogue (disc_id, puis volume_id), sinon label évoquant DBZ dont on lit un n° de
 * volume. Même règle pour le disque physique, une image ISO locale et un ISO du cloud (étiquette et `discId` de l'index).
 */
object CatalogDiscMatch {
    private val DBZ_LABEL = Regex("""(?i)(dbz|dragon[\s_]*ball)""")

    /** [entry] : le disque du catalogue s'il y est ; [volume] : son n° de volume (catalogue, sinon label). */
    data class Match(val entry: DiscEntry?, val volume: Int?)

    /** Le disque DBZ reconnu, ou null si ce n'en est pas un ; [labelVolume] : le n° de volume lu dans le label. */
    fun find(catalog: DvdCatalog, discLabel: String, discId: String?): Match? {
        val volume = labelVolume(discLabel)
        val entry = catalog.findDisc(discId, discLabel)
            ?: volume?.takeIf { DBZ_LABEL.containsMatchIn(discLabel) }?.let { catalog.findDiscByVolume(it) }
        if (entry == null && (volume == null || !DBZ_LABEL.containsMatchIn(discLabel))) return null
        return Match(entry, entry?.volumeNumber ?: volume)
    }

    fun labelVolume(discLabel: String): Int? = PonyCanyonLayout.parseVolumeNumber(discLabel)
}
