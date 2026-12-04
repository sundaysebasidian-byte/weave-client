package io.weave.client.core.vpn

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.util.Log
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.weave.client.MainActivity
import io.weave.client.core.ipc.CoreClient
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.RoutingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

class BootVpnReconnectDeviceTest {
    @Test fun consentAndPreviousConnectionSurviveOptInButManualStopDisarmsRecovery() = runBlocking {
        val settings = disposableSettings("weaveBootTest")
        val previous = settings.networkPreferences()
        val previousMode = settings.routingMode()
        settings.setReconnectAfterBoot(false)
        settings.setResumableConnection(false)
        settings.setRoutingMode(RoutingMode.DIRECT)
        settings.setIpv6Mode(Ipv6Mode.DUAL_STACK)
        try {
            assertFalse(settings.canResumeAfterBoot())
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                try {
                    connected(scenario)
                    assertFalse(settings.canResumeAfterBoot())
                    settings.setReconnectAfterBoot(true)
                    assertTrue(settings.canResumeAfterBoot())
                } finally {
                    scenario.onActivity { WeaveVpnService.stop(it) }
                    withTimeout(20_000) { VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED } }
                }
            }
            assertFalse(settings.canResumeAfterBoot())
        } finally {
            settings.setReconnectAfterBoot(previous.reconnectAfterBoot)
            settings.setIpv6Mode(previous.ipv6Mode)
            settings.setRoutingMode(previousMode)
        }
    }

    @Test fun prepareAConnectedSessionForAnExternalEmulatorReboot() = runBlocking {
        val settings = disposableSettings("weaveBootSetup")
        settings.setReconnectAfterBoot(true)
        settings.setRoutingMode(RoutingMode.DIRECT)
        settings.setIpv6Mode(Ipv6Mode.DUAL_STACK)
        ActivityScenario.launch(MainActivity::class.java).use { connected(it) }
        assertTrue(settings.canResumeAfterBoot())
    }

    @Test(timeout = 115_000)
    fun manualStopImmediatelyFollowedByStartKeepsTheNewSession() = runBlocking<Unit> {
        Log.i("WeaveRapidStop", "check disposable VPN consent")
        val settings = disposableSettings("weaveRapidStartStop")
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cm = context.getSystemService(ConnectivityManager::class.java)
        fun hasVpnRoute() = cm.getNetworkCapabilities(cm.activeNetwork)
            ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        check(!hasVpnRoute()) { "Start on a disconnected disposable emulator without system Always-on" }
        val oldMode = settings.routingMode()
        settings.setRoutingMode(RoutingMode.DIRECT)
        var attached = false
        var startIssued = false
        try {
            Log.i("WeaveRapidStop", "launch main activity without idle synchronization")
            onMainBounded {
                context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            withTimeout(15_000) {
                while (!onMainBounded { resumedWeaveActivity() }) delay(100)
            }
            Log.i("WeaveRapidStop", "main activity resumed; binding VPN state")
            onMainBounded {
                CoreClient.attach(context)
                attached = true
            }
            assertTrue("VPN state did not bind", CoreClient.awaitConnected(5_000))
            val disconnected = VpnRuntimeState.snapshot.value
            assertEquals(ConnectionState.DISCONNECTED, disconnected.state)

            onMainBounded {
                check(resumedWeaveActivity()) { "No foreground activity for the first VPN start" }
                WeaveVpnService.start(context)
                startIssued = true
            }
            Log.i("WeaveRapidStop", "first start command dispatched")
            val initial = awaitNewConnection(disconnected.revision, 30_000)
            assertEquals(initial.message, ConnectionState.CONNECTED, initial.state)
            assertTrue("VPN active route missing after first start", hasVpnRoute())
            check(initial.systemAlwaysOn == false && !initial.systemManagedSession) {
                "Use a disposable emulator without system Always-on"
            }

            onMainBounded {
                check(resumedWeaveActivity()) { "No foreground activity for the rapid restart" }
                WeaveVpnService.stop(context)
                WeaveVpnService.start(context)
                WeaveVpnService.start(context)
            }
            Log.i("WeaveRapidStop", "rapid stop/start/start commands dispatched")
            val resumed = awaitNewConnection(initial.revision, 30_000)
            assertEquals(resumed.message, ConnectionState.CONNECTED, resumed.state)
            assertTrue("VPN active route missing after rapid restart", hasVpnRoute())
            delay(500)
            assertEquals(ConnectionState.CONNECTED, VpnRuntimeState.snapshot.value.state)
            assertTrue("VPN disappeared after duplicate start", hasVpnRoute())
            Log.i("WeaveRapidStop", "new active VPN revision confirmed")
        } finally {
            try {
                val last = VpnRuntimeState.snapshot.value
                if (startIssued && (last.state != ConnectionState.DISCONNECTED || hasVpnRoute())) {
                    onMainBounded { WeaveVpnService.stop(context) }
                    val stopped = withTimeout(12_000) {
                        VpnRuntimeState.snapshot.first {
                            it.state == ConnectionState.DISCONNECTED && it.revision > last.revision
                        }
                    }
                    check(stopped.revision > last.revision)
                    Log.i("WeaveRapidStop", "manual stop confirmed")
                }
            } finally {
                if (attached) onMainBounded { CoreClient.detach() }
                settings.setRoutingMode(oldMode)
            }
        }
    }

    private fun resumedWeaveActivity(): Boolean =
        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .any { it is MainActivity }

    private suspend fun <T> onMainBounded(block: () -> T): T =
        withTimeout(6_000) { withContext(Dispatchers.Main) { block() } }

    private suspend fun awaitNewConnection(revision: Long, timeoutMs: Long): VpnRuntimeSnapshot =
        withTimeout(timeoutMs) {
            VpnRuntimeState.snapshot.first { it.revision > revision &&
                (it.state == ConnectionState.CONNECTED || it.state == ConnectionState.ERROR) }
        }

    /** Setup only. The host must reboot offline with system Always-on and observe without launching the app. */
    @Test fun prepareSystemOwnedOfflineBootWithAppAutoResumeDisabled() {
        val settings = disposableSettings("weaveSystemAlwaysOnSetup")
        settings.setRoutingMode(RoutingMode.DIRECT)
        settings.setReconnectAfterBoot(false)
        settings.setResumableConnection(false)
        assertFalse(settings.canResumeAfterBoot())
    }

    private fun disposableSettings(argument: String): RuntimeSettingsStore {
        assumeTrue(InstrumentationRegistry.getArguments().getString(argument) == "true")
        check(Build.HARDWARE == "ranchu")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(VpnService.prepare(context) == null)
        return RuntimeSettingsStore(context)
    }

    private suspend fun connected(scenario: ActivityScenario<MainActivity>) {
        scenario.onActivity { WeaveVpnService.start(it) }
        val state = withTimeout(40_000) {
            VpnRuntimeState.snapshot.first { it.state == ConnectionState.CONNECTED || it.state == ConnectionState.ERROR }
        }
        assertEquals(state.message, ConnectionState.CONNECTED, state.state)
    }
}
