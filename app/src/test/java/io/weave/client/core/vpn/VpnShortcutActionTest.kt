package io.weave.client.core.vpn

import io.weave.client.domain.ConnectionState
import org.junit.Assert.assertEquals
import org.junit.Test

class VpnShortcutActionTest {
    @Test fun systemOwnedAlwaysOpensSettingsEvenWhenTheTunnelHasAnError() {
        for (state in ConnectionState.entries) {
            assertEquals(VpnShortcutAction.SYSTEM_SETTINGS, VpnShortcutAction.forSession(state, true))
        }
    }

    @Test fun userCanStillControlAManuallyStartedVpn() {
        for (state in listOf(ConnectionState.CONNECTING, ConnectionState.CONNECTED)) {
            assertEquals(VpnShortcutAction.DISCONNECT, VpnShortcutAction.forSession(state, false))
        }
        for (state in listOf(ConnectionState.DISCONNECTED, ConnectionState.ERROR)) {
            assertEquals(VpnShortcutAction.CONNECT, VpnShortcutAction.forSession(state, false))
        }
    }
}
