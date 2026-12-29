package space.opsio.kidszone

import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.security.KeyStore
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.TrustManagerFactory
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import org.junit.Assert.*
import org.junit.Test

class SyncTest {
    @Test fun liveSyncCombinesBurstsAndKeepsChangesDuringUpload() = runBlocking {
        val requests = Channel<Unit>(Channel.CONFLATED)
        val sent = Channel<Int>(Channel.UNLIMITED)
        repeat(10) { requests.trySend(Unit) }
        var count = 0
        val worker = launch {
            requests.processSyncRequests {
                if (++count == 1) repeat(5) { requests.trySend(Unit) }
                sent.send(count)
            }
        }
        try {
            withTimeout(5000) {
                assertEquals(1, sent.receive())
                assertEquals(2, sent.receive())
            }
            requests.close()
            worker.join()
            assertEquals(2, count)
        } finally {
            worker.cancel()
        }
    }

    @Test fun anAddressIsAlwaysHttps() {
        assertEquals("https://sync.example.com", serverAddress(" sync.example.com "))
        assertEquals("https://sync.example.com:8443", serverAddress("https://Sync.Example.com:8443/"))
        for (wrong in listOf("", "http://sync.example.com", "ftp://sync.example.com", "https://", "sync example", "https://user:pass@example.com",
            "https://example.com/path", "https://example.com?x=1", "https://example.com:99999")) assertNull(wrong, serverAddress(wrong))
    }

    private fun event(seq: Long, data: String = "{}") = Event("id $seq", "error", null, "2026-12-28", "{}", data, seq = seq)

    @Test fun aBatchStaysUnderTheServersLimit() {
        val small = (1L..600L).map { event(it) }
        assertEquals(small.take(500), small.fitting())
        val large = (1L..10L).map { event(it, "é".repeat(100_000)) }
        assertEquals(listOf(1L, 2L), large.fitting().map { it.seq })
        val huge = listOf(event(1, "x".repeat(900_000)), event(2))
        assertEquals("one event always goes, or it would block the rest", listOf(1L), huge.fitting().map { it.seq })
    }

    /** A real HTTPS server on this machine with a certificate made for the test. */
    private fun https(trusted: Boolean, name: String = "localhost", block: (String, MutableList<String>) -> Unit) {
        val file = File.createTempFile("server", ".p12").apply { delete() }
        val tool = ProcessBuilder(System.getProperty("java.home")!! + "/bin/keytool", "-genkeypair", "-keystore", file.path, "-storetype", "PKCS12",
            "-storepass", "changeit", "-keyalg", "RSA", "-alias", "a", "-dname", "CN=$name", "-ext", "SAN=dns:$name").redirectErrorStream(true).start()
        val output = tool.inputStream.readBytes().decodeToString()
        assertEquals(output, 0, tool.waitFor())
        val keys = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, "changeit".toCharArray()) } }
        file.delete()
        val managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply { init(keys, "changeit".toCharArray()) }
        val trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(KeyStore.getInstance("PKCS12").apply { load(null); setCertificateEntry("a", keys.getCertificate("a")) })
        }
        val seen = java.util.Collections.synchronizedList(mutableListOf<String>())
        val server = SSLContext.getInstance("TLS").apply { init(managers.keyManagers, null, null) }
            .serverSocketFactory.createServerSocket(0, 5, InetAddress.getByName("localhost"))
        val answering = thread(start = false) {
            while (!server.isClosed) try {
                server.accept().use { socket ->
                    val input = socket.getInputStream()
                    fun line() = buildString { while (true) { val byte = input.read(); if (byte < 0 || byte == 10) break; append(byte.toChar()) } }.trim()
                    val (method, path) = line().split(" ")
                    val headers = generateSequence { line().ifEmpty { null } }.associate { it.substringBefore(":").lowercase() to it.substringAfter(": ") }
                    val body = input.readNBytes(headers.getValue("content-length").toInt()).decodeToString()
                    seen += "$method $path ${headers["authorization"]} $body"
                    val (status, text) = when (path) {
                        "/ok" -> "200 OK" to """{"stored":1}"""
                        "/moved" -> "302 Found\r\nLocation: /ok" to ""
                        "/large" -> "200 OK" to "x".repeat(200_000)
                        else -> "401 Unauthorized" to "{}"
                    }
                    socket.getOutputStream().write("HTTP/1.1 $status\r\nConnection: close\r\nContent-Length: ${text.length}\r\n\r\n$text".toByteArray())
                }
            } catch (_: IOException) {
                // The client gave up on purpose, or the test is over.
            }
        }
        val before = HttpsURLConnection.getDefaultSSLSocketFactory()
        try {
            if (trusted) HttpsURLConnection.setDefaultSSLSocketFactory(SSLContext.getInstance("TLS").apply { init(null, trust.trustManagers, null) }.socketFactory)
            answering.start()
            block("https://localhost:${server.localPort}", seen)
        } finally {
            HttpsURLConnection.setDefaultSSLSocketFactory(before)
            server.close()
            answering.join()
        }
    }

    @Test fun postsJsonWithTheTokenOverHttps() = https(trusted = true) { address, seen ->
        assertEquals(Answer(200, "{\"stored\":1}"), post("$address/ok", "secret", "{\"name\":\"Zoë\"}"))
        assertEquals(Answer(401, ""), post("$address/other", null, "{}"))
        assertEquals(listOf("POST /ok Bearer secret {\"name\":\"Zoë\"}", "POST /other null {}"), seen)
    }

    @Test fun aRedirectIsNotFollowed() = https(trusted = true) { address, seen ->
        assertEquals(302, post("$address/moved", "secret", "{}").status)
        assertEquals(1, seen.size)
    }

    @Test fun anUnexpectedlyLargeAnswerIsCutOff() = https(trusted = true) { address, _ ->
        assertTrue(post("$address/large", null, "{}").text.length <= 65_536)
    }

    @Test fun nothingIsSentToAServerThatCannotProveWhoItIs() {
        https(trusted = false) { address, seen ->
            assertThrows(SSLException::class.java) { post("$address/ok", "secret", "{}") }
            assertEquals(emptyList<String>(), seen)
        }
        https(trusted = true, name = "other.example.com") { address, seen ->
            assertThrows(SSLException::class.java) { post("$address/ok", "secret", "{}") }
            assertEquals(emptyList<String>(), seen)
        }
    }

    @Test fun plainHttpIsRefusedBeforeConnecting() {
        assertThrows(IllegalArgumentException::class.java) { post("http://localhost:1/ok", "secret", "{}") }
    }
}
