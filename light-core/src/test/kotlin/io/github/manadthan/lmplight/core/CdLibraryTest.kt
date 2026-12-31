package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.cd.CdAlbum
import io.github.manadthan.lmpplus.cd.CdFiles
import io.github.manadthan.lmpplus.cd.CdNames
import io.github.manadthan.lmpplus.stream.DriveException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.UnknownHostException

/** FEAT-061 A1 (CD, pistes, indisponibles), A6 (images), A2 (file de lecture, reprise). */
class CdLibraryTest {
    private fun e(path: String, size: Long = 10) = DriveEntry("id-$path", path, size, "v1")
    private fun json(n: Int = 3) = CdAlbum(id = "disc-a", artist = "A", title = "B", year = "1999",
        tracks = (1..n).map { CdAlbum.Track(it, "Titre $it", if (it == 2) "Invité" else "A", 60_000L * it, "%02d - Titre %d.flac".format(it, it)) }).toJson()
    private fun flacs(dir: String, n: Int = 3) = (1..n).map { e("$dir/%02d - Titre %d.flac".format(it, it)) }
    private fun one(vararg extra: DriveEntry, text: String? = json(), tracks: List<DriveEntry> = flacs("CD/A - B")) =
        CdLibrary.disc(CdLibrary.folders(FolderListing(tracks + e("CD/A - B/album.json") + extra)).single(), text)

    @Test fun `A1 - un CD par dossier avec album json, copie inachevee ignoree`() {
        val l = FolderListing(flacs("CD/Z - Y") + e("CD/Z - Y/album.json") + flacs("CD/A - B") + e("CD/A - B/album.json") +
            flacs("CD/Inachevé") + e("Autre/album.json") + e("CD/album.json") + e("CD/A - B/scans/album.json") + e("Musique/CD/M - N/album.json"))
        assertEquals(listOf("A - B", "M - N", "Z - Y"), CdLibrary.folders(l).map { it.name })
        assertTrue(CdLibrary.folders(FolderListing(listOf(e("DBZ_Vol_01.iso")))).isEmpty())
    }

    @Test fun `dossier des CD choisi - CD lui-meme ou son parent`() {
        fun names(vararg l: DriveEntry) = CdLibrary.folders(FolderListing(l.toList()), chosen = true).map { it.name }
        assertEquals(listOf("A - B", "Z - Y"), names(e("Z - Y/album.json"), e("A - B/album.json"), e("A - B/01 - Un.flac"), e("Inachevé/01.flac"),
            e("album.json"), e("A - B/scans/album.json")))
        assertEquals(listOf("A - B"), names(e("CD/A - B/album.json"), e("DVD/ISO/x.iso"), e("DVD/FLAC/y.flac")))
        val d = CdLibrary.disc(CdLibrary.folders(FolderListing(flacs("A - B") + e("A - B/album.json") + e("A - B/front.jpg")), chosen = true).single(), json())
        assertEquals(listOf("id-A - B/01 - Titre 1.flac", "id-A - B/02 - Titre 2.flac", "id-A - B/03 - Titre 3.flac"), d.tracks.map { it.file?.key })
        assertEquals("id-A - B/front.jpg", d.images[CdImage.FRONT]!!.single().key)
    }

    @Test fun `A1 - pistes, artiste de piste seulement s'il differe, duree`() {
        val d = one()
        assertEquals(listOf("B", "A", "1999"), listOf(d.title, d.artist, d.year))
        assertEquals(listOf(1, 2, 3), d.tracks.map { it.number })
        assertEquals(listOf(null, "Invité", null), d.tracks.map { it.artist })
        assertEquals(360_000L, d.durationMs)
        assertEquals("id-CD/A - B/02 - Titre 2.flac", d.tracks[1].file?.key)
    }

    /** FEAT-104 : titre d'un CD selon le nom de son dossier. */
    private fun named(folder: String, title: String? = "Album: un", artist: String? = "A.C. Artiste", id: String = "ab_CD.12345678-", number: Int? = null): CdDisc {
        val json = CdAlbum(id = id, artist = artist, title = title, discNumber = number, tracks = listOf(CdAlbum.Track(1, "T", null, 1000, "01 - T.flac"))).toJson()
        return CdLibrary.disc(CdLibrary.folders(FolderListing(listOf(e("CD/$folder/album.json")))).single(), json)
    }

    @Test fun `FEAT-104 S5 - nom donne par la copie, titre d'album json`() {
        for (n in listOf(null, 2)) {
            val given = CdNames("Album: un", "A.C. Artiste", discNumber = n).folder("ab_CD.12345678-")
            for (f in listOf(given, "$given (abCD1234)", "CD inconnu abCD1234")) assertEquals(f, "Album: un" to n, named(f, number = n).run { title to discNumber })
        }
        val long = "x".repeat(200)
        for (n in listOf(null, 2)) {
            val given = CdNames(long, "A", discNumber = n).folder("abc")
            for (f in listOf(given, CdFiles.safe("$given (abc)"))) assertEquals(f, long, named(f, long, "A", "abc", n).title)
        }
        assertEquals("CD inconnu abc", named("CD inconnu abc", null, null, "abc").title)
        assertEquals("accents décomposés par un Mac", "Été", named("E\u0301te\u0301", "Été", null).title)
        assertEquals("A.C. Artiste", named("A.C. Artiste - Album_ un").artist)
    }

    @Test fun `FEAT-104 S4 - numero ajoute ou change, caractere remis, titre d'album json`() {
        for ((f, n) in mapOf("A.C. Artiste - Album_ un (Disque 3)" to 3, "A.C. Artiste - Album_ un CD 3" to 3, "A.C. Artiste - Album: un" to 2, "A.C. Artiste - Album_ un (Disque 3) (abCD1234)" to 3))
            assertEquals(f, "Album: un" to n, named(f, number = 2).run { title to discNumber })
        val long = "x".repeat(200)
        assertEquals(long to 1, named(CdNames(long, "A", discNumber = 1).folder("abc"), long, "A", "abc", 2).run { title to discNumber })
    }

    @Test fun `FEAT-104 S2 S3 - nom change, il devient le titre`() {
        for ((f, t) in mapOf("A.C. Artiste - Mon titre" to "Mon titre", "a.c. artiste - Mon titre" to "Mon titre", "Mon titre" to "Mon titre", "Autre - Mon titre" to "Autre - Mon titre",
            "A.C. Artiste - Mon titre (Original)" to "Mon titre (Original)", "A.C. Artiste - Mon titre (abCD1234)" to "Mon titre", "A.C. Artiste - 3DS∕Wii U" to "3DS/Wii U", "Mon titre (Disque 4)" to "Mon titre (Disque 4)",
            "CD inconnu 87654321" to "CD inconnu 87654321", "A.C. Artiste - Album" to "Album"))
            assertEquals(f, t, named(f).title)
        assertEquals(listOf(4, 2, null), listOf(named("Mon titre (Disque 4)", number = 2), named("Mon titre", number = 2), named("Mon titre")).map { it.discNumber })
        assertEquals("sans titre connu", "Mon titre", named("Mon titre", null, null).title)
        assertEquals("numéro du titre retiré à la main", "Album", named("Album", "Album (Disc 1)", null).title)
        val d = named("Mon titre"); assertEquals(listOf("A.C. Artiste", "T", true), listOf(d.artist, d.tracks.single().title, d.readable))
    }

    @Test fun `A1 S7 - album json illisible ou vide, CD indisponible nomme par son dossier`() {
        for (bad in listOf(null, "", "{", "[]", "{\"id\":3", """{"id":"x"}""")) {
            val d = one(text = bad)
            assertFalse("$bad", d.readable)
            assertFalse(d.playable)
            assertEquals("A - B", d.title)
        }
    }

    @Test fun `A1 S7 - piste absente ou vide indisponible, les autres restent`() {
        val d = one(tracks = listOf(e("CD/A - B/01 - Titre 1.flac"), e("CD/A - B/02 - Titre 2.flac", 0)))
        assertEquals(listOf(true, false, false), d.tracks.map { it.file != null })
        assertTrue(d.playable)
    }

    @Test fun `A6 - trois images, casse ignoree, front avant cover, jamais celles d'un autre CD`() {
        val d = one(e("CD/A - B/cover.jpg"), e("CD/A - B/Front.PNG"), e("CD/A - B/BACK.jpeg"), e("CD/A - B/disk.png"), e("CD/A - B/disc.jpg"),
            e("CD/C - D/back.jpg"), e("back.jpg"))
        assertEquals(CdImage.entries.toList(), d.images.keys.toList())
        assertEquals(listOf("Front.PNG", "cover.jpg"), d.images[CdImage.FRONT]!!.map { it.path.substringAfterLast('/') })
        assertEquals("CD/A - B/BACK.jpeg", d.images[CdImage.BACK]!!.single().path)
        assertEquals("CD/A - B/disc.jpg", d.images[CdImage.DISC]!!.first().path)
        assertEquals(listOf("cover.jpg"), one(e("CD/A - B/cover.jpg")).images[CdImage.FRONT]!!.map { it.path.substringAfterLast('/') })
        assertTrue(one().images.isEmpty())
        val big = one(e("CD/A - B/front.jpg", BackCover.MAX_BYTES + 1), e("CD/A - B/cover.jpg"), e("CD/A - B/back.jpg", BackCover.MAX_BYTES + 1), e("CD/A - B/disc.gif"))
        assertEquals("trop lourde : comme absente", setOf(CdImage.FRONT), big.images.keys)
        assertEquals(1, big.images[CdImage.FRONT]!!.size)
    }

    @Test fun `A6 A3 - les images d'un CD ne sont jamais celles d'un DVD`() {
        val l = FolderListing(listOf(e("DBZ_VOL_18.iso"), e("CD/A - B/DBZ_VOL_18-back.jpg"), e("CD/A - B/DBZ_VOL_18.jpg"), e("CD/A - B/album.json")))
        assertNull(BackCover.find(l.images, "DBZ_VOL_18.iso", "DBZ_VOL_18", null))
        assertNull(l.isos.single().cover)
    }

    @Test fun `A2 S3 - enchainement, precedent, suivant, piste absente sautee`() {
        val q = CdQueue(one(tracks = flacs("CD/A - B").filterIndexed { i, _ -> i != 1 }))
        assertEquals(2, q.size)
        assertEquals(listOf(0, 2, null), listOf(q.trackAt(0), q.trackAt(1), q.trackAt(2)))
        assertEquals("piste absente touchée : la suivante", 1, q.startAt(1))
        assertEquals(1, q.next(0))
        assertNull(q.next(1))
        assertEquals("plus de 3 s : début de la piste", 1, q.previous(1, 3_001))
        assertEquals(0, q.previous(1, 3_000))
        assertEquals(0, q.previous(0, 0))
        assertNull(CdQueue(one(tracks = emptyList())).startAt(0))
    }

    @Test fun `A2 S7 - piste perdue en cours de lecture retiree, la suivante prend sa place`() {
        val q = CdQueue(one())
        assertEquals(1, q.remove(1))
        assertEquals(2, q.trackAt(1))
        assertNull("dernière piste", q.remove(1))
        assertEquals(0, q.trackAt(0))
    }

    private class Mem : KeyValueStore {
        val m = HashMap<String, String>()
        override fun get(key: String) = m[key]
        override fun put(key: String, value: String) { m[key] = value }
        override fun remove(key: String) { m.remove(key) }
        override fun keys() = m.keys.toSet()
    }

    @Test fun `A2 S5 - reprise a la piste et a la position quittees`() {
        val mem = Mem()
        val s = CdResumeStore(mem)
        val d = one()
        assertNull(s.get(d))
        s.save(d, 0, 2_000)
        assertNull("à peine commencé", s.get(d))
        s.save(d, 1, 42_000)
        assertEquals(CdResume(1, 42_000), s.get(d))
        s.save(d, 1, 0)
        assertEquals("début de la 2e piste", CdResume(1, 0), s.get(d))
        s.save(d, 2, 999_000_000)
        assertEquals("au-delà de la piste : son début", CdResume(2, 0), s.get(d))
        assertNull("piste disparue", s.get(one(tracks = flacs("CD/A - B", 2))))
        mem.m.keys.toList().forEach { mem.m[it] = "n'importe quoi" }
        assertNull(s.get(d))
        s.save(d, 1, 42_000); s.clear(d)
        assertTrue("CD fini : rien à reprendre", mem.m.isEmpty())
        // FEAT-109 : date de l'écoute ; un point gardé par une version plus ancienne n'en a pas
        s.save(d, 1, 42_000, nowMs = 77)
        assertEquals(77, s.playedAt(d)); assertEquals(CdResume(1, 42_000), s.get(d))
        mem.m.keys.toList().forEach { mem.m[it] = "2;42000" }
        assertEquals(0, s.playedAt(d)); assertEquals(CdResume(1, 42_000), s.get(d))
    }

    @Test fun `S6 - au moins 30 s de nouveaux essais, sauf acces refuse ou piste perdue`() {
        val cut = UnknownHostException()
        assertTrue((1 until CdRetry.ATTEMPTS).sumOf { CdRetry.delayMs(it, cut)!! } >= 30_000)
        assertNull(CdRetry.delayMs(1, DriveException(DriveException.Kind.AUTH, 401, null, "x")))
        assertNull(CdRetry.delayMs(1, DriveException(DriveException.Kind.NOT_FOUND, 404, null, "x")))
        assertTrue(CdRetry.isLost(DriveException(DriveException.Kind.NOT_FOUND, 404, null, "x")))
        assertFalse(CdRetry.isLost(cut))
    }
}
