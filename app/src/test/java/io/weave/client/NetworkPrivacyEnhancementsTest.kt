package io.weave.client

import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.ipquality.IpQualityHttpResponse
import io.weave.client.core.ipquality.IpQualityHttpTransport
import io.weave.client.core.ipquality.IpQualityProbe
import io.weave.client.core.ipquality.IpQualityReport
import io.weave.client.core.ipquality.IpQualityState
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.BrowserIceCandidate
import io.weave.client.ui.BrowserPrivacyResult
import io.weave.client.ui.PrivacyDnsState
import io.weave.client.ui.WebRtcVerdict
import io.weave.client.ui.localizeWeaveText
import io.weave.client.ui.probePollDelayMillis
import io.weave.client.ui.webRtcCrossCheck
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NetworkPrivacyEnhancementsTest {
    @Test
    fun `ip quality probe streams partial progress before slow ipv6 finishes`() = runBlocking {
        val ipv4Delivered = CompletableDeferred<Unit>()
        val releaseIpv6 = CompletableDeferred<Unit>()
        val snapshots = CopyOnWriteArrayList<IpQualityReport>()

        val transport = IpQualityHttpTransport { url, _ ->
            when {
                url.contains("api4.ipify") -> IpQualityHttpResponse(200, """{"ip":"8.8.8.8"}""", 12)
                url.contains("api6.ipify") -> {
                    releaseIpv6.await()
                    IpQualityHttpResponse(200, """{"ip":"2001:4860:4860::8888"}""", 40)
                }
                url.contains("ipwho.is") -> IpQualityHttpResponse(
                    200,
                    """{"success":true,"ip":"8.8.8.8","country":"United States","country_code":"US"}""",
                    15,
                )
                url.contains("cloudflare.com/cdn-cgi") -> IpQualityHttpResponse(200, "ip=8.8.8.8\nloc=US\ncolo=SJC\nwarp=off\n", 14)
                else -> IpQualityHttpResponse(204, "", 10)
            }
        }

        val job = async {
            IpQualityProbe(transport).run(
                ipv6Mode = Ipv6Mode.DUAL_STACK,
                now = 1_000L,
                onProgress = { partial ->
                    snapshots.add(partial)
                    if (partial.ipv4 == "8.8.8.8" && partial.ipv6 == null) {
                        ipv4Delivered.complete(Unit)
                    }
                },
            )
        }

        try {
            withTimeout(2_000) { ipv4Delivered.await() }
            assertTrue("Expected at least one partial snapshot with IPv4 populated before IPv6 completes", snapshots.any { it.ipv4 == "8.8.8.8" && it.ipv6 == null })
        } finally {
            releaseIpv6.complete(Unit)
        }
        val finalReport = job.await()
        assertEquals("8.8.8.8", finalReport.ipv4)
        assertEquals("2001:4860:4860:0:0:0:0:8888", finalReport.ipv6)
        assertEquals(finalReport.totalProbes, finalReport.completedProbes)
    }

    @Test
    fun `progress deliveries cannot overlap or roll back`() = runBlocking {
        val currentCallbacks = AtomicInteger()
        val maxCallbacks = AtomicInteger()
        val completed = CopyOnWriteArrayList<Int>()
        val laterDelivery = CompletableDeferred<Unit>()
        val transport = IpQualityHttpTransport { _, _ -> IpQualityHttpResponse(204, "", 10) }

        withTimeout(3_000) {
            IpQualityProbe(transport).run(onProgress = { report ->
                val count = currentCallbacks.incrementAndGet()
                maxCallbacks.accumulateAndGet(count, ::maxOf)
                try {
                    if (count > 1) laterDelivery.complete(Unit)
                    withTimeoutOrNull(75L) { laterDelivery.await() }
                    completed.add(report.completedProbes)
                } finally {
                    currentCallbacks.decrementAndGet()
                }
            })
        }
        assertTrue(completed.isNotEmpty())
        assertEquals(1, maxCallbacks.get())
        assertEquals(completed.sorted(), completed.toList())
    }

    @Test
    fun `cross family country mismatch is flagged without overwriting primary metadata`() = runBlocking {
        val transport = IpQualityHttpTransport { url, _ ->
            when {
                url.contains("api4.ipify") -> IpQualityHttpResponse(200, """{"ip":"111.205.230.185"}""", 15)
                url.contains("api6.ipify") -> IpQualityHttpResponse(200, """{"ip":"2605:52c0:3:4b3:be24:11ff:fe12:8b46"}""", 20)
                url.contains("ipwho.is") -> IpQualityHttpResponse(
                    200,
                    """{"success":true,"ip":"111.205.230.185","country":"China","country_code":"CN","region":"Beijing"}""",
                    25,
                )
                url.contains("cloudflare.com/cdn-cgi") -> IpQualityHttpResponse(
                    200,
                    "ip=2605:52c0:3:4b3:be24:11ff:fe12:8b46\nloc=US\ncolo=SJC\nwarp=off\n",
                    20,
                )
                else -> IpQualityHttpResponse(204, "", 18)
            }
        }

        val report = IpQualityProbe(transport).run(ipv6Mode = Ipv6Mode.DUAL_STACK, now = 2_000L)
        assertTrue("Expected split IPv4(CN)/IPv6(US) exits to trigger crossFamilyRegionMismatch", report.crossFamilyRegionMismatch)
        assertEquals(IpQualityState.ATTENTION, report.checks.first { it.id == "consistency" }.state)
        assertEquals("China", report.metadata?.country)
        assertEquals("CN", report.metadata?.countryCode)
    }

    @Test
    fun `ipv6 in ipv4 only mode explains mismatch cleanly and localizes without han leakage`() = runBlocking {
        val transport = IpQualityHttpTransport { url, _ ->
            when {
                url.contains("api4.ipify") -> IpQualityHttpResponse(200, """{"ip":"8.8.8.8"}""", 10)
                url.contains("api6.ipify") -> IpQualityHttpResponse(200, """{"ip":"2001:4860:4860::8888"}""", 10)
                url.contains("ipwho.is") -> IpQualityHttpResponse(200, """{"success":true,"ip":"8.8.8.8","country":"US","country_code":"US"}""", 10)
                url.contains("cloudflare.com/cdn-cgi") -> IpQualityHttpResponse(200, "ip=8.8.8.8\nloc=US\ncolo=SJC\nwarp=off\n", 10)
                else -> IpQualityHttpResponse(204, "", 10)
            }
        }
        val report = IpQualityProbe(transport).run(ipv6Mode = Ipv6Mode.IPV4_ONLY, now = 3_000L)
        val ipv6Check = report.checks.first { it.id == "ipv6" }
        assertEquals(IpQualityState.ATTENTION, ipv6Check.state)
        assertTrue(ipv6Check.detail.contains("2001:4860:4860:0:0:0:0:8888"))
        for (lang in listOf(WeaveLanguage.ENGLISH, WeaveLanguage.FRENCH, WeaveLanguage.GERMAN)) {
            val translated = localizeWeaveText(ipv6Check.detail, lang)
            assertFalse("Unexpected Han characters in $lang translation: $translated", translated.any { Character.UnicodeScript.of(it.code) == Character.UnicodeScript.HAN })
        }
    }

    @Test
    fun `privacy dns stopped preserves completed path and marks stale only on cancelled refresh`() {
        val path = CoreApi.DnsPath(elapsedMs = 24, answered = true, attempts = emptyList())
        val idleDone = PrivacyDnsState(running = false, path = path, stale = false)
        assertEquals(idleDone, idleDone.stopped())

        val refreshingOverDone = PrivacyDnsState(running = true, path = path, stale = false)
        val stoppedRefresh = refreshingOverDone.stopped()
        assertFalse(stoppedRefresh.running)
        assertEquals(path, stoppedRefresh.path)
        assertTrue(stoppedRefresh.stale)

        val firstRunCancelled = PrivacyDnsState(running = true, path = null, stale = false)
        val stoppedFirst = firstRunCancelled.stopped()
        assertFalse(stoppedFirst.running)
        assertFalse(stoppedFirst.stale)
    }

    @Test
    fun `webrtc cross check records unmatched public host candidates without changing exit unknown verdict`() {
        val browser = BrowserPrivacyResult(
            userAgent = "", platform = "", languages = "", timezone = "", screen = "", hardware = "",
            clientHints = "", privacySignals = "", canvasHash = "", webGl = "",
            webrtcSupported = true,
            candidates = listOf(BrowserIceCandidate("host", "udp", "2606:4700:4700::1111")),
            error = null,
        )
        val check = webRtcCrossCheck(browser, browserRunning = false, exitAddresses = listOf("1.1.1.1"), exitRunning = false)
        assertEquals(WebRtcVerdict.EXIT_UNKNOWN, check.verdict)
        assertEquals(setOf("2606:4700:4700:0:0:0:0:1111"), check.unmatchedHosts)
    }

    @Test
    fun `adaptive browser probe polling starts fast and backs off smoothly`() {
        assertEquals(50L, probePollDelayMillis(0))
        assertEquals(50L, probePollDelayMillis(1))
        assertEquals(80L, probePollDelayMillis(2))
        assertEquals(120L, probePollDelayMillis(4))
        assertEquals(200L, probePollDelayMillis(6))
        assertEquals(350L, probePollDelayMillis(9))
    }
}
