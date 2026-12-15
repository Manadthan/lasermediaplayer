package io.github.pierrebog.lasermediaplayer.ext

import io.github.pierrebog.lasermediaplayer.disc.PlayMode
import io.github.pierrebog.lasermediaplayer.resume.ResumePoint
import org.junit.Assert.assertEquals
import org.junit.Test

/** ISO cloud lancé depuis le début : annonces d'avant-menu (programme « first play ») jouées, comme VLC iOS. */
class CloudImageFirstPlayTest {

    @Test fun `lancé depuis le début - dvdnav ne saute pas le first play`() {
        assertEquals(listOf(":no-dvdnav-menu"), CloudImage.firstPlayOptions(null, intros = true))
    }

    @Test fun `repris ou ouvert sur un épisode - saut direct gardé`() {
        val point = ResumePoint(title = 3, timeMs = 120_000L, lengthMs = 1_400_000L, mode = PlayMode.MENUS)
        assertEquals(emptyList<String>(), CloudImage.firstPlayOptions(point, intros = true))
    }

    @Test fun `réglage désactivé - menu direct même depuis le début`() {
        assertEquals(emptyList<String>(), CloudImage.firstPlayOptions(null, intros = false))
    }
}
