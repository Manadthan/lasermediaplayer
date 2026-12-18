package io.github.manadthan.lmpplus.stream

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class CloudMediaCacheTest {
    @get:Rule val tmp = TemporaryFolder()

    @Test fun `A1 A2 S3 - liste FLAC et sous-titres, cache ETag sans retelechargement et eviction LRU`() {
        FakeS3().use { s3 ->
            val flac1 = ByteArray(6000) { (it % 127).toByte() }
            val flac2 = ByteArray(6000) { ((it + 3) % 127).toByte() }
            val sub1 = "1\n00:00:01,000 --> 00:00:02,000\nSalut\n".toByteArray()
            s3.put("media/Flac/DBZ_103_FR.flac", flac1)
            s3.put("media/Flac/DBZ_104_FR.flac", flac2)
            s3.put("media/Flac/DBZ_103_FR.srt", sub1)
            s3.put("media/Flac/notes.txt", "ignore".toByteArray())

            val client = S3Client(
                S3Config(s3.endpoint, s3.region, s3.bucket, "media", s3.keyId, "secret/TEST+key"),
                clock = { FakeS3.NOW },
            )
            val cache = CloudMediaCache(client, tmp.newFolder("cache"), maxBytes = 8000L)

            val list = cache.listMedia("Flac")
            assertEquals(listOf("DBZ_103_FR.flac", "DBZ_103_FR.srt", "DBZ_104_FR.flac"), list.map { it.path })

            val f1 = list.first { it.path == "DBZ_103_FR.flac" }
            val local1 = cache.fetch(f1)
            assertArrayEquals(flac1, local1.readBytes())

            // 2e lecture : servie du cache (0 requête réseau)
            val hitsBefore = s3.gets[f1.key]?.get() ?: 0
            val local1Again = cache.fetch(f1)
            assertEquals(local1, local1Again)
            assertEquals(hitsBefore, s3.gets[f1.key]?.get() ?: 0)

            // Eviction LRU quand un 2e fichier dépasse maxBytes (8000 o)
            Thread.sleep(20)
            val f2 = list.first { it.path == "DBZ_104_FR.flac" }
            val local2 = cache.fetch(f2)
            assertArrayEquals(flac2, local2.readBytes())
            assertTrue("taille cache=${cache.currentBytes()}", cache.currentBytes() <= 8000L)
            assertNull(cache.cached(f1))
            assertNotNull(cache.cached(f2))
        }
    }

    @Test fun `A2 hors-ligne - fichier deja en cache reste disponible sans reseau et ETag change retelecharge`() {
        val cacheDir = tmp.newFolder("offline-cache")
        val payloadV1 = ByteArray(2048) { 1 }
        val payloadV2 = ByteArray(2048) { 2 }
        var failNetwork = false
        var etag = "etag-v1"
        var downloads = 0

        val store = object : RemoteStore {
            override val storeId = "fake-store"
            override fun rangeSource(iso: CloudIso) = error("unused")
            override fun get(key: String, maxBytes: Long) = error("unused")
            override fun listFiles(subfolder: String, extensions: Set<String>): List<CloudFile> {
                if (failNetwork) throw IOException("offline")
                return listOf(CloudFile("Flac/DBZ_103_FR.flac", "DBZ_103_FR.flac", payloadV1.size.toLong(), etag))
            }
            override fun downloadTo(file: CloudFile, dest: java.io.File, maxBytes: Long) {
                if (failNetwork) throw IOException("offline")
                downloads++
                dest.writeBytes(if (etag == "etag-v1") payloadV1 else payloadV2)
            }
        }

        val cache = CloudMediaCache(store, cacheDir)
        val listed = cache.listMedia("Flac")
        val f1 = cache.fetch(listed.single())
        assertArrayEquals(payloadV1, f1.readBytes())
        assertEquals(1, downloads)

        // Hors-ligne dans une nouvelle instance de cache : la liste retombe sur l'instantané + cache disque
        failNetwork = true
        val offlineCache = CloudMediaCache(store, cacheDir)
        val offlineList = offlineCache.listMedia("Flac")
        assertEquals(1, offlineList.size)
        val fOffline = offlineCache.fetch(offlineList.single())
        assertArrayEquals(payloadV1, fOffline.readBytes())
        assertEquals(1, downloads)

        // Retour en ligne avec ETag modifié → retéléchargé
        failNetwork = false
        etag = "etag-v2"
        val updatedList = offlineCache.listMedia("Flac", forceRefresh = true)
        val f2 = offlineCache.fetch(updatedList.single())
        assertArrayEquals(payloadV2, f2.readBytes())
        assertEquals(2, downloads)
    }

    @Test fun `A1 A4 Drive - liste sous-dossier et jaquette par discId puis label`() {
        FakeDrive().use { drive ->
            drive.valid.add("tok")
            val flac = ByteArray(1024) { 7 }
            val coverById = byteArrayOf(1, 2, 3, 4)
            val coverByLabel = byteArrayOf(5, 6, 7, 8)
            val flacDir = drive.folder("Flac")
            drive.file("DBZ_103_FR.flac", flac, parent = flacDir)
            drive.file("27c4b8bc89ac810d18442e8742b3ea7f.jpg", coverById, parent = flacDir)
            drive.file("DBZ_VOL_18.png", coverByLabel, parent = flacDir)

            val token = object : GoogleToken {
                override fun get() = "tok"
                override fun refresh() = "tok"
            }
            val client = DriveClient(DriveConfig(""), token, api = drive.api)
            val cache = CloudMediaCache(client, tmp.newFolder("drive-cache"))

            val list = cache.listMedia("Flac")
            assertEquals(3, list.size)
            val flacFile = cache.fetch(list.first { it.path.endsWith(".flac") })
            assertArrayEquals(flac, flacFile.readBytes())

            // Jaquette par discId prioritaire
            val byId = cache.findCover("Flac", "DBZ_VOL_18", "27c4b8bc89ac810d18442e8742b3ea7f")
            assertNotNull(byId)
            assertArrayEquals(coverById, byId!!.readBytes())

            // Jaquette par label normalisé quand discId absent
            val byLabel = cache.findCover("Flac", "DBZ VOL 18", null)
            assertNotNull(byLabel)
            assertArrayEquals(coverByLabel, byLabel!!.readBytes())
        }
    }

    @Test fun `liste relue apres expiration - sous-titre depose sur Drive pendant que l'appli tourne`() {
        FakeDrive().use { drive ->
            drive.valid.add("tok")
            val flacDir = drive.folder("FLAC")
            drive.file("DBZ_103_FR.flac", ByteArray(1024) { 7 }, parent = flacDir)
            val token = object : GoogleToken {
                override fun get() = "tok"
                override fun refresh() = "tok"
            }
            var now = 1_000_000L
            val cache = CloudMediaCache(DriveClient(DriveConfig(""), token, api = drive.api),
                tmp.newFolder("drive-ttl"), clock = { now })

            assertEquals(listOf("DBZ_103_FR.flac"), cache.listMedia("FLAC").map { it.path })

            // L'utilisateur dépose des sous-titres dans FLAC/SUBTITLE/ (constat Tab S3, APK 249)
            val subDir = drive.folder("SUBTITLE", parent = flacDir)
            drive.file("DBZ_103_FR.srt", "1\n00:00:01,000 --> 00:00:02,000\nSalut\n".toByteArray(), parent = subDir)

            // Même lecture, moins de 10 min : liste en mémoire (une découverte par épisode)
            now += 30_000L
            assertEquals(1, cache.listMedia("FLAC").size)

            // Nouvelle lecture plus d'une minute après la liste : relue, le sous-titre apparaît
            now += 31_000L
            cache.expireListsOlderThan(CloudMediaCache.SESSION_LIST_MAX_AGE_MS)
            assertEquals(listOf("DBZ_103_FR.flac", "SUBTITLE/DBZ_103_FR.srt"), cache.listMedia("FLAC").map { it.path })

            // Nouvelle lecture juste après : pas de relecture inutile
            drive.file("DBZ_104_FR.srt", "x".toByteArray(), parent = subDir)
            now += 5_000L
            cache.expireListsOlderThan(CloudMediaCache.SESSION_LIST_MAX_AGE_MS)
            assertEquals(2, cache.listMedia("FLAC").size)

            // Sans nouvelle lecture, la liste expire d'elle-même après 10 min
            now += CloudMediaCache.LIST_MAX_AGE_MS + 1
            assertEquals(3, cache.listMedia("FLAC").size)
        }
    }

    @Test fun `liste expiree et reseau coupe - l'ancienne liste reste servie`() {
        var fail = false
        var files = listOf(CloudFile("k1", "DBZ_103_FR.flac", 10L, "e1"))
        val store = object : RemoteStore {
            override val storeId = "ttl-store"
            override fun rangeSource(iso: CloudIso) = error("unused")
            override fun get(key: String, maxBytes: Long) = error("unused")
            override fun listFiles(subfolder: String, extensions: Set<String>): List<CloudFile> {
                if (fail) throw IOException("offline")
                return files
            }
            override fun downloadTo(file: CloudFile, dest: java.io.File, maxBytes: Long) = error("unused")
        }
        var now = 0L
        val cache = CloudMediaCache(store, tmp.newFolder("ttl-offline"), clock = { now })
        assertEquals(1, cache.listMedia("Flac").size)
        fail = true
        now += CloudMediaCache.LIST_MAX_AGE_MS + 1
        assertEquals(1, cache.listMedia("Flac").size)
        fail = false
        files = files + CloudFile("k2", "DBZ_103_FR.srt", 5L, "e2")
        assertEquals(2, cache.listMedia("Flac").size)
    }

    @Test fun `A3 erreur reseau sur fichier non en cache leve une IOException propre`() {
        val store = object : RemoteStore {
            override val storeId = "err-store"
            override fun rangeSource(iso: CloudIso) = error("unused")
            override fun get(key: String, maxBytes: Long) = error("unused")
            override fun listFiles(subfolder: String, extensions: Set<String>): List<CloudFile> =
                throw S3Exception(S3Exception.Kind.CAP_EXCEEDED, 403, "DownloadCapExceeded", "plafond atteint")
        }
        val cache = CloudMediaCache(store, tmp.newFolder("err-cache"))
        val err = try { cache.listMedia("Flac"); null } catch (e: S3Exception) { e }
        assertEquals(S3Exception.Kind.CAP_EXCEEDED, err?.kind)
        // findCover ne lève jamais d'exception
        assertNull(cache.findCover("Flac", "DBZ_VOL_18", null))
    }
}
