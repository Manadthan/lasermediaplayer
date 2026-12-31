package io.github.manadthan.lmplight.core

import com.sun.net.httpserver.HttpServer
import io.github.manadthan.lmpplus.stream.CloudMediaCache
import io.github.manadthan.lmpplus.stream.DriveClient
import io.github.manadthan.lmpplus.stream.DriveConfig
import io.github.manadthan.lmpplus.stream.DriveException
import io.github.manadthan.lmpplus.stream.GoogleOAuth
import io.github.manadthan.lmpplus.stream.GoogleToken
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/**
 * FEAT-030d — corrections du retour Tab S3 (APK 269) :
 * 1. connexion : 1re connexion muette → nouvel essai, jeton obtenu en ≤ 5 s (au lieu de 15,7 s) ;
 * 2. liste des ISO : parcours parallèle = `DriveClient.listIsos` (mêmes ISO, jaquettes, index), avancement, cache ;
 * 3. liste des FLAC / catalogues : gardée (mémoire, disque), non relue à la 2e ouverture, relue après 60 s.
 */
class DriveListingTest {
    /** Faux Drive v3 : arborescence en mémoire, `files.list` paginé (2 par page), requêtes et simultanéité comptées. */
    private class FakeDrive(private val tree: Map<String, List<Item>>, private val delayMs: Long = 0) {
        data class Item(val id: String, val name: String, val folder: Boolean = false, val size: Long? = 10, val md5: String? = "m-$id", val created: String? = null, val discId: String? = null)
        val requests = AtomicInteger()
        val maxConcurrent = AtomicInteger()
        private val current = AtomicInteger()
        private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 16).apply {
            executor = java.util.concurrent.Executors.newFixedThreadPool(8)
            createContext("/drive/v3/files") { ex ->
                requests.incrementAndGet()
                val now = current.incrementAndGet(); maxConcurrent.accumulateAndGet(now) { a, b -> maxOf(a, b) }
                try {
                    if (delayMs > 0) Thread.sleep(delayMs)
                    val q = ex.requestURI.rawQuery.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }
                    val parent = Regex("""'([^']+)' in parents""").find(q["q"] ?: "")!!.groupValues[1]
                    val foldersOnly = (q["q"] ?: "").contains("mimeType = ")
                    val all = tree[parent].orEmpty().filter { !foldersOnly || it.folder }
                    val start = q["pageToken"]?.toInt() ?: 0
                    val page = all.drop(start).take(2)
                    val next = if (start + 2 < all.size) ",\"nextPageToken\":\"${start + 2}\"" else ""
                    val files = page.joinToString(",") { i ->
                        "{\"id\":\"${i.id}\",\"name\":\"${i.name}\",\"mimeType\":\"${if (i.folder) DriveClient.FOLDER else "application/octet-stream"}\"" +
                            (i.size?.let { ",\"size\":\"$it\"" } ?: "") + (i.md5?.let { ",\"md5Checksum\":\"$it\"" } ?: "") +
                            // comme Drive : seulement les champs demandés
                            (i.created?.takeIf { "createdTime" in q["fields"]!! }?.let { ",\"createdTime\":\"$it\"" } ?: "") +
                            (i.discId?.takeIf { "properties" in q["fields"]!! }?.let { ",\"properties\":{\"autre\":\"x\",\"discId\":\"$it\"}" } ?: "") + "}"
                    }
                    val body = "{\"files\":[$files]$next}".toByteArray()
                    ex.sendResponseHeaders(200, body.size.toLong()); ex.responseBody.use { it.write(body) }
                } finally { current.decrementAndGet() }
            }
            start()
        }
        val api = "http://127.0.0.1:${server.address.port}"
        fun stop() = server.stop(0)
    }

    private object Token : GoogleToken { override fun get() = "t"; override fun refresh() = "t" }

    private fun I(id: String, name: String, size: Long? = 10) = FakeDrive.Item(id, name, size = size)
    private fun D(id: String, name: String) = FakeDrive.Item(id, name, folder = true, size = null, md5 = null)

    /** Dossier type du PE (noms génériques) : ISO dans des sous-dossiers, jaquettes, index, FLAC, sous-titres, catalogue. */
    private val tree = mapOf(
        "root" to listOf(D("dVol", "ISO"), D("dFlac", "FLAC"), I("cat", "dbz.catalog.json"), I("gdoc", "Notes", size = null), I("vide", "vide.srt", size = 0)),
        "dVol" to listOf(I("i18", "DBZ_VOL_18.iso", 7_900_000_000), I("c18", "DBZ_VOL_18.jpg"), I("x18", "DBZ_VOL_18.idx"),
            I("i1", "DRAGON_BALL_Z_1.iso", 7_000_000_000), D("dOld", "Anciens")),
        "dOld" to listOf(I("i2", "Dragon Ball Z 02.iso", 6_000_000_000), I("c2", "Dragon Ball Z 02.png"), D("dDeep", "Profond")),
        "dDeep" to listOf(I("iDeep", "Autre.iso", 100)),
        "dFlac" to (103..108).map { I("vf$it", "DBZ_${it}_FR.flac", 70_000_000) } + listOf(D("dSub", "SUBTITLE")),
        "dSub" to listOf(I("s103fr", "DBZ_103_FR.srt"), I("s103en", "DBZ_103_EN.srt"), I("s1103", "DBZ_1103_FR.srt")),
    )

    private val servers = ArrayList<FakeDrive>()
    private val dirs = ArrayList<File>()
    @After fun cleanup() { servers.forEach { it.stop() }; dirs.forEach { it.deleteRecursively() } }
    private fun drive(t: Map<String, List<FakeDrive.Item>> = tree, delayMs: Long = 0) = FakeDrive(t, delayMs).also { servers += it }
    private fun tmp() = Files.createTempDirectory("lmplight-list").toFile().also { dirs += it }

    @Test fun parallelWalkEqualsDriveClient() {
        val d = drive()
        val progress = ArrayList<Int>()
        val l = DriveTree(DriveBrowser(Token, d.api)::children, 4).walk("root") { synchronized(progress) { progress += it } }
        val client = DriveClient(DriveConfig(""), Token, d.api)
        assertEquals("mêmes ISO, jaquettes et index que DriveClient.listIsos", client.listIsos(), l.isos)
        assertEquals("mêmes fichiers auxiliaires que DriveClient.listFiles", client.listFiles("", CloudMediaCache.ALL_EXT), l.media)
        assertEquals(listOf("ISO/DBZ_VOL_18.iso", "ISO/DRAGON_BALL_Z_1.iso", "ISO/Anciens/Dragon Ball Z 02.iso", "ISO/Anciens/Profond/Autre.iso").sorted(),
            l.isos.map { it.name }.sorted())
        assertEquals("c18", l.isos.first { it.name.endsWith("VOL_18.iso") }.cover!!.key)
        assertEquals("avancement : 1 à 6 dossiers parcourus", (1..6).toList(), progress.sorted())
        assertTrue(l.images.map { it.path }.containsAll(listOf("ISO/DBZ_VOL_18.jpg", "ISO/Anciens/Dragon Ball Z 02.png")))
    }

    @Test fun parallelIsFaster() {
        // 8 dossiers au même niveau, 150 ms par requête : parcours 4 à la fois contre un dossier après l'autre
        val wide = mapOf("root" to (1..8).map { D("f$it", "V$it") }) + (1..8).associate { "f$it" to listOf(I("i$it", "DBZ $it.iso")) }
        val d = drive(wide, delayMs = 150)
        fun timed(parallel: Int): Pair<FolderListing, Long> {
            val t0 = System.nanoTime()
            val l = DriveTree(DriveBrowser(Token, d.api)::children, parallel).walk("root")
            return l to (System.nanoTime() - t0) / 1_000_000
        }
        val (seq, seqMs) = timed(1)
        d.maxConcurrent.set(0)
        val (par, parMs) = timed(4)
        assertEquals(seq.isos, par.isos)
        assertEquals(8, par.isos.size)
        assertTrue("requêtes simultanées : ${d.maxConcurrent.get()}", d.maxConcurrent.get() >= 3)
        assertTrue("parallèle $parMs ms, séquentiel $seqMs ms", parMs * 10 < seqMs * 7)
    }

    /** FEAT-109 A4 — date et `discId` lus dans la même requête, gardés sur disque ; `etag` et listes inchangés. */
    @Test fun feat109DateAndDiscIdComeWithTheSameRequests() {
        val dated = mapOf("root" to listOf(FakeDrive.Item("a", "A.iso", created = "2026-12-31T10:00:00.500Z", discId = "ABC"),
            FakeDrive.Item("b", "B.iso", created = "pas une date"), FakeDrive.Item("c", "C.iso", md5 = null)))
        val d = drive(dated)
        val l = DriveTree(DriveBrowser(Token, d.api)::children).walk("root")
        assertEquals("3 fichiers, 2 par page : 2 requêtes, comme avant", 2, d.requests.get())
        assertEquals(listOf(DriveEntry("a", "A.iso", 10, "m-a", 1_798_711_200_500, "ABC"), DriveEntry("b", "B.iso", 10, "m-b"), DriveEntry("c", "C.iso", 10, null)), l.entries)
        assertEquals("aller-retour", l.entries, FolderListing.decode(l.encode()).entries)
        // liste gardée par la version précédente : 4 champs
        val old = "a\tDVD/A.iso\t10\tm-a\nb\tB.iso\t20\t\ncassée\tx\n"
        assertEquals(listOf(DriveEntry("a", "DVD/A.iso", 10, "m-a"), DriveEntry("b", "B.iso", 20, null)), FolderListing.decode(old).entries)
    }

    @Test fun cachedListingShownAtOnceAndRefreshedAfter60s() {
        val d = drive()
        var now = 1_000_000L
        val dir = tmp()
        fun listing() = CachedListing(DiskText(File(dir, "root.tsv")), { p -> DriveTree(DriveBrowser(Token, d.api)::children).walk("root", p) }, { now })
        val a = listing()
        assertNull("jamais lue : rien à montrer", a.peek())
        assertTrue(a.stale())
        val first = a.get()
        val req = d.requests.get()
        // 2e ouverture (même processus) : liste gardée, aucune requête
        assertEquals(first.media, a.get().media)
        assertEquals(1, a.fetches); assertEquals(req, d.requests.get())
        // redémarrage de l'appli : la dernière liste connue vient du disque, tout de suite, sans requête
        val b = listing()
        val cold = b.peek()
        assertNotNull(cold); assertTrue(b.fromDisk)
        assertEquals(first.isos, cold!!.isos); assertEquals(first.media, cold.media)
        assertEquals(req, d.requests.get())
        assertTrue("moins de 60 s : pas relue", !b.stale())
        // plus de 60 s : relue (SRT déposé entre-temps : visible)
        now += 61_000
        assertTrue(b.stale())
        val fresh = b.get()
        assertEquals(1, b.fetches)
        assertTrue(d.requests.get() > req)
        assertEquals(first.media, fresh.media)
    }

    @Test fun refreshFailureKeepsLastList() {
        val d = drive()
        val dir = tmp()
        val ok = CachedListing(DiskText(File(dir, "root.tsv")), { DriveTree(DriveBrowser(Token, d.api)::children).walk("root") })
        val first = ok.get()
        d.stop()                                                  // dossier injoignable
        val broken = CachedListing(DiskText(File(dir, "root.tsv")), { DriveTree(DriveBrowser(Token, d.api, connectAttempts = 1)::children).walk("root") })
        assertEquals(first.isos, broken.peek()!!.isos)
        try { broken.refresh(); fail("relecture en erreur attendue") } catch (e: DriveException) { assertEquals(DriveException.Kind.NETWORK, e.kind) }
        assertEquals("l'ancienne liste reste servie", first.isos, broken.peek()!!.isos)
    }

    /** Régression Tab S3 (APK 322) : expire() avec horloge epoch réelle ne doit pas déborder Long ni être annulé par peek(). */
    @Test fun expireWithRealEpochClockForcesRefreshEvenWithDiskCache() {
        val d = drive()
        val dir = tmp()
        val file = File(dir, "root.tsv")
        val a = CachedListing(DiskText(file), { p -> DriveTree(DriveBrowser(Token, d.api)::children).walk("root", p) })
        a.get()
        assertEquals(1, a.fetches)
        // Clic « Actualiser » sur une liste déjà en mémoire
        a.expire()
        assertTrue("expirée en mémoire -> stale() doit être vrai", a.stale())
        a.get()
        assertEquals(2, a.fetches)
        // Nouveau processus (cache disque récent < 60 s) + clic « Actualiser » immédiat avant peek()
        val b = CachedListing(DiskText(file), { p -> DriveTree(DriveBrowser(Token, d.api)::children).walk("root", p) })
        b.expire()
        assertNotNull("cache disque toujours affiché en attendant Drive", b.peek())
        assertTrue("expirée sur cache disque -> stale() doit rester vrai", b.stale())
        b.get()
        assertEquals(1, b.fetches)
    }

    /**
     * Correction 1 — serveur de jeton dont la 1re connexion reste sans réponse (file d'attente TCP pleine : le SYN est
     * ignoré, comme une adresse injoignable), puis qui répond : délai de connexion 4 s + 1 nouvel essai → jeton en ≤ 5 s ;
     * un seul essai → erreur réseau (l'ancien réglage, 15 s, aurait attendu 15 s).
     */
    @Test fun muteFirstConnectionFallsBackWithin5s() {
        val lo = (DriveBrowser.CONNECT_TIMEOUT_MS - 500).toLong()
        val hi = (DriveBrowser.CONNECT_TIMEOUT_MS + 1_000).toLong()
        val (ok, okMs) = tokenWithMuteFirstConnection(attempts = 2)
        assertTrue("jeton obtenu", ok)
        assertTrue("bascule en $okMs ms (≤ 5 s)", okMs in lo..hi)
        val (ok1, ms1) = tokenWithMuteFirstConnection(attempts = 1)
        assertTrue("un seul essai : échec réseau après $ms1 ms", !ok1 && ms1 in lo..hi)
    }

    private fun tokenWithMuteFirstConnection(attempts: Int): Pair<Boolean, Long> {
        val server = ServerSocket(0, 1, java.net.InetAddress.getByName("127.0.0.1"))
        val fillers = (1..8).mapNotNull { runCatching { Socket().apply { connect(server.localSocketAddress, 300) } }.getOrNull() }
        val probe = runCatching { Socket().apply { connect(server.localSocketAddress, 500) } }.getOrNull()
        assumeTrue("file d'attente TCP non saturable ici", probe == null)
        // à 3,6 s : la file se vide (le SYN du 1er essai, réémis à 1 s et 3 s, ne l'est plus avant 7 s : il reste sans
        // réponse jusqu'à son délai de 4 s) ; le nouvel essai se connecte aussitôt
        val serving = thread(isDaemon = true) {
            Thread.sleep((DriveBrowser.CONNECT_TIMEOUT_MS - 400).toLong())
            runCatching { server.soTimeout = 1_000; repeat(fillers.size) { server.accept().close() } }
            fillers.forEach { runCatching { it.close() } }
            runCatching {
                server.soTimeout = 6_000
                while (true) {
                    val s = server.accept()
                    s.soTimeout = 2_000
                    val inp = s.getInputStream().bufferedReader()
                    var len = 0
                    while (true) { val line = inp.readLine() ?: break; if (line.isEmpty()) break
                        if (line.startsWith("Content-Length:", true)) len = line.substringAfter(':').trim().toInt() }
                    if (len <= 0) { s.close(); continue }
                    repeat(len) { inp.read() }
                    val body = """{"access_token":"a","expires_in":3600}"""
                    s.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray())
                    s.close(); break
                }
            }
        }
        val t0 = System.nanoTime()
        val ok = runCatching {
            GoogleOAuth.refreshAccessToken("id", "", "rt", "http://127.0.0.1:${server.localPort}/token",
                connectTimeoutMs = DriveBrowser.CONNECT_TIMEOUT_MS, connectAttempts = attempts)
        }.isSuccess
        val ms = (System.nanoTime() - t0) / 1_000_000
        serving.join(8_000)
        server.close()
        return ok to ms
    }
}
