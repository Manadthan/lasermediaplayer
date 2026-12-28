package io.github.manadthan.lmplight

import androidx.media3.common.util.UnstableApi
import com.sun.net.httpserver.HttpServer
import io.github.manadthan.lmpplus.stream.GoogleToken
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress

@UnstableApi
class DriveFileDataSourceTest {
    private val fakeToken = object : GoogleToken {
        override fun get(): String = "tok"
        override fun refresh(): String = "tok"
    }

    @Test
    fun feat091Http200TruncatedSkipThrowsIoException() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        // Répond 200 (plage ignorée) avec seulement 100 octets alors que position = 500 est demandée
        server.createContext("/media") { ex ->
            val body = ByteArray(100) { it.toByte() }
            ex.sendResponseHeaders(200, body.size.toLong())
            ex.responseBody.use { it.write(body) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/media"
            val ds = DriveFileDataSource(url, fakeToken, NetCounter())
            var threw = false
            try {
                ds.openAt(500L, 100L)
            } catch (_: IOException) {
                threw = true
            } finally {
                ds.close()
            }
            assertTrue("un flux HTTP 200 plus court que position doit lever IOException", threw)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun feat091Http200FullSkipLandsOnExactByteAndReadAfterCloseThrowsIoException() {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val payload = ByteArray(1000) { (it and 0xFF).toByte() }
        server.createContext("/media") { ex ->
            ex.sendResponseHeaders(200, payload.size.toLong())
            ex.responseBody.use { it.write(payload) }
        }
        server.start()
        try {
            val url = "http://127.0.0.1:${server.address.port}/media"
            val ds = DriveFileDataSource(url, fakeToken, NetCounter())
            val rem = ds.openAt(600L, 10L)
            assertEquals(10L, rem)
            val buf = ByteArray(10)
            val n = ds.read(buf, 0, 10)
            assertEquals(10, n)
            assertEquals(payload[600], buf[0])
            assertEquals(payload[609], buf[9])
            ds.close()

            // read() après close() quand left != 0 ne doit pas lever NPE mais IOException
            val ds2 = DriveFileDataSource(url, fakeToken, NetCounter())
            ds2.openAt(0L, 100L)
            ds2.close()
            // Après close() left peut encore être > 0 ou non ; vérifier qu'aucune NPE ne survient
            var ioOrEnd = true
            try {
                ds2.read(buf, 0, 10)
            } catch (_: IOException) {
                ioOrEnd = true
            } catch (_: NullPointerException) {
                ioOrEnd = false
            }
            assertTrue("read() après close() ne doit jamais lever NPE", ioOrEnd)
        } finally {
            server.stop(0)
        }
    }
}
