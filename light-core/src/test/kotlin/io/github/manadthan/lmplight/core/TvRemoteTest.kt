package io.github.manadthan.lmplight.core

import io.github.manadthan.lmplight.core.TvPlayerState.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** FEAT-068 A2 — télécommande : touches du lecteur et focus d'arrivée. */
class TvRemoteTest {
    private val k = TvPlayerKeys
    private fun media(a: MediaKeyAction) = TvKeyAction.Media(a)
    private val oks = listOf(k.CENTER, k.ENTER, k.NUMPAD_ENTER)

    @Test fun hiddenControls() {                                       // S3
        assertEquals(media(MediaKeyAction.BACK_10), k.action(HIDDEN, k.LEFT))
        assertEquals(media(MediaKeyAction.FORWARD_10), k.action(HIDDEN, k.RIGHT))
        for (ok in oks) assertEquals(TvKeyAction.ToggleAndShow, k.action(HIDDEN, ok))
        assertEquals(TvKeyAction.ShowControls, k.action(HIDDEN, k.UP))
        assertEquals(TvKeyAction.ShowControls, k.action(HIDDEN, k.DOWN))
        assertEquals(TvKeyAction.Pass, k.action(HIDDEN, k.BACK))       // Android : retour aux épisodes
    }

    @Test fun shownControls() {                                        // S4
        for (key in listOf(k.LEFT, k.RIGHT, k.UP, k.DOWN) + oks) assertEquals(TvKeyAction.Pass, k.action(SHOWN, key))
        assertEquals(TvKeyAction.HideControls, k.action(SHOWN, k.BACK))
        assertEquals(TvKeyAction.HideControls, k.action(SHOWN_SEEK, k.BACK))
        assertEquals(media(MediaKeyAction.BACK_10), k.action(SHOWN_SEEK, k.LEFT))
        assertEquals(media(MediaKeyAction.FORWARD_10), k.action(SHOWN_SEEK, k.RIGHT))
        assertEquals(TvKeyAction.Pass, k.action(SHOWN_SEEK, k.UP))
        assertEquals(TvKeyAction.Pass, k.action(SHOWN_SEEK, k.DOWN))
        for (ok in oks) assertEquals(media(MediaKeyAction.PLAY_PAUSE), k.action(SHOWN_SEEK, ok))
    }

    @Test fun mediaKeysEverywhereButCards() {                          // S5
        val keys = listOf(62, 79, 85, 87, 88, 89, 90, 126, 127)
        for (s in listOf(HIDDEN, HIDDEN_SKIP, SHOWN, SHOWN_SEEK)) for (key in keys)
            assertEquals("$s $key", media(MediaKeyMapper.map(key)!!), k.action(s, key))
    }

    @Test fun skipAndCards() {                                         // S6
        for (ok in oks) assertEquals(TvKeyAction.Skip, k.action(HIDDEN_SKIP, ok))
        assertEquals(media(MediaKeyAction.FORWARD_10), k.action(HIDDEN_SKIP, k.RIGHT))
        assertEquals(TvKeyAction.ShowControls, k.action(HIDDEN_SKIP, k.UP))
        for (key in listOf(k.LEFT, k.RIGHT, k.UP, k.DOWN, k.BACK, 85) + oks) assertEquals(TvKeyAction.Pass, k.action(CARD, key))
    }

    @Test fun volumeAndOthersPass() {
        for (s in TvPlayerState.values()) for (key in listOf(3, 24, 25, 164)) assertEquals(TvKeyAction.Pass, k.action(s, key))
    }

    @Test fun heldKeyRepeatsOnlyJumps() {
        assertTrue(k.repeats(media(MediaKeyAction.FORWARD_10), 300))
        assertFalse(k.repeats(media(MediaKeyAction.FORWARD_10), 50))
        assertFalse(k.repeats(media(MediaKeyAction.PLAY_PAUSE), 5_000))
        assertFalse(k.repeats(TvKeyAction.ToggleAndShow, 5_000))
    }

    @Test fun frenchSoundOfAnyDvd() {                                  // S10
        fun t(i: Int, lang: String) = DvdAudioTrack(i, 0x80 + i, DvdAudioCodec.AC3, 2, lang)
        val dvd = listOf(t(0, "en"), t(1, "fr"), t(2, "de"))
        assertEquals(1, FilmAudio.startFrench(dvd, null).dvdIndex)
        assertEquals(2, FilmAudio.startFrench(dvd, FilmAudio.idOf(dvd[2])).dvdIndex)
        assertEquals(0, FilmAudio.startFrench(listOf(t(0, "en")), null).dvdIndex)
        assertEquals(0, FilmAudio.startFrench(emptyList(), null).dvdIndex)
    }

    private val home = listOf(TvFocusItem("Rechercher"), TvFocusItem("Réglages"), TvFocusItem("disque|a", 1), TvFocusItem("disque|b", 1))

    @Test fun arrivalOnContent() {
        assertEquals(TvFocusPick(2, true), TvFocusRule.pick(home, null))
        assertEquals(TvFocusPick(0, false), TvFocusRule.pick(home.take(2), null))      // rien encore : provisoire
        assertNull(TvFocusRule.pick(emptyList(), null))
        // la liste passe avant « Réessayer » d'un avertissement
        assertEquals(2, TvFocusRule.pick(listOf(TvFocusItem("Retour"), TvFocusItem("Réessayer", 1), TvFocusItem("liste", 2)), null)!!.index)
    }

    @Test fun backToWhereWeWere() {
        assertEquals(TvFocusPick(3, true, true), TvFocusRule.pick(home, TvFocusAnchor("disque|b", 3, 4)))
        // disque disparu : premier contenu
        assertEquals(2, TvFocusRule.pick(home, TvFocusAnchor("disque|z", 7, 9))!!.index)
        assertFalse(TvFocusRule.pick(home, TvFocusAnchor("disque|z", 7, 9))!!.settled)
        // page encore en chargement : provisoire, puis l'élément à son arrivée
        assertFalse(TvFocusRule.pick(home.take(2), TvFocusAnchor("disque|b", 3, 4))!!.settled)
    }

    @Test fun upAndDownInGrid() {
        // 0 titre, 1 à 8 jaquettes par lignes de 3, 9 rangée de CD
        fun n(pos: Int, down: Boolean) = TvFocusRule.neighbour(pos, down, 3, 10) { it in 1..8 }
        assertEquals(1, n(0, true)); assertNull(n(0, false))
        assertEquals(5, n(2, true)); assertEquals(2, n(5, false)); assertEquals(0, n(2, false))
        assertEquals("ligne incomplète", 8, n(6, true))
        assertEquals(9, n(7, true)); assertEquals(8, n(9, false)); assertNull(n(9, true))
    }

    @Test fun repeatedAndRenamedKeys() {
        val settings = listOf("Oui", "Non", "Activée", "Oui", "Non").map { TvFocusItem(it) }
        assertEquals(4, TvFocusRule.pick(settings, TvFocusAnchor("Non", 4, 5))!!.index)
        assertEquals(1, TvFocusRule.pick(settings, TvFocusAnchor("Non", 1, 5))!!.index)
        assertEquals(2, TvFocusRule.pick(settings, TvFocusAnchor("Ancien libellé", 2, 5))!!.index)
    }
}
