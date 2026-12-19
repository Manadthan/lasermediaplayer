package io.github.manadthan.lmplight.core

import java.util.Locale

/**
 * FEAT-030a S5 — compteurs cumulés d'une lecture (`DecoderCounters` de Media3 + octets lus du réseau) ; FEAT-030a2 :
 * images sautées par le décodeur intégré ([decodeErrors]) et histogramme cumulé de ses temps de décodage
 * ([decodeTimes], [DecodeTimes] ; null avec MediaCodec, qui ne les donne pas).
 */
data class LightCounters(
    val decoded: Long,
    val rendered: Long,
    val dropped: Long,
    val skipped: Long,
    val bytes: Long,
    val decodeErrors: Long = 0,
    val decodeTimes: LongArray? = null,
)

/**
 * FEAT-030a2 S5 — temps de décodage par image du décodeur intégré : histogramme cumulé (pas de 0,1 ms jusqu'à
 * 100 ms, dernière case au-delà), rempli par le fil du décodeur, lu chaque seconde par le lecteur ([snapshot]).
 * Médiane et p95 d'une fenêtre = celles de la différence de deux instantanés.
 */
class DecodeTimes {
    private val bins = LongArray(BINS)

    @Synchronized fun record(nanos: Long) {
        bins[(nanos / (STEP_US * 1000L)).coerceIn(0, BINS - 1L).toInt()]++
    }

    @Synchronized fun snapshot(): LongArray = bins.copyOf()

    companion object {
        const val STEP_US = 100
        const val BINS = 1001

        /** Quantile [q] (0..1) en ms (centre de la case), null sans mesure. */
        fun quantile(hist: LongArray, q: Double): Double? {
            val n = hist.sum()
            if (n <= 0) return null
            val rank = maxOf(1L, Math.ceil(q * n).toLong())
            var acc = 0L
            for (i in hist.indices) {
                acc += hist[i]
                if (acc >= rank) return (i + 0.5) * STEP_US / 1000.0
            }
            return null
        }
    }
}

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
        c.decoded, c.rendered, c.dropped) + (decoder?.let { decoderPart(it) } ?: "")

    /** Décodeur de la lecture (`intégré` / `matériel`, FEAT-030a2 S5), ou null (lignes de FEAT-030a). */
    var decoder: String? = null

    /** Médiane et p95 du temps de décodage par image (ms), null sans mesure. */
    val decodeMedianMs: Double? get() = c.decodeTimes?.let { DecodeTimes.quantile(it, 0.5) }
    val decodeP95Ms: Double? get() = c.decodeTimes?.let { DecodeTimes.quantile(it, 0.95) }

    /** ` décodeur=intégré décodage_med=6.25 ms décodage_p95=9.85 ms erreurs_décodage=0` (`n/d` avec MediaCodec). */
    private fun decoderPart(kind: String): String {
        if (c.decodeTimes == null) return " décodeur=$kind décodage_med=n/d décodage_p95=n/d erreurs_décodage=n/d"
        fun ms(v: Double?) = v?.let { String.format(Locale.ROOT, "%.2f ms", it) } ?: "n/d"
        return " décodeur=$kind décodage_med=${ms(decodeMedianMs)} décodage_p95=${ms(decodeP95Ms)} erreurs_décodage=${c.decodeErrors}"
    }
}

/**
 * FEAT-030a S5 — fenêtres d'au moins [windowMs] de lecture continue ; une pause ou un saut repart d'une nouvelle base
 * ([reset]). Le total couvre toutes les fenêtres closes plus la dernière, partielle. Pur : testé sur JVM.
 */
class LightStatsWindow(private val windowMs: Long = 25_000, private val decoder: String? = null) {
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
        val w = LightWindow(nowMs - baseAt, diff(c, b)).also { it.decoder = decoder }
        add(w); base = c; baseAt = nowMs
        return w
    }

    /** Toute la lecture mesurée (fenêtres closes + fenêtre en cours). */
    fun total(): LightWindow? {
        closePartial()
        return if (totalMs > 0) LightWindow(totalMs, total).also { it.decoder = decoder } else null
    }

    private fun closePartial() {
        val b = base ?: return
        val l = last ?: return
        if (lastAt > baseAt) { add(LightWindow(lastAt - baseAt, diff(l, b))); base = l; baseAt = lastAt }
    }

    private fun add(w: LightWindow) {
        totalMs += w.elapsedMs
        total = LightCounters(total.decoded + w.c.decoded, total.rendered + w.c.rendered, total.dropped + w.c.dropped,
            total.skipped + w.c.skipped, total.bytes + w.c.bytes, total.decodeErrors + w.c.decodeErrors,
            combine(total.decodeTimes, w.c.decodeTimes) { x, y -> x + y })
    }

    private fun diff(a: LightCounters, b: LightCounters) =
        LightCounters(a.decoded - b.decoded, a.rendered - b.rendered, a.dropped - b.dropped, a.skipped - b.skipped,
            a.bytes - b.bytes, a.decodeErrors - b.decodeErrors, combine(a.decodeTimes, b.decodeTimes) { x, y -> x - y })

    /** Histogrammes case par case (l'absent compte pour zéro ; null si les deux le sont). */
    private fun combine(a: LongArray?, b: LongArray?, op: (Long, Long) -> Long): LongArray? = when {
        a == null && b == null -> null
        else -> LongArray(DecodeTimes.BINS) { i -> op(a?.getOrNull(i) ?: 0, b?.getOrNull(i) ?: 0) }
    }
}
