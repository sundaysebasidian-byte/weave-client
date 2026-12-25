package io.weave.client.subscription

import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionQuota
import io.weave.client.ui.PickerProviderRows
import io.weave.client.ui.subscriptionTotals
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test

class SubscriptionOptionsTest {
    @Test fun customAgentIsBoundedAndNeverForwardedToDifferentAuthority() = runBlocking<Unit> {
        for (bad in listOf("x\r\nX-Test: y", "x\t", "x\u007f", "x\u0000", "x\u0085", "x".repeat(257))) {
            assertFalse(SubscriptionOptions.validAgent(bad))
        }
        assertTrue(SubscriptionOptions.validAgent("x".repeat(256)))
        val agents = mutableListOf<String?>()
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            val req = chain.request()
            agents += req.header("User-Agent")
            Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("ok")
                .apply {
                    when (agents.size) {
                        1 -> code(302).header("Location", "/same")
                        2 -> code(307).header("Location", "https://other.example.com/file")
                        else -> code(200)
                    }
                }.body("ok".toResponseBody()).build()
        }.build()
        val fetcher = SafeSubscriptionFetcher(client = client)
        fetcher.fetch("https://example.com/one", userAgent = "Client/1")
        assertEquals(listOf("Client/1", "Client/1", SubscriptionClientIdentity.USER_AGENT), agents)
        assertFalse(sameSubscriptionAuthority("https://example.com/", "https://example.com:444/"))
        assertTrue(sameSubscriptionAuthority("https://example.com/", "https://EXAMPLE.COM/token"))
        assertTrue(runCatching { fetcher.fetch("https://example.com/", userAgent = "x\ry") }.isFailure)
        assertEquals(3, agents.size)
    }

    @Test fun proxyIsOptInOnceAndNeverRetriesValidationOrCancellation() = runBlocking<Unit> {
        var direct = 0
        var proxy = 0
        suspend fun attempt(retry: Boolean, once: Boolean, error: Exception) =
            downloadWithRetry(retry, once, direct = { direct++; throw error }, proxy = { ++proxy })
        val offline = SubscriptionConnectionFailure("offline")
        assertSame(offline, runCatching { attempt(false, false, offline) }.exceptionOrNull())
        assertEquals(0, proxy)
        assertEquals(1, attempt(false, true, offline))
        assertEquals(1, direct)
        assertEquals(2, attempt(true, false, offline))
        assertEquals(2, direct)
        for (failure in listOf(SubscriptionImportException("policy"), CancellationException(), IllegalStateException())) {
            assertSame(failure, runCatching { attempt(true, false, failure) }.exceptionOrNull())
        }
        assertEquals(2, proxy)
        assertEquals("ok", downloadWithRetry(true, false, { "ok" }, { error("unexpected retry") }))
    }

    @Test fun wordsAreLiteralScopedAndLeaveFixedIdsAvailable() {
        val words = requireNotNull(SubscriptionOptions.words("官网， 余量, [a-z] \n 余量,EXAMPLE,Example"))
        assertEquals(listOf("官网", "余量", "[a-z]", "EXAMPLE"), words)
        val local = SubscriptionOptions("Fixture/1", hiddenWords = words)
        assertFalse(local.retryViaProxy)
        assertEquals(local, SubscriptionOptions.decode(local.encode()))
        assertFalse(local.toString().contains("Fixture"))
        assertFalse(local.hides("a"))
        assertTrue(local.hides("example date"))
        assertNull(SubscriptionOptions.words("a".repeat(49)))
        assertNull(SubscriptionOptions.words((1..25).joinToString(",")))
        val stored = StoredSubscription("a", "A", 2, SubscriptionFormat.CLASH_YAML,
            listOf(StoredNode("1", "官网", "http"), StoredNode("2", "Node", "http")), true, options = local)
        val catalog = projectStoredSubscriptionNodes(listOf(stored, stored.copy(id = "b", options = SubscriptionOptions.DEFAULT)))
        assertEquals(4, catalog.size)
        assertEquals("1", catalog.first().id)
        assertEquals(listOf("2"), PickerProviderRows(catalog, "a").get {}.map(ProxyNode::id))
        assertEquals(2, PickerProviderRows(catalog, "b").get {}.size)
    }

    @Test fun selectionRejectsUntrustedTextAndOnlyBuildsAnOfflineOffer() {
        val parser = ExternalImportParser
        listOf("", "just a note", "http://example.com", "https://192.0.2.1/", "https://localhost/",
            "https://user@example.com", "x".repeat(parser.MAX_SELECTION + 1), "a\u0000b").forEach {
            assertNull(parser.fromSelection(it))
        }
        assertNull(parser.fromSelection("sub://".repeat(512) + "https://example.com/one"))
        assertTrue(parser.fromSelection("https://example.com/one") is ExternalImport.Remote)
        assertTrue(parser.fromSelection("socks5://192.0.2.10:1080#Fixture") is ExternalImport.Inline)
    }

    @Test fun independentQuotaAndExpiryNeverInventMissingTotals() {
        fun totals(vararg items: Subscription) = subscriptionTotals(items.toList(), now = 50)
        val blank = Subscription("a", "A", 2)
        val limited = blank.copy(id = "b", quota = SubscriptionQuota(12, 20, null))
        val dateOnly = blank.copy(id = "c", quota = SubscriptionQuota(0, 0, 100))
        assertNull(totals(limited))
        val partial = requireNotNull(SubscriptionUsage.parse("total=100;expire=5"))
        assertTrue(partial.incompleteCounters)
        assertFalse(SubscriptionUsage.parse("upload=0;download=0;total=100")!!.incompleteCounters)
        val incomplete = SubscriptionQuota(partial.usedBytes, partial.totalBytes, partial.expireAtMillis,
            partial.incompleteCounters)
        assertNull(totals(blank, limited.copy(quota = incomplete))!!.remaining)
        assertEquals(5000L, totals(blank, limited.copy(quota = incomplete))!!.expiry)
        assertNull(totals(blank, blank.copy(id = "b")))
        assertNull(totals(blank, dateOnly)!!.remaining)
        val later = blank.copy(id = "d", quota = SubscriptionQuota(40, 20, 200))
        val summary = totals(blank, limited, dateOnly, later)!!
        assertEquals(200L, subscriptionTotals(listOf(dateOnly, later), now = 101)!!.expiry)
        assertEquals(200L, subscriptionTotals(listOf(dateOnly, later), now = 201)!!.expiry)
        assertEquals(8L, summary.remaining)
        assertEquals(100L, summary.expiry)
        assertEquals(0.2f, summary.fraction, 0.0001f)
        val huge = limited.copy(quota = SubscriptionQuota(0, Long.MAX_VALUE, -1))
        assertEquals(Long.MAX_VALUE, totals(limited, huge)!!.remaining)
    }
}
