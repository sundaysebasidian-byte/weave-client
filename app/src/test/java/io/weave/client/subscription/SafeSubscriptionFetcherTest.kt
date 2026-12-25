package io.weave.client.subscription

import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import javax.net.SocketFactory
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import kotlinx.coroutines.runBlocking

class SafeSubscriptionFetcherTest {
    private val dns: (String) -> Array<InetAddress> = { arrayOf(InetAddress.getByName("1.1.1.1")) }

    @Test fun `Meta identity is sent on main and provider requests including redirects`() = runBlocking<Unit> {
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request().also { requests += it }
            response(request, if (requests.size == 1) 302 else 200, "proxies: []", "/final")
        }.build()
        val fetcher = SafeSubscriptionFetcher(resolver = dns, client = client)
        assertEquals("https://example.test/final", fetcher.fetch("https://example.test/main").finalUri.toString())
        fetcher.fetch("https://example.test/provider?group=all", adaptMainSubscription = false)
        assertEquals(3, requests.size)
        requests.forEach { assertEquals(SubscriptionClientIdentity.USER_AGENT, it.header("User-Agent")) }
        assertEquals("group=all", requests.last().url.encodedQuery)
    }

    @Test fun queryOnlyRedirectsKeepEscapedPathsAndReplaceTheWholeQuery() = runBlocking<Unit> {
        val requests = mutableListOf<Request>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val request = chain.request().also { requests += it }
            response(request, if (requests.size == 1) 307 else 200, "proxies: []", "?next=a%2Fb+z&next=x")
        }.build()
        val result = SafeSubscriptionFetcher(resolver = dns, client = client)
            .fetch("https://example.test/profile/a%2Fb?old=1")
        assertEquals("https://example.test/profile/a%2Fb?next=a%2Fb+z&next=x", result.finalUri.toString())
        assertEquals(result.finalUri.toString(), requests.last().url.toString())
        assertEquals(2, requests.size)
    }

    @Test fun `unsafe redirects never open the destination`() = runBlocking<Unit> {
        for (target in listOf("http://127.0.0.1/private", "https://[64:ff9b::7f00:1]/", "https://2130706433/", "https://198.18.0.1/")) {
            var opened = 0
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                opened++
                response(chain.request(), 302, "", target)
            }.build()
            assertThrowsSuspending(target, SubscriptionImportException::class.java) {
                SafeSubscriptionFetcher(resolver = dns, client = client).fetch("https://example.test/main")
            }
            assertEquals(1, opened)
        }
    }

    @Test fun `resolved private addresses never reach socket connect`() = runBlocking<Unit> {
        val sockets = RecordingSockets()
        val client = OkHttpClient.Builder().socketFactory(sockets).retryOnConnectionFailure(false).build()
        val fetcher = SafeSubscriptionFetcher(resolver = { arrayOf(InetAddress.getByName("127.0.0.1")) }, client = client)
        assertThrowsSuspending(SubscriptionImportException::class.java) { fetcher.fetch("https://fixture.invalid/") }
        assertTrue(sockets.attempts.isEmpty())
    }

    @Test fun `connect uses the exact validated answer without a second lookup`() = runBlocking<Unit> {
        var lookups = 0
        val sockets = RecordingSockets()
        val client = OkHttpClient.Builder().socketFactory(sockets).retryOnConnectionFailure(false).build()
        val fetcher = SafeSubscriptionFetcher(resolver = {
            lookups++
            arrayOf(InetAddress.getByName(if (lookups == 1) "8.8.8.8" else "127.0.0.1"))
        }, client = client)
        assertThrowsSuspending(SubscriptionImportException::class.java) { fetcher.fetch("https://fixture.invalid/") }
        assertEquals(1, lookups)
        assertEquals(listOf("8.8.8.8"), sockets.attempts.map { it.address.hostAddress })
    }

    @Test fun `response limit and invalid UTF8 fail without exposing tokens`() = runBlocking<Unit> {
        for (body in listOf(byteArrayOf(0xff.toByte()), ByteArray(65))) {
            val client = OkHttpClient.Builder().addInterceptor { chain ->
                response(chain.request(), 200, body.toResponseBody())
            }.build()
            val error = assertThrowsSuspending(SubscriptionImportException::class.java) {
                SafeSubscriptionFetcher(maxBytes = 64, client = client).fetch("https://fixture.invalid/?secret=private-token")
            }
            assertFalse(error.message.orEmpty().contains("private-token"))
        }
    }

    @Test fun routerDnsOnRedirectAndProviderKeepsTheHostnameAndPinnedAnswer() = runBlocking<Unit> {
        val sockets = RecordingSockets()
        val names = mutableListOf<String>()
        val client = OkHttpClient.Builder().socketFactory(sockets).retryOnConnectionFailure(false)
            .addInterceptor { chain ->
                val request = chain.request()
                if (request.url.host == "example.com") response(request, 302, "", "https://redirect.example.com/sub")
                else chain.proceed(request)
            }.build()
        val dns = SubscriptionDNSResolver({ false }, { error("Unexpected core lookup") }) {
            names += it
            arrayOf(InetAddress.getByName("198.19.0.2"))
        }
        val fetcher = SafeSubscriptionFetcher(resolver = dns::resolve, client = client)
        assertThrowsSuspending(SubscriptionImportException::class.java) { fetcher.fetch("https://example.com/sub") }
        assertThrowsSuspending(SubscriptionImportException::class.java) {
            fetcher.fetch("https://provider.example.com/nodes", adaptMainSubscription = false)
        }
        assertEquals(listOf("redirect.example.com", "provider.example.com"), names)
        assertEquals(listOf("198.19.0.2", "198.19.0.2"), sockets.attempts.map { it.address.hostAddress })
    }

    private fun response(request: Request, status: Int, text: String, location: String? = null): Response =
        response(request, status, text.toResponseBody(), location)

    private fun response(request: Request, status: Int, body: ResponseBody, location: String? = null): Response =
        Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(status).message("fixture").body(body)
            .apply { location?.let { header("Location", it) } }.build()

    internal class RecordingSockets(private val routerPort: Int? = null) : SocketFactory() {
        val attempts = mutableListOf<InetSocketAddress>()
        override fun createSocket(): Socket = object : Socket() {
            override fun connect(endpoint: SocketAddress, timeout: Int) {
                val target = endpoint as InetSocketAddress
                synchronized(attempts) { attempts += target }
                if (routerPort == null) throw IOException("Offline fixture refuses before connecting")
                // Only the fixture router may forward a synthetic answer to the loopback listener.
                check(target.port == routerPort && target.address.hostAddress == "198.18.0.1")
                super.connect(InetSocketAddress("127.0.0.1", routerPort), timeout)
            }
        }
        override fun createSocket(host: String, port: Int): Socket = error("Unexpected resolving socket")
        override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int): Socket = error("Unexpected resolving socket")
        override fun createSocket(host: InetAddress, port: Int): Socket = error("Unexpected connected socket")
        override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int): Socket = error("Unexpected connected socket")
    }
}
