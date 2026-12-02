package io.weave.client.ui

import org.junit.Assert.*
import org.junit.Test

class WeaveEntranceHistoryTest {
    @Test fun repeatedlyFilteringNewRowsNeverReplaysOrRetainsTheirNames() {
        val history = WeaveEntranceHistory()
        var animations = 0
        repeat(5000) {
            for (screen in EntranceRowSlots.entries) for (i in 0 until 40) {
                val slot = screen.key(i) ?: continue
                if (history.claim(slot)) animations++
            }
        }
        assertEquals(20, animations)
    }

    @Test fun headerRowAndDifferentScreensNeverConsumeEachOthersEntrances() {
        val history = WeaveEntranceHistory()
        assertTrue(history.claim("routes/header"))
        assertTrue(history.claim(EntranceRowSlots.ROUTES.key(0)!!))
        assertTrue(history.claim(EntranceRowSlots.SUBSCRIPTIONS.key(0)!!))
        assertFalse(history.claim(EntranceRowSlots.ROUTES.key(0)!!))
        assertNull(EntranceRowSlots.ROUTES.key(14))
        assertNull(EntranceRowSlots.SUBSCRIPTIONS.key(6))
        assertNull(EntranceRowSlots.ROUTES.key(-1))
    }
}
