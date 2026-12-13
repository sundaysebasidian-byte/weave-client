package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LiveConnectionPresentationTest {
    @Test fun reservedSlotsCannotCollideWithValidStringIds() {
        val keys = mutableSetOf<Any>("overview", "state", "OVERVIEW", "STATE", "1", "0")
        keys.addAll(ConnectionListSlot.entries)
        assertEquals(8, keys.size)
    }

    @Test fun loadingHasNoTotalsWhileMeasuredZeroStillHasALabel() {
        assertNull(connectionSummaryLabel(null, 0, 0, 0))
        assertEquals("↑ 0 B · ↓ 0 B · 0", connectionSummaryLabel(0L to 0L, 0, 0, 0))
        assertEquals("↑ 1.0 KB · ↓ 2 B · …/700", connectionSummaryLabel(1024L to 2L, 500, 200, null))
        assertEquals("↑ 1.0 KB · ↓ 2 B · 9/700", connectionSummaryLabel(1024L to 2L, 500, 200, 9))
    }
}
