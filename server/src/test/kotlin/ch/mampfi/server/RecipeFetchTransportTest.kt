package ch.mampfi.server

import kotlinx.coroutines.runBlocking
import okhttp3.Dns
import okhttp3.Protocol
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import okio.Buffer
import okio.GzipSink
import okio.buffer
import java.io.IOException
import java.net.*
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import kotlin.test.*

/** Real TLS/HTTP tests. Only this test socket factory maps a validated public IP to a local fixture server. */
class RecipeFetchTransportTest {
    private val certificate = HeldCertificate.Builder().addSubjectAlternativeName("recipe.example").build()
    private val serverCertificates = HandshakeCertificates.Builder().heldCertificate(certificate).build()
    private val clientCertificates = HandshakeCertificates.Builder().addTrustedCertificate(certificate.certificate).build()

    private class TestSockets(private val fixturePort: Int) : SocketFactory() {
        val destinations = mutableListOf<InetSocketAddress>()
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                destinations += endpoint as InetSocketAddress
                super.connect(InetSocketAddress(InetAddress.getLoopbackAddress(), fixturePort), timeout)
            }
        }
        override fun createSocket(host: String, port: Int): Socket = error("Unused")
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = error("Unused")
        override fun createSocket(host: InetAddress, port: Int): Socket = error("Unused")
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = error("Unused")
    }

    private fun withServer(test: (MockWebServer, TestSockets) -> Unit) {
        MockWebServer().use { server ->
            server.protocols = listOf(Protocol.HTTP_1_1)
            server.useHttps(serverCertificates.sslSocketFactory(), false)
            server.start()
            test(server, TestSockets(server.port))
        }
    }

    private fun client(sockets: TestSockets, dns: Dns, timeout: Long = 10_000) = SafeRecipePageFetcher(dns, timeout) {
        protocols(listOf(Protocol.HTTP_1_1))
        socketFactory(sockets)
        sslSocketFactory(clientCertificates.sslSocketFactory(), clientCertificates.trustManager)
    }
    private fun dns(address: String) = object : Dns {
        override fun lookup(hostname: String) = listOf(InetAddress.getByName(address))
    }

    @Test fun `HTTP connects to the exact validated DNS answer with hostname verification`() = withServer { server, sockets ->
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<h1>Recipe</h1>"))
        var lookups = 0
        val dns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                lookups++
                // A second lookup would be a DNS rebinding attack.
                return listOf(InetAddress.getByName(if (lookups == 1) "1.1.1.1" else "127.0.0.1"))
            }
        }
        val page = runBlocking { client(sockets, dns).fetch("https://recipe.example/recipe") }
        assertEquals("<h1>Recipe</h1>", page.html)
        assertEquals(1, lookups)
        assertEquals("1.1.1.1", sockets.destinations.single().address.hostAddress)
        assertEquals("recipe.example", server.takeRequest().getHeader("Host"))
    }

    @Test fun `private DNS answers never reach a socket`() = withServer { _, sockets ->
        assertFailsWith<IllegalArgumentException> {
            runBlocking { client(sockets, dns("192.168.1.1")).fetch("https://recipe.example/") }
        }
        assertTrue(sockets.destinations.isEmpty())
    }

    @Test fun `TLS still rejects a certificate for a different hostname`() = withServer { _, sockets ->
        assertFailsWith<javax.net.ssl.SSLPeerUnverifiedException> {
            runBlocking { client(sockets, dns("1.1.1.1")).fetch("https://other.example/") }
        }
    }

    @Test fun `redirect DNS is validated before connecting to another host`() = withServer { server, sockets ->
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://internal.example/"))
        val dns = object : Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getByName(
                if (hostname == "recipe.example") "1.1.1.1" else "10.0.0.1"))
        }
        assertFailsWith<IllegalArgumentException> {
            runBlocking { client(sockets, dns).fetch("https://recipe.example/") }
        }
        assertEquals(1, sockets.destinations.size)
        assertEquals(1, server.requestCount)
    }

    @Test fun `DNS lookup respects the same import deadline`() {
        val slowDns = object : Dns {
            override fun lookup(hostname: String): List<InetAddress> {
                Thread.sleep(2_000)
                return listOf(InetAddress.getByName("1.1.1.1"))
            }
        }
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(50)
        assertFailsWith<IOException> { DeadlineRecipeDns(slowDns, deadline).lookup("example.com") }
        assertTrue(System.nanoTime() - deadline < TimeUnit.SECONDS.toNanos(1))
    }

    @Test fun `gzip page limit applies to decompressed bytes`() = withServer { server, sockets ->
        val compressed = Buffer()
        GzipSink(compressed).buffer().use { it.write(ByteArray(3_000_001) { 65 }) }
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setHeader("Content-Encoding", "gzip")
            .setChunkedBody(compressed, 1024))
        assertFailsWith<IllegalArgumentException> {
            runBlocking { client(sockets, dns("1.1.1.1")).fetch("https://recipe.example/") }
        }
    }

    @Test fun `slow response is cancelled by the import deadline`() = withServer { server, sockets ->
        server.enqueue(MockResponse().setHeader("Content-Type", "text/html").setBody("<html></html>").setBodyDelay(2, TimeUnit.SECONDS))
        assertFailsWith<IOException> {
            runBlocking { client(sockets, dns("1.1.1.1"), timeout = 500).fetch("https://recipe.example/") }
        }
    }
}
