package io.weave.client.core.ipc

import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.NetworkPathStatus
import org.junit.Assert.*
import org.junit.Test

class TaskerStatusTest {
    private val installed = VpnRuntimeSnapshot(
        state = ConnectionState.CONNECTED,
        pathStatus = NetworkPathStatus.TUN_READY,
        message = "Fixture contains an endpoint diagnostic",
    )

    @Test fun reportsOnlyCurrentCoarseStateAndNeverMessage() {
        assertEquals("disconnected", taskerStatus(installed.copy(state = ConnectionState.DISCONNECTED)))
        assertEquals("connecting", taskerStatus(installed.copy(state = ConnectionState.CONNECTING)))
        assertEquals("unavailable", taskerStatus(installed.copy(state = ConnectionState.ERROR)))
        assertEquals("connected", taskerStatus(installed))
        assertEquals("connected", taskerStatus(installed.copy(pathStatus = NetworkPathStatus.VERIFIED)))
    }

    @Test fun doesNotReportConnectedWhileRecoveringOrBeforeTunnelReady() {
        listOf(NetworkPathStatus.WAITING_NETWORK, NetworkPathStatus.RECOVERING).forEach {
            assertEquals("recovering", taskerStatus(installed.copy(pathStatus = it)))
        }
        listOf(NetworkPathStatus.INACTIVE, NetworkPathStatus.STARTING).forEach {
            assertEquals("unavailable", taskerStatus(installed.copy(pathStatus = it)))
        }
    }

    @Test fun exactIdentityAndCurrentGrantAreBothRequiredOnEveryRead() {
        val tasker = "net.dinglisch.android.taskerm"
        var grant = false
        var checks = 0
        fun call(name: String? = tasker, uid: Int = 11001, actualUid: Int? = 11001) =
            mayReadTaskerStatus(name, uid, { actualUid }) { checks++; grant }
        assertFalse(call())
        grant = true
        assertTrue(call())
        assertTrue(call())
        assertFalse(call("com.example.tasker.clone"))
        assertFalse(call(uid = 11002))
        assertFalse(call(name = null))
        assertFalse(call(actualUid = null))
        assertEquals(3, checks)
        grant = false
        assertFalse(call())
        assertEquals(4, checks)
    }
}
