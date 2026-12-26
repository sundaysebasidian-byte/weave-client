package io.weave.client.core.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class NetworkAvailabilityTrackerTest {
    @Test
    fun `duplicate callbacks do not trigger recovery`() {
        val tracker = NetworkAvailabilityTracker<String>()

        assertEquals(
            NetworkAvailabilityTransition.AVAILABLE_CHANGED,
            tracker.update("wifi", true),
        )
        assertEquals(
            NetworkAvailabilityTransition.NONE,
            tracker.update("wifi", true),
        )
        assertEquals(
            NetworkAvailabilityTransition.UNAVAILABLE,
            tracker.update("wifi", false),
        )
        assertEquals(
            NetworkAvailabilityTransition.NONE,
            tracker.update("wifi", false),
        )
        assertEquals(emptyList<String>(), tracker.snapshot())
    }

    @Test
    fun `handover reports changes without false unavailability`() {
        val tracker = NetworkAvailabilityTracker<String>()
        tracker.update("wifi", true)

        assertEquals(
            NetworkAvailabilityTransition.AVAILABLE_CHANGED,
            tracker.update("cellular", true),
        )
        assertEquals(
            NetworkAvailabilityTransition.AVAILABLE_CHANGED,
            tracker.update("wifi", false),
        )
        assertEquals(listOf("cellular"), tracker.snapshot())
        assertEquals(
            NetworkAvailabilityTransition.UNAVAILABLE,
            tracker.update("cellular", false),
        )
    }


    @Test fun stableSnapshotIsImmutableAndOldSnapshotDoesNotChange() {
        val tracker = NetworkAvailabilityTracker<String>()
        tracker.update("wifi", true)
        tracker.update("ethernet", true)
        val old = tracker.snapshot()
        org.junit.Assert.assertSame(old, tracker.snapshot())
        org.junit.Assert.assertTrue(runCatching { (old as MutableList<String>).add("unexpected") }.isFailure)
        tracker.update("cellular", true)
        assertEquals(listOf("wifi", "ethernet"), old)
        assertEquals(listOf("wifi", "ethernet", "cellular"), tracker.snapshot())
        tracker.clear()
        assertEquals(emptyList<String>(), tracker.snapshot())
    }

}
