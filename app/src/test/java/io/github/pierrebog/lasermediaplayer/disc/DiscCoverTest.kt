package io.github.pierrebog.lasermediaplayer.disc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.File

/** FEAT-002 — A2 : priorité des images d'un disque, image locale > affiche TMDB > jaquette de remplacement. */
class DiscCoverTest {

    private val local = File("local-covers/abc.jpg")
    private val poster = File("films/xyz.jpg")
    private val album = File("albums/cd.jpg")

    private fun dvd(localCover: File? = null, poster: File? = null) = DiscInfo(
        deviceName = "/dev/bus/usb/001/002",
        title = "DBZ_VOL_18",
        rows = listOf(DiscRow("dvd:///x", DiscKind.DVD_VIDEO, PlayMode.MENUS)),
        audioTracks = emptyList(),
        subtitleTracks = emptyList(),
        film = poster?.let { FilmInfo("Dragon Ball Z", "1989", it, "fr") },
        lookupDone = true,
        localCover = localCover,
    )

    @Test fun `image locale avant l'affiche TMDB (S3)`() {
        assertEquals(local, dvd(localCover = local, poster = poster).cover)
    }

    @Test fun `sans image locale, l'affiche TMDB (S2)`() {
        assertEquals(poster, dvd(poster = poster).cover)
    }

    @Test fun `ni l'une ni l'autre - aucune image, donc la jaquette de remplacement (S2, S5, S6)`() {
        assertNull(dvd().cover)
    }

    @Test fun `le titre TMDB reste affiche avec une image locale (S3)`() {
        assertEquals("Dragon Ball Z", dvd(localCover = local, poster = poster).displayTitle)
    }

    @Test fun `image locale avant la pochette d'album`() {
        val cd = dvd(localCover = local).copy(album = AlbumInfo("A", "B", "2000", emptyList(), cover = album))
        assertEquals(local, cd.cover)
        assertEquals(album, cd.copy(localCover = null).cover)
    }
}
