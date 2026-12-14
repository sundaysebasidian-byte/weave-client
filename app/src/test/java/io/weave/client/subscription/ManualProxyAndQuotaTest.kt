package io.weave.client.subscription

import io.weave.client.domain.SubscriptionQuota
import java.time.LocalDate
import java.time.ZonedDateTime
import org.junit.Assert.*
import org.junit.Test

class ManualProxyAndQuotaTest {
    @Test fun allNewProtocolsRoundTripThroughTheRuntimeParser() {
        for (p in ManualProtocol.entries.filterNot { it == ManualProtocol.SOCKS }) {
            val draft = ManualProxyDraft(p, "test", "example.org", "443", if (p.usesUser) "example" else "",
                if (p.usesId) "29bb5f90-5f49-4989-a624-ce62717f0f55" else "test-only",
                p.requiresTls || p.supportsTls, "", "aes-256-gcm")
            val node = draft.materialize()
            val yaml = ClashYamlCodec.write(mapOf("proxies" to listOf(node)))
            val parsed = SubscriptionPayloadParser().runtimeNodes(yaml).single()
            assertEquals(node, ManualNodeDraft.read(parsed)!!.materialize(parsed))
            assertNull(ManualNodeDraft.read(parsed + ("plugin" to "unsupported")))
            assertNull(ManualNodeDraft.read(parsed + ("skip-cert-verify" to true)))
            assertFalse(draft.toString().contains("test-only"))
        }
    }

    @Test fun transportsRoundTripWithoutDroppingNestedOptions() {
        fun draft(transport: String, path: String, host: String = "") =
            ManualProxyDraft(ManualProtocol.TROJAN, "sample", "example.org", "443", "", "test", true,
                "", "", transport, path, host, true)
        for (item in listOf(draft("grpc", "demo"), draft("ws", "/demo", "example.org"))) {
            val raw = item.materialize()
            assertEquals(raw, ManualNodeDraft.read(raw)!!.materialize())
            assertNull(ManualNodeDraft.read(raw + ("unknown" to true)))
        }
        assertThrows(IllegalArgumentException::class.java) { draft("ws", "/path\nnext").materialize() }
        assertThrows(IllegalArgumentException::class.java) { draft("grpc", "demo", "example.org").materialize() }
    }

    @Test fun quotaOnlyRefreshRequiresCompleteCounters() {
        assertNull(SubscriptionUsage.parse("expire=123", true))
        assertNull(SubscriptionUsage.parse("upload=1;download=x;total=300", true))
        assertNull(SubscriptionUsage.parse("upload=1;download=2;total=300;total=100", true))
        assertEquals(3L, SubscriptionUsage.parse("upload=1;download=2;total=300", true)!!.usedBytes)
        assertNotNull(SubscriptionUsage.parse("expire=123"))
        val counters = "upload=1;download=2;total=300"
        assertEquals(123L, SubscriptionUsage.parse(counters, true, 123L)!!.expireEpochSeconds)
        assertNull(SubscriptionUsage.parse("$counters;expire=0", true, 123L)!!.expireEpochSeconds)
        assertNull(SubscriptionUsage.parse("$counters;expire=x", true, 123L))
        assertNull(SubscriptionUsage.parse("total=x;$counters", true))
        assertNotNull(SubscriptionUsage.parse("other=x;other=y;$counters", true))
    }

    @Test fun resetDayClampsPerMonthWithoutDrifting() {
        val feb = ZonedDateTime.parse("2028-02-26T00:00:00Z")
        val quota = SubscriptionQuota(99, 100, null)
        val cycle = QuotaCycle.forecast(31, quota, feb)!!
        assertEquals(LocalDate.parse("2028-02-29"), cycle.reset)
        assertEquals(0, cycle.daysRemaining)
        val next = QuotaCycle.forecast(31, quota, feb.plusDays(3))!!
        assertEquals(LocalDate.parse("2028-03-31"), next.reset)
        assertNull(next.daysRemaining)
        assertNull(QuotaCycle.forecast(0, quota, feb))
    }
}
