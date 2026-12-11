package io.weave.client.core.vpn

import io.weave.client.core.engine.EngineRuntimeSnapshot
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DashboardState
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.ui.WeaveStatusTone
import io.weave.client.ui.HeroDetail
import io.weave.client.ui.heroModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class RuntimePresentationLifecycleTest {
    private val runtime = VpnRuntimeState
    private val state get() = runtime.snapshot.value
    @Before @After fun reset() { runtime.update(ConnectionState.DISCONNECTED) }
    private fun install(online: Boolean = true, message: String? = null) =
        runtime.installedRuntime(message, online, Ipv6Mode.IPV4_ONLY, setOf("fixture-grant"))
    private fun detail() = heroModel(DashboardState(
        connectionState = state.state, networkPathStatus = state.pathStatus,
    )).detail

    @Test fun aSubscriberNeverSeesAnEmptyOrPrematurelyOnlineInstall() = runBlocking {
        runtime.update(ConnectionState.CONNECTING)
        val events = mutableListOf<VpnRuntimeSnapshot>()
        val collection = launch(Dispatchers.Unconfined) { runtime.snapshot.collect { events += it } }
        try {
            install(online = false)
            val change = events.drop(1).single()
            assertEquals(NetworkPathStatus.WAITING_NETWORK, change.pathStatus)
            assertEquals(Ipv6Mode.IPV4_ONLY, change.installedTunIpMode)
            assertEquals(setOf("fixture-grant"), change.configuredGrantReceipts)
            assertEquals(HeroDetail.WAITING_NETWORK, detail())
            assertNull(change.appliedTunIpMode())
        } finally { collection.cancelAndJoin() }
    }

    @Test fun oldChecksAndExitNamesCannotVerifyOrLabelANewInstall() {
        install()
        val prior = state.revision
        assertTrue(runtime.exitChanged(prior, "old fixture"))
        runtime.confirmReachable(prior)
        install()
        assertNull(runtime.exitName.value)
        runtime.confirmReachable(prior)
        assertFalse(runtime.exitChanged(prior, "old fixture"))
        assertEquals(HeroDetail.REACHABILITY_UNCHECKED, detail())
    }

    @Test fun aPhysicalLossClearsTheExitAndItsProofAndDoesNotPollTheCore() {
        install()
        runtime.exitChanged(state.revision, "old fixture")
        runtime.confirmReachable(state.revision)
        runtime.upstreamChanged(false)
        val policy = TrafficNotificationPolicy()
        assertNull(runtime.exitName.value)
        assertFalse(runtime.exitChanged(state.revision, "late sample"))
        assertEquals("等待网络", state.shortcutStatus().source)
        assertEquals(HeroDetail.WAITING_NETWORK, detail())
        assertEquals(TrafficNotificationPolicy.IDLE_INTERVAL_MS, policy.sample(
            { TrafficSurface.WIDGET }, { error("No current path should query the core") },
        ) { _, _ -> error("Widget must not post a notification") })
        assertNotNull(state.message)
        runtime.upstreamChanged(true)
        assertNull(state.message)
        assertEquals(Ipv6Mode.IPV4_ONLY, state.appliedTunIpMode())
        assertEquals(setOf("fixture-grant"), state.configuredGrantReceipts)
        assertNotNull(policy.sample({ TrafficSurface.WIDGET }, {
            EngineRuntimeSnapshot("new fixture", "", null, 0, 0, 0)
        }) { _, _ -> error("Widget must not post a notification") })
        assertEquals("new fixture", runtime.exitName.value)
    }

    @Test fun callbackAfterStopCannotReviveTheHomePathOrSilenceAnError() {
        for (terminal in listOf(ConnectionState.DISCONNECTED, ConnectionState.ERROR)) {
            runtime.update(terminal, "terminal fixture")
            val before = state
            runtime.upstreamChanged(true)
            runtime.upstreamChanged(false)
            runtime.pathChanged(NetworkPathStatus.RECOVERING)
            runtime.waitingForStartupNetwork("old start")
            runtime.serviceDestroyed()
            assertEquals(before, state)
        }
    }

    @Test fun destroyingALiveOrStartingServiceClearsItsOwnershipAndExit() {
        for (live in listOf(ConnectionState.CONNECTED, ConnectionState.CONNECTING)) {
            runtime.mirror(VpnRuntimeSnapshot(state = live, systemManagedSession = true,
                pathStatus = NetworkPathStatus.TUN_READY, installedTunIpMode = Ipv6Mode.DUAL_STACK,
                configuredGrantReceipts = setOf("fixture")))
            if (live == ConnectionState.CONNECTED) runtime.exitChanged(state.revision, "fixture")
            runtime.serviceDestroyed()
            assertEquals(ConnectionState.DISCONNECTED, state.state)
            assertEquals(NetworkPathStatus.INACTIVE, state.pathStatus)
            assertFalse(state.systemManagedSession)
            assertNull(runtime.exitName.value)
            assertTrue(state.configuredGrantReceipts.isEmpty())
        }
    }

    @Test fun anOrdinaryStartKeepsItsProgressToneAndNeverShowsVerified() {
        runtime.update(ConnectionState.CONNECTING)
        val model = heroModel(DashboardState(connectionState = state.state, networkPathStatus = state.pathStatus))
        assertEquals(HeroDetail.ESTABLISHING, model.detail)
        assertEquals(WeaveStatusTone.PROGRESS, model.tone)
    }

    @Test fun waitingFlappingRetryAndInstallKeepDifferentVisiblePhases() = runBlocking {
        withTimeout(5_000) {
            val gate = AutomaticVpnStart()
            val waits = Channel<Unit>(Channel.UNLIMITED)
            val attempting = Channel<Unit>(Channel.UNLIMITED)
            val canInstall = Channel<Boolean>()
            var online = false
            runtime.update(ConnectionState.CONNECTING)
            val revision = state.revision
            val run = async(start = CoroutineStart.UNDISPATCHED) {
                gate.await({ true }, { online }, {
                    runtime.waitingForStartupNetwork("waiting")
                    waits.trySend(Unit)
                }) {
                    assertTrue(runtime.resumeStartupAttempt())
                    attempting.trySend(Unit)
                    if (canInstall.receive()) "installed" else null
                }
            }
            waits.receive()
            repeat(2) { index ->
                assertEquals(HeroDetail.WAITING_NETWORK, detail())
                assertEquals(ShortcutStatus.WAITING, state.shortcutStatus())
                online = true
                gate.changed()
                attempting.receive()
                assertEquals(HeroDetail.ESTABLISHING, detail())
                assertEquals(ShortcutStatus.STARTING, state.shortcutStatus())
                assertEquals(revision, state.revision)
                assertNull(state.message)
                assertFalse(runtime.acceptsEvidence(revision))
                if (index == 0) {
                    online = false
                    gate.changed()
                    canInstall.send(false)
                    waits.receive()
                } else canInstall.send(true)
            }
            assertEquals("installed", run.await())
            install()
            assertFalse(runtime.resumeStartupAttempt())
            assertEquals(HeroDetail.REACHABILITY_UNCHECKED, detail())
        }
    }

    @Test fun waitingAtStartupIsNotReportedAsEstablishingOrAsAUsableTunnel() {
        runtime.update(ConnectionState.CONNECTING)
        val revision = state.revision
        runtime.waitingForStartupNetwork("waiting fixture")
        assertEquals(revision, state.revision)
        assertEquals("等待网络", state.shortcutStatus().source)
        assertEquals(HeroDetail.WAITING_NETWORK, detail())
        assertFalse(runtime.acceptsEvidence(revision))
        install()
        runtime.waitingForStartupNetwork("late fixture")
        assertEquals(HeroDetail.REACHABILITY_UNCHECKED, detail())
    }

    @Test fun aRejectedConfigKeepsThePreviousFactsWithoutClaimingReachability() {
        runtime.update(ConnectionState.CONNECTING)
        install(online = false, message = "rejected fixture")
        runtime.upstreamChanged(true)
        assertEquals("rejected fixture", state.message)
        assertEquals(NetworkPathStatus.TUN_READY, state.pathStatus)
        assertEquals(Ipv6Mode.IPV4_ONLY, state.appliedTunIpMode())
        assertEquals(setOf("fixture-grant"), state.configuredGrantReceipts)
    }

    @Test fun compactSurfacesDistinguishFailuresAndRecoveryFromIdle() {
        runtime.update(ConnectionState.DISCONNECTED)
        assertEquals("未连接", state.shortcutStatus().source)
        runtime.update(ConnectionState.ERROR)
        assertEquals("连接未建立", state.shortcutStatus().source)
        runtime.update(ConnectionState.CONNECTING)
        assertEquals("正在恢复", state.shortcutStatus().source)
        assertEquals(HeroDetail.RECOVERING, detail())
        install()
        runtime.pathChanged(NetworkPathStatus.RECOVERING)
        assertEquals("正在恢复", state.shortcutStatus().source)
    }
}
