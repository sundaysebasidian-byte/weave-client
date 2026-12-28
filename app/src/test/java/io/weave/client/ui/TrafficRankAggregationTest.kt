package io.weave.client.ui
import io.weave.client.core.diagnostics.*
import org.junit.Assert.*
import org.junit.Test

class TrafficRankAggregationTest {
    @Test fun saturatedTotalsAndTiesRetainExactStoredValues() {
        val rows = listOf(
            TrafficDay(2, TrafficKey(EvidenceAxis.NODE, "z"), TrafficCount(Long.MAX_VALUE - 2, 4, Long.MAX_VALUE)),
            TrafficDay(1, TrafficKey(EvidenceAxis.NODE, "z"), TrafficCount(3, 5, 3)),
            TrafficDay(2, TrafficKey(EvidenceAxis.NODE, "a"), TrafficCount(Long.MAX_VALUE, 1, 2)),
            TrafficDay(1, TrafficKey(EvidenceAxis.NODE, "only"), TrafficCount(2, 7, 1)),
        )
        assertEquals(listOf("a", "z", "only"), rankTraffic(rows).map { it.first })
        assertEquals(TrafficCount(Long.MAX_VALUE, 9, Long.MAX_VALUE), rankTraffic(rows)[1].second)
        assertEquals(TrafficCount(2, 7, 1), rankTraffic(rows).last().second)
        assertTrue(rankTraffic(emptyList()).isEmpty())
    }
}
