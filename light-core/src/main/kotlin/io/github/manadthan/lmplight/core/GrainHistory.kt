package io.github.manadthan.lmplight.core

import java.nio.ByteBuffer
import java.util.Locale

/** FEAT-046 — ce que la passe de débruitage temporel doit faire de l'image à dessiner. */
enum class GrainStep {
    /** Pas de débruitage : autre profil, « Original », shader ou texture refusés. */
    OFF,
    /** Image sans précédente : gardée telle quelle, elle ouvre l'historique. */
    START,
    /** Mélangée à la précédente déjà débruitée. */
    BLEND,
    /** Même image redessinée : résultat déjà calculé. */
    REUSE,
}

/**
 * FEAT-046 S3 / S4 — l'image d'avant peut-elle servir à débruiter celle-ci ?
 *
 * Deux conditions : les deux images se suivent (ni saut, ni changement de plan, de définition ou d'épisode : même règle que
 * [FieldHistory]) et celle d'avant a bien été débruitée (elle ne l'est pas en `Puriste`, en `Léger`
 * ni pendant « Maintenir : Original »).
 *
 * FEAT-064 — une image entrelacée est débruitée après son désentrelacement : une zone fixe y porte ses deux trames, comparées
 * chacune à la même trame d'avant. Le passage d'images progressives à entrelacées, ou l'inverse, est une rupture. Appels : fil de rendu ; bilan : tout fil.
 */
class GrainHistory {
    private val follow = FieldHistory()
    private var picture = 0L
    private var follows = false
    private var progressive = true
    /** Image dont le résultat est dans la texture d'historique ; [NONE] : aucune. */
    private var stored = NONE

    private var images = 0; private var alone = 0; private var interlaced = 0

    /** Une nouvelle image arrive. À appeler une fois par image, quel que soit le profil, pas quand elle est redessinée. */
    @Synchronized fun onFrame(timeUs: Long, progressive: Boolean, width: Int, height: Int, luma: ByteBuffer, stride: Int) {
        picture++
        if (progressive != this.progressive) follow.reset()
        this.progressive = progressive
        follows = follow.onFrame(timeUs, true, width, height, luma, stride)
    }

    /** FEAT-093 S5 — variante partageant la [LumaGrid] déjà échantillonnée pour [FieldHistory]. */
    @Synchronized fun onFrame(timeUs: Long, progressive: Boolean, sampled: LumaGrid) {
        picture++
        if (progressive != this.progressive) follow.reset()
        this.progressive = progressive
        follows = follow.onFrame(timeUs, true, sampled)
    }

    /** L'image à l'écran va être dessinée ; [active] : filtre qui débruite (`Film / série`, `Anime 90s`, `Anime4K`) et ressources GL prêtes. */
    @Synchronized fun step(active: Boolean): GrainStep {
        if (!active) return GrainStep.OFF
        if (stored == picture) return GrainStep.REUSE
        val blend = follows && stored == picture - 1
        stored = picture
        images++
        if (!blend) alone++
        if (!progressive) interlaced++
        return if (blend) GrainStep.BLEND else GrainStep.START
    }

    /** Textures d'historique perdues ou libérées. */
    @Synchronized fun forget() { stored = NONE }

    /** Saut ou autre épisode : la prochaine image ne suit pas celle à l'écran, même si leurs heures se touchent. */
    @Synchronized fun onSeek() { follow.reset(); follows = false }

    /** Ligne `Grain bilan` et remise à zéro ; null sans image débruitée. */
    @Synchronized fun take(): String? {
        val line = if (images == 0) null else String.format(Locale.ROOT, "Grain bilan images=%d sans_précédente=%d", images, alone) +
            if (interlaced == 0) "" else " entrelacées=$interlaced"
        images = 0; alone = 0; interlaced = 0
        return line
    }

    private companion object { const val NONE = -1L }
}
