package io.github.manadthan.lmplight.core

/**
 * FEAT-064 S1 / S3 — images marquées entrelacées dont les deux trames viennent du même instant (Dragon Ball Kai) : elles sont
 * affichées entières, sans désentrelacement.
 *
 * Preuve : dans les blocs qui bougent, la trame basse prolonge la trame haute de sa propre image, sans peigne. Il en faut
 * [PROOF] images sans aucun doute entre elles pour commencer ; un film converti en PAL n'en aligne qu'une douzaine. Une seule
 * image douteuse suffit pour arrêter, et une image n'est jamais affichée entière si elle est douteuse ou pas encore comparée.
 * Après [SETTLED] preuves, un doute isolé (changement de plan, dessin très fin) n'écarte que son image ; il en faut [DOUBTS] en
 * [DOUBT_SPAN] images pour arrêter : un écran fixe, qui ne prouve rien, suit souvent un changement de plan.
 * Une image immobile ne dit rien : l'état est gardé. L'état survit à un saut (même disque) mais pas à un nouveau décodeur.
 *
 * Appels : [onDecoded] du décodeur (ordre d'affichage, en avance sur l'écran), [whole] du rendu.
 */
class WholeFrames {
    private val sure = LinkedHashMap<Long, Boolean>()
    private var proofs = 0
    private var on = false
    private var compared = 0L
    private val doubts = ArrayDeque<Long>()
    private var lastDecodedUs = NONE
    private var askedUs = NONE
    private var answer = false
    private var shown = 0

    /** Une image vient d'être décodée ; [previous] : comparaison de la précédente (null : aucune). */
    @Synchronized fun onDecoded(timeUs: Long, previous: FieldVotes?) {
        if (previous != null && lastDecodedUs != NONE) {
            compared++
            val doubt = previous.combed >= COMBED && previous.combed * 10 >= previous.moving || previous.moving >= DOUBT && previous.movingInside * 2 < previous.moving
            if (doubt) {
                doubts.addLast(compared)
                while (doubts.first() <= compared - DOUBT_SPAN) doubts.removeFirst()
                if (proofs < SETTLED || doubts.size >= DOUBTS) { on = false; proofs = 0 }
            }
            else if (previous.moving >= MOVING && previous.movingInside * 10 >= previous.moving * 7 && ++proofs >= PROOF) on = true
            sure[lastDecodedUs] = !doubt
            while (sure.size > MAX_ENTRIES) sure.remove(sure.keys.first())
        }
        lastDecodedUs = timeUs
    }

    /** Dernier état connu, côté décodeur (l'image affichée est décidée par [whole]). */
    val proven: Boolean @Synchronized get() = on

    /** Vrai : afficher l'image [timeUs] entière. Même réponse si la même image est redessinée. */
    @Synchronized fun whole(timeUs: Long): Boolean {
        if (timeUs == askedUs) return answer
        askedUs = timeUs
        answer = on && sure[timeUs] == true
        if (answer) shown++
        return answer
    }

    /** Saut : les heures d'avant ne comptent plus, la nature du disque reste connue. */
    @Synchronized fun reset() { sure.clear(); lastDecodedUs = NONE }

    /** Nouveau décodeur : autre disque possible, tout est à prouver. */
    @Synchronized fun forget() { reset(); on = false; proofs = 0; doubts.clear(); askedUs = NONE; answer = false }

    /** Images affichées entières depuis le dernier appel. */
    @Synchronized fun take(): Int = shown.also { shown = 0 }

    companion object {
        /** Images en mouvement et sans doute à la suite avant d'afficher entier (une seconde de mouvement en PAL). */
        const val PROOF = 25
        /** Blocs mobiles et détaillés, sur 1 376 en PAL, pour qu'une image serve de preuve. */
        const val MOVING = 10
        /** Autant de blocs mobiles sans ressemblance nette rendent l'image douteuse, même sans peigne visible. */
        const val DOUBT = 25
        /** Preuves (10 s de mouvement) qui établissent la nature du disque. */
        const val SETTLED = 250
        const val DOUBTS = 5
        const val DOUBT_SPAN = 25
        /** Blocs à peigne (dents de plus de 4 niveaux) qui rendent l'image douteuse, s'ils font au moins un dixième des blocs mobiles :
         * 70 à 80 % dans du vrai entrelacé, 1 % sur les traits d'une ligne des génériques de Kai, pourtant progressifs. */
        const val COMBED = 4
        private const val MAX_ENTRIES = 64
        private const val NONE = Long.MIN_VALUE
    }
}
