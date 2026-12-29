package io.weave.client.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsPageScrollResetPolicyTest {
    @Test
    fun explicitSelectionDoesNotUndoLaterVerticalScroll() {
        val policy = SettingsPageScrollResetPolicy()
        var firstVisibleItem = 8
        val owner = policy.requested(4, alreadySettled = false)
        firstVisibleItem = 0 // Actual selection callback resets before navigation.
        assertEquals(0, firstVisibleItem)
        firstVisibleItem = 5 // User/bring-into-view scroll on selected page.
        policy.finished(owner, 4)
        if (policy.shouldResetOnSettled(4, 4)) firstVisibleItem = 0
        assertEquals(5, firstVisibleItem)
    }

    @Test
    fun settlementBeforeCoroutineFinalizationDoesNotReset() {
        val policy = SettingsPageScrollResetPolicy()
        val owner = policy.requested(4, alreadySettled = false)
        assertFalse(policy.shouldResetOnSettled(4, 4))
        policy.finished(owner, 4)
        assertTrue(policy.shouldResetOnSettled(5, 5))
    }

    @Test
    fun supersededOwnerAndIntermediateSettlementDoNotResetLatestSelection() {
        val policy = SettingsPageScrollResetPolicy()
        val oldOwner = policy.requested(2, alreadySettled = false)
        val newOwner = policy.requested(4, alreadySettled = false)
        assertFalse(policy.shouldResetOnSettled(2, 2))
        policy.finished(oldOwner, 2)
        assertFalse(policy.shouldResetOnSettled(4, 4))
        policy.finished(newOwner, 4)
        assertTrue(policy.shouldResetOnSettled(6, 6))
    }

    @Test
    fun obsoleteQueuedPageCannotResetCurrentPage() {
        val policy = SettingsPageScrollResetPolicy()
        assertFalse(policy.shouldResetOnSettled(2, 4))
        val owner = policy.requested(4, alreadySettled = false)
        policy.finished(owner, 4)
        assertFalse(policy.shouldResetOnSettled(2, 4))
        assertFalse(policy.shouldResetOnSettled(4, 4))
    }

    @Test
    fun directSwipeOrScrubOwnsNextSettlementEvenIfExplicitNavigationWasPending() {
        val policy = SettingsPageScrollResetPolicy()
        val previous = policy.requested(4, alreadySettled = false)
        policy.userNavigationStarted()
        policy.finished(previous, 2)
        assertTrue(policy.shouldResetOnSettled(2, 2))
    }

    @Test
    fun explicitAlreadySettledReselectDoesNotDisarmFutureAccessibilityNavigation() {
        val policy = SettingsPageScrollResetPolicy()
        policy.requested(4, alreadySettled = true)
        assertTrue(policy.shouldResetOnSettled(5, 5))
    }

    @Test
    fun canceledNavigationDoesNotDisarmDifferentLaterPage() {
        val policy = SettingsPageScrollResetPolicy()
        val owner = policy.requested(4, alreadySettled = false)
        policy.finished(owner, 1)
        assertFalse(policy.shouldResetOnSettled(1, 1))
        assertTrue(policy.shouldResetOnSettled(2, 2))
    }

    @Test
    fun restoredPageHasNoExplicitOwnerAndUnsolicitedSettlementResets() {
        val policy = SettingsPageScrollResetPolicy()
        assertTrue(policy.shouldResetOnSettled(3, 3))
    }

    @Test
    fun searchRequestAndRapidReturnKeepNewOwner() {
        val policy = SettingsPageScrollResetPolicy()
        policy.requested(4, alreadySettled = false)
        policy.requested(0, alreadySettled = false)
        assertFalse(policy.shouldResetOnSettled(4, 4))
        assertFalse(policy.shouldResetOnSettled(0, 0))
        assertTrue(policy.shouldResetOnSettled(1, 1))
    }
}
