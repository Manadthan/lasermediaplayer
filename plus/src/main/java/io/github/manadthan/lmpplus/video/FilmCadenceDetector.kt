package io.github.manadthan.lmpplus.video

import java.util.Locale
import kotlin.math.abs

/**
 * Reconnaît un film à 23,976 i/s annoncé à 29,97 (télécinéma logiciel des DVD NTSC) d'après les images que libVLC
 * affiche vraiment, pour régler l'écran sur un multiple de 24 (FEAT-026).
 *
 * libVLC ne rafraîchit ses compteurs que toutes les 250 ms (`stats-min-report-interval`) : une fenêtre de 4 s est
 * juste à ~10 % près, deux fenêtres accolées à ~5 % près. Il faut donc deux fenêtres de suite compatibles **et** leur
 * somme compatible, ce qui sépare 24 de 29,97 avec de la marge. Pur (horloge et compteurs fournis) : testé sur JVM.
 */
class FilmCadenceDetector(private val windowMs: Long = 4_000) {
    /** Fréquence à donner à l'écran, ou null pour celle que libVLC annonce. */
    var displayRate: Float? = null
        private set
    /** Dernière cadence mesurée sur deux fenêtres (images/s) ; 0 si aucune. */
    var measuredFps = 0.0
        private set

    private var base: VlcCounters? = null
    private var baseAtMs = 0L
    private var previous: PlaybackWindow? = null
    private var place: Pair<Int, Boolean>? = null

    /** Pause, saut : les mesures en cours sont abandonnées, la fréquence retenue est gardée. */
    fun interrupted() { base = null; previous = null }

    /** Appelé souvent avec les mêmes valeurs : seul un vrai changement de titre ou de menu fait tout oublier. */
    fun onTitle(title: Int, inMenu: Boolean) {
        val now = title to inMenu
        if (now == place) return
        place = now
        interrupted()
        displayRate = null
        measuredFps = 0.0
    }

    fun wantsSample(nowMs: Long): Boolean = base == null || nowMs - baseAtMs >= windowMs

    /** Compteurs lus à [nowMs] pendant la lecture ; [announcedFps] : cadence de la piste selon libVLC (0 = inconnue). */
    fun sample(nowMs: Long, c: VlcCounters, announcedFps: Float) {
        if (!near(announcedFps.toDouble(), NTSC, ANNOUNCED_TOLERANCE)) {
            interrupted()
            displayRate = null
            return
        }
        val b = base
        if (b != null && c.displayedPictures >= b.displayedPictures && nowMs - baseAtMs < windowMs) return
        /* Rien d'affiché encore : la fenêtre ne commence pas pendant le démarrage. */
        if (c.displayedPictures == 0L) { interrupted(); return }
        val from = baseAtMs
        val p = previous
        base = c
        baseAtMs = nowMs
        previous = null
        /* Première base, compteurs repartis de zéro (nouveau média) ou images perdues : on recommence. */
        if (b == null || c.displayedPictures < b.displayedPictures || c.lostPictures != b.lostPictures) return
        val w = PlaybackWindow(nowMs - from, c.decodedVideo - b.decodedVideo,
            c.displayedPictures - b.displayedPictures, 0, 0)
        previous = w
        if (p == null) return
        val fps = (p.displayed + w.displayed) * 1000.0 / (p.elapsedMs + w.elapsedMs)
        measuredFps = fps
        if (both(p, w, fps, FILM)) displayRate = FILM.toFloat()
        else if (both(p, w, fps, NTSC)) displayRate = null
    }

    private fun both(p: PlaybackWindow, w: PlaybackWindow, fps: Double, target: Double) =
        near(p.displayedFps, target, WINDOW_TOLERANCE) && near(w.displayedFps, target, WINDOW_TOLERANCE) &&
            near(fps, target, PAIR_TOLERANCE)

    /** Ligne du journal à chaque changement de fréquence retenue. */
    fun line(announcedFps: Float): String = String.format(Locale.ROOT,
        "Cadence écran : annoncée=%.2f i/s mesurée=%s retenue=%.3f i/s", announcedFps,
        if (measuredFps > 0) String.format(Locale.ROOT, "%.2f i/s", measuredFps) else "-", displayRate ?: announcedFps)

    private fun near(value: Double, target: Double, tolerance: Double) = abs(value - target) <= target * tolerance

    private companion object {
        const val FILM = 24000.0 / 1001
        const val NTSC = 30000.0 / 1001
        const val ANNOUNCED_TOLERANCE = 0.005
        const val WINDOW_TOLERANCE = 0.10
        const val PAIR_TOLERANCE = 0.05
    }
}
