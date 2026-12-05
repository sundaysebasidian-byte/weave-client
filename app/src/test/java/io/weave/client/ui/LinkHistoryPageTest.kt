package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class LinkHistoryPageTest {
    @Test fun pagesPreserveNewestFirstAcrossSizesAndOutOfBoundsRequests() {
        for (size in 0..111) {
            val rows = (0 until size).toList()
            val expected = rows.asReversed().chunked(8)
            for (page in listOf(-1, 0, 1, 2, expected.size, Int.MAX_VALUE)) {
                val want = if (expected.isEmpty()) emptyList() else expected[page.coerceIn(expected.indices)]
                assertEquals(want, newestLinkHistoryPage(rows, page))
            }
        }
    }

    @Test fun readingAPageNeverTouchesOffscreenRows() {
        for (capacity in listOf(64, 50_000)) {
            var accesses = 0
            val rows = object : AbstractList<Int>() {
                override val size = capacity
                override fun get(index: Int): Int { accesses++; return index }
            }
            assertEquals((capacity - 9 downTo capacity - 16).toList(), newestLinkHistoryPage(rows, 1).toList())
            assertEquals(8, accesses)
        }
    }
}
