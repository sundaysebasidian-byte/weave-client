package io.weave.client.core.diagnostics

import io.weave.client.core.control.NodeFailure
import io.weave.client.core.control.sustainedFailure
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class NodeBatchTest {
    @Test fun sustainedRequiresSeveralDestinationsAndAWorkingUnderlay() {
        val now = 1_000_000L
        val bad = NodeFailure("main", 5, 3, now - 60_000, now, 0)
        assertTrue(sustainedFailure(listOf(bad), "main", now))
        assertFalse(sustainedFailure(listOf(bad, bad.copy(name = "DIRECT")), "main", now))
        for (row in listOf(bad.copy(failed = 4), bad.copy(hosts = 2), bad.copy(firstAt = now - 59_999),
            bad.copy(answeredAt = now), bad.copy(lastAt = now + 1), bad.copy(name = "other"))) {
            assertFalse(sustainedFailure(listOf(row), "main", now))
        }
        assertFalse(sustainedFailure(listOf(bad), "main", now + 120_001))
        assertFalse(sustainedFailure(emptyList(), "main", now))
    }

    @Test fun totalIsNeverExceededEvenWhenNotDivisible() {
        for (limit in listOf(10_000_000L, 50_000_000L, 200_000_000L)) for (count in 1..5) {
            val parts = downloadShares(limit, count)
            assertEquals(count, parts.size)
            assertEquals(limit, parts.sum())
            assertTrue(parts.max() - parts.min() <= 1L)
        }
        assertThrows(IllegalArgumentException::class.java) { downloadShares(10, 0) }
        assertThrows(IllegalArgumentException::class.java) { downloadShares(Long.MAX_VALUE, 1) }
    }

    @Test fun matrixLimitsParallelismAndDoesNotInventMissingResults() = runBlocking {
        val lines = (1..5).map { MeasureLine(MeasureLine.Kind.NODE, "test", "n$it") }
        var active = 0
        var peak = 0
        val cells = mutableMapOf<Pair<MeasureLine, String>, Long?>()
        compareEntries(lines, { line, site ->
            peak = maxOf(peak, ++active)
            yield()
            active--
            if (line == lines.first()) error("fixture")
            if (site == "netflix") return@compareEntries 0L
            33L
        }) { line, id, ms -> cells[line to id] = ms }
        assertEquals(3, peak)
        assertEquals(15, cells.size)
        assertEquals(8, cells.values.count { it == 33L })
        val entered = CompletableDeferred<Unit>()
        val job = launch {
            compareEntries(lines, { _, _ -> entered.complete(Unit); awaitCancellation() }) { _, _, _ -> fail() }
        }
        entered.await()
        job.cancelAndJoin()
        assertTrue(job.isCancelled)
    }
}
