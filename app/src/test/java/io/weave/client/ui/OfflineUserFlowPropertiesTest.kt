package io.weave.client.ui

import io.weave.client.NotificationPermissionAction
import io.weave.client.domain.WeavePalette
import io.weave.client.notificationPermissionAction
import io.weave.client.transfer.ReviewedPaletteChange
import org.junit.Assert.*
import org.junit.Test

class OfflineUserFlowPropertiesTest {
    @Test fun aStaleAppearancePreviewNeverReplacesANewerUserSelection() {
        for (before in WeavePalette.entries) for (after in WeavePalette.entries) for (current in WeavePalette.entries) {
            val plan = ReviewedPaletteChange(before, after)
            val writes = mutableListOf<WeavePalette>()
            if (before == current) plan.apply(current, writes::add)
            else assertThrows(IllegalStateException::class.java) { plan.apply(current, writes::add) }
            assertEquals(if (before == current) listOf(after) else emptyList(), writes)
        }
    }

    @Test fun aDismissedOrWrongGuideStepCannotConsumeAnyLateAction() {
        for (step in QuickStartStep.entries) for (action in QuickStartAction.entries) {
            val idle = QuickStartState(visible = true, step = step)
            val started = idle.beginAction(action)
            if (started.action == QuickStartAction.NONE) assertEquals(idle, started)
            else {
                assertEquals(step.name, started.action.name)
                for (other in QuickStartAction.entries) assertEquals(started, started.beginAction(other))
            }
            for (finished in listOf(started.dismiss(), started.cancelAction(), started.restored())) {
                val rejected: () -> Boolean = { fail("late callback evaluated for $finished"); false }
                assertEquals(finished, finished.imported(rejected))
                assertEquals(finished, finished.selected(rejected))
            }
            if (started.action != QuickStartAction.IMPORT) {
                assertEquals(started, started.imported { error("wrong step examined import data") })
            }
            if (started.action != QuickStartAction.NODE) {
                assertEquals(started, started.selected { error("wrong step examined a selection") })
            }
        }
    }

    @Test fun notificationGuidanceRequestsOnlyAnAvailableMissingPermission() {
        for (mask in 0 until 64) {
            fun flag(bit: Int) = mask and (1 shl bit) != 0
            val (runtime, granted, enabled) = listOf(flag(0), flag(1), flag(2))
            val blocked = flag(3); val asked = flag(4); val rationale = flag(5)
            val result = notificationPermissionAction(runtime, granted, enabled, blocked, asked, rationale)
            val canAsk = runtime && !granted && (!asked || rationale)
            assertEquals("mask=$mask", canAsk, result == NotificationPermissionAction.REQUEST)
            if (runtime && !granted && !canAsk) assertEquals(NotificationPermissionAction.OPEN_APP_SETTINGS, result)
            if (!runtime || granted) {
                if (!enabled) assertEquals(NotificationPermissionAction.OPEN_APP_SETTINGS, result)
                else assertEquals(if (blocked) NotificationPermissionAction.OPEN_CONNECTION_CHANNEL
                    else NotificationPermissionAction.NONE, result)
            }
        }
    }

    @Test fun oldGestureCallbacksCannotReleaseTheNewGestureOrIndependentTabOwners() {
        for (seed in 0 until 192) {
            val random = kotlin.random.Random(seed)
            val gate = PagerNavigationGate()
            val tabOwners = (0 until random.nextInt(1, 8)).toMutableList()
            tabOwners.forEach { gate.beginTabAnimation() }
            val expired = List(random.nextInt(1, 12)) { gate.beginScrub(); gate.beginScrubSettle() }
            val current = gate.beginScrub()
            assertTrue(gate.scrubbing)
            val done = mutableListOf<() -> Unit>()
            for (old in expired) repeat(2) { done.add { assertFalse(gate.endScrubSettle(old)) } }
            for (owner in tabOwners.toList()) done.add { tabOwners.remove(owner); gate.endTabAnimation() }
            var ownsScrub = true
            done.add {
                assertTrue(gate.scrubbing)
                assertEquals(current, gate.beginScrubSettle())
                assertTrue(gate.busy)
                assertTrue(gate.endScrubSettle(current))
                ownsScrub = false
            }
            for (finish in done.shuffled(random)) {
                finish()
                assertEquals("seed=$seed", ownsScrub || tabOwners.isNotEmpty(), gate.busy)
            }
            assertFalse(gate.busy)
        }
    }
}
