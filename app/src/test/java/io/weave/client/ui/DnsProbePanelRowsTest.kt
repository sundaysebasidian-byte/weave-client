package io.weave.client.ui

import io.weave.client.core.dns.DnsProbeResult
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsTransport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DnsProbePanelRowsTest {
    private fun result(profile: DnsProfile, latency: Int?, available: Boolean, replies: Int) =
        DnsProbeResult(profile, DnsTransport.DOH, "fixture", latency, available, "", attempts = 3, answered = replies)

    @Test fun runningKeepsDisplayOrderAndUnavailableRowsDoNotSetTheScale() {
        val data = mapOf(
            DnsProfile.CUSTOM to result(DnsProfile.CUSTOM, 4, true, 3),
            DnsProfile.PRIVACY to result(DnsProfile.PRIVACY, 999, false, 0),
        )
        val rows = dnsProbePanelRows(true, data)
        assertEquals(DnsProfile.entries, rows.profiles)
        assertEquals(4, rows.slowestMs)
        assertNull(dnsProbePanelRows(false, emptyMap()).slowestMs)
    }

    @Test fun completedRowsRetainStableTiesAndHideAnAbsentCustomProfile() {
        val data = mapOf(
            DnsProfile.QUAD9_DNS to result(DnsProfile.QUAD9_DNS, 12, true, 2),
            DnsProfile.GOOGLE_DNS to result(DnsProfile.GOOGLE_DNS, 12, true, 2),
            DnsProfile.FAMILY to result(DnsProfile.FAMILY, 77, true, 3),
        )
        val top = listOf(DnsProfile.FAMILY, DnsProfile.GOOGLE_DNS, DnsProfile.QUAD9_DNS)
        val rows = dnsProbePanelRows(false, data)
        assertEquals(top + DnsProfile.entries.filter { it != DnsProfile.CUSTOM && it !in top }, rows.profiles)
        assertEquals(77, rows.slowestMs)
    }
}
