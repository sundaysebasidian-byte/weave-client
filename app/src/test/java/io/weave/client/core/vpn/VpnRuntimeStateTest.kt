package io.weave.client.core.vpn

import io.weave.client.domain.ConnectionState
import io.weave.client.domain.NetworkPathStatus
import org.junit.Assert.*
import org.junit.After
import org.junit.Test

class VpnRuntimeStateTest {
    @After fun reset() { VpnRuntimeState.update(ConnectionState.DISCONNECTED) }

    @Test fun `generic connected and a rollback cannot confirm a newly saved grant`() {
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        VpnRuntimeState.reportGrantReceipts(setOf("candidate"))
        assertTrue(VpnRuntimeState.snapshot.value.configuredGrantReceipts.isEmpty())
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        VpnRuntimeState.reportGrantReceipts(setOf("previous"))
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        assertTrue(VpnRuntimeState.snapshot.value.configuredGrantReceipts.isEmpty())
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        assertTrue(VpnRuntimeState.snapshot.value.configuredGrantReceipts.isEmpty())
        VpnRuntimeState.reportGrantReceipts(setOf("previous"))
        assertFalse("candidate" in VpnRuntimeState.snapshot.value.configuredGrantReceipts)
        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        assertTrue(VpnRuntimeState.snapshot.value.configuredGrantReceipts.isEmpty())
    }

    @Test fun `tunnel start is not reachability evidence`() {
        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        assertEquals(NetworkPathStatus.TUN_READY, VpnRuntimeState.snapshot.value.pathStatus)
        VpnRuntimeState.confirmReachable(VpnRuntimeState.snapshot.value.revision)
        assertEquals(NetworkPathStatus.VERIFIED, VpnRuntimeState.snapshot.value.pathStatus)
    }

    @Test fun `background restoration is revision bound and never claims internet verification`() {
        VpnRuntimeState.update(ConnectionState.CONNECTED, "offline")
        VpnRuntimeState.pathChanged(NetworkPathStatus.RECOVERING)
        val old = VpnRuntimeState.snapshot.value.revision
        VpnRuntimeState.pathChanged(NetworkPathStatus.RECOVERING)
        VpnRuntimeState.pathRestored(old)
        assertEquals(NetworkPathStatus.RECOVERING, VpnRuntimeState.snapshot.value.pathStatus)
        val revision = VpnRuntimeState.snapshot.value.revision
        VpnRuntimeState.pathRestored(revision)
        assertEquals(NetworkPathStatus.TUN_READY, VpnRuntimeState.snapshot.value.pathStatus)
        assertNull(VpnRuntimeState.snapshot.value.message)
        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        VpnRuntimeState.pathRestored(revision)
        assertEquals(NetworkPathStatus.INACTIVE, VpnRuntimeState.snapshot.value.pathStatus)
    }

    @Test fun `old probes cannot verify a new network or reconnect`() {
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        val old = VpnRuntimeState.snapshot.value.revision
        VpnRuntimeState.pathChanged(NetworkPathStatus.WAITING_NETWORK)
        VpnRuntimeState.confirmReachable(old)
        VpnRuntimeState.confirmReachable(VpnRuntimeState.snapshot.value.revision)
        assertEquals(NetworkPathStatus.WAITING_NETWORK, VpnRuntimeState.snapshot.value.pathStatus)
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        VpnRuntimeState.confirmReachable(old)
        assertEquals(NetworkPathStatus.TUN_READY, VpnRuntimeState.snapshot.value.pathStatus)
    }

    @Test fun `recovering and disconnected paths reject current revision evidence too`() {
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        assertTrue(VpnRuntimeState.acceptsEvidence(VpnRuntimeState.snapshot.value.revision))
        VpnRuntimeState.pathChanged(NetworkPathStatus.RECOVERING)
        val recovering = VpnRuntimeState.snapshot.value.revision
        assertFalse(VpnRuntimeState.acceptsEvidence(recovering))
        VpnRuntimeState.confirmReachable(recovering)
        assertEquals(NetworkPathStatus.RECOVERING, VpnRuntimeState.snapshot.value.pathStatus)
        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        assertFalse(VpnRuntimeState.acceptsEvidence(VpnRuntimeState.snapshot.value.revision))
    }

    @Test fun `one revision marks the offline wait and retires the previous tunnel evidence`() {
        VpnRuntimeState.mirror(VpnRuntimeSnapshot(
            state = ConnectionState.CONNECTED, pathStatus = NetworkPathStatus.VERIFIED,
            systemManagedSession = true, configuredGrantReceipts = setOf("previous"),
        ))
        val before = VpnRuntimeState.snapshot.value.revision
        VpnRuntimeState.waitingForNetwork("offline")
        val waiting = VpnRuntimeState.snapshot.value
        assertEquals(before + 1, waiting.revision)
        assertEquals(ConnectionState.CONNECTING, waiting.state)
        assertEquals(NetworkPathStatus.WAITING_NETWORK, waiting.pathStatus)
        assertTrue(waiting.systemManagedSession)
        assertTrue(waiting.configuredGrantReceipts.isEmpty())
        assertFalse(VpnRuntimeState.acceptsEvidence(waiting.revision))
        VpnRuntimeState.update(ConnectionState.ERROR, "exhausted")
        assertEquals(NetworkPathStatus.INACTIVE, VpnRuntimeState.snapshot.value.pathStatus)
    }

    @Test fun `system ownership survives transient status changes but clears when disconnected`() {
        VpnRuntimeState.mirror(VpnRuntimeSnapshot(state = ConnectionState.CONNECTED, systemManagedSession = true))
        assertNull(VpnRuntimeState.snapshot.value.systemAlwaysOn)
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        VpnRuntimeState.update(ConnectionState.ERROR)
        assertTrue(VpnRuntimeState.snapshot.value.systemManagedSession)
        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        assertFalse(VpnRuntimeState.snapshot.value.systemManagedSession)
    }
}
