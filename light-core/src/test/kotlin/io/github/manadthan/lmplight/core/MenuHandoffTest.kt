package io.github.manadthan.lmplight.core

import io.github.manadthan.lmplight.core.MenuHandoff.Action.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

/** FEAT-062 — bandes-annonces, menu, titre choisi. */
class MenuHandoffTest {
    @Test fun hiddenButtonsBeforeTrailers() {
        val m = MenuHandoff()
        m.onButtons()                                              // boutons invisibles d'avant-menu
        assertEquals(STAY, m.onTitle(wanted = false, skipIntros = false)); assertFalse(m.menuShown)
        assertEquals("bande-annonce prise pour un titre principal : menu, pas lecteur", ROOT_MENU, m.onTitle(true, false))
        assertEquals("menu racine refusé : l'annonce continue", STAY, m.onTitle(true, false))
        m.onButtons(); m.onChosen()
        assertEquals(PLAYER, m.onTitle(true, false))
    }

    @Test fun chosenTitle() {
        val m = MenuHandoff().apply { onButtons(); onChosen() }
        assertEquals("bonus lu sur place", STAY, m.onTitle(false, false)); assertEquals(PLAYER, m.onTitle(true, false))
    }

    @Test fun discThatChainsToPlayAll() {                          // Vol. 18 : annonces puis « tout lire »
        val m = MenuHandoff()
        assertEquals(ROOT_MENU, m.onTitle(true, false))
        m.onButtons()
        assertEquals("menu qui lance la lecture tout seul", PLAYER, m.onTitle(true, false))
    }

    @Test fun skipIntros() { assertEquals(ROOT_MENU, MenuHandoff().onTitle(false, true)) }
}
