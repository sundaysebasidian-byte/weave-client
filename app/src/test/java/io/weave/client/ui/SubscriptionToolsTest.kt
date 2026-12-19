package io.weave.client.ui

import io.weave.client.domain.*
import io.weave.client.R
import org.junit.Assert.*
import org.junit.Test

class SubscriptionToolsTest {
    @Test fun batchIsBoundedAndRedacted() {
        val link = "https://example.org/path?key=private"
        val rows = parseLinks("$link\n$link")
        assertEquals(1, rows.size)
        assertFalse(rows.single().title.contains("private"))
        assertFalse(rows.toString().contains("private"))
        for (bad in listOf("http://example.org", "https://127.0.0.1", "https://a:b@example.org",
            (1..9).joinToString("\n") { "$link$it" })) assertTrue(runCatching { parseLinks(bad) }.isFailure)
    }

    @Test fun alertsReportBothConditionsWithoutTreatingUnknownAsEmpty() {
        val row = Subscription("s", "source", 1)
        assertTrue(warningLabels(row, 10).isEmpty())
        assertEquals(listOf(R.string.source_quota_empty, R.string.source_expired),
            warningLabels(row.copy(quota = SubscriptionQuota(100, 100, 1)), 1000))
    }

    @Test fun endpointScopeIsNeverWidenedToASubnet() {
        assertEquals("192.0.2.1/32", destinationRules("192.0.2.1:443", "tcp").single().value)
        assertTrue(destinationRules("[2001:db8::1]:53", "udp").single().value.endsWith("/128"))
        assertEquals(listOf("a.test:443/tcp", "a.test"), destinationRules("A.test:443", "TCP").map { it.value })
        listOf("one.test:99999", "a.test,b.test", "https://foo", "x".repeat(260)).forEach {
            assertTrue(destinationRules(it, "tcp").isEmpty())
        }
    }
}
