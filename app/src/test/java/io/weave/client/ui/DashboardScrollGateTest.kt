package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class DashboardScrollGateTest {
    @Test fun cancellingPageAnimationDoesNotUnpauseAnActiveDockDrag() {
        val calls = mutableListOf<Boolean>()
        val gate = DashboardScrollGate { calls.add(it) }
        gate.set(DashboardMotion.PAGER, true)
        gate.set(DashboardMotion.DOCK, true)
        gate.set(DashboardMotion.PAGER, false)
        assertEquals(listOf(true), calls)
        gate.set(DashboardMotion.DOCK, false)
        assertEquals(listOf(true, false), calls)
    }

    @Test fun staleHomeOrDockIdleDoesNotClearAnActivePager() {
        val calls = mutableListOf<Boolean>()
        val gate = DashboardScrollGate { calls.add(it) }
        gate.set(DashboardMotion.DOCK, true)
        gate.set(DashboardMotion.HOME_LIST, true)
        gate.set(DashboardMotion.PAGER, true)
        gate.set(DashboardMotion.DOCK, false)
        gate.set(DashboardMotion.HOME_LIST, false)
        assertEquals(listOf(true), calls)
        gate.set(DashboardMotion.PAGER, false)
        assertEquals(listOf(true, false), calls)
    }

    @Test fun disposingAnActiveOwnerResumesOnceAndLateIdleEventsDoNothing() {
        val calls = mutableListOf<Boolean>()
        val gate = DashboardScrollGate { calls.add(it) }
        DashboardMotion.entries.forEach { gate.set(it, true) }
        gate.reset()
        DashboardMotion.entries.forEach { gate.set(it, false) }
        gate.reset()
        assertEquals(listOf(true, false), calls)
    }

    @Test fun everyEightEventInterleavingAgreesWithIndependentLatestSourceStates() {
        val cases = DashboardMotion.entries.flatMap { listOf(it to false, it to true) }
        // Enumerate every four-event prefix and replay it followed by the reverse releases.
        for (a in cases) for (b in cases) for (c in cases) for (d in cases) {
            var actual = false
            val gate = DashboardScrollGate { actual = it }
            val prefix = listOf(a, b, c, d)
            val expected = BooleanArray(DashboardMotion.entries.size)
            for ((source, value) in prefix + prefix.asReversed().map { it.first to false }) {
                expected[source.ordinal] = value
                gate.set(source, value)
                assertEquals(expected.any { it }, actual)
            }
        }
    }
}
