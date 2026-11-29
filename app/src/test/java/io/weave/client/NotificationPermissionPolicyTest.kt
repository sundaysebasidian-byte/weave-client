package io.weave.client

import org.junit.Assert.assertEquals
import org.junit.Test

class NotificationPermissionPolicyTest {
    private fun choice(
        needsRuntime: Boolean = true,
        granted: Boolean = true,
        appEnabled: Boolean = true,
        channelBlocked: Boolean = false,
        requestedBefore: Boolean = false,
        rationale: Boolean = false,
    ) = notificationPermissionAction(needsRuntime, granted, appEnabled, channelBlocked, requestedBefore, rationale)

    @Test fun firstRequestIsExplicitAndDenialDoesNotForceAnotherPrompt() {
        assertEquals(NotificationPermissionAction.REQUEST, choice(granted = false, appEnabled = false))
        assertEquals(NotificationPermissionAction.OPEN_APP_SETTINGS,
            choice(granted = false, appEnabled = false, requestedBefore = true))
        assertEquals(NotificationPermissionAction.REQUEST,
            choice(granted = false, appEnabled = false, requestedBefore = true, rationale = true))
    }

    @Test fun onlyAMutedConnectionChannelOpensItsOwnSettings() {
        assertEquals(NotificationPermissionAction.OPEN_CONNECTION_CHANNEL, choice(channelBlocked = true))
        assertEquals(NotificationPermissionAction.OPEN_CONNECTION_CHANNEL, choice(needsRuntime = false, channelBlocked = true))
        assertEquals(NotificationPermissionAction.OPEN_APP_SETTINGS, choice(appEnabled = false, channelBlocked = true))
        assertEquals(NotificationPermissionAction.OPEN_APP_SETTINGS, choice(appEnabled = false, needsRuntime = false))
        assertEquals(NotificationPermissionAction.NONE, choice())
    }
}
