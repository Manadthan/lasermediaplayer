package io.github.manadthan.lmplight.core

/**
 * FEAT-055 — images remises par le lecteur et pas encore à l'écran, avec [slots] réserves de textures.
 *
 * Le travail lourd d'une image (reconstruction, filtres, agrandissement) se fait dès qu'une réserve est libre ; seule la passe
 * écran, très courte, attend son heure. L'image à l'écran garde sa réserve, pour être redessinée en pause.
 *
 * [add] et [clear] : fil du lecteur. Le reste : fil de dessin. [release] rend l'image au décodeur, une seule fois par image.
 */
class AheadQueue<F : AheadQueue.Item>(private val slots: Int, private val release: (F) -> Unit) {
    open class Item {
        /** Réserve attribuée ; -1 : aucune. */
        @Volatile var slot = -1; internal set
        internal var busy = false
        internal var dropped = false
    }

    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN")
    private val lock = Object()
    private val pending = ArrayDeque<F>()
    private var current: F? = null
    private var changes = 0

    /** Nouvelle image ; au-delà de [max] en attente, les plus anciennes sont abandonnées. Renvoie leur nombre. */
    fun add(item: F, max: Int): Int {
        val old = ArrayList<F>()
        val out = synchronized(lock) {
            while (pending.size >= max) old += pending.removeFirst()
            pending.addLast(item)
            changes++; lock.notifyAll()
            old.filter { drop(it) }
        }
        out.forEach(release)
        return old.size
    }

    /** Saut ou fin : les images en attente ne seront pas affichées. */
    fun clear() {
        val out = synchronized(lock) {
            val old = pending.toList()
            pending.clear()
            changes++; lock.notifyAll()
            old.filter { drop(it) }
        }
        out.forEach(release)
    }

    /** Vrai : à rendre tout de suite. En cours de préparation : rendue par [done]. */
    private fun drop(i: F): Boolean { i.dropped = true; i.slot = -1; return !i.busy }

    fun peek(): F? = synchronized(lock) { pending.firstOrNull() }
    val size: Int get() = synchronized(lock) { pending.size }

    /** Prochaine image à préparer, avec sa réserve ; null : tout est prêt ou aucune réserve libre. Finir par [done]. */
    fun prepare(): F? = synchronized(lock) {
        val i = pending.firstOrNull { it.slot < 0 } ?: return null
        val s = freeSlot() ?: return null
        i.slot = s; i.busy = true
        i
    }

    /** Préparation finie ; [ok] faux : réserve refusée par l'appareil. Faux si l'image a été abandonnée entre-temps. */
    fun done(item: F, ok: Boolean): Boolean {
        val giveBack = synchronized(lock) {
            item.busy = false
            if (!ok) item.slot = -1
            item.dropped
        }
        if (giveBack) release(item)
        return !giveBack
    }

    /** L'image suivante passe à l'écran ; la réserve de la précédente est libérée. */
    fun next(): F? = synchronized(lock) {
        val i = pending.removeFirstOrNull() ?: return null
        current?.slot = -1
        current = i
        i
    }

    /** Réserve pour l'image déjà à l'écran (pas préparée d'avance) ; faux si aucune n'est libre. */
    fun reserveCurrent(): Boolean = synchronized(lock) {
        val i = current ?: return false
        if (i.slot < 0) i.slot = freeSlot() ?: return false
        true
    }

    fun freeCurrent() = synchronized(lock) { current?.slot = -1 }

    /** Textures perdues (nouveau contexte graphique) : tout est à refaire. */
    fun forgetSlots() = synchronized(lock) { pending.forEach { it.slot = -1 }; current?.slot = -1 }

    val slotsInUse: Int get() = synchronized(lock) { pending.count { it.slot >= 0 } + if ((current?.slot ?: -1) >= 0) 1 else 0 }

    /**
     * Fil de dessin, avant [next] : attend l'heure [turnNs] de l'image suivante. Avec [ahead], ce temps sert à préparer les images
     * en attente ([prepare] : faux si refusé, l'avance s'arrête là) ; l'image suivante l'est toujours, même en retard. Un saut
     * ([clear]) interrompt l'attente.
     */
    fun waitTurn(turnNs: Long, ahead: Boolean, now: () -> Long, sleep: (Long, Int) -> Unit = ::await, prepare: (F) -> Boolean) {
        var on = ahead
        if (turnNs - now() > (if (on) MAX_WAIT_AHEAD_MS else MAX_WAIT_MS) * 1_000_000) return
        while (true) {
            val seen = version
            val first = peek() ?: return
            val ms = (turnNs - now()) / 1_000_000
            if (ms < 1 && (!on || first.slot >= 0)) return
            val todo = if (on) prepare() else null
            if (todo != null) {
                val ok = prepare(todo)
                done(todo, ok)
                on = on && ok
            } else if (ms < 1) return else sleep(ms, seen)
        }
    }

    /** Attend [ms] au plus, ou l'arrivée ou l'abandon d'une image depuis [seen] (valeur de [version]). */
    fun await(ms: Long, seen: Int) = synchronized(lock) { if (changes == seen && ms > 0) lock.wait(ms) }
    val version: Int get() = synchronized(lock) { changes }

    private fun freeSlot(): Int? = (0 until slots).firstOrNull { s -> current?.slot != s && pending.none { it.slot == s } }

    companion object {
        /** Deux images d'avance et celle à l'écran : 25 Mo en PAL. */
        const val SLOTS = 3
        /** Images en attente au plus : l'avance du lecteur, et de quoi traverser un blocage de 80 ms sans en perdre. */
        const val MAX_PENDING = 6
        const val MAX_WAIT_MS = 40L
        const val MAX_WAIT_AHEAD_MS = 120L
    }
}
