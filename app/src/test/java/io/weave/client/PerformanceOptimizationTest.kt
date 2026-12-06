package io.weave.client

import io.weave.client.core.diagnostics.UrlConnectionCommonEndpointTransport
import io.weave.client.core.ipquality.UrlConnectionIpQualityTransport
import io.weave.client.domain.WeaveLanguage
import io.weave.client.routing.RuleSetBehavior
import io.weave.client.routing.RuleSetException
import io.weave.client.routing.RuleSetParser
import io.weave.client.ui.StagedComposeLocale
import io.weave.client.ui.localizeStagedWeaveText
import io.weave.client.ui.localizeWeaveText
import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class PerformanceOptimizationTest {
    @Test
    fun `localization cache and ascii fast reject preserve outputs across languages`() {
        val samples = listOf(
            "连接",
            "共 12 个节点",
            "正在恢复代理连接（第 3 次）",
            "Weave 0.6.1 可用，可在设置中查看。",
            "my-node-tokyo-01.example.com",
            "2606:4700:4700::1111",
            "8.8.8.8",
            "TLS handshake [S01]",
            "Error code [S06]",
            "pure ascii without error code [S99]",
            "a".repeat(300),
            "连接".repeat(160),
        )
        for (language in WeaveLanguage.entries) {
            val firstPass = samples.map { localizeWeaveText(it, language) }
            val secondPass = samples.map { localizeWeaveText(it, language) }
            assertEquals("Cached pass must match first pass for $language", firstPass, secondPass)
        }
        // Error code suffix still composes through recursive localization.
        assertEquals("Connect [S01]", localizeWeaveText("连接 [S01]", WeaveLanguage.ENGLISH))
        assertEquals("TLS handshake [S06]", localizeWeaveText("TLS handshake [S06]", WeaveLanguage.ENGLISH))
        // Non-error-code pure ASCII passes through untouched.
        assertEquals("pure ascii without error code [S99]", localizeWeaveText("pure ascii without error code [S99]", WeaveLanguage.ENGLISH))
    }

    @Test
    fun `staged locale overlay cache tracks staged object identity without thrashing`() {
        val overlayA = StagedComposeLocale("ko", mapOf("连接" to "연결A"))
        val overlayB = StagedComposeLocale("ko", mapOf("连接" to "연결B"))
        assertEquals("연결A", localizeStagedWeaveText("连接", overlayA))
        assertEquals("연결A", localizeStagedWeaveText("连接", overlayA))
        assertEquals("연결B", localizeStagedWeaveText("连接", overlayB))
        assertEquals("Connect", localizeWeaveText("连接", WeaveLanguage.ENGLISH))
    }

    @Test
    fun `rule set parser fast validators enforce exact domain port asn and token grammar`() {
        val validDomains = listOf(
            "example.com",
            "+.Example.COM",
            "*.sub_1.example-2.org",
            ".a",
            "_dmarc.example.com",
            "a".repeat(63) + ".com",
        )
        assertEquals(
            listOf("example.com", "+.example.com", "*.sub_1.example-2.org", ".a", "_dmarc.example.com", "a".repeat(63) + ".com"),
            RuleSetParser.parse(validDomains.joinToString("\n"), RuleSetBehavior.DOMAIN),
        )

        val invalidDomains = listOf(
            "",
            "+.",
            "*.",
            ".",
            "..example.com",
            "example.com.",
            "-bad.example.com",
            "bad-.example.com",
            "a".repeat(64) + ".com",
            "bad..example.com",
            "bad domain.com",
            "http://example.com",
        )
        for (bad in invalidDomains) {
            if (bad.isEmpty()) continue
            try {
                RuleSetParser.parse(bad, RuleSetBehavior.DOMAIN)
                fail("Expected invalid domain to be rejected: '$bad'")
            } catch (_: RuleSetException) {
                // expected
            }
        }

        val validClassical = listOf(
            "DOMAIN,example.com",
            "DOMAIN-SUFFIX,sub_1.example-2.org",
            "IP-CIDR,1.1.1.0/24,no-resolve",
            "IP-CIDR6,2606:4700::/32,no-resolve",
            "DST-PORT,0",
            "DST-PORT,443",
            "DST-PORT,80-443",
            "DST-PORT,00080-65535",
            "IP-ASN,0",
            "IP-ASN,13335,no-resolve",
            "IP-ASN,4294967295",
            "PROCESS-NAME,com.example.app_1+@!-ok",
            "GEOSITE,cn",
        )
        assertEquals(validClassical, RuleSetParser.parse(validClassical.joinToString("\n"), RuleSetBehavior.CLASSICAL))

        val invalidClassical = listOf(
            "DOMAIN,+.example.com",
            "DOMAIN,example.com,no-resolve",
            "DST-PORT,65536",
            "DST-PORT,443-80",
            "DST-PORT,80-80-80",
            "DST-PORT,123456",
            "IP-ASN,01",
            "IP-ASN,4294967296",
            "PROCESS-NAME,bad space",
            "PROCESS-NAME," + "a".repeat(129),
            "IP-CIDR,1.1.1.0/24,bad-option",
            "IP-CIDR,1.1.1.0/24,no-resolve,extra",
        )
        for (bad in invalidClassical) {
            try {
                RuleSetParser.parse(bad, RuleSetBehavior.CLASSICAL)
                fail("Expected invalid classical rule to be rejected: '$bad'")
            } catch (_: RuleSetException) {
                // expected
            }
        }
    }

    @Test
    fun `streaming sha256 matches byte array sha256 for large canonical rule sets`() {
        val entries = List(5_000) { i -> "host-$i.sub-${i % 37}.example.org" }
        val canonicalBytes = entries.joinToString("\n").toByteArray(Charsets.UTF_8)
        assertEquals(RuleSetParser.sha256Bytes(canonicalBytes), RuleSetParser.sha256(entries))
        val parsed = RuleSetParser.parse(canonicalBytes.toString(Charsets.UTF_8), RuleSetBehavior.DOMAIN)
        assertEquals(entries.size, parsed.size)
        assertEquals(entries.first(), parsed.first())
        assertEquals(entries.last(), parsed.last())
    }

    @Test
    fun `ip quality and common site pools are isolated and never starve each other`() = runBlocking {
        val ipPoolFull = CompletableDeferred<Unit>()
        val holding = AtomicInteger()
        val release = CountDownLatch(1)

        val ipTransport = UrlConnectionIpQualityTransport(open = { url ->
            fakeConnection(url, read = {
                if (holding.incrementAndGet() == 6) ipPoolFull.complete(Unit)
                release.await(5, TimeUnit.SECONDS)
                204
            })
        })
        val siteTransport = UrlConnectionCommonEndpointTransport(open = { url ->
            fakeConnection(url, read = { 204 })
        })

        val ipJobs = List(6) {
            async(start = CoroutineStart.UNDISPATCHED) {
                ipTransport.get("https://example.invalid/ip-$it", 4_000)
            }
        }
        try {
            withTimeout(2_000) { ipPoolFull.await() }
            // Even while all 6 IP_QUALITY workers are completely occupied, SITES probes run immediately.
            val siteJobs = List(3) {
                async { siteTransport.get("https://example.invalid/site-$it", 1_500) }
            }
            val responses = withTimeout(2_000) { siteJobs.map { it.await() } }
            assertEquals(listOf(204, 204, 204), responses.map { it.statusCode })
        } finally {
            release.countDown()
            ipJobs.forEach { runCatching { it.await() } }
        }
    }

    private fun fakeConnection(url: URL, read: () -> Int): HttpURLConnection = object : HttpURLConnection(url) {
        override fun getResponseCode(): Int = read()
        override fun getInputStream(): InputStream = ByteArrayInputStream(ByteArray(0))
        override fun disconnect() {}
        override fun usingProxy(): Boolean = false
        override fun connect() {}
    }
}
