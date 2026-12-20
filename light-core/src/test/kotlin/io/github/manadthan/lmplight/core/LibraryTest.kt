package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.HttpByteSource
import io.github.manadthan.lmpplus.stream.RemoteStore
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * FEAT-030d A1 — bibliothèque à partir d'une liste Drive simulée : volumes reconnus (nom de l'ISO, disque déjà ouvert),
 * non reconnus à la fin avec leur raison, ordre par n° de volume, jaquette trouvée par `CloudMediaCache.findCover`.
 */
class LibraryTest {
    /** Faux Drive : fichiers auxiliaires listés, contenus servis en mémoire, requêtes comptées. */
    private class FakeDrive(val files: List<CloudFile>, val bytes: Map<String, ByteArray>) : RemoteStore {
        var lists = 0
        var downloads = 0
        override val storeId = "fake"
        override fun rangeSource(iso: CloudIso): HttpByteSource = throw UnsupportedOperationException()
        override fun get(key: String, maxBytes: Long) = bytes.getValue(key)
        override fun listFiles(subfolder: String, extensions: Set<String>): List<CloudFile> {
            lists++
            return files.filter { it.path.substringAfterLast('.').lowercase() in extensions }
        }
        override fun downloadTo(file: CloudFile, dest: File, maxBytes: Long) { downloads++; dest.writeBytes(bytes.getValue(file.key)) }
    }

    private fun iso(key: String, name: String, cover: CloudObject? = null) = CloudIso(CloudObject(key, 7_900_000_000, "e-$key"), name, cover, null)

    private val vol18 = iso("i18", "DBZ/DBZ_VOL_18.iso")
    private val vol2 = iso("i2", "DBZ/Dragon Ball Z 02.iso", cover = CloudObject("c2", 3, "c2e"))
    private val vol1 = iso("i1", "DBZ/DRAGON_BALL_Z_1.iso")
    private val renamed = iso("ir", "Divers/Disque A.iso")            // déjà ouvert : étiquette DBZ_VOL_33
    private val other = iso("io", "Divers/Film de vacances.iso")       // jamais ouvert, nom inconnu
    private val foreign = iso("if", "Divers/Autre serie 4.iso")        // déjà ouvert, étiquette inconnue

    private val known = mapOf(
        "ir" to KnownDisc(33, "DBZ_VOL_33", "33333333333333333333333333333333"),
        "if" to KnownDisc(null, "AUTRE_SERIE_4", "ffff"),
        "i18" to KnownDisc(18, "DBZ_VOL_18", "18181818181818181818181818181818"),
    )

    @Test fun orderAndRecognition() {
        val items = LightLibrary.build(listOf(other, vol18, foreign, renamed, vol2, vol1)) { known[it.key] }
        assertEquals(listOf(1, 2, 18, 33, null, null), items.map { it.volume })
        assertEquals(listOf("DRAGON_BALL_Z_1", "Dragon Ball Z 02", "DBZ_VOL_18", "Disque A", "Autre serie 4", "Film de vacances"),
            items.map { it.title })
        val v18 = items[2]
        assertEquals("Vol. 18 — ép. 103 à 108", v18.label)
        assertEquals("Vol. 18", v18.caption)
        assertEquals("ép. 103-108", v18.subCaption)
        assertEquals(103..108, v18.episodes)
        assertNull(v18.reason)
        // non reconnus : à la fin, grisés (recognized = false), raison au toucher
        assertTrue(items[4].reason!!.contains("AUTRE_SERIE_4"))
        assertTrue(items[5].reason!!.contains("Ouvrir quand même"))
        assertEquals("non reconnu", items[5].subCaption)
        assertEquals("Vol. 2 — ép. 7 à 12", items[1].label)
        // volume à 5 épisodes (Vol. 23 : 133-137)
        assertEquals("Vol. 23 — ép. 133 à 137", LightLibrary.build(listOf(iso("i23", "DBZ 23.iso"))) { null }.single().label)
    }

    @Test fun volumeOfName() {
        assertEquals(18, LightLibrary.volumeOfName("DBZ_VOL_18.iso"))
        assertEquals(18, LightLibrary.volumeOfName("Rangement/Dragon.Ball.Z 18.ISO"))
        assertNull(LightLibrary.volumeOfName("Naruto 18.iso"))
        assertNull(LightLibrary.volumeOfName("DBZ coffret.iso"))
        assertNull(LightLibrary.volumeOfName("DBZ 99.iso"))           // hors des volumes Pony Canyon
    }

    @Test fun knownDiscRoundTrip() {
        val k = KnownDisc(18, "DBZ_VOL_18", "abc")
        assertEquals(k, KnownDisc.decode(k.encode()))
        assertEquals(KnownDisc(null, "X", null), KnownDisc.decode(KnownDisc(null, "X", null).encode()))
        assertNull(KnownDisc.decode("n'importe quoi"))
    }

    @Test fun coversByFindCover() {
        val jpg18 = byteArrayOf(1, 8)
        val jpg33 = byteArrayOf(3, 3)
        val beside = byteArrayOf(2, 2, 2)
        val drive = FakeDrive(listOf(
            CloudFile("k18", "Jaquettes/DBZ_VOL_18.jpg", 2, "a"),                          // au nom de l'ISO
            CloudFile("k33", "Jaquettes/33333333333333333333333333333333.png", 2, "b"),    // au discId du disque ouvert
            CloudFile("kf", "FLAC/DBZ_103_FR.flac", 9, "f"),
        ), mapOf("k18" to jpg18, "k33" to jpg33, "c2" to beside))
        val dir = Files.createTempDirectory("lmplight-covers").toFile()
        try {
            val cache = CloudMediaCache(drive, dir)
            val items = LightLibrary.build(listOf(vol18, vol2, renamed, other)) { known[it.key] }
            val covers = items.associate { it.title to LightLibrary.cover(it, cache)?.readBytes() }
            assertArrayEquals(jpg18, covers["DBZ_VOL_18"])
            assertArrayEquals(beside, covers["Dragon Ball Z 02"])          // image posée à côté de l'ISO
            assertArrayEquals(jpg33, covers["Disque A"])
            assertNull(covers["Film de vacances"])                          // vignette sans image
            assertEquals("une seule liste Drive pour toute la grille", 1, drive.lists)
            // 2e passage : jaquettes servies par le cache disque, aucun téléchargement de plus
            val before = drive.downloads
            assertNotNull(LightLibrary.cover(items.first { it.volume == 18 }, cache))
            assertEquals(before, drive.downloads)
        } finally { dir.deleteRecursively() }
    }

    /** FEAT-030d correction 2 : jaquettes d'après la liste du dossier déjà lue (même règle que `findCover`), aucune relecture. */
    @Test fun coversFromKnownListing() {
        val files = listOf(CloudFile("k18", "Jaquettes/DBZ_VOL_18.jpg", 2, "a"), CloudFile("k33", "33333333333333333333333333333333.png", 2, "b"))
        val drive = FakeDrive(files, mapOf("k18" to byteArrayOf(1, 8), "k33" to byteArrayOf(3, 3), "c2" to byteArrayOf(2)))
        val dir = Files.createTempDirectory("lmplight-covers2").toFile()
        try {
            val cache = CloudMediaCache(drive, dir)
            val items = LightLibrary.build(listOf(vol18, vol2, renamed, other)) { known[it.key] }
            val covers = items.associate { it.title to LightLibrary.cover(it, cache, files)?.readBytes()?.toList() }
            assertEquals(listOf<Byte>(1, 8), covers["DBZ_VOL_18"])
            assertEquals(listOf<Byte>(2), covers["Dragon Ball Z 02"])
            assertEquals(listOf<Byte>(3, 3), covers["Disque A"])
            assertNull(covers["Film de vacances"])
            assertEquals("aucune liste Drive relue", 0, drive.lists)
        } finally { dir.deleteRecursively() }
    }
}
