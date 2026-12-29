package io.weave.client.ui

import io.weave.client.core.diagnostics.*
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class RecordPlotOrderingTest {
    private fun request(i: Int, at: Long) = RecordedRequest(
        i.toLong(), at, 5, 2, "tcp", "fixture.example", 443, 101, "", "Match", listOf("DIRECT"), 3,
        if (i % 3 == 0) 0 else 2, RecordedRequest.Outcome.CLOSED, null,
    )
    private fun query(i: Int, at: Long) = RecordedQuery(
        i.toLong(), at, 4, "fixture.example", "A", RecordedQuery.Source.UPSTREAM, "", "udp", emptyList(),
        if (i % 3 == 0) RecordedQuery.Outcome.FAILED else RecordedQuery.Outcome.ANSWERED, null,
    )

    @Test fun typedRequestOrderPreservesRowsTiesExtremesAndRtl() {
        val rows = listOf(request(0, 60010), request(1, Long.MIN_VALUE), request(2, 60010), request(3, Long.MAX_VALUE),
            request(4, 0), request(5, 60010), request(6, -1))
        for (rtl in listOf(false, true)) {
            val old = recordPlot(rows, 24, rtl, { it.at }, { it.failed })
            val actual = recordRequestPlot(rows, 24, rtl)
            assertEquals(old, actual)
            for ((expected, observed) in old.minutes.flatMap { it.rows }.zip(actual.minutes.flatMap { it.rows }))
                assertSame(expected, observed)
            assertEquals(listOf(0L, 2L, 5L), actual.minutes.flatMap { it.rows }.filter { it.at == 60010L }.map { it.seq })
        }
    }

    @Test fun typedDnsMatchesGenericOnUnsortedBoundaryAndDuplicateInputs() {
        val gen = Random(202)
        repeat(500) {
            val rows = List(gen.nextInt(0, 500)) { i -> query(i, when (gen.nextInt(4)) {
                0 -> Long.MIN_VALUE + gen.nextInt(10000)
                1 -> Long.MAX_VALUE - gen.nextInt(10000)
                2 -> gen.nextLong(-30000, 30000)
                else -> 0L
            }) }
            val cols = gen.nextInt(-2, 68)
            val rtl = gen.nextBoolean()
            assertEquals(recordPlot(rows, cols, rtl, { it.at }, { it.failed }), recordQueryPlot(rows, cols, rtl))
        }
    }

    @Test fun typedEmptyAndSingleCasesAndGenericCallbackFailureRemainUnchanged() {
        assertEquals(recordPlot(emptyList<RecordedRequest>(), 1, false, { it.at }, { it.failed }),
            recordRequestPlot(emptyList(), 1, false))
        val q = query(1, 17)
        assertEquals(recordPlot(listOf(q), 64, true, { it.at }, { it.failed }), recordQueryPlot(listOf(q), 64, true))
        val marker = IllegalStateException("fixture")
        assertSame(marker, runCatching { recordPlot(listOf(2, 1), 3, false, { throw marker }, { false }) }.exceptionOrNull())
    }
}
