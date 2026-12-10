package io.weave.client.ui

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import kotlin.random.Random

class LogLevelWindowTest {
    private val order = listOf("debug", "info", "warning", "error")

    @Test fun unknownLevelsAndRepeatedSnapshotsDoNotInventValuesOrReadRowsAgain() {
        val window = LogLevelWindow(order, 5)
        val rows = listOf("error", "info", "trace", "info", "INFO")
        val counts = window.read(10, rows.size, rows::get)
        assertArrayEquals(intArrayOf(0, 2, 0, 1), counts)
        assertSame(counts, window.read(10, 5) { error("unchanged row") })
        assertSame(counts, window.read(11, 5) { i -> assertEquals(4, i); "error" })
        assertArrayEquals(IntArray(4), window.read(0, 0) { error("empty") })
        assertArrayEquals(intArrayOf(0, 2, 0, 1), counts)
    }

    @Test fun largeDisplayGapsInspectOnlyTheCurrentWindowAndShortGapsOnlyNewRows() {
        val window = LogLevelWindow(order, 500)
        val reads = mutableListOf<Int>()
        val cost: (Int) -> String = { reads.add(it); "info" }
        window.read(0, 500, cost)
        reads.clear()
        window.read(3, 500, cost)
        assertEquals(listOf(497, 498, 499), reads)
        reads.clear()
        window.read(1000, 500, cost)
        assertEquals((0 until 500).toList(), reads)
    }

    @Test fun parityForWrapsResetsSkippedPublicationsAndOutOfOrderSnapshots() {
        val random = Random(6240)
        val levels = order + "trace"
        val window = LogLevelWindow(order, 500)
        val rows = mutableListOf<String>()
        var nextId = 0L
        var previous: Pair<Long, List<String>>? = null
        fun verify(first: Long, slice: List<String>) = assertArrayEquals(
            IntArray(order.size) { i -> slice.count { it == order[i] } }, window.read(first, slice.size, slice::get),
        )
        for (i in 1..2000) {
            if (i % 79 == 0) { rows.clear(); verify(0, rows) }
            val batch = List(if (i % 97 == 0) 515 else random.nextInt(1, 33)) { levels.random(random) }
            nextId += batch.size
            rows += batch
            rows.subList(0, (rows.size - 500).coerceAtLeast(0)).clear()
            if (i % 37 == 0) previous?.let { (first, slice) -> verify(first, slice) }
            if (i % 11 != 0) verify(nextId - rows.size, rows)
            if (i % 13 == 0) previous = nextId - rows.size to rows.toList()
        }
    }
}
