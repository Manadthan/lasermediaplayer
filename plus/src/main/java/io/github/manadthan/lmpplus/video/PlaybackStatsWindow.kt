package io.github.manadthan.lmpplus.video

import java.util.Locale

/** Compteurs cumulés de libVLC (`IMedia.Stats`) depuis l'ouverture du média. */
data class VlcCounters(
    val decodedVideo: Long,
    val displayedPictures: Long,
    val lostPictures: Long,
    val lostAudioBuffers: Long,
)

/** Une fenêtre de lecture continue : écarts des compteurs libVLC sur [elapsedMs] de temps réel. */
data class PlaybackWindow(
    val elapsedMs: Long,
    val decoded: Long,
    val displayed: Long,
    val lost: Long,
    val lostAudio: Long,
) {
    private fun perSecond(n: Long) = if (elapsedMs > 0) n * 1000.0 / elapsedMs else 0.0
    val decodedFps get() = perSecond(decoded)
    val displayedFps get() = perSecond(displayed)
    /** Part des images perdues parmi celles que libVLC devait afficher. */
    val lostPercent get() = if (displayed + lost > 0) lost * 100.0 / (displayed + lost) else 0.0

    /**
     * Ligne `Lecture bilan` du journal : cadence tenue par la sortie vidéo, avec **ou sans** shader (les
     * `Rendu bilan` n'existent qu'avec le shader). Ex. :
     * `Lecture bilan 25.0 s shader=non désentrelacement=yadif décodées=29.97 i/s affichées=23.98 i/s perdues=0 (0.0 %) audio_perdus=0`
     */
    fun line(shader: Boolean, deinterlace: String): String = String.format(Locale.ROOT,
        "Lecture bilan %.1f s shader=%s désentrelacement=%s décodées=%.2f i/s affichées=%.2f i/s perdues=%d (%.1f %%) audio_perdus=%d",
        elapsedMs / 1000.0, if (shader) "oui" else "non", deinterlace, decodedFps, displayedFps, lost, lostPercent, lostAudio)
}

/**
 * Découpe la lecture en fenêtres d'au moins [windowMs] de lecture continue : une pause, un saut, un changement de
 * titre ou des compteurs qui reculent (nouveau média) repartent d'une nouvelle base, pour ne mesurer que la
 * lecture établie. Pur (horloge et compteurs fournis) : testé sur JVM.
 */
class PlaybackStatsWindow(private val windowMs: Long = 25_000) {
    private var base: VlcCounters? = null
    private var baseAtMs = 0L
    private var totals = PlaybackWindow(0, 0, 0, 0, 0)

    /** Lecture interrompue (pause, saut, titre) : la fenêtre en cours est abandonnée. */
    fun reset() { base = null }

    /** Une base est posée et la fenêtre est assez longue pour être close à [nowMs] : lire les compteurs. */
    fun wantsSample(nowMs: Long): Boolean = base == null || nowMs - baseAtMs >= windowMs

    /** Compteurs lus à [nowMs] pendant la lecture ; renvoie la fenêtre close, ou null. */
    fun sample(nowMs: Long, c: VlcCounters?): PlaybackWindow? {
        if (c == null) return null
        val b = base
        if (b == null || c.decodedVideo < b.decodedVideo || c.displayedPictures < b.displayedPictures) {
            base = c; baseAtMs = nowMs; return null
        }
        if (nowMs - baseAtMs < windowMs) return null
        val w = PlaybackWindow(nowMs - baseAtMs, c.decodedVideo - b.decodedVideo, c.displayedPictures - b.displayedPictures,
            maxOf(0, c.lostPictures - b.lostPictures), maxOf(0, c.lostAudioBuffers - b.lostAudioBuffers))
        totals = PlaybackWindow(totals.elapsedMs + w.elapsedMs, totals.decoded + w.decoded, totals.displayed + w.displayed,
            totals.lost + w.lost, totals.lostAudio + w.lostAudio)
        base = c; baseAtMs = nowMs
        return w
    }

    /** Somme des fenêtres closes (null si aucune) : ligne de fin de lecture. */
    fun total(): PlaybackWindow? = totals.takeIf { it.elapsedMs > 0 }

    companion object {
        /** Désentrelacement demandé à libVLC par les options du média ; `Comme LMP` sans option (réglages de LMP). */
        fun deinterlaceLabel(mediaOptions: List<String>): String {
            mediaOptions.lastOrNull { it.startsWith(":deinterlace-mode=") }?.let { return it.substringAfter('=') }
            return if (":deinterlace=0" in mediaOptions) "non" else "Comme LMP"
        }
    }
}
