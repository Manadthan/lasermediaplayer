package io.github.manadthan.lmplight.core

/** FEAT-068 — où en est le lecteur quand une touche de la télécommande arrive. */
enum class TvPlayerState {
    /** Commandes masquées. */ HIDDEN,
    /** Commandes masquées, « Passer l'intro / le générique » affiché. */ HIDDEN_SKIP,
    /** Commandes affichées, focus sur un bouton. */ SHOWN,
    /** Commandes affichées, focus sur le curseur. */ SHOWN_SEEK,
    /** Carte par-dessus l'image (erreur, « Épisode N dans 5 s »). */ CARD,
}

/** FEAT-068 — effet d'une touche. [PASS] : laissée à Android (focus, clic, Retour, volume). */
sealed interface TvKeyAction {
    object Pass : TvKeyAction
    object ShowControls : TvKeyAction
    object HideControls : TvKeyAction
    /** Pause ou lecture, commandes affichées. */
    object ToggleAndShow : TvKeyAction
    object Skip : TvKeyAction
    data class Media(val action: MediaKeyAction) : TvKeyAction
}

/** FEAT-068 S3 à S6 / A2 — règle des touches du lecteur sur TV (codes `KeyEvent.KEYCODE_*`). */
object TvPlayerKeys {
    const val BACK = 4
    const val UP = 19
    const val DOWN = 20
    const val LEFT = MediaKeyMapper.KEYCODE_DPAD_LEFT
    const val RIGHT = MediaKeyMapper.KEYCODE_DPAD_RIGHT
    const val CENTER = 23
    const val ENTER = 66
    const val NUMPAD_ENTER = 160
    /** Touche maintenue : au plus un saut de 10 s par intervalle. */
    const val REPEAT_MS = 300L

    fun isOk(key: Int) = key == CENTER || key == ENTER || key == NUMPAD_ENTER

    fun action(state: TvPlayerState, key: Int): TvKeyAction {
        if (state == TvPlayerState.CARD) return TvKeyAction.Pass
        val arrow = key == LEFT || key == RIGHT
        if (!arrow) MediaKeyMapper.map(key)?.let { return TvKeyAction.Media(it) }
        val shown = state == TvPlayerState.SHOWN || state == TvPlayerState.SHOWN_SEEK
        return when {
            arrow -> if (state == TvPlayerState.SHOWN) TvKeyAction.Pass else TvKeyAction.Media(MediaKeyMapper.map(key)!!)
            isOk(key) -> when (state) {
                TvPlayerState.HIDDEN -> TvKeyAction.ToggleAndShow
                TvPlayerState.HIDDEN_SKIP -> TvKeyAction.Skip
                TvPlayerState.SHOWN_SEEK -> TvKeyAction.Media(MediaKeyAction.PLAY_PAUSE)
                else -> TvKeyAction.Pass
            }
            key == UP || key == DOWN -> if (shown) TvKeyAction.Pass else TvKeyAction.ShowControls
            key == BACK -> if (shown) TvKeyAction.HideControls else TvKeyAction.Pass
            else -> TvKeyAction.Pass
        }
    }

    /** Touche maintenue : seuls les sauts se répètent, espacés de [REPEAT_MS]. */
    fun repeats(action: TvKeyAction, sinceLastMs: Long): Boolean =
        action is TvKeyAction.Media && (action.action == MediaKeyAction.BACK_10 || action.action == MediaKeyAction.FORWARD_10) &&
            sinceLastMs >= REPEAT_MS
}

/** Un élément focalisable d'un écran, dans l'ordre de lecture ; [priority] > 0 : contenu (disque, liste, « Réessayer »). */
data class TvFocusItem(val key: String?, val priority: Int = 0)

/** Élément où était l'utilisateur sur un écran : sa clé, sa place parmi [count] ; [row] : ligne choisie dans une liste. */
data class TvFocusAnchor(val key: String?, val index: Int, val count: Int, val row: Int = -1)

/** [settled] faux : choix provisoire (page encore en chargement), à refaire quand le contenu arrive. */
data class TvFocusPick(val index: Int, val settled: Boolean, val fromAnchor: Boolean = false)

/**
 * FEAT-068 S2 / S9 — élément qui reçoit le focus à l'arrivée sur un écran : celui d'où l'on vient (même clé, la plus
 * proche si elle est répétée ; à défaut même place si l'écran a la même composition), sinon le premier contenu de plus
 * forte priorité, sinon le premier élément.
 */
object TvFocusRule {
    fun pick(items: List<TvFocusItem>, anchor: TvFocusAnchor?): TvFocusPick? {
        if (items.isEmpty()) return null
        if (anchor != null) {
            if (anchor.key != null) items.indices.filter { items[it].key == anchor.key }
                .minByOrNull { kotlin.math.abs(it - anchor.index) }?.let { return TvFocusPick(it, true, true) }
            if (anchor.count == items.size && anchor.index in items.indices) return TvFocusPick(anchor.index, anchor.key == null, true)
        }
        val top = items.maxOf { it.priority }
        // l'élément cherché peut encore arriver (rangée pas encore affichée) : provisoire
        return if (top > 0) TvFocusPick(items.indexOfFirst { it.priority == top }, anchor?.key == null) else TvFocusPick(0, false)
    }

    /**
     * Élément voisin de [pos] vers le bas ou le haut dans une liste de [count] éléments où les jaquettes ([cell]) se suivent
     * par lignes de [cols] et où tout autre élément occupe une ligne entière ; null : bord de la liste.
     */
    fun neighbour(pos: Int, down: Boolean, cols: Int, count: Int, cell: (Int) -> Boolean): Int? {
        if (!cell(pos)) return (if (down) pos + 1 else pos - 1).takeIf { it in 0 until count }
        var first = pos; while (first > 0 && cell(first - 1)) first--
        var last = pos; while (last < count - 1 && cell(last + 1)) last++
        if (!down) return if (pos - cols >= first) pos - cols else (first - 1).takeIf { it >= 0 }
        if (pos + cols <= last) return pos + cols
        if ((last - first) / cols > (pos - first) / cols) return last      // dernière ligne incomplète
        return (last + 1).takeIf { it < count }
    }
}
