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
        for ((_, count) in rankTraffic(rows)) assertTrue(rows.none { it.count === count })
        val singleton = rows.last()
        assertNotSame(singleton.count, rankTraffic(listOf(singleton)).single().second)
        assertTrue(rankTraffic(emptyList()).isEmpty())
    }
    @Test fun singletonCountIdentityAndSignedExtremesRemainFresh() {
        val signed = longArrayOf(Long.MIN_VALUE, Long.MIN_VALUE + 1, -2, -1, 0, 1, 2, Long.MAX_VALUE - 1, Long.MAX_VALUE)
        for (up in signed) for (down in signed) for (appearances in signed) {
            val count = TrafficCount(up, down, appearances)
            val row = TrafficDay(1L, TrafficKey(EvidenceAxis.NODE, "singleton"), count)
            val actual = rankTraffic(listOf(row))
            assertEquals(listOf("singleton" to count), actual)
            assertNotSame(count, actual.single().second)
        }
    }
    @Test fun boundedProbeDoesNotChangeSparseOrDenseOrderOrFreshness() {
        fun makeRows(groups: Int, n: Int) = List(n) { i ->
            TrafficDay(i.toLong(), TrafficKey(EvidenceAxis.NODE, "node-${i % groups}"),
                TrafficCount(i.toLong(), (i * 3).toLong(), 1))
        }
        for (rows in listOf(makeRows(30, 419), makeRows(30, 420), makeRows(120, 1024),
            makeRows(600, 1024), makeRows(400, 1024).asReversed(), makeRows(120, 1024).shuffled(java.util.Random(32)))) {
            val expected = rows.groupingBy { it.key.name }.fold(TrafficCount()) { total, row -> total + row.count }
                .toList().sortedWith(compareByDescending<Pair<String,TrafficCount>> { it.second.volume }.thenBy { it.first })
            val actual=rankTraffic(java.util.LinkedList(rows))
            assertEquals(expected,actual)
            assertTrue(actual.all { (_, count) -> rows.none { it.count === count } })
        }
    }
}
