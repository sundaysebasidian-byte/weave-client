package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartGapTest {
    @Test fun theStandardLayoutDoesNotChange() {
        assertEquals(0f, chartGap(300f,1,4f),0f)
        assertEquals(4f, chartGap(300f,10,4f),0f)
    }
    @Test fun dataDoesNotDisappearInNarrowPanes() {
        for (w in 1..100) for(n in 2..60) {
            val gap = chartGap(w.toFloat(), n, 4f)
            val segment = (w - gap * (n - 1)) / n
            assertTrue(segment > 0f)
            assertTrue(segment + 0.0001f >= gap)
        }
    }
}
