package ch.mampfi.server

import kotlinx.coroutines.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import java.net.InetAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.*

class RecipePageFetcherTest {
    private fun ip(text: String) = InetAddress.getByName(text)
    private fun fetcher(respond: (Request) -> Response) = SafeRecipePageFetcher(configureClient = {
        addInterceptor { chain -> respond(chain.request()) }
    })
    private fun response(request: Request, code: Int = 200, location: String? = null, body: ResponseBody = "<html></html>".toResponseBody("text/html".toMediaType())) =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("test").code(code).body(body)
            .apply { if (location != null) header("Location", location) }.build()

    @Test fun `rejects private special and mapped addresses`() {
        listOf("0.0.0.0", "10.0.0.1", "127.0.0.1", "100.64.0.1", "169.254.169.254", "172.16.0.1", "192.168.1.1",
            "192.0.2.1", "198.18.0.1", "198.51.100.1", "203.0.113.1", "224.0.0.1", "240.0.0.1",
            "::", "::1", "fc00::1", "fe80::1", "::ffff:127.0.0.1", "2001:db8::1", "2002:7f00:1::", "3fff::1").forEach {
            assertFalse(isPublicRecipeAddress(ip(it)), it)
        }
        listOf("1.1.1.1", "8.8.8.8", "2606:4700:4700::1111", "2001:4860:4860::8888").forEach {
            assertTrue(isPublicRecipeAddress(ip(it)), it)
        }
    }

    @Test fun `DNS rejects mixed answers and checks changed answers on every lookup`() {
        val mixed = PublicRecipeDns(object : Dns { override fun lookup(hostname: String) = listOf(ip("1.1.1.1"), ip("10.0.0.1")) })
        assertFailsWith<IllegalArgumentException> { mixed.lookup("example.com") }
        var lookups = 0
        val changing = PublicRecipeDns(object : Dns { override fun lookup(hostname: String) = listOf(ip(if (lookups++ == 0) "1.1.1.1" else "127.0.0.1")) })
        assertEquals(listOf(ip("1.1.1.1")), changing.lookup("example.com"))
        assertFailsWith<IllegalArgumentException> { changing.lookup("example.com") }
    }

    @Test fun `rejects credentials insecure URLs and unusual ports before sending`() = runBlocking<Unit> {
        val fetcher = fetcher { error("Must not send") }
        for (url in listOf("http://example.com", "https://user:pass@example.com", "https://example.com:8080", "not a url",
            "https://127.0.0.1", "https://[::1]", "https://[::ffff:127.0.0.1]")) {
            assertFailsWith<IllegalArgumentException>(url) { fetcher.fetch(url) }
        }
    }

    @Test fun `follows public cross-host relative and shared-link redirects`() = runBlocking<Unit> {
        val seen = mutableListOf<String>()
        val fetcher = fetcher { request ->
            seen += request.url.toString()
            when (seen.size) {
                1 -> response(request, 302, "https://app.kptncook.com/recipe")
                2 -> response(request, 301, "/recipe/final")
                else -> response(request)
            }
        }
        val result = fetcher.fetch("https://share.kptncook.com/share")
        assertEquals("https://app.kptncook.com/recipe/final", result.url)
        assertEquals(3, seen.size)
    }

    @Test fun `blocks unsafe redirect before another request`() = runBlocking<Unit> {
        for (target in listOf("https://192.168.1.1", "https://[::1]", "http://example.com", "https://example.com:8443", "https://user@example.com")) {
            var requests = 0
            val fetcher = fetcher { request -> requests++; response(request, 302, target) }
            assertFailsWith<IllegalArgumentException>(target) { fetcher.fetch("https://example.com") }
            assertEquals(1, requests)
        }
    }

    @Test fun `limits redirect chains and rejects non HTML and failed responses`() = runBlocking<Unit> {
        var requests = 0
        assertFailsWith<IllegalArgumentException> {
            fetcher { requests++; response(it, 302, "/again") }.fetch("https://example.com")
        }
        assertEquals(6, requests)
        assertFailsWith<IllegalArgumentException> {
            fetcher { response(it, body = "image".toResponseBody("image/png".toMediaType())) }.fetch("https://example.com")
        }
        assertFailsWith<IllegalArgumentException> { fetcher { response(it, 404) }.fetch("https://example.com") }
    }

    @Test fun `bounds streamed bodies with unknown content length`() = runBlocking<Unit> {
        val body = object : ResponseBody() {
            override fun contentType() = "text/html".toMediaType()
            override fun contentLength() = -1L
            override fun source(): BufferedSource = Buffer().write(ByteArray(3_000_001))
        }
        assertFailsWith<IllegalArgumentException> { fetcher { response(it, body = body) }.fetch("https://example.com") }
    }

    @Test fun `rejects third concurrent import and releases slots after requests finish`() = runBlocking<Unit> {
        val entered = CountDownLatch(2)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val fetcher = fetcher { request ->
            if (calls.incrementAndGet() <= 2) { entered.countDown(); check(release.await(5, TimeUnit.SECONDS)) }
            response(request)
        }
        val first = async(Dispatchers.IO) { fetcher.fetch("https://example.com/one") }
        val second = async(Dispatchers.IO) { fetcher.fetch("https://example.com/two") }
        try {
            assertTrue(withContext(Dispatchers.IO) { entered.await(5, TimeUnit.SECONDS) })
            assertFailsWith<IllegalArgumentException> { fetcher.fetch("https://example.com/three") }
        } finally { release.countDown() }
        first.await(); second.await()
        assertEquals("<html></html>", fetcher.fetch("https://example.com/four").html)
    }
}
