package io.weave.client.ui

import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DashboardState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeMissingSourceUxTest {
    @Test fun failedConnectionDoesNotSendAnEmptyLibraryToTheExitPicker() {
        val empty = DashboardState(connectionState = ConnectionState.ERROR, coreAvailable = true, hasUsableSubscription = false)
        assertEquals(HeroAction.IMPORT, heroModel(empty).action)
        assertFalse(checkNotNull(heroIssue(empty)).offersExitChange)
        val usable = empty.copy(hasUsableSubscription = true)
        assertEquals(HeroAction.RETRY, heroModel(usable).action)
        assertTrue(checkNotNull(heroIssue(usable)).offersExitChange)
    }
}
