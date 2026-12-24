package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SubscriptionRingTest {
    private val now = 1_800_000_000_000L
    private val day = 86_400_000L

    @Test fun aPartDayCountsAsADayAndAnUnknownDateHasNoTicks() {
        assertNull(ringDaysLeft(null, now))
        assertNull(ringDaysLeft(0L, now))
        assertEquals(0, ringDaysLeft(now, now))
        assertEquals(0, ringDaysLeft(now - day, now))
        assertEquals(1, ringDaysLeft(now + 1, now))
        assertEquals(1, ringDaysLeft(now + day, now))
        assertEquals(4, ringDaysLeft(now + 3 * day + 1, now))
        assertEquals(ringDaysLeft(now + 400 * day, now), ringDaysLeft(now + 4_000 * day, now))
    }
}
