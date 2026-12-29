package io.github.manadthan.lmplight.core

import java.util.Locale
import kotlin.math.abs

/**
 * FEAT-099 — l'image suivante peut-elle compléter celle à dessiner ?
 *
 * Elle est remise à la vue une image plus tôt ([VsyncScheduler.NEXT_IMAGE_US]) ; [ready] décide quand dessiner : dès que la suivante est
 * là, au plus tard à l'heure d'avant FEAT-099. [follows] : même règle que [FieldHistory] (suite, définition, changement de plan), et
 * même nature de balayage. Sinon le rendu se fait sans elle (S5). Appels : fil de rendu ; bilan : tout fil.
 */
class NextImage {
    private var images = 0; private var known = 0; private var complete = 0L; private var points = 0L

    /** Une nouvelle image va être dessinée ; [next] : grille de la suivante, null si elle n'est pas arrivée. */
    @Synchronized fun follows(timeUs: Long, now: LumaGrid, nextUs: Long, next: LumaGrid?, sameScan: Boolean): Boolean {
        images++
        val ok = next != null && sameScan && nextUs - timeUs in 1..FieldHistory.MAX_GAP_US &&
            now.width == next.width && now.height == next.height && !FieldHistory.compare(next.values, now.values).cut
        if (ok) known++
        return ok
    }

    /** S7 — image entrelacée : part des points fixes par rapport à l'image d'avant ou à la suivante (null : absente). */
    @Synchronized fun detail(now: LumaGrid, before: LumaGrid?, next: LumaGrid?) {
        for (i in now.values.indices) {
            val v = now.values[i]
            if (before != null && abs(v - before.values[i]) <= STILL || next != null && abs(v - next.values[i]) <= STILL) complete++
        }
        points += now.values.size
    }

    /** Fin de la ligne `Peigne bilan`, et remise à zéro. */
    @Synchronized fun take(): String {
        val line = if (images == 0) "" else String.format(Locale.ROOT, " avec_suivante=%.0f %%", known * 100.0 / images) +
            if (points == 0L) "" else String.format(Locale.ROOT, " détail_complet=%.0f %%", complete * 100.0 / points)
        images = 0; known = 0; complete = 0; points = 0
        return line
    }

    companion object {
        private const val STILL = 6

        /** L'image en tête de file peut être dessinée ; [waiting] : images en attente, elle comprise. */
        fun ready(waiting: Int, paced: Boolean, targetNs: Long, nowNs: Long): Boolean =
            waiting > 0 && (!paced || waiting > 1 || nowNs >= deadlineNs(targetNs))

        /** Dernier moment pour dessiner une image dont la suivante n'est pas arrivée : l'avance de rendu d'avant FEAT-099. */
        fun deadlineNs(targetNs: Long): Long = targetNs - VsyncScheduler.HANDOFF_US * 1000
    }
}
