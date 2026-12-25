package io.github.manadthan.lmplight.core

import java.util.Locale

/**
 * FEAT-065 S1 à S4 — le disque est-il mou dans le sens vertical seulement (Dragon Ball Kai), et de combien accentuer ?
 *
 * Le décodeur donne pour chaque image la largeur de ses contours (amplitude / pente maximale), dans les deux sens : [BUCKETS]
 * dixièmes de pixel chacun. Sur les [WINDOW] dernières images mesurées, l'écart entre les deux médianes vaut 0,6 à 1,6 px pour
 * Kai et au plus 0,4 px pour les autres disques. Les génériques de Kai, images numériques nettes (2,2 px en hauteur, 1,6 en largeur),
 * sont écartés par la largeur verticale elle-même ([ENTER_WIDTH], [LEAVE_WIDTH]). Comparer les deux sens évite de prendre une scène floue pour un disque mou.
 * Trop peu de contours (noir, aplat) : l'état ne change pas.
 *
 * Appels : [onDecoded] du décodeur ; [onImage] du rendu, une fois par image, puis [strength] autant de fois qu'elle est redessinée.
 */
class SoftEdges {
    private val window = ArrayDeque<IntArray>()
    private val sum = IntArray(2 * BUCKETS)
    private var soft = false
    /** Force à l'écran, de 0 à 1. */
    @get:Synchronized var strength = 0f
        private set

    private var images = 0; private var active = 0; private var measured = 0
    private var widths: Pair<Double, Double>? = null
    private val costMs = ArrayList<Double>()

    /** Image décodée : contours verticaux puis horizontaux ; null : pas de mesure, ou image à désentrelacer. */
    @Synchronized fun onDecoded(edges: IntArray?, costMs: Double = 0.0) {
        if (edges == null) return
        measured++; this.costMs += costMs
        window.addLast(edges)
        for (i in sum.indices) sum[i] += edges[i]
        if (window.size > WINDOW) window.removeFirst().let { for (i in sum.indices) sum[i] -= it[i] }
        val v = median(0) ?: return; val h = median(BUCKETS) ?: return
        widths = v to h
        soft = if (soft) v - h > LEAVE && v > LEAVE_WIDTH else v - h > ENTER && v > ENTER_WIDTH
    }

    private fun median(from: Int): Double? {
        var n = 0
        for (i in from until from + BUCKETS) n += sum[i]
        if (n < MIN_EDGES) return null
        var before = 0
        for (i in 0 until BUCKETS) {
            val c = sum[from + i]
            if (2 * (before + c) >= n) return (i + (n / 2.0 - before) / c) / 10
            before += c
        }
        return null
    }

    /** Nouvelle image à l'écran ; [eligible] : affichée sans désentrelacement. La force monte et descend en [RAMP] images. */
    @Synchronized fun onImage(eligible: Boolean) {
        strength = if (!eligible) 0f else if (soft) minOf(1f, strength + 1f / RAMP) else maxOf(0f, strength - 1f / RAMP)
        if (eligible) images++
        if (strength > 0) active++
    }

    /** Nouveau décodeur : autre disque possible, tout est à remesurer. */
    @Synchronized fun forget() { window.clear(); sum.fill(0); soft = false; widths = null }

    /** Ligne `Piqué bilan` et remise à zéro ; null sans image affichée entière (les autres ne sont ni mesurées ni accentuées). */
    @Synchronized fun take(): String? {
        val line = if (images == 0) null else if (measured == 0) "Piqué bilan images=$images mesure=absente"
            else String.format(Locale.ROOT, "Piqué bilan images=%d accentuées=%d verticale=%s horizontale=%s coût=%.2f ms", images, active,
                width(widths?.first), width(widths?.second), costMs.sorted()[costMs.size / 2])
        images = 0; active = 0; measured = 0; costMs.clear()
        return line
    }

    private fun width(px: Double?) = if (px == null) "inconnue" else String.format(Locale.ROOT, "%.1f", px)

    companion object {
        const val BUCKETS = 60
        const val RAMP = 20
        /** 3 s en PAL : une scène ne décide pas seule, une bascule se voit en 1,5 s. */
        const val WINDOW = 75
        /** Contours nécessaires dans chaque sens (une image de dessin animé en donne 100 à 500). */
        const val MIN_EDGES = 400
        const val ENTER = 0.7
        const val LEAVE = 0.5
        const val ENTER_WIDTH = 2.8
        const val LEAVE_WIDTH = 2.4
    }
}
