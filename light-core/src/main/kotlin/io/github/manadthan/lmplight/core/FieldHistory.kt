package io.github.manadthan.lmplight.core

import java.nio.ByteBuffer
import java.util.Locale
import kotlin.math.abs

/**
 * FEAT-045 S1 / S2 / S5 — l'image d'avant peut-elle dire quelles zones sont fixes ?
 *
 * Le shader compare chaque image entrelacée à la précédente. Ce n'est possible que si les deux se suivent vraiment : pas après un
 * saut, une piste ou une définition différente, une image progressive ou un changement de plan. Dans ces cas, l'image est
 * reconstruite depuis une seule trame, comme avant FEAT-045.
 *
 * Le changement de plan est cherché sur une grille de [COLS] × [ROWS] points. Images : fil de rendu ; bilan : tout fil.
 */
class FieldHistory {
    private val grid = IntArray(COLS * ROWS)
    private var lastUs = NONE
    private var lastW = 0
    private var lastH = 0

    private var images = 0; private var alone = 0; private var cuts = 0; private var still = 0L; private var points = 0L

    /** Une nouvelle image arrive. Vrai : la précédente peut servir. À appeler une fois par image, pas quand elle est redessinée. */
    @Synchronized fun onFrame(timeUs: Long, interlaced: Boolean, width: Int, height: Int, luma: ByteBuffer, stride: Int): Boolean {
        if (!interlaced) { reset(); return false }
        val follows = lastUs != NONE && timeUs - lastUs in 1..MAX_GAP_US && width == lastW && height == lastH
        var sum = 0L; var diff = 0L; var fixed = 0
        for (r in 0 until ROWS) for (c in 0 until COLS) {
            val x = (2 * c + 1) * width / (2 * COLS); val y = (2 * r + 1) * height / (2 * ROWS)
            val v = luma.get(y * stride + x).toInt() and 0xFF
            val i = r * COLS + c
            val d = abs(v - grid[i])
            sum += v; diff += d; if (d <= STILL) fixed++
            grid[i] = v
        }
        val n = COLS * ROWS
        val mean = (sum / n).toInt()
        var contrast = 0L
        for (v in grid) contrast += abs(v - mean)
        lastUs = timeUs; lastW = width; lastH = height
        val cut = follows && (diff > CUT_LEVELS * n || diff > CUT_CONTRAST * contrast + n)
        val usable = follows && !cut
        images++
        if (cut) cuts++
        if (usable) { still += fixed; points += n } else alone++
        return usable
    }

    /** Rupture (S5) : l'image suivante n'a pas de précédente. */
    @Synchronized fun reset() { lastUs = NONE }

    /** Ligne `Peigne bilan` et remise à zéro ; null sans image entrelacée. [active] : le shader compare vraiment les images. */
    @Synchronized fun take(active: Boolean): String? {
        val line = if (images == 0) null else String.format(Locale.ROOT,
            "Peigne bilan images=%d sans_précédente=%d coupes=%d points_fixes=%.0f %% deux_trames=%s",
            images, alone, cuts, if (points == 0L) 0.0 else still * 100.0 / points, if (active) "oui" else "non")
        images = 0; alone = 0; cuts = 0; still = 0; points = 0
        return line
    }

    companion object {
        const val COLS = 48
        const val ROWS = 36
        /** Au plus une image manquante entre les deux (PAL : 80 ms). */
        const val MAX_GAP_US = 90_000L
        /** Changement de plan : écart moyen au-delà de 20 niveaux, ou de la moitié du contraste de l'image (plans sombres). */
        private const val CUT_LEVELS = 20
        private const val CUT_CONTRAST = 0.5
        private const val STILL = 6
        private const val NONE = Long.MIN_VALUE
    }
}
