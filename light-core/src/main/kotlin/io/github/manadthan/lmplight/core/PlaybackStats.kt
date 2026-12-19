package io.github.manadthan.lmplight.core

import java.util.Locale

/** FEAT-030a S5 — compteurs cumulés d'une lecture (`DecoderCounters` de Media3 + octets lus du réseau). */
data class LightCounters(
    val decoded: Long,
    val rendered: Long,
    val dropped: Long,
    val skipped: Long,
    val bytes: Long,
)

/** Une fenêtre de lecture close : différences de compteurs sur [elapsedMs]. */
data class LightWindow(val elapsedMs: Long, val c: LightCounters) {
    private fun rate(n: Long) = if (elapsedMs > 0) n * 1000.0 / elapsedMs else 0.0
    /** Images perdues, en % des images décodées (critère A8 : ≤ 0,1 %). */
    val lostPercent: Double get() = if (c.decoded > 0) c.dropped * 100.0 / c.decoded else 0.0
    val mbps: Double get() = if (elapsedMs > 0) c.bytes * 8.0 / elapsedMs / 1000.0 else 0.0

    /**
     * Ligne `Lecture bilan` (même début que Plus : la section « Cadence de lecture » de `rp6-report` la lit), ex.
     * `Lecture bilan 25.0 s shader=non désentrelacement=aucun décodées=23.98 i/s affichées=23.98 i/s perdues=0 (0.00 %)
     * audio_perdus=0 sautées=0 débit=5.21 Mbit/s octets=16281600 images=600/600/0`.
     */
    fun line(prefix: String = "Lecture bilan"): String = String.format(Locale.ROOT,
        "%s %.1f s shader=non désentrelacement=aucun décodées=%.2f i/s affichées=%.2f i/s perdues=%d (%.2f %%) " +
            "audio_perdus=0 sautées=%d débit=%.2f Mbit/s octets=%d images=%d/%d/%d",
        prefix, elapsedMs / 1000.0, rate(c.decoded), rate(c.rendered), c.dropped, lostPercent, c.skipped, mbps, c.bytes,
        c.decoded, c.rendered, c.dropped)
}

/**
 * FEAT-030a S5 — fenêtres d'au moins [windowMs] de lecture continue ; une pause ou un saut repart d'une nouvelle base
 * ([reset]). Le total couvre toutes les fenêtres closes plus la dernière, partielle. Pur : testé sur JVM.
 */
class LightStatsWindow(private val windowMs: Long = 25_000) {
    private var base: LightCounters? = null
    private var baseAt = 0L
    private var last: LightCounters? = null
    private var lastAt = 0L
    private var totalMs = 0L
    private var total = LightCounters(0, 0, 0, 0, 0)

    fun reset() { closePartial(); base = null }

    /** Compteurs lus à [nowMs] pendant la lecture ; renvoie la fenêtre close, ou null. */
    fun sample(nowMs: Long, c: LightCounters): LightWindow? {
        val b = base
        if (b == null || c.decoded < b.decoded || c.rendered < b.rendered) { base = c; baseAt = nowMs; last = c; lastAt = nowMs; return null }
        last = c; lastAt = nowMs
        if (nowMs - baseAt < windowMs) return null
        val w = LightWindow(nowMs - baseAt, diff(c, b))
        add(w); base = c; baseAt = nowMs
        return w
    }

    /** Toute la lecture mesurée (fenêtres closes + fenêtre en cours). */
    fun total(): LightWindow? {
        closePartial()
        return if (totalMs > 0) LightWindow(totalMs, total) else null
    }

    private fun closePartial() {
        val b = base ?: return
        val l = last ?: return
        if (lastAt > baseAt) { add(LightWindow(lastAt - baseAt, diff(l, b))); base = l; baseAt = lastAt }
    }

    private fun add(w: LightWindow) {
        totalMs += w.elapsedMs
        total = LightCounters(total.decoded + w.c.decoded, total.rendered + w.c.rendered, total.dropped + w.c.dropped,
            total.skipped + w.c.skipped, total.bytes + w.c.bytes)
    }

    private fun diff(a: LightCounters, b: LightCounters) =
        LightCounters(a.decoded - b.decoded, a.rendered - b.rendered, a.dropped - b.dropped, a.skipped - b.skipped, a.bytes - b.bytes)
}
