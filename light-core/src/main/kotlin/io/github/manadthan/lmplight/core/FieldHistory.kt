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
/**
 * FEAT-093 S5 — grille de luminance 48 × 36 pré-allouée, échantillonnée une seule fois par image
 * sur le fil de rendu et partagée entre [FieldHistory] et [GrainHistory].
 */
class LumaGrid {
    val values = IntArray(FieldHistory.COLS * FieldHistory.ROWS)
    var width = 0; private set
    var height = 0; private set

    fun sample(width: Int, height: Int, luma: ByteBuffer, stride: Int) {
        this.width = width
        this.height = height
        var i = 0
        for (r in 0 until FieldHistory.ROWS) {
            val rowOff = ((2 * r + 1) * height / (2 * FieldHistory.ROWS)) * stride
            for (c in 0 until FieldHistory.COLS) {
                val x = (2 * c + 1) * width / (2 * FieldHistory.COLS)
                values[i++] = luma.get(rowOff + x).toInt() and 0xFF
            }
        }
    }
}

class FieldHistory {
    private var grid = IntArray(COLS * ROWS)
    private var prevGrid = IntArray(COLS * ROWS)
    private var lastUs = NONE
    private var lastW = 0
    private var lastH = 0

    private var images = 0; private var alone = 0; private var cuts = 0; private var fixedPoints = 0L; private var points = 0L

    /** Une nouvelle image arrive. Vrai : la précédente peut servir. À appeler une fois par image, pas quand elle est redessinée. */
    @Synchronized fun onFrame(timeUs: Long, interlaced: Boolean, width: Int, height: Int, luma: ByteBuffer, stride: Int): Boolean {
        if (!interlaced) { reset(); return false }
        val tmp = prevGrid; prevGrid = grid; grid = tmp
        var i = 0
        for (r in 0 until ROWS) {
            val rowOff = ((2 * r + 1) * height / (2 * ROWS)) * stride
            for (c in 0 until COLS) {
                val x = (2 * c + 1) * width / (2 * COLS)
                grid[i++] = luma.get(rowOff + x).toInt() and 0xFF
            }
        }
        return evaluate(timeUs, width, height)
    }

    /** FEAT-093 S5 — variante sans relecture du plan Y : réutilise une [LumaGrid] déjà échantillonnée. */
    @Synchronized fun onFrame(timeUs: Long, interlaced: Boolean, sampled: LumaGrid): Boolean {
        if (!interlaced) { reset(); return false }
        val tmp = prevGrid; prevGrid = grid; grid = tmp
        System.arraycopy(sampled.values, 0, grid, 0, grid.size)
        return evaluate(timeUs, sampled.width, sampled.height)
    }

    private fun evaluate(timeUs: Long, width: Int, height: Int): Boolean {
        val follows = lastUs != NONE && timeUs - lastUs in 1..MAX_GAP_US && width == lastW && height == lastH
        val n = COLS * ROWS
        val seen = compare(grid, prevGrid)
        lastUs = timeUs; lastW = width; lastH = height
        val cut = follows && seen.cut
        val usable = follows && !cut
        images++
        if (cut) cuts++
        if (usable) { fixedPoints += seen.fixed; points += n } else alone++
        return usable
    }

    /** Rupture (S5) : l'image suivante n'a pas de précédente. */
    @Synchronized fun reset() { lastUs = NONE }

    /** Ligne `Peigne bilan` et remise à zéro ; null sans image entrelacée. [active] : le shader compare vraiment les images. */
    @Synchronized fun take(active: Boolean): String? {
        val line = if (images == 0) null else String.format(Locale.ROOT,
            "Peigne bilan images=%d sans_précédente=%d coupes=%d points_fixes=%.0f %% deux_trames=%s",
            images, alone, cuts, if (points == 0L) 0.0 else fixedPoints * 100.0 / points, if (active) "oui" else "non")
        images = 0; alone = 0; cuts = 0; fixedPoints = 0; points = 0
        return line
    }

    companion object {
        const val COLS = 48
        const val ROWS = 36
        /** Au plus une image manquante entre les deux (PAL : 80 ms). */
        const val MAX_GAP_US = 90_000L
        /** Changement de plan : peu de points fixes, et écart moyen au-delà de 20 niveaux ou de la moitié du contraste (plans sombres). */
        private const val CUT_LEVELS = 20
        private const val CUT_CONTRAST = 0.5
        /** Une partie nette de l'image est restée fixe : pas une coupe, le shader trie zone par zone. */
        private const val CUT_FIXED = 0.3
        /** Plan très sombre (contraste sous [DARK] niveaux) : deux plans différents ont 30 à 40 % de points semblables. */
        private const val DARK = 8
        private const val CUT_FIXED_DARK = 0.5
        private const val STILL = 6
        private const val NONE = Long.MIN_VALUE

        class Compared(val fixed: Int, val cut: Boolean)

        /** Points fixes entre deux grilles, et changement de plan ; le contraste est celui de [grid], la plus récente. */
        fun compare(grid: IntArray, prevGrid: IntArray): Compared {
            val n = COLS * ROWS
            var sum = 0L; var diff = 0L
            for (i in 0 until n) {
                val v = grid[i]
                sum += v
                diff += abs(v - prevGrid[i])
            }
            val mean = (sum / n).toInt()
            var contrast = 0L
            for (i in 0 until n) contrast += abs(grid[i] - mean)
            // Plan sombre : deux points différents se ressemblent vite, l'écart admis suit le contraste
            val still = (contrast / n / 4).toInt().coerceIn(2, STILL)
            var fixed = 0
            for (i in 0 until n) if (abs(grid[i] - prevGrid[i]) <= still) fixed++
            return Compared(fixed, fixed < (if (contrast < DARK * n) CUT_FIXED_DARK else CUT_FIXED) * n &&
                (diff > CUT_LEVELS * n || diff > CUT_CONTRAST * contrast + n))
        }
    }
}
