package io.github.manadthan.lmplight.core

/**
 * FEAT-062 — quand un titre lu par le menu du DVD part dans le lecteur d'épisodes. Des boutons à l'écran ne prouvent pas que le menu
 * est là : certains disques en posent d'invisibles **avant** les bandes-annonces, qui passaient alors pour un titre choisi. Fait foi :
 * un bouton activé par l'utilisateur, ou des boutons vus après l'appel du menu racine.
 */
class MenuHandoff {
    enum class Action { PLAYER, ROOT_MENU, STAY }

    var menuShown = false; private set
    /** Menu racine déjà appelé (une seule fois par session). */
    var jumpedToRoot = false; private set
    @Volatile private var chosen = false

    fun onButtons() { menuShown = true }
    fun onChosen() { chosen = true }
    fun onRootJump() { jumpedToRoot = true }

    /** Un titre est lu ; [wanted] : épisode ou titre principal ; [skipIntros] : aller au menu sans les annonces. */
    fun onTitle(wanted: Boolean, skipIntros: Boolean): Action {
        if (!chosen && !jumpedToRoot) menuShown = false
        return when {
            chosen || menuShown -> if (wanted) Action.PLAYER else Action.STAY
            !jumpedToRoot && (skipIntros || wanted) -> { jumpedToRoot = true; Action.ROOT_MENU }
            else -> Action.STAY
        }
    }
}
