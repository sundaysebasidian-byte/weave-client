package io.weave.client.core.vpn

import io.weave.client.core.diagnostics.PrivacyConfiguration
import io.weave.client.core.ipc.taskerStatus
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.RetainedConfiguration
import io.weave.client.domain.RoutingMode
import org.junit.Assert.*
import org.junit.After
import org.junit.Test

class VpnRuntimeStateTest {
    @After fun reset() { VpnRuntimeState.update(ConnectionState.DISCONNECTED) }

    @Test fun `generic connected and a rollback cannot confirm a newly saved grant`() {
        VpnRuntimeState.tunnelConnected(null, NetworkPathStatus.TUN_READY, Ipv6Mode.DUAL_STACK, setOf("candidate"))
        assertEquals(setOf("candidate"), VpnRuntimeState.snapshot.value.configuredGrantReceipts)
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        assertTrue(VpnRuntimeState.snapshot.value.configuredGrantReceipts.isEmpty())
        VpnRuntimeState.update(ConnectionState.CONNECTED)
        assertTrue(VpnRuntimeState.snapshot.value.configuredGrantReceipts.isEmpty())
        VpnRuntimeState.tunnelConnected("rollback", NetworkPathStatus.TUN_READY, Ipv6Mode.IPV4_ONLY, setOf("previous"))
        assertEquals(setOf("previous"), VpnRuntimeState.snapshot.value.configuredGrantReceipts)
        assertFalse("candidate" in VpnRuntimeState.snapshot.value.configuredGrantReceipts)
        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        assertTrue(VpnRuntimeState.snapshot.value.configuredGrantReceipts.isEmpty())
    }

    @Test fun `rejected reload retains installed facts without granting offline reachability`() {
        VpnRuntimeState.mirror(VpnRuntimeSnapshot(
            state = ConnectionState.CONNECTING, revision = 42, systemManagedSession = true,
        ))
        VpnRuntimeState.tunnelConnected("rejected", NetworkPathStatus.WAITING_NETWORK, Ipv6Mode.DUAL_STACK, setOf("old"))
        val retained = VpnRuntimeState.snapshot.value
        assertEquals(43L, retained.revision)
        assertTrue(retained.systemManagedSession)
        assertEquals("rejected", retained.message)
        assertEquals("recovering", taskerStatus(retained))
        assertEquals(setOf("old"), retained.configuredGrantReceipts)
        assertEquals(Ipv6Mode.DUAL_STACK, retained.installedTunIpMode)
        assertNull(retained.appliedTunIpMode())
        VpnRuntimeState.confirmReachable(retained.revision)
        assertEquals(retained, VpnRuntimeState.snapshot.value)
        VpnRuntimeState.pathChanged(NetworkPathStatus.RECOVERING)
        assertFalse(VpnRuntimeState.pathRestored(retained.revision))
        assertTrue(VpnRuntimeState.pathRestored(VpnRuntimeState.snapshot.value.revision))
        val ready = VpnRuntimeState.snapshot.value
        assertEquals(Ipv6Mode.DUAL_STACK, ready.appliedTunIpMode())
        assertEquals("connected", taskerStatus(ready))
        assertEquals(NetworkPathStatus.TUN_READY, ready.pathStatus)
    }

    @Test fun `late network updates cannot mark a disconnected or starting session ready`() {
        for (state in listOf(ConnectionState.DISCONNECTED, ConnectionState.CONNECTING, ConnectionState.ERROR)) {
            VpnRuntimeState.update(state)
            val before = VpnRuntimeState.snapshot.value
            VpnRuntimeState.pathChanged(NetworkPathStatus.TUN_READY)
            VpnRuntimeState.pathChanged(NetworkPathStatus.WAITING_NETWORK)
            assertEquals(before, VpnRuntimeState.snapshot.value)
        }
    }

    @Test fun `a recovery keeps the session clock and only a disconnect resets it`() {
        fun connect() = VpnRuntimeState.tunnelConnected(null, NetworkPathStatus.TUN_READY, Ipv6Mode.DUAL_STACK, emptySet())
        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        connect()
        val started = VpnRuntimeState.snapshot.value.connectedSince
        assertTrue(started > 0)
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        assertEquals(started, VpnRuntimeState.snapshot.value.connectedSince)
        connect()
        assertEquals(started, VpnRuntimeState.snapshot.value.connectedSince)
        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        assertEquals(0L, VpnRuntimeState.snapshot.value.connectedSince)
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

    @Test fun rejectedSettingsSurvivePathUpdatesButDoNotOutliveTheTunnel() {
        val failure = RetainedConfiguration(RoutingMode.DIRECT, RuntimeFailure.NO_SUBSCRIPTION.message)
        fun retained() = VpnRuntimeState.tunnelConnected(
            "rejected", NetworkPathStatus.WAITING_NETWORK, Ipv6Mode.DUAL_STACK, emptySet(), failure,
        )
        retained()
        VpnRuntimeState.pathChanged(NetworkPathStatus.RECOVERING)
        assertTrue(VpnRuntimeState.pathRestored(VpnRuntimeState.snapshot.value.revision))
        VpnRuntimeState.confirmReachable(VpnRuntimeState.snapshot.value.revision)
        val verified = VpnRuntimeState.snapshot.value
        assertNull(verified.message)
        assertEquals(failure, verified.retainedConfiguration)
        VpnRuntimeState.pathChanged(NetworkPathStatus.WAITING_NETWORK)
        assertEquals(failure, VpnRuntimeState.snapshot.value.retainedConfiguration)
        VpnRuntimeState.tunnelConnected(null, NetworkPathStatus.TUN_READY, Ipv6Mode.IPV4_ONLY, emptySet())
        assertNull(VpnRuntimeState.snapshot.value.retainedConfiguration)
        retained()
        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
        assertNull(VpnRuntimeState.snapshot.value.retainedConfiguration)
    }

    @Test fun installedEvidenceFollowsOneTunnelAndIsRetiredWithIt() {
        val config = PrivacyConfiguration.from(RoutingMode.DIRECT, NetworkPreferences(), emptyList(), null)
        fun installed() = VpnRuntimeState.tunnelConnected(
            null, NetworkPathStatus.TUN_READY, config.ipv6Mode, emptySet(), installedPrivacy = config,
        )
        installed()
        VpnRuntimeState.pathChanged(NetworkPathStatus.WAITING_NETWORK)
        assertEquals(config, VpnRuntimeState.snapshot.value.installedPrivacy)
        VpnRuntimeState.reportInstalledTunIpMode(null)
        assertNull(VpnRuntimeState.snapshot.value.installedPrivacy)
        for (state in listOf(ConnectionState.CONNECTING, ConnectionState.DISCONNECTED, ConnectionState.ERROR)) {
            installed()
            VpnRuntimeState.update(state)
            assertNull(VpnRuntimeState.snapshot.value.installedPrivacy)
        }
    }
}
