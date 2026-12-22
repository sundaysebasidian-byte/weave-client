package io.weave.client.ui

import io.weave.client.core.engine.EngineRuntimeSnapshot
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.DashboardState
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.SessionTraffic
import org.junit.Assert.*
import org.junit.Test

class DashboardRefreshPolicyTest {
    private val idle = EngineRuntimeSnapshot("test-node", "http", 25, 0, 0, 0)

    @Test fun `traffic polling stops on unavailable paths and follows the new revision`() {
        val ready = VpnRuntimeSnapshot(ConnectionState.CONNECTED, revision = 17, pathStatus = NetworkPathStatus.TUN_READY)
        assertEquals(17L, ready.dashboardTrafficRevision())
        assertEquals(17L, ready.copy(pathStatus = NetworkPathStatus.VERIFIED).dashboardTrafficRevision())
        assertNull(ready.copy(pathStatus = NetworkPathStatus.WAITING_NETWORK).dashboardTrafficRevision())
        assertNull(ready.copy(pathStatus = NetworkPathStatus.RECOVERING).dashboardTrafficRevision())
        assertNull(ready.copy(state = ConnectionState.DISCONNECTED).dashboardTrafficRevision())
        assertEquals(18L, ready.copy(revision = 18).dashboardTrafficRevision())
    }

    @Test fun `idle polling backs off only after three samples`() {
        val policy = DashboardRefreshPolicy()
        assertEquals(3_000L, policy.nextDelayMillis(idle))
        assertEquals(3_000L, policy.nextDelayMillis(idle))
        repeat(100) { assertEquals(15_000L, policy.nextDelayMillis(idle)) }
    }

    @Test fun `either traffic direction immediately restores active cadence`() {
        listOf(idle.copy(uploadBytesPerSecond = 1), idle.copy(downloadBytesPerSecond = 1)).forEach { active ->
            val policy = DashboardRefreshPolicy()
            repeat(4) { policy.nextDelayMillis(idle) }
            assertEquals(3_000L, policy.nextDelayMillis(active))
            assertEquals(3_000L, policy.nextDelayMillis(idle))
        }
    }

    @Test fun `failed telemetry is bounded and recovery samples start fresh`() {
        val policy = DashboardRefreshPolicy()
        repeat(100) { assertEquals(15_000L, policy.nextDelayMillis(null)) }
        assertEquals(3_000L, policy.nextDelayMillis(idle))
    }

    @Test fun `resumed visibility starts with a fresh policy`() {
        val previous = DashboardRefreshPolicy()
        repeat(4) { previous.nextDelayMillis(idle) }
        assertEquals(3_000L, DashboardRefreshPolicy().nextDelayMillis(idle))
    }

    @Test fun `ten minutes of idle UI needs at most 42 queries instead of 200`() {
        val policy = DashboardRefreshPolicy()
        var elapsed = 0L
        var queries = 0
        while (elapsed < 600_000L) {
            queries++
            elapsed += policy.nextDelayMillis(idle)
        }
        assertEquals(42, queries)
    }

    @Test fun aRouteWithoutASingleNodeFallsBackToTheSavedChoice() {
        val balanced = DashboardState().withRuntime(EngineRuntimeSnapshot("", "Mihomo", null, 10, 20, 0))
        assertEquals(null, balanced.activeNode)
        assertEquals(20L, balanced.downloadBytesPerSecond)
    }

    @Test fun `unchanged samples retain the identical dashboard and node`() {
        val state = DashboardState().withRuntime(idle)
        repeat(100) {
            assertSame(state, state.withRuntime(idle))
            assertSame(state.activeNode, state.withRuntime(idle).activeNode)
        }
    }

    @Test fun `traffic changes reuse node metadata and preserve control state`() {
        val state = DashboardState(
            connectionState = ConnectionState.CONNECTED,
            routingMode = RoutingMode.GLOBAL,
            coreAvailable = true,
            statusMessage = "status",
        ).withRuntime(idle)
        val next = state.withRuntime(idle.copy(downloadBytesPerSecond = 1024))
        assertSame(state.activeNode, next.activeNode)
        assertEquals(1024L, next.downloadBytesPerSecond)
        assertEquals(state.connectionState, next.connectionState)
        assertEquals(state.routingMode, next.routingMode)
        assertEquals(state.statusMessage, next.statusMessage)
        assertTrue(next.coreAvailable)
    }

    @Test fun `a foreground refresh can advance the session total while rates remain idle`() {
        val previous = DashboardState().withRuntime(idle.copy(sessionTraffic = SessionTraffic(0, 0)))
        val resumed = idle.copy(sessionTraffic = SessionTraffic(512, 1_048_064))
        val next = previous.withRuntime(resumed)
        assertEquals(1_048_576L, next.sessionTraffic?.totalBytes)
        assertSame(previous.activeNode, next.activeNode)
        assertSame(next, next.withRuntime(resumed))
        assertNull(next.withRuntime(idle).sessionTraffic?.totalBytes)
    }

    @Test fun `node changes and probe latency updates remain visible`() {
        val state = DashboardState().withRuntime(idle)
        val next = state.withRuntime(idle.copy(nodeName = "other", protocol = "hysteria2", latencyMs = 42))
        assertEquals("other", next.activeNode?.name)
        assertEquals("hysteria2", next.activeNode?.protocol)
        assertEquals(42, next.activeNode?.latencyMs)
        assertNotSame(state.activeNode, next.activeNode)
        assertNull(next.withRuntime(idle.copy(latencyMs = null)).activeNode?.latencyMs)
    }

    @Test fun `full flat window reuses the published snapshot`() {
        val full = List(40) { 0L }
        val repeated = appendTrafficHistorySample(full, 0L, 40)
        assertSame(full, repeated)
        val next = appendTrafficHistorySample(full, 100L, 40)
        assertNotSame(full, next)
        assertEquals(List(39) { 0L } + 100L, next)
        assertEquals(List(40) { 0L }, full)
    }

    @Test fun `mixed and flat samples match baseline values across the capacity boundary`() {
        var current: List<Long> = emptyList()
        var baseline: List<Long> = emptyList()
        val samples = listOf(0L, 1L, 0L, 15L, 15L, 15L, 15L, 15L, 0L, Long.MAX_VALUE)
        for (sample in samples) {
            baseline = (baseline + sample).takeLast(4)
            current = appendTrafficHistorySample(current, sample, 4)
            assertEquals(baseline, current)
        }
        assertEquals(listOf(15L, 15L, 0L, Long.MAX_VALUE), current)
    }

    @Test fun `partial updates copy only their own immutable history`() {
        val initial = listOf(2L, 3L)
        val next = appendTrafficHistorySample(initial, 4L, 40)
        assertNotSame(initial, next)
        assertEquals(listOf(2L, 3L, 4L), next)
        assertEquals(listOf(2L, 3L, 4L, 5L), appendTrafficHistorySample(next, 5L, 40))
        assertEquals(listOf(2L, 3L, 4L), next)
        assertEquals(listOf(2L, 3L), initial)
    }
}
