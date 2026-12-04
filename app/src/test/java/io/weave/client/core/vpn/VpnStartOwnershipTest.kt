package io.weave.client.core.vpn

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class VpnStartOwnershipTest {
    @Test fun olderAndroidRemembersExplicitSystemStartAcrossAppCommands() {
        val owner = VpnStartOwnership()
        owner.observeStart(true)
        owner.observeStart(false)
        assertTrue(owner.isSystemManaged(null))
    }

    @Test fun manualOrStickyStartDoesNotProveSystemOwnership() {
        val owner = VpnStartOwnership()
        owner.observeStart(false)
        assertFalse(owner.isSystemManaged(null))
    }

    @Test fun revokeOrDestroyClearsOldSystemSession() {
        val owner = VpnStartOwnership()
        owner.observeStart(true)
        owner.clear()
        assertFalse(owner.isSystemManaged(null))
    }

    @Test fun newAndroidPolicyWinsOverOldStartSource() {
        val owner = VpnStartOwnership()
        assertTrue(owner.isSystemManaged(true))
        owner.observeStart(true)
        assertFalse(owner.isSystemManaged(false))
    }
}
