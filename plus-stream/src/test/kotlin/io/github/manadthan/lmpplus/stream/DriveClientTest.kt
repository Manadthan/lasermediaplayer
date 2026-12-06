package io.github.manadthan.lmpplus.stream

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.ServerSocket
import java.net.URL
import java.nio.file.Files

/** FEAT-006b A1, A2, A4 — source Google Drive contre un faux Drive API v3 (pages de 2 fichiers). */
class DriveClientTest {
    private val drive = FakeDrive(pageSize = 2)
    private val token = drive.Token()
    private val root: File = Files.createTempDirectory("drive").toFile()

    @After fun tearDown() { drive.close(); root.deleteRecursively() }

    private fun client(folder: String = "", api: String = drive.api) = DriveClient(DriveConfig(folder), token, api, timeoutMs = 5_000)
    private fun bytes(n: Int, seed: Int = 1) = ByteArray(n) { (it * 31 + seed).toByte() }

    private fun expect(kind: DriveException.Kind, block: () -> Unit): DriveException {
        try { block(); fail("erreur $kind attendue") } catch (e: DriveException) { assertEquals(kind, e.kind); return e }
        throw AssertionError()
    }

    @Test fun `A1 liste - sous-dossiers, pages, jaquettes et index voisins, documents Google ignorés`() {
        val films = drive.folder("Films")
        val dvd = drive.folder("DVD", films)
        val vol = drive.folder("Vol 18", dvd)
        drive.file("DBZ 18.iso", bytes(500), vol); drive.file("DBZ 18.JPG", bytes(20), vol); drive.file("DBZ 18.idx", bytes(10), vol)
        drive.file("A.iso", bytes(300), dvd); drive.file("a.png", bytes(5), dvd)
        drive.file("lisez-moi.txt", bytes(3), dvd); drive.googleDoc("notes", dvd)
        drive.file("hors.iso", bytes(7), films)                                   // hors du dossier choisi

        val list = client("Films/DVD").listIsos()
        assertEquals(listOf("A.iso", "Vol 18/DBZ 18.iso"), list.map { it.name })
        val a = list[0]; val d = list[1]
        assertEquals(300L, a.size); assertEquals("a.png", drive.nodes[a.cover!!.key]!!.name); assertNull(a.index)
        assertEquals("DBZ 18.JPG", drive.nodes[d.cover!!.key]!!.name); assertEquals("DBZ 18.idx", drive.nodes[d.index!!.key]!!.name)
        assertEquals("md5-500", d.etag)
        assertTrue(drive.nodes.containsKey(d.key))                                // clé = identifiant Drive
        assertArrayEquals(bytes(20), client("Films/DVD").fetchCover(d, File(root, "covers"))!!.readBytes())   // jaquette voisine

        // même dossier désigné par son lien ou son identifiant ; tout « Mon Drive » par défaut
        assertEquals(list.map { it.key }, client("https://drive.google.com/drive/folders/$dvd?usp=sharing").listIsos().map { it.key })
        assertEquals(list.map { it.key }, client(dvd).listIsos().map { it.key })
        assertEquals(3, client().listIsos().size)
        expect(DriveException.Kind.NOT_FOUND) { client("Films/Absent").test() }
        expect(DriveException.Kind.NOT_FOUND) { client(drive.file("x.iso", bytes(1), films)).test() }   // pas un dossier
    }

    @Test fun `A1 erreurs typées - accès retiré, quota, réseau`() {
        drive.file("A.iso", bytes(100))
        token.revoked = true
        expect(DriveException.Kind.AUTH) { client().listIsos() }
        token.revoked = false
        drive.force = 403 to "userRateLimitExceeded"
        expect(DriveException.Kind.QUOTA) { client().listIsos() }
        drive.force = 429 to "rateLimitExceeded"
        expect(DriveException.Kind.QUOTA) { client().listIsos() }
        drive.force = 403 to "insufficientPermissions"
        expect(DriveException.Kind.AUTH) { client().listIsos() }
        drive.force = null
        val dead = ServerSocket(0).use { it.localPort }
        expect(DriveException.Kind.NETWORK) { client(api = "http://127.0.0.1:$dead").listIsos() }
    }

    @Test fun `A2 lecture par plages - jeton expiré renouvelé sans couper, quota de téléchargement typé`() {
        val data = bytes(64 * 1024, 5)
        drive.file("A.iso", data)
        val c = client()
        val iso = c.listIsos().single()
        val src = c.rangeSource(iso)
        assertArrayEquals(data.copyOfRange(1000, 3000), src.read(1000, 2000))
        drive.expireTokens()                                                       // le jeton d'une heure expire
        assertArrayEquals(data.copyOfRange(40_000, 41_000), src.read(40_000, 1000))
        assertEquals(1, token.refreshes.get())
        // accès retiré pendant la lecture : « reconnecter le compte »
        drive.expireTokens(); token.revoked = true
        expect(DriveException.Kind.AUTH) { src.read(0, 10) }
        token.revoked = false
        drive.force = 403 to "downloadQuotaExceeded"
        expect(DriveException.Kind.QUOTA) { c.rangeSource(iso).read(0, 10) }
    }

    @Test fun `S2 ouverture par le moteur commun - index, serveur local, jeton renouvelé pendant la lecture`() {
        val dvd = SyntheticDvd()
        drive.file("T.iso", dvd.image)
        val c = client()
        val iso = c.listIsos().single()
        val opener = CloudOpener(c, root, 64L * 1024 * 1024)
        val p = opener.open(iso)
        assertEquals("TEST_DVD_01", p.label)
        assertEquals(DvdIndexer.index(dvd.source(), iso.etag).discId, p.discId)
        drive.expireTokens()
        val conn = URL(p.url).openConnection(Proxy.NO_PROXY) as HttpURLConnection
        conn.setRequestProperty("Range", "bytes=${900L * 2048}-${910L * 2048 - 1}")
        assertArrayEquals(dvd.image.copyOfRange(900 * 2048, 910 * 2048), conn.inputStream.use { it.readBytes() })
        p.close()
        assertEquals(CloudOpener.IndexOrigin.LOCAL, opener.open(iso).also { it.close() }.indexOrigin)
    }

    @Test fun `A4 jeton jamais dans une URL ni dans un message d'erreur`() {
        drive.file("A.iso", bytes(100))
        val c = client()
        val iso = c.listIsos().single()
        c.rangeSource(iso).read(0, 10)
        val messages = ArrayList<String>()
        drive.expireTokens(); token.revoked = true
        runCatching { c.rangeSource(iso).read(0, 10) }.exceptionOrNull()?.let { messages += it.toString() }
        runCatching { c.listIsos() }.exceptionOrNull()?.let { messages += it.toString() }
        token.revoked = false
        drive.force = 403 to "downloadQuotaExceeded"
        runCatching { c.get(iso.key, 1000) }.exceptionOrNull()?.let { messages += it.toString() }
        messages += c.config.toString(); messages += DriveConfig("Films/DVD").toString()
        assertEquals(5, messages.size)
        (messages + drive.urls).forEach { m -> assertFalse(m, m.contains("ya29")); assertFalse(m, m.contains("SECRET")) }
        assertTrue(drive.urls.isNotEmpty())
    }
}
