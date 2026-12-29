package io.github.manadthan.lmplight.core

import java.util.Locale

/**
 * FEAT-045 S3 — comparaison par blocs d'une image avec ses voisines (décodeur) : pour chaque bloc détaillé, la trame basse
 * ressemble-t-elle à la trame haute de la même image ([inside]) ou à celle de l'image suivante ([across]) ?
 * FEAT-064 : blocs détaillés qui ont changé jusqu'à l'image suivante ([moving]), ceux dont la trame basse ressemble à la trame
 * haute de la même image ([movingInside]), et ceux où les deux trames font un peigne ([combed]).
 */
data class FieldVotes(val inside: Int, val across: Int, val detailed: Int, val moving: Int = 0, val movingInside: Int = 0, val combed: Int = 0)

/**
 * FEAT-045 S3 / S4 — trame gardée pour chaque image entrelacée.
 *
 * Un film converti en PAL porte 24 dessins/s sur 50 trames/s : la moitié du temps, les deux trames d'un dessin sont dans deux
 * images voisines, et garder toujours la trame haute fait avancer le décor par à-coups. Quand le même dessin est à cheval sur
 * deux images, la trame basse est gardée ; dans l'image, la trame haute.
 *
 * La décision est prise [AHEAD] images à l'avance (images déjà décodées) : la bascule tombe ainsi sur la répétition d'un dessin.
 * Elle n'a lieu que si une bonne part de l'image bouge ([MIN_ACTIVITY]) : sur un décor fixe, changer de trame le ferait vibrer.
 * Sans assez d'images d'avance, la trame ne change pas.
 *
 * Utilisable de plusieurs fils : [onDecoded] (décodeur, ordre d'affichage), [keepBottom] (rendu).
 */
class FieldChooser {
    /** FEAT-064 — images à afficher entières, d'après la même comparaison. */
    val wholeFrames = WholeFrames()
    /** FEAT-065 — finesse des contours, mesurée par le même décodeur. */
    val softEdges = SoftEdges()
    private class Entry(val timeUs: Long) { var balance = 0.0; var activity = 0.0; var known = false; var sameDrawing = false }
    private val entries = ArrayList<Entry>()
    private var bottom = false
    private var lastUs = Long.MIN_VALUE
    private var lastBottom = false
    private var lastSameUs = Long.MIN_VALUE
    private var lastSame = false
    private var disabled = false

    private var shown = 0; private var shownBottom = 0; private var shownWeave = 0; private var changes = 0
    private val ahead = ArrayList<Int>(); private val costMs = ArrayList<Double>()

    /** Faux après [disable] (tablette trop lente, S6). */
    val enabled: Boolean @Synchronized get() = !disabled

    /**
     * Une image vient d'être décodée ; [previous] : votes de la précédente, connus maintenant (null : la précédente ou celle-ci
     * n'est pas entrelacée, ou l'ordre des trames a changé). [costMs] : durée du calcul.
     */
    @Synchronized fun onDecoded(timeUs: Long, previous: FieldVotes?, costMs: Double = 0.0) {
        wholeFrames.onDecoded(timeUs, previous)
        val last = entries.lastOrNull()
        if (last != null && timeUs <= last.timeUs) clear()                       // retour en arrière sans [reset]
        if (previous != null) {
            entries.lastOrNull()?.let { e ->
                val n = previous.detailed.coerceAtLeast(1).toDouble()
                e.balance = (previous.across - previous.inside) / n
                e.activity = (previous.across + previous.inside) / n
                e.known = true
                // FEAT-093 S3 : 0 bloc à peigne et mouvement clairement dans la même image → luminance tissable sans peigne
                e.sameDrawing = previous.combed == 0 &&
                    previous.moving >= WholeFrames.MOVING &&
                    previous.movingInside * 10 >= previous.moving * 9 &&
                    previous.inside >= previous.across * 3
            }
            this.costMs += costMs
        } else clear()                                                           // suite rompue : rien à comparer avant
        entries += Entry(timeUs)
        while (entries.size > MAX_ENTRIES) entries.removeAt(0)
    }

    /** Saut ou changement de piste (S5) : les images d'avant ne comptent plus ; l'image à l'écran garde sa trame. */
    @Synchronized fun reset() { clear(); wholeFrames.reset() }

    private fun clear() { entries.clear(); bottom = false }

    /** Vrai : garder la seconde trame de l'image [timeUs] (basse en TFF, haute en BFF). Même réponse si redessinée (pause). */
    @Synchronized fun keepBottom(timeUs: Long): Boolean {
        if (timeUs == lastUs) return lastBottom && !disabled
        val i = entries.binarySearchBy(timeUs) { it.timeUs }
        if (i >= 0 && !disabled) {
            decide(i)
            ahead += entries.size - 1 - i
        }
        val keep = i >= 0 && bottom && !disabled
        if (keep != lastBottom && lastUs != Long.MIN_VALUE) changes++
        lastUs = timeUs; lastBottom = keep
        shown++; if (keep) shownBottom++
        return keep
    }

    /** FEAT-093 S3 — vrai : les deux trames de [timeUs] portent le même dessin en mouvement, sans aucun bloc à peigne. */
    @Synchronized fun sameDrawing(timeUs: Long): Boolean {
        if (timeUs == lastSameUs) return lastSame && !disabled
        val i = entries.binarySearchBy(timeUs) { it.timeUs }
        val same = i >= 0 && !disabled && entries[i].known && entries[i].sameDrawing
        lastSameUs = timeUs; lastSame = same
        if (same) shownWeave++
        return same
    }

    /**
     * FEAT-099 S4 — vrai : [sameDrawing] pour [timeUs] et pour une image voisine au moins. Une image entière isolée entre deux images
     * reconstruites se verrait : l'image suivante connue, elle est décidée zone par zone. Une suite d'images entières reste entière.
     */
    @Synchronized fun sameRun(timeUs: Long): Boolean {
        val i = entries.binarySearchBy(timeUs) { it.timeUs }
        if (i < 0) return timeUs == lastSameUs && lastSame && !disabled
        fun same(k: Int) = entries.getOrNull(k)?.let { it.known && it.sameDrawing } == true
        return (same(i - 1) || same(i + 1)) && sameDrawing(timeUs)
    }

    private fun decide(i: Int) {
        val c = i + AHEAD - 1 - SMOOTH.size / 2                                  // centre du lissage : image la plus lointaine connue
        if (c + SMOOTH.size / 2 >= entries.size || !entries[c + SMOOTH.size / 2].known) return
        var balance = 0.0
        for ((k, w) in SMOOTH.withIndex()) balance += w * entries[(c + k - SMOOTH.size / 2).coerceAtLeast(0)].balance
        var activity = 0.0
        val end = c + SMOOTH.size / 2
        for (k in 0 until ACTIVITY) activity += entries[(end - k).coerceAtLeast(0)].activity / ACTIVITY
        if (activity <= MIN_ACTIVITY) return
        if (balance > MIN_BALANCE) bottom = true else if (balance < -MIN_BALANCE) bottom = false
    }

    /** S6 — retour définitif à la trame haute (jusqu'à la prochaine lecture). */
    @Synchronized fun disable() { disabled = true }

    /** Durée médiane du calcul (ms) depuis le dernier bilan ; 0 sans mesure. */
    @Synchronized fun medianCostMs(): Double = if (costMs.isEmpty()) 0.0 else costMs.sorted()[costMs.size / 2]

    /** Ligne `Trame bilan` et remise à zéro ; null si aucune image entrelacée comparée ; `images=0` : comparées, mais trame jamais demandée. */
    @Synchronized fun take(): String? {
        val whole = wholeFrames.take()
        val line = if (costMs.isEmpty()) null else String.format(Locale.ROOT,
            "Trame bilan images=%d basse=%d (%.1f %%) changements=%d avance_médiane=%d coût=%.2f ms choix=%s",
            shown, shownBottom, shownBottom * 100.0 / shown.coerceAtLeast(1), changes,
            if (ahead.isEmpty()) 0 else ahead.sorted()[ahead.size / 2], medianCostMs(), if (disabled) "non" else "oui") +
            (if (whole == 0) "" else " entières=$whole") +
            (if (shownWeave == 0) "" else " tissées=$shownWeave")
        shown = 0; shownBottom = 0; shownWeave = 0; changes = 0; ahead.clear(); costMs.clear()
        return line
    }

    companion object {
        /** Images décodées après celle affichée, nécessaires pour choisir (360 ms en PAL). */
        const val AHEAD = 9
        /** Images remises plus tôt pour l'image suivante (FEAT-099) : 51 ms, soit deux images de 33 ms. */
        const val HELD = 2
        /** Images de sortie du décodeur : [AHEAD], celle à l'écran, celle en cours de décodage, [HELD], et 3 de marge. */
        const val OUTPUT_BUFFERS = AHEAD + HELD + 5
        /** Coût au-delà duquel le choix est accusé d'un retard (S6) : 5 % du temps d'une image PAL. */
        const val MAX_COST_MS = 2.0
        private val SMOOTH = doubleArrayOf(.1, .2, .4, .2, .1)
        private const val ACTIVITY = 9
        private const val MIN_ACTIVITY = 0.4
        private const val MIN_BALANCE = 0.2
        private const val MAX_ENTRIES = 64
    }
}
