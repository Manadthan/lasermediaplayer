package io.github.manadthan.lmpplus.stream

import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files

/** FEAT-006a1 A2 (S1, S2) et A6 — client S3 contre le faux serveur, qui vérifie chaque signature. */
class S3ClientTest {
    private val s3 = FakeS3()
    private val tmp: File = Files.createTempDirectory("s3client").toFile()

    @After fun tearDown() { s3.close(); tmp.deleteRecursively() }

    private fun client(prefix: String = "iso", secret: String? = null, bucket: String? = null, timeoutMs: Int = 10_000) =
        S3Client(s3.config(prefix, secret ?: s3.config().secret, bucket ?: s3.bucket), timeoutMs, clock = { FakeS3.NOW })

    private fun bytes(n: Int, seed: Int = 1) = ByteArray(n) { (it * 31 + seed).toByte() }

    private fun expectError(kind: S3Exception.Kind, block: () -> Unit): S3Exception {
        try { block(); fail("erreur $kind attendue") } catch (e: S3Exception) { assertEquals(kind, e.kind); return e }
        throw AssertionError()
    }

    @Test fun `liste - ISO seulement, noms sans préfixe, tri, jaquettes et index voisins`() {
        s3.put("iso/B.iso", bytes(100)); s3.put("iso/B.idx", bytes(10))
        s3.put("iso/a.ISO", bytes(200)); s3.put("iso/a.png", bytes(20))
        s3.put("iso/sub/C.iso", bytes(300)); s3.put("iso/sub/C.JPG", bytes(30))
        s3.put("iso/big.iso", bytes(10)); s3.objects["iso/big.jpg"] = FakeS3.Obj(6L * 1024 * 1024, "\"x\"") { _, n -> ByteArray(n) }
        s3.put("iso/lisez-moi.txt", bytes(5)); s3.put("autre/D.iso", bytes(5)); s3.put("iso/vide.jpeg", bytes(1))
        val list = client().listIsos()
        assertEquals(listOf("a.ISO", "B.iso", "big.iso", "sub/C.iso"), list.map { it.name })
        assertEquals(listOf(200L, 100L, 10L, 300L), list.map { it.size })
        assertEquals(listOf("iso/a.png", null, null, "iso/sub/C.JPG"), list.map { it.cover?.key })
        assertEquals(listOf(null, "iso/B.idx", null, null), list.map { it.index?.key })
        assertEquals("e-200", list[0].etag)                                   // sans guillemets
        // préfixe sous d'autres formes, et racine du bucket
        assertEquals(4, client("/iso/").listIsos().size)
        assertEquals(listOf("autre/D.iso", "a.ISO", "B.iso", "big.iso", "sub/C.iso"),         // tri sur le nom complet
            client("").listIsos().map { it.name.removePrefix("iso/") })
    }

    @Test fun `liste - plus de 1000 objets sur plusieurs pages, liste vide`() {
        repeat(2500) { s3.put("iso/v%04d.iso".format(it), bytes(1)) }
        val list = client().listIsos()
        assertEquals(2500, list.size)
        assertEquals("v0000.iso", list.first().name); assertEquals("v2499.iso", list.last().name)
        assertEquals(3, s3.lists.get())
        assertEquals(0, s3.failures.get())                                     // jeton de pagination signé correctement
        assertTrue(client("rien").listIsos().isEmpty())
    }

    @Test fun `test de la source et erreurs typées`() {
        client().test()
        assertEquals(S3Exception.Kind.CREDENTIALS, expectError(S3Exception.Kind.CREDENTIALS) { client(secret = "faux").test() }.kind)
        expectError(S3Exception.Kind.CREDENTIALS) {
            S3Client(s3.config("iso").copy(keyId = "AUTRE"), clock = { FakeS3.NOW }).test()
        }
        expectError(S3Exception.Kind.BUCKET_NOT_FOUND) { client(bucket = "inconnu").test() }
        s3.force = 500 to "InternalError"
        val e = expectError(S3Exception.Kind.OTHER) { client().test() }
        assertEquals(500, e.httpCode); assertEquals("InternalError", e.s3Code)
        s3.force = null
        // réseau : port fermé, puis serveur muet (délai)
        val closed = ServerSocket(0, 1, InetAddress.getLoopbackAddress()).run { val p = localPort; close(); p }
        expectError(S3Exception.Kind.NETWORK) {
            S3Client(S3Config("http://127.0.0.1:$closed", "r", "b", "", "i", "s"), clock = { FakeS3.NOW }).test()
        }
        ServerSocket(0, 1, InetAddress.getLoopbackAddress()).use { mute ->
            val t0 = System.nanoTime()
            expectError(S3Exception.Kind.NETWORK) {
                S3Client(S3Config("http://127.0.0.1:${mute.localPort}", "r", "b", "", "i", "s"), timeoutMs = 300, clock = { FakeS3.NOW }).test()
            }
            assertTrue((System.nanoTime() - t0) / 1_000_000 < 5_000)
        }
    }

    @Test fun `jaquette téléchargée une fois puis servie du cache, nouvelle version si l'ETag change`() {
        val img = bytes(5000, 7)
        s3.put("iso/X.iso", bytes(10)); s3.put("iso/X.jpg", img, "\"v1\"")
        val c = client()
        val iso = c.listIsos().single()
        val f1 = c.fetchCover(iso, tmp)!!
        assertArrayEquals(img, f1.readBytes())
        assertEquals(f1, c.fetchCover(iso, tmp))
        assertEquals(1, s3.getsOf("iso/X.jpg"))
        val img2 = bytes(4000, 9)
        s3.put("iso/X.jpg", img2, "\"v2\"")
        val f2 = c.fetchCover(c.listIsos().single(), tmp)!!
        assertArrayEquals(img2, f2.readBytes())
        assertFalse(f1.exists())                                                // l'ancienne version est retirée
        assertEquals(2, s3.getsOf("iso/X.jpg"))
        s3.put("iso/Y.iso", bytes(10))
        assertNull(c.fetchCover(c.listIsos().first { it.name == "Y.iso" }, tmp))
    }

    @Test fun `URL présignée lue par plages, nom avec espaces et accents`() {
        val data = bytes(64 * 1024, 3)
        s3.put("iso/Mon DVD été (1).iso", data)
        val c = client()
        val iso = c.listIsos().single()
        assertEquals("Mon DVD été (1).iso", iso.name)
        val src = HttpByteSource(c.presignedUrl(iso.key), knownSize = iso.size)
        assertArrayEquals(data.copyOfRange(1000, 3000), src.read(1000, 2000))
        assertEquals(0, s3.failures.get())
        assertNotNull(c.get("iso/Mon DVD été (1).iso", 1L shl 20))
        expectError(S3Exception.Kind.OTHER) { c.get("iso/Mon DVD été (1).iso", 100) }  // trop gros
    }

    @Test fun `A6 - ni clé secrète ni signature dans les messages d'erreur`() {
        val secret = s3.config().secret
        s3.put("iso/Z.iso", bytes(100))
        val c = client(secret = "$secret-faux")
        val messages = ArrayList<String>()
        runCatching { c.listIsos() }.exceptionOrNull()?.let { messages += it.toString(); messages += it.message.orEmpty() }
        val url = client().presignedUrl("iso/Z.iso")
        s3.force = 403 to "AccessDenied"
        runCatching { HttpByteSource(url, knownSize = 100).read(0, 10) }.exceptionOrNull()?.let { messages += it.toString() }
        messages += c.config.toString(); messages += client().config.toString()
        assertTrue(messages.size >= 4)
        messages.forEach { m ->
            assertFalse(m, m.contains(secret)); assertFalse(m, m.contains("X-Amz-Signature")); assertFalse(m, m.contains(url))
        }
    }

    @Test fun `plafonds B2 - lecture et liste refusées par 403 reconnues, pas des identifiants`() {
        // retour RP6 (APK 139) : B2 répondait 403 « download … cap exceeded », affiché « erreur (IOException) »
        val data = bytes(8192)
        s3.put("iso/Z.iso", data)
        val c = client()
        val iso = c.listIsos().single()
        s3.force = 403 to "AccessDenied"
        s3.errorMessage = "Cannot download file, download bandwidth or transaction (Class B) cap exceeded. See the Caps & Alerts page to increase your cap."
        val e = expectError(S3Exception.Kind.CAP_EXCEEDED) { HttpByteSource(c.presignedUrl(iso.key), knownSize = iso.size).read(0, 2048) }
        assertEquals("DownloadCapExceeded", e.s3Code); assertEquals(403, e.httpCode)
        s3.errorMessage = "Transaction cap exceeded. See the Caps & Alerts page to increase your cap."
        assertEquals("TransactionCapExceeded", expectError(S3Exception.Kind.CAP_EXCEEDED) { c.listIsos() }.s3Code)
        // une signature refusée reste un problème d'identifiants, en lecture comme en liste
        s3.errorMessage = "x"; s3.force = 403 to "SignatureDoesNotMatch"
        expectError(S3Exception.Kind.CREDENTIALS) { HttpByteSource(c.presignedUrl(iso.key), knownSize = iso.size).read(0, 10) }
        // API native de B2 (JSON) et plafond de stockage (copie FEAT-007b : « plus de place »)
        assertEquals("DownloadCapExceeded", S3Client.errorCodeOf(
            "{\"code\": \"download_cap_exceeded\", \"message\": \"Cannot download file, download bandwidth or transaction (Class B) cap exceeded.\", \"status\": 403}".toByteArray()))
        assertEquals("StorageCapExceeded", S3Client.codeOf("AccessDenied", "Cannot upload files, storage cap exceeded."))
        assertEquals("AccessDenied", S3Client.codeOf("AccessDenied", "Access Denied"))
    }

    @Test fun `ISO disparu - lecture refusée par 404, objet absent et non bucket introuvable`() {
        s3.put("iso/Z.iso", bytes(100))
        val c = client()
        val iso = c.listIsos().single()
        s3.objects.clear()
        val e = expectError(S3Exception.Kind.OTHER) { HttpByteSource(c.presignedUrl(iso.key), knownSize = iso.size).read(0, 10) }
        assertEquals("NoSuchKey", e.s3Code)
    }
}
