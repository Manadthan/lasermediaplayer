package io.github.manadthan.lmplight.core

/** FEAT-044 S5 — étapes du rendu GL d'une image de Light, dans l'ordre du journal (lu par `rp6-report`). */
enum class GpuPass(val logName: String) {
    /** À la définition du DVD : YUV → RVB, désentrelacement et filtres du profil. */
    SOURCE("source"),
    UPSCALE("2×"),
    SCREEN("écran"),
    /** Puriste progressif : une seule passe, directement à l'écran. */
    DIRECT("direct"),
}

/**
 * FEAT-028 : requêtes de temps GPU (`GL_EXT_disjoint_timer_query`) vues comme une interface, pour tester la logique
 * de [GpuPassTimings] sur JVM. Logique copiée de `:plus` (Light n'en dépend pas) ;
 * implémentation GL : `GlTimerQueries` de `:light`.
 */
interface TimerQueries {
    fun generate(count: Int): IntArray
    fun begin(id: Int)
    fun end()
    /** Résultat prêt, sans attendre. */
    fun available(id: Int): Boolean
    /** Durée mesurée (ns) ; seulement si [available]. */
    fun resultNs(id: Int): Long
    /** Le GPU a signalé une discontinuité depuis la dernière lecture (lecture = remise à zéro). */
    fun disjoint(): Boolean
}

/** FEAT-028 : temps GPU des passes d'une image, rattaché au numéro ([tag], période du gouverneur) donné à la fin de cette image. */
data class GpuFrame(val tag: Int, val passMs: Map<GpuPass, Double>) {
    val totalMs: Double get() = passMs.values.sum()
}

/**
 * FEAT-028 S1/S4 : mesure **asynchrone** du temps GPU de chaque passe. Un anneau de [ring] images × une requête par
 * [GpuPass] ; une seule requête active à la fois (contrainte de l'extension). Les résultats sont lus une à plusieurs
 * images plus tard, sans jamais attendre : une image dont les résultats ne sont pas prêts quand son emplacement est
 * réutilisé est abandonnée ; une discontinuité GPU jette toutes les mesures en cours.
 *
 * Utilisation (thread GL) : [poll] au début de l'image, [beginFrame], puis [begin]/[end] autour de chaque passe,
 * et [endFrame] (ou [abandonFrame]).
 */
class GpuPassTimings(private val queries: TimerQueries, private val ring: Int = 4) {
    private class Slot {
        var pending = false
        var tag = 0
        val used = BooleanArray(GpuPass.entries.size)
    }

    private val ids: IntArray = queries.generate(ring * GpuPass.entries.size)
    private val slots = Array(ring) { Slot() }
    private var current = -1
    private var next = 0
    private var active: GpuPass? = null
    /** Images abandonnées (résultat pas prêt à temps ou discontinuité) : pour le diagnostic et les tests. */
    var dropped = 0
        private set

    private fun id(slot: Int, pass: GpuPass) = ids[slot * GpuPass.entries.size + pass.ordinal]

    /** Lit les résultats prêts, de la plus ancienne image à la plus récente ; jamais bloquant. */
    fun poll(): List<GpuFrame> {
        if (queries.disjoint()) {
            for (s in slots) if (s.pending) { s.pending = false; dropped++ }
            return emptyList()
        }
        val out = ArrayList<GpuFrame>(ring)
        for (k in 0 until ring) {
            val i = (next + k) % ring
            val s = slots[i]
            if (!s.pending) continue
            val passes = GpuPass.entries.filter { s.used[it.ordinal] }
            if (passes.all { queries.available(id(i, it)) }) {
                out.add(GpuFrame(s.tag, passes.associateWith { queries.resultNs(id(i, it)) / 1e6 }))
                s.pending = false
            }
        }
        return out
    }

    /** Début d'une image mesurée : prend l'emplacement suivant (une image encore en attente y est abandonnée). */
    fun beginFrame() {
        val s = slots[next]
        if (s.pending) { s.pending = false; dropped++ }
        s.used.fill(false)
        current = next
        next = (next + 1) % ring
    }

    fun begin(pass: GpuPass) {
        if (current < 0 || active != null) return
        queries.begin(id(current, pass))
        slots[current].used[pass.ordinal] = true
        active = pass
    }

    fun end() {
        if (active == null) return
        queries.end()
        active = null
    }

    /** Fin d'une image mesurée : ses résultats seront rattachés à [tag]. */
    fun endFrame(tag: Int) {
        end()
        if (current < 0) return
        val s = slots[current]
        s.tag = tag
        s.pending = s.used.any { it }
        current = -1
    }

    /** Image non comptée (première image, après une pause) : ses mesures sont ignorées. */
    fun abandonFrame() {
        end()
        if (current >= 0) slots[current].pending = false
        current = -1
    }
}
