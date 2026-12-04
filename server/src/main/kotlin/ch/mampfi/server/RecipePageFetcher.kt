package ch.mampfi.server

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Semaphore
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetAddress
import java.net.Proxy
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.ExecutionException
import java.util.concurrent.TimeoutException
import java.util.concurrent.RejectedExecutionException

internal data class RecipePage(val html: String, val url: String)
internal fun interface RecipePageFetcher { suspend fun fetch(url: String): RecipePage }

internal fun recipeUri(url: String): URI {
    val uri = runCatching { URI(url) }.getOrElse { throw IllegalArgumentException("Ungültiger Rezept-Link") }
    require(uri.scheme.equals("https", true) && !uri.host.isNullOrBlank() && uri.rawUserInfo == null &&
        uri.port in setOf(-1, 443)) { "Bitte verwende einen öffentlichen HTTPS-Rezept-Link" }
    return uri
}

/** Fail closed for special-use ranges, including mapped IPv4 and IPv6 transition networks. */
internal fun isPublicRecipeAddress(address: InetAddress): Boolean {
    if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
        address.isSiteLocalAddress || address.isMulticastAddress) return false
    val b = address.address.map { it.toInt() and 255 }
    if (b.size == 4) {
        val (a, c, d) = b
        return !(a == 0 || a == 10 || a == 127 || a >= 224 ||
            (a == 100 && c in 64..127) || (a == 169 && c == 254) ||
            (a == 172 && c in 16..31) || (a == 192 && (c == 168 || c == 0 && d in setOf(0, 2) || c == 88 && d == 99)) ||
            (a == 198 && (c in 18..19 || c == 51 && d == 100)) || (a == 203 && c == 0 && d == 113))
    }
    // Only global unicast; reject special-use 2001::/23, documentation and 6to4.
    return b.size == 16 && b[0] in 0x20..0x3f &&
        !(b[0] == 0x20 && (b[1] == 1 && (b[2] < 2 || b[2] == 0x0d && b[3] == 0xb8) || b[1] == 2)) &&
        !(b[0] == 0x3f && b[1] == 0xff && b[2] < 0x10)
}

internal class PublicRecipeDns(private val delegate: Dns = Dns.SYSTEM) : Dns {
    override fun lookup(hostname: String): List<InetAddress> = delegate.lookup(hostname).also { addresses ->
        require(addresses.isNotEmpty() && addresses.all(::isPublicRecipeAddress)) {
            "Dieser Rezept-Link verweist nicht auf eine öffentliche Webseite"
        }
    }
}

/** System DNS may ignore interrupts. Keep its work bounded even when the OS resolver stalls. */
internal class DeadlineRecipeDns(private val delegate: Dns, private val deadline: Long) : Dns {
    override fun lookup(hostname: String): List<InetAddress> {
        val remaining = deadline - System.nanoTime()
        if (remaining <= 0) throw IOException("Zeitlimit bei der Namensauflösung")
        val future = try { workers.submit<List<InetAddress>> { delegate.lookup(hostname) } }
        catch (error: RejectedExecutionException) { throw IOException("Namensauflösung ist ausgelastet", error) }
        try { return future.get(remaining, TimeUnit.NANOSECONDS) }
        catch (error: TimeoutException) { throw IOException("Zeitlimit bei der Namensauflösung", error) }
        catch (error: ExecutionException) { throw IOException("Namensauflösung fehlgeschlagen", error.cause) }
        catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw IOException("Namensauflösung abgebrochen", error)
        } finally { future.cancel(true) }
    }

    private companion object {
        val workers = ThreadPoolExecutor(2, 2, 0, TimeUnit.MILLISECONDS, SynchronousQueue(), { task ->
            Thread(task, "mampfi-recipe-dns").apply { isDaemon = true }
        })
    }
}

/** This client uses the validated DNS result for the connection, preserving TLS/SNI. */
internal class SafeRecipePageFetcher(
    private val dns: Dns = Dns.SYSTEM,
    private val timeoutMillis: Long = 10_000,
    configureClient: OkHttpClient.Builder.() -> Unit = {},
) : RecipePageFetcher {
    private val slots = Semaphore(2)
    private val client = OkHttpClient.Builder()
        .dns(PublicRecipeDns(dns)).proxy(Proxy.NO_PROXY)
        .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.SECONDS).apply(configureClient).build()

    override suspend fun fetch(url: String): RecipePage {
        var uri = recipeUri(url)
        require(slots.tryAcquire()) { "Es werden bereits Rezepte geladen. Bitte versuche es gleich erneut." }
        try {
            return withContext(Dispatchers.IO) {
                val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMillis)
                repeat(6) { redirects ->
                    // OkHttp skips Dns for IP literals, so validate those explicitly as well.
                    val host = uri.toString().toHttpUrl().host
                    if (host.contains(':') || host.all { it.isDigit() || it == '.' }) {
                        require(isPublicRecipeAddress(InetAddress.getByName(host))) { "Keine öffentliche Rezeptseite" }
                    }
                    val remaining = deadline - System.nanoTime()
                    require(remaining > 0) { "Das Laden der Rezeptseite dauerte zu lange" }
                    val requestClient = client.newBuilder().dns(PublicRecipeDns(DeadlineRecipeDns(dns, deadline))).build()
                    val call = requestClient.newCall(Request.Builder().url(uri.toString())
                        .header("User-Agent", "Mampfi/1.0 (private recipe planner)").build())
                    call.timeout().timeout(remaining, TimeUnit.NANOSECONDS)
                    call.execute().use { response ->
                        if (response.code in setOf(301, 302, 303, 307, 308)) {
                            require(redirects < 5) { "Zu viele Weiterleitungen beim Laden des Rezepts" }
                            val location = response.header("Location") ?: error("Ungültige Weiterleitung")
                            uri = recipeUri(uri.resolve(location).toString())
                        } else {
                            require(response.isSuccessful) { "Rezeptseite konnte nicht geladen werden (${response.code})" }
                            val body = response.body ?: error("Leere Rezeptseite")
                            val type = body.contentType()
                            require(type == null || type.subtype in setOf("html", "xhtml+xml")) { "Der Link enthält keine HTML-Rezeptseite" }
                            require(body.contentLength() <= MAX_BYTES) { "Rezeptseite ist zu gross" }
                            val output = ByteArrayOutputStream()
                            body.byteStream().use { input ->
                                val buffer = ByteArray(8192)
                                while (true) {
                                    require(System.nanoTime() < deadline) { "Das Laden der Rezeptseite dauerte zu lange" }
                                    val count = input.read(buffer)
                                    if (count == -1) break
                                    require(output.size() + count <= MAX_BYTES) { "Rezeptseite ist zu gross" }
                                    output.write(buffer, 0, count)
                                }
                            }
                            return@withContext RecipePage(output.toString(type?.charset(Charsets.UTF_8) ?: Charsets.UTF_8), uri.toString())
                        }
                    }
                }
                error("Rezeptseite konnte nicht geladen werden")
            }
        } finally { slots.release() }
    }

    private companion object { const val MAX_BYTES = 3_000_000 }
}
