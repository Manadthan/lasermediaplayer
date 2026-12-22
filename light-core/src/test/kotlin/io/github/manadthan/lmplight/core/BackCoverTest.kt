package io.github.manadthan.lmplight.core

import io.github.manadthan.lmpplus.stream.CloudFile
import io.github.manadthan.lmpplus.stream.CloudIso
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.stream.CloudObject
import io.github.manadthan.lmpplus.stream.HttpByteSource
import io.github.manadthan.lmpplus.stream.RemoteStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.IOException
import java.nio.file.Files

/** FEAT-051 — recherche du dos (A1), jaquette avant préservée (A2), hors-ligne (A3), remplacement et erreurs (A4), zoom (A5). */
class BackCoverTest {
    private val dir = Files.createTempDirectory("lmplight-back").toFile()
    @After fun clean() { dir.deleteRecursively() }

    private val discId = "18181818181818181818181818181818"
    private fun img(path: String, size: Long = 2, etag: String = "e") = CloudFile("k:$path", path, size, etag)
    private fun find(vararg paths: String, iso: String = "DBZ/DBZ_Vol_18.iso", label: String = "DBZ_VOL_18", id: String? = discId) =
        BackCover.find(paths.map { img(it) }, iso, label, id)?.path

    private class FakeDrive(val bytes: MutableMap<String, ByteArray>) : RemoteStore {
        var downloads = 0
        var lists = 0
        var down = false
        override val storeId = "fake"
        override fun rangeSource(iso: CloudIso): HttpByteSource = throw UnsupportedOperationException()
        override fun get(key: String, maxBytes: Long) = bytes.getValue(key)
        override fun listFiles(subfolder: String, extensions: Set<String>): List<CloudFile> { lists++; return emptyList() }
        override fun downloadTo(file: CloudFile, dest: File, maxBytes: Long) {
            downloads++
            if (down) throw IOException("réseau coupé")
            dest.writeBytes(bytes.getValue(file.key))
        }
    }

    // --- A1 ---
    @Test fun threeNamesInOrder() {
        val beside = "DBZ/DBZ_Vol_18-back.jpg"
        val byId = "Scans/$discId-back.png"
        val byLabel = "Scans/dbz vol 18-Back.JPEG"
        assertEquals(beside, find(byLabel, byId, beside))
        assertEquals(byId, find(byLabel, byId))
        assertEquals(byLabel, find(byLabel))
    }

    @Test fun caseExtensionsAndFolders() {
        assertEquals("DBZ/dbz_vol_18-BACK.PNG", find("DBZ/dbz_vol_18-BACK.PNG"))
        // au nom de l'ISO, rangé ailleurs, étiquette différente
        assertEquals("Dos/Film A-back.jpg", find("Dos/Film A-back.jpg", iso = "Films/Film A.iso", label = "XRTD20371", id = null))
        // DVD hors volumes DBZ, à la racine
        assertEquals("Film A-back.jpg", find("Film A-back.jpg", iso = "Film A.iso", label = "", id = null))
    }

    @Test fun nothingFound() {
        assertNull(find())
        assertNull("jaquette avant", find("DBZ/DBZ_Vol_18.jpg", "$discId.jpg"))
        assertNull("autre volume", find("DBZ/DBZ_Vol_1-back.jpg", "DBZ/DBZ_Vol_180-back.jpg"))
        assertNull("extension", find("DBZ/DBZ_Vol_18-back.gif"))
        assertNull("nom vide", find("-back.jpg", label = "", id = ""))
        assertNull("fichier vide", BackCover.find(listOf(img("DBZ/DBZ_Vol_18-back.jpg", size = 0)), "DBZ/DBZ_Vol_18.iso", "", null))
    }

    // --- FEAT-053 : image du disque ---
    @Test fun diskImageAndBackAreNeverMixed() {
        val images = listOf(img("DBZ/DBZ_Vol_18.jpg"), img("DBZ/DBZ_Vol_18-disk.png"), img("DBZ/DBZ_Vol_18-back.jpg"))
        fun of(l: List<CloudFile>, k: BoxImage) = BackCover.find(l, "DBZ/DBZ_Vol_18.iso", "DBZ_VOL_18", discId, k)?.path
        assertEquals("DBZ/DBZ_Vol_18-disk.png", of(images, BoxImage.DISK))
        assertEquals("DBZ/DBZ_Vol_18-back.jpg", of(images, BoxImage.BACK))
        assertNull("disque seul : pas de dos", of(images.take(2), BoxImage.BACK))
        assertNull("dos seul : pas de disque", of(images.takeLast(1), BoxImage.DISK))
        // mêmes noms que le dos : discId, étiquette ; « -disc » admis
        assertEquals("$discId-DISK.jpg", of(listOf(img("Scans/dbz vol 18-disk.jpg"), img("$discId-DISK.jpg")), BoxImage.DISK))
        assertEquals("Scans/dbz vol 18-disc.jpg", of(listOf(img("Scans/dbz vol 18-disc.jpg")), BoxImage.DISK))
    }

    @Test fun diskImageOffline() {
        val disk = File(dir, "DBZ_Vol_18-disk.png").apply { writeBytes(byteArrayOf(9)) }
        val files = listOf(disk, File(dir, "DBZ_Vol_18-back.jpg").apply { writeBytes(byteArrayOf(8)) })
        assertEquals(disk, BackCover.findLocal(files, "DBZ/DBZ_Vol_18.iso", "DBZ_VOL_18", discId, BoxImage.DISK))
        assertNull("jamais la jaquette avant", BackCover.frontOf(files))
    }

    @Test fun frontCoverIgnoresDiskImageOnline() {
        val drive = FakeDrive(mutableMapOf("d" to byteArrayOf(9)))
        val l = FolderListing(listOf(DriveEntry("i18", "DBZ/DBZ_Vol_18.iso", 7_900_000_000, "i"), DriveEntry("d", "DBZ/DBZ_Vol_18-disk.png", 1, "d")))
        val item = LightLibrary.build(l.isos) { KnownDisc(18, "DBZ_VOL_18", discId) }.single()
        assertNull(LightLibrary.cover(item, CloudMediaCache(drive, dir), l.images))
    }

    // --- A2 ---
    @Test fun frontCoverUnchangedOnline() {
        val drive = FakeDrive(mutableMapOf("k:DBZ/DBZ_Vol_18-back.jpg" to byteArrayOf(9, 9), "k:DBZ/DBZ_Vol_18.jpg" to byteArrayOf(1, 8)))
        val cache = CloudMediaCache(drive, dir)
        val back = DriveEntry("k:DBZ/DBZ_Vol_18-back.jpg", "DBZ/DBZ_Vol_18-back.jpg", 2, "b")
        val front = DriveEntry("k:DBZ/DBZ_Vol_18.jpg", "DBZ/DBZ_Vol_18.jpg", 2, "f")
        val iso = DriveEntry("i18", "DBZ/DBZ_Vol_18.iso", 7_900_000_000, "i")
        fun cover(vararg e: DriveEntry): List<Byte>? {
            val l = FolderListing(e.toList())
            val item = LightLibrary.build(l.isos) { KnownDisc(18, "DBZ_VOL_18", discId) }.single()
            return LightLibrary.cover(item, cache, l.images)?.readBytes()?.toList()
        }
        assertNull("dos seul", cover(iso, back))
        assertEquals(listOf<Byte>(1, 8), cover(back, iso, front))
    }

    @Test fun frontCoverUnchangedOffline() {
        val back = File(dir, "DBZ_Vol_18-back.jpg").apply { writeBytes(byteArrayOf(9)) }
        val srt = File(dir, "DBZ_103_FR.srt").apply { writeText("x") }
        val front = File(dir, "DBZ_Vol_18.webp").apply { writeBytes(byteArrayOf(1)) }
        assertNull("dos seul", BackCover.frontOf(listOf(back, srt)))
        assertEquals(front, BackCover.frontOf(listOf(back, srt, front)))
    }

    // --- A3 ---
    @Test fun downloadedWithTheDiscThenFoundLocally() {
        val image = ByteArray(5000) { it.toByte() }
        val iso = ByteArray(3000) { 7 }
        fun fetcher(b: ByteArray) = RangeFetcher { off, len, sink -> sink(b, off.toInt(), minOf(len.toInt(), b.size - off.toInt())) }
        val cf = BackCover.find(listOf(img("Scans/$discId-back.jpg", image.size.toLong())), "DBZ/DBZ_Vol_18.iso", "DBZ_VOL_18", discId)!!
        val store = LightOfflineStore({ listOf(dir) }, { dir })
        val pinned = store.download("i18", "Vol. 18", "DBZ_Vol_18.iso", iso.size.toLong(), fetcher(iso),
            auxFiles = listOf(cf.path.substringAfterLast('/') to (cf.size to fetcher(image))), freeBytes = { 1L shl 40 })
        val files = pinned.mediaDir.listFiles()!!.toList()
        val local = BackCover.findLocal(files, "DBZ/DBZ_Vol_18.iso", "DBZ_VOL_18", discId)!!
        assertTrue(image.contentEquals(local.readBytes()))
        assertNull(BackCover.frontOf(files))
        assertNull("autre disque", BackCover.findLocal(files, "Film A.iso", "XRTD20371", "ffff"))
        assertNull("téléchargé sans son dos", BackCover.findLocal(emptyList(), "DBZ/DBZ_Vol_18.iso", "DBZ_VOL_18", discId))
    }

    // --- A4 ---
    @Test fun replacedImageIsReadAgainOnlyOnce() {
        val f1 = img("DBZ/DBZ_Vol_18-back.jpg", 2, "v1")
        val drive = FakeDrive(mutableMapOf(f1.key to byteArrayOf(1, 1)))
        val cache = CloudMediaCache(drive, dir)
        val fail = { e: Throwable -> throw AssertionError(e) }
        assertEquals(listOf<Byte>(1, 1), BackCover.fetch(f1, cache, fail)!!.readBytes().toList())
        BackCover.fetch(f1, cache, fail)
        assertEquals(1, drive.downloads)
        drive.bytes[f1.key] = byteArrayOf(2, 2)
        assertEquals(listOf<Byte>(2, 2), BackCover.fetch(f1.copy(etag = "v2"), cache, fail)!!.readBytes().toList())
        assertEquals(2, drive.downloads)
        assertEquals("aucune liste Drive relue", 0, drive.lists)
    }

    @Test fun tooBigOrNetworkErrorGivesNothing() {
        val drive = FakeDrive(mutableMapOf())
        val cache = CloudMediaCache(drive, dir)
        val errors = ArrayList<String?>()
        assertNull(BackCover.fetch(img("a-back.jpg", BackCover.MAX_BYTES + 1), cache) { errors += it.message })
        assertEquals("trop lourd : rien n'est téléchargé", 0, drive.downloads)
        drive.down = true
        assertNull(BackCover.fetch(img("b-back.jpg"), cache) { errors += it.message })
        assertEquals(listOf("image de 16 Mo, maximum 15 Mo", "réseau coupé"), errors)
    }

    // --- A5 ---
    @Test fun zoomBoundsAndCentering() {
        val z = ZoomGeometry(2048f, 1536f, 1000f, 1400f)
        assertEquals(1536f, z.height, 0.5f)
        assertEquals((2048f - z.width) / 2, z.left, 0.5f)
        z.zoomBy(0.1f, 100f, 100f)
        assertEquals(1f, z.zoom, 0f)
        repeat(20) { z.zoomBy(1.5f, 1024f, 768f) }
        assertEquals(4f, z.zoom, 0f)
        z.zoomBy(Float.NaN, 0f, 0f); z.zoomBy(0f, 0f, 0f)
        assertEquals(4f, z.zoom, 0f)
        z.toggle(10f, 10f)
        assertEquals(1f, z.zoom, 0.001f)
        z.toggle(1024f, 768f)
        assertEquals(ZoomGeometry.DOUBLE_TAP_ZOOM, z.zoom, 0f)
    }

    @Test fun zoomKeepsThePointUnderTheFinger() {
        val z = ZoomGeometry(2000f, 1500f, 2000f, 1500f)
        z.zoomBy(2f, 500f, 600f)
        assertEquals(-500f, z.left, 0.01f)
        assertEquals(-600f, z.top, 0.01f)
    }

    @Test fun imageNeverLeavesTheScreen() {
        val rnd = java.util.Random(51)
        for ((w, h) in listOf(1000f to 1400f, 3000f to 500f, 40f to 60f)) {
            val z = ZoomGeometry(1536f, 2048f, w, h)
            repeat(5000) {
                if (rnd.nextBoolean()) z.pan((rnd.nextFloat() - 0.5f) * 6000, (rnd.nextFloat() - 0.5f) * 6000)
                else z.zoomBy(0.3f + rnd.nextFloat() * 2, rnd.nextFloat() * 1536, rnd.nextFloat() * 2048)
                assertTrue(z.zoom in 1f..4f)
                for ((pos, len, view) in listOf(Triple(z.left, z.width, 1536f), Triple(z.top, z.height, 2048f))) {
                    if (len <= view) assertEquals((view - len) / 2, pos, 0.5f)
                    else { assertTrue(pos <= 0.5f); assertTrue(pos + len >= view - 0.5f) }
                }
            }
        }
    }

    @Test fun decodingAndDisplaySizes() {
        assertEquals(1, BackCover.sampleSize(4096, 2900, 4096))
        assertEquals(2, BackCover.sampleSize(4097, 2900, 4096))
        assertEquals(4, BackCover.sampleSize(3000, 12000, 4096))
        assertEquals(260 to 364, BackCover.fit(1000, 1400, 260, 420))
        assertEquals(142 to 200, BackCover.fit(1000, 1400, 600, 200))
        assertFalse(BackCover.isBoxImage("DBZ/back.jpg"))
    }
}
