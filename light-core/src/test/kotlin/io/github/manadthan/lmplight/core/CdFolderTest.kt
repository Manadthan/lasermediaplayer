package io.github.manadthan.lmplight.core

import org.junit.Assert.assertEquals
import org.junit.Test

/** FEAT-060 S8 / A5 — un CD copié dans le dossier de la bibliothèque ne change rien aux DVD. */
class CdFolderTest {
    private fun e(path: String) = DriveEntry("id-$path", path, 10, null)
    private val dvd = listOf("DBZ_Vol_01.iso", "DBZ_Vol_01.jpg", "VF/DBZ_003_FR.flac", "DBZ_003_FR.srt", "pony_canyon_catalog.json").map(::e)
    private val cd = listOf("01 - A.flac", "03 - Dragon Box FR.flac", "album.json", "cover.jpg", "front.jpg", "DBZ_Vol_01.jpg").map { e("CD/X - Y/$it") }

    @Test fun `memes ISO et memes medias avec et sans CD`() {
        val without = FolderListing(dvd)
        val with = FolderListing(dvd + cd)
        assertEquals(without.media, with.media)
        assertEquals(without.images, with.images)
        assertEquals(without.isos, with.isos)
        assertEquals("les CD restent dans la liste pour FEAT-061", dvd.size + cd.size, with.entries.size)
    }
}
