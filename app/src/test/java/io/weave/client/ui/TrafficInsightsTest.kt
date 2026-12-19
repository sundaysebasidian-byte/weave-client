package io.weave.client.ui

import io.weave.client.core.diagnostics.*
import java.util.UUID
import org.junit.Assert.*
import org.junit.Test

class TrafficInsightsTest {
    private val route = TrafficKey(EvidenceAxis.ROUTE, "DIRECT")
    private val rule = TrafficKey(EvidenceAxis.RULE, "MATCH")
    private val history = TrafficHistory(TrafficConsent(UUID.randomUUID(), 7), listOf(
        TrafficDay(10, route, TrafficCount(2, 3)),
        TrafficDay(10, rule, TrafficCount(2, 3)),
        TrafficDay(8, route, TrafficCount(1, 8)),
        TrafficDay(3, route, TrafficCount(90, 10)),
    ))

    @Test fun rankingPreservesAxisAndCombinesOnlySameCategory() {
        val report = prepareTrafficEvidence(history, 10, 7)
        val proxy = TrafficDay(10, TrafficKey(EvidenceAxis.ROUTE, "PROXY"), TrafficCount(10, 20))
        val ranks = rankTraffic(report.routes + proxy)
        assertEquals(listOf("PROXY", "DIRECT"), ranks.map { it.first })
        assertEquals(14L, ranks.last().second.volume)
        assertEquals(listOf("MATCH" to TrafficCount(2, 3)), rankTraffic(report.rules))
    }

    @Test fun peakUsesLatestDayForTiesAndDoesNotInventTraffic() {
        val totals = prepareTrafficEvidence(history, 10, 7).totals
        assertEquals(8L, peakDay(totals))
        assertEquals(11L, peakDay(totals + (11L to TrafficCount(1, 8))))
        assertNull(peakDay(mapOf(10L to TrafficCount())))
    }

    @Test fun differencesIncludeDirectionWithoutDividingByZero() {
        assertTrue(trafficDifference(1, 0).startsWith("+"))
        assertTrue(trafficDifference(0, Long.MAX_VALUE).startsWith("−"))
        assertEquals(io.weave.client.domain.TrafficFormat.bytes(0), trafficDifference(42, 42))
    }

    @Test fun consentBoundsEachDayAndOnlyOneAxisContributesToPeriod() {
        val report = prepareTrafficEvidence(history, 10, 30)
        assertEquals(TrafficCount(3, 11), report.period)
        assertEquals(setOf(8L, 10L), report.totals.keys)
        assertEquals(5L, prepareTrafficEvidence(history, 10, 1).period.volume)
        assertEquals(Long.MAX_VALUE, TrafficCount(Long.MAX_VALUE, 2).volume)
        assertTrue(prepareTrafficEvidence(history.copy(consent = null), 10, 30).totals.isEmpty())
    }
}
