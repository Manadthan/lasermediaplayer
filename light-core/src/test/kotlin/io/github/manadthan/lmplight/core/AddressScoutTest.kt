package io.github.manadthan.lmplight.core

import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import java.security.KeyStore
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** FEAT-054 A1 à A3 — adresses muettes, relais et diagnostic, sur un vrai serveur HTTPS local et un faux réseau. */
class AddressScoutTest {
    private val v6 = (1..8).map { InetAddress.getByName("2001:db8::$it") }
    private val v4 = (1..8).map { InetAddress.getByName("192.0.2.$it") }
    private val log = CopyOnWriteArrayList<String>()
    private val tried = CopyOnWriteArrayList<InetAddress>()
    private var net = "maison"
    private val dir = File.createTempFile("scout", "").apply { delete(); mkdirs() }
    private val ssl: SSLContext by lazy { selfSigned() }
    private val payload = ByteArray(3_000_000) { (it * 31 + it / 977).toByte() }
    private val server: HttpsServer by lazy {
        HttpsServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0).apply {
            httpsConfigurator = HttpsConfigurator(ssl)
            executor = Executors.newCachedThreadPool { Thread(it).apply { isDaemon = true } }
            createContext("/") { x -> x.sendResponseHeaders(200, payload.size.toLong()); runCatching { x.responseBody.use { it.write(payload) } } }
            start()
        }
    }

    @After fun stop() { server.stop(0); dir.deleteRecursively() }

    private fun selfSigned(): SSLContext {
        val f = File(dir, "k.p12")
        val tool = File(System.getProperty("java.home"), "bin/keytool").path
        val p = ProcessBuilder(tool, "-genkeypair", "-alias", "t", "-keyalg", "RSA", "-dname", "CN=localhost", "-ext", "san=dns:localhost",
            "-storetype", "PKCS12", "-keystore", f.path, "-storepass", "secret").redirectErrorStream(true).start()
        val text = p.inputStream.readBytes().decodeToString()
        assertEquals(text, 0, p.waitFor())
        val ks = KeyStore.getInstance("PKCS12").apply { f.inputStream().use { load(it, "secret".toCharArray()) } }
        val km = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(ks, "secret".toCharArray()) }
        val tm = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(ks) }
        return SSLContext.getInstance("TLS").apply { init(km.keyManagers, tm.trustManagers, null) }
    }

    /** Faux réseau : [answers] dit si l'adresse répond ; une adresse muette épuise le délai. */
    private fun scout(addresses: List<InetAddress>, latencyMs: Long = 20, answers: (InetAddress) -> Boolean) = AddressScout(
        log = { log += it }, allowed = { h, _ -> h == "localhost" }, resolve = { addresses }, network = { net },
        connect = { a, port, timeout ->
            tried += a
            if (!answers(a)) { Thread.sleep(timeout.toLong()); throw SocketTimeoutException("muette") }
            Thread.sleep(latencyMs)
            Socket(InetAddress.getByName("127.0.0.1"), port)
        })

    private fun get(s: AddressScout, trust: Boolean = true): ByteArray {
        val c = s.open(URL("https://localhost:${server.address.port}/")) as HttpsURLConnection
        if (trust) c.sslSocketFactory = ssl.socketFactory
        c.connectTimeout = 2_000; c.readTimeout = 5_000
        return try { c.inputStream.use { it.readBytes() } } finally { c.disconnect() }
    }

    @Test fun eightSilentAddressesCostLessThanThreeSeconds() {
        server; val s = scout(v6 + v4) { it !is Inet6Address }
        val t = System.nanoTime()
        assertArrayEquals(payload, get(s))
        val ms = (System.nanoTime() - t) / 1_000_000
        assertTrue("$ms ms", ms < 3_000)
        assertTrue("IPv6 : deux adresses sondées au plus", tried.count { it is Inet6Address } <= 2)
        assertEquals("$log", 1, log.size)
        assertTrue(log[0], log[0].matches(Regex("Réseau adresses localhost IPv6=8 IPv4=8 retenu=IPv4 \\(relais, réponse en \\d+ ms\\) sans_réponse=2 en \\d+ ms")))
    }

    @Test fun parallelReadsShareOneProbe() {
        val s = scout(v6 + v4) { it !is Inet6Address }
        server
        val pool = Executors.newFixedThreadPool(6)
        (1..12).map { pool.submit<ByteArray> { get(s) } }.forEach { assertArrayEquals(payload, it.get()) }
        pool.shutdown()
        assertEquals(1, log.size)
        assertEquals(2, tried.count { it is Inet6Address })
    }

    @Test fun workingNetworksAreLeftAlone() {
        server
        for ((name, list) in listOf("IPv4" to v4, "IPv6" to v6)) {      // une seule famille : aucun essai en plus
            tried.clear(); log.clear()
            assertArrayEquals(payload, get(scout(list) { true }))
            assertTrue(tried.isEmpty())
            assertTrue("$log", log.single().contains("retenu=$name "))
        }
        log.clear()
        val s = scout(v6 + v4) { true }
        assertTrue(s.relayAddresses("localhost", server.address.port).isEmpty())
        assertTrue("$log", log.single().contains("retenu=IPv6 "))
    }

    /** IPv6 seulement plus lent qu'IPv4 : il n'est pas déclaré muet. */
    @Test fun slowerIpv6IsKept() {
        val s = AddressScout(log = { log += it }, allowed = { _, _ -> true }, resolve = { v6 + v4 }, network = { net },
            connect = { a, _, _ -> Thread.sleep(if (a is Inet6Address) 180 else 60); Socket() })
        assertTrue(s.relayAddresses("localhost", 443).isEmpty())
    }

    @Test fun ipv6RefusedAtOnceStillWaitsForIpv4() {
        val s = AddressScout(log = { log += it }, allowed = { _, _ -> true }, resolve = { v6 + v4 }, network = { net },
            connect = { a, _, _ -> if (a is Inet6Address) throw ConnectException("pas de route"); Thread.sleep(150); Socket() })
        assertEquals(8, s.relayAddresses("localhost", 443).size)
    }

    /** Wi-Fi qui se réveille : IPv4 répond après le délai d'IPv6, le relais est quand même choisi. */
    @Test fun slowFirstIpv4IsStillFound() {
        val s = scout(v6 + v4, latencyMs = 1_500) { it !is Inet6Address }
        assertEquals(8, s.relayAddresses("localhost", server.address.port).size)
    }

    @Test fun nothingAnswersIsBoundedAndNotRemembered() {
        val s = scout(v6 + v4) { false }
        val t = System.nanoTime()
        assertTrue(s.relayAddresses("localhost", 443).isEmpty())
        assertTrue((System.nanoTime() - t) / 1_000_000 < 3_000)
        s.relayAddresses("localhost", 443); assertEquals(2, log.size)
    }

    @Test fun noNetworkFailsAtOnceAndIsNotRemembered() {
        val calls = AtomicInteger()
        val s = AddressScout(log = { log += it }, allowed = { _, _ -> true }, network = { net },
            resolve = { if (calls.incrementAndGet() == 1) throw UnknownHostException(it) else v6 + v4 },
            connect = { a, _, t -> if (a is Inet6Address) { Thread.sleep(t.toLong()); throw IOException() }; Socket() })
        val t = System.nanoTime()
        assertTrue(s.relayAddresses("localhost", 443).isEmpty())
        assertTrue((System.nanoTime() - t) / 1_000_000 < 200)
        assertFalse("le réseau est revenu", s.relayAddresses("localhost", 443).isEmpty())
    }

    @Test fun networkChangeProbesAgain() {
        var dead = true
        val s = scout(v6 + v4) { it !is Inet6Address || !dead }
        assertFalse(s.relayAddresses("localhost", server.address.port).isEmpty())
        assertFalse(s.relayAddresses("localhost", server.address.port).isEmpty()); assertEquals(1, log.size)
        dead = false; net = "ailleurs"
        assertTrue(s.relayAddresses("localhost", server.address.port).isEmpty()); assertEquals(2, log.size)
    }

    /** Le relais ne touche pas au chiffrement : un certificat inconnu est refusé comme en direct. */
    @Test fun certificateIsStillChecked() {
        server; val s = scout(v6 + v4) { it !is Inet6Address }
        try { get(s, trust = false); fail("certificat accepté") } catch (e: SSLException) { /* attendu */ }
    }

    @Test fun relayRefusesOtherServers() {
        val s = scout(v6 + v4) { it !is Inet6Address }
        for (target in listOf("CONNECT example.org:443", "GET http://localhost/")) Socket("127.0.0.1", s.relayPort()).use {
            it.soTimeout = 3_000
            it.getOutputStream().write("$target HTTP/1.1\r\n\r\n".toByteArray())
            assertTrue(it.getInputStream().readBytes().decodeToString().startsWith("HTTP/1.1 403"))
        }
        assertTrue(AddressScout.isGoogle("www.googleapis.com", 443))
        assertFalse(AddressScout.isGoogle("www.googleapis.com", 80))
        assertFalse(AddressScout.isGoogle("evilgoogleapis.com", 443))
    }

    /** Saut pendant la lecture : la connexion coupée ne laisse ni blocage ni lecture suivante en échec. */
    @Test fun cancelledReadDoesNotBreakTheNext() {
        server; val s = scout(v6 + v4) { it !is Inet6Address }
        repeat(5) {
            val c = s.open(URL("https://localhost:${server.address.port}/")) as HttpsURLConnection
            c.sslSocketFactory = ssl.socketFactory
            c.inputStream.read(ByteArray(1_000)); c.disconnect()
        }
        assertArrayEquals(payload, get(s))
    }

    @Test fun relayFailureIsForgotten() {
        var up = true
        val s = scout(v6 + v4.take(1)) { up && it !is Inet6Address }
        server
        assertArrayEquals(payload, get(s))
        up = false
        try { get(s); fail() } catch (e: IOException) { /* attendu */ }
        up = true
        assertArrayEquals(payload, get(s))
        assertEquals("nouvelle sonde après l'échec : $log", 2, log.size)
    }
}
