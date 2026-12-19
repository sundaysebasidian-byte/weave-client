package io.weave.client.core.vpn

import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import io.weave.client.BuildConfig
import io.weave.client.MainActivity
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.DirectExposure
import io.weave.client.core.diagnostics.ObservatoryState
import io.weave.client.core.ipc.CoreClient
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.RetainedConfiguration
import io.weave.client.domain.RoutingMode
import io.weave.client.subscription.SubscriptionRepository
import io.weave.client.ui.AppViewModel
import io.weave.client.ui.StartupProfile
import io.weave.client.ui.localizeWeaveText
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CompletableDeferred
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

    @Test(timeout = 170_000)
    fun removingUiTaskKeepsTheVpnRunning() = runBlocking<Unit> {
        val settings = disposableSettings("weaveTaskRemoval")
        check(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cm = context.getSystemService(ConnectivityManager::class.java)
        fun route() = cm.activeNetwork?.takeIf {
            cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
        check(route() == null) { "Start disconnected on a disposable emulator" }
        val oldMode = settings.routingMode()
        settings.setRoutingMode(RoutingMode.DIRECT)
        var started = false
        var attached = false
        try {
            // Launch without waiting for an idle queue (the home screen has an animation).
            onMainBounded {
                context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            withTimeout(15_000) {
                while (!onMainBounded { resumedWeaveActivity() }) delay(100)
            }
            onMainBounded {
                CoreClient.attach(context)
                attached = true
            }
            check(CoreClient.awaitConnected(5_000))
            val previous = VpnRuntimeState.snapshot.value
            check(previous.state == ConnectionState.DISCONNECTED)
            onMainBounded {
                WeaveVpnService.start(context)
                started = true
            }
            val state = awaitNewConnection(previous.revision, 40_000)
            assertEquals(state.message, ConnectionState.CONNECTED, state.state)
            check(state.systemAlwaysOn == false && !state.systemManagedSession)
            val before = checkNotNull(route())
            onMainBounded {
                // Do not keep a test binding to :vpn while the task is gone.
                CoreClient.detach()
                attached = false
                ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                    .filterIsInstance<MainActivity>().single().finishAndRemoveTask()
            }
            withTimeout(10_000) {
                while (CoreClient.connectionReady.value || onMainBounded { resumedWeaveActivity() }) delay(50)
            }
            repeat(12) {
                delay(250)
                assertEquals("a healthy TUN must not be torn down on swipe", before, route())
            }
            val api = CoreApi(context)
            assertTrue("controller unavailable without UI", api.controllerReady())
            InstrumentationRegistry.getArguments().getString("weaveBackgroundFixturePort")?.let {
                verifyBackgroundHandover(cm, api, it.toInt())
            }
        } finally {
            try {
                if (attached) onMainBounded { CoreClient.detach() }
                if (started) {
                    onMainBounded { WeaveVpnService.stop(context) }
                    withTimeout(12_000) { while (route() != null) delay(100) }
                    delay(2_500)
                    assertTrue("task removal undid a manual disconnect", route() == null)
                }
            } finally {
                settings.setRoutingMode(oldMode)
            }
        }
    }

    /**
     * Opt-in ranchu only. Host loopback sends "weave-fixture\n" on accept and waits for EOF.
     * Each leg must create a new flow in the local core, not merely reach the host outside VPN.
     */
    @Suppress("DEPRECATION")
    private suspend fun verifyBackgroundHandover(cm: ConnectivityManager, api: CoreApi, port: Int) {
        check(port in 1024..65535)
        fun physical(transport: Int) = cm.allNetworks.any { network ->
            cm.getNetworkCapabilities(network)?.let {
                it.hasTransport(transport) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN) &&
                    it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            } == true
        }
        val seen = mutableSetOf<String>()
        suspend fun exchange(transport: Int) {
            withTimeout(30_000) {
                while (!physical(transport) ||
                    (transport == NetworkCapabilities.TRANSPORT_CELLULAR && physical(NetworkCapabilities.TRANSPORT_WIFI)) ||
                    cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != true
                ) delay(100)
            }
            delay(2_500)
            assertFalse("UI must remain detached", CoreClient.connectionReady.value)
            withContext(Dispatchers.IO) {
                Socket(Proxy.NO_PROXY).use { socket ->
                    socket.soTimeout = 5_000
                    socket.connect(InetSocketAddress("10.0.2.2", port), 5_000)
                    socket.getOutputStream().write(1)
                    assertEquals("weave-fixture", socket.getInputStream().bufferedReader().readLine())
                    withTimeout(4_000) {
                        while (true) {
                            val flow = api.connections().connections.firstOrNull {
                                it.destination == "10.0.2.2:$port" && it.network.equals("tcp", ignoreCase = true) &&
                                    it.id !in seen && it.downloadBytes > 0L
                            }
                            if (flow != null) {
                                seen += flow.id
                                break
                            }
                            delay(100)
                        }
                    }
                }
            }
            Log.i("WeaveAcceptance", "BACKGROUND_HANDOVER transport=$transport fresh-core-flow")
        }
        check(physical(NetworkCapabilities.TRANSPORT_WIFI)) { "Start the disposable guest on Wi-Fi" }
        exchange(NetworkCapabilities.TRANSPORT_WIFI)
        val exerciseSleep = InstrumentationRegistry.getArguments().getString("weaveGuardSleep") == "true"
        suspend fun display(on: Boolean) {
            val shell = InstrumentationRegistry.getInstrumentation().uiAutomation
            val key = if (on) "KEYCODE_WAKEUP" else "KEYCODE_SLEEP"
            ParcelFileDescriptor.AutoCloseInputStream(shell.executeShellCommand("input keyevent $key")).use { it.readBytes() }
            val power = InstrumentationRegistry.getInstrumentation().targetContext
                .getSystemService(android.os.PowerManager::class.java)
            withTimeout(10_000) { while (power.isInteractive != on) delay(100) }
        }
        try {
            if (exerciseSleep) {
                display(false)
                exchange(NetworkCapabilities.TRANSPORT_WIFI)
            }
            try {
                wifi(false)
                exchange(NetworkCapabilities.TRANSPORT_CELLULAR)
            } finally {
                wifi(true)
                if (exerciseSleep) {
                    // A sleeping emulator can defer discovery beyond the handover window.
                    delay(1_000)
                    val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
                    ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand("cmd wifi start-scan")).use { it.readBytes() }
                }
            }
            exchange(NetworkCapabilities.TRANSPORT_WIFI)
        } finally {
            if (exerciseSleep) display(true)
        }
        if (exerciseSleep) exchange(NetworkCapabilities.TRANSPORT_WIFI)
    }

    private suspend fun foregroundModel(context: Context): AppViewModel {
        val profile = StartupProfile.read(context.applicationContext as android.app.Application)
        onMainBounded {
            context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
        withTimeout(15_000) { while (!onMainBounded { resumedWeaveActivity() }) delay(100) }
        return onMainBounded {
            val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
                .filterIsInstance<MainActivity>().single()
            val factory = viewModelFactory { initializer { AppViewModel(activity.application, profile) } }
            ViewModelProvider(activity, factory)[AppViewModel::class.java]
        }
    }

    private suspend fun emulatorCommand(command: String) = withContext(Dispatchers.IO) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        ParcelFileDescriptor.AutoCloseInputStream(ui.executeShellCommand(command)).bufferedReader().use { it.readText() }
    }

    private suspend fun wifi(enable: Boolean) {
        emulatorCommand(if (enable) "svc wifi enable" else "svc wifi disable")
    }

    @Test(timeout = 100_000)
    fun savesWhileWaitingForNetworkUseOneFreshTunnel() = runBlocking<Unit> {
        val settings = disposableSettings("weaveStartupSaves")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(BuildConfig.DEBUG && context.packageName == "io.weave.client.next.acceptance")
        val cm = context.getSystemService(ConnectivityManager::class.java)
        check(cm.activeNetwork == null && !settings.hasResumableConnection())
        val oldMode = settings.routingMode()
        val oldIp = settings.networkPreferences().ipv6Mode
        val tunnels = ConcurrentHashMap.newKeySet<Network>()
        val interfaces = ConcurrentHashMap.newKeySet<String>()
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { tunnels.add(network) }
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                linkProperties.interfaceName?.let(interfaces::add)
            }
        }
        val request = NetworkRequest.Builder().removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .addTransportType(NetworkCapabilities.TRANSPORT_VPN).build()
        var attached = false
        var started = false
        cm.registerNetworkCallback(request, callback)
        try {
            settings.setRoutingMode(RoutingMode.DIRECT)
            settings.setIpv6Mode(Ipv6Mode.DUAL_STACK)
            val model = foregroundModel(context)
            onMainBounded {
                CoreClient.attach(context)
                attached = true
            }
            check(CoreClient.awaitConnected(5_000))
            withTimeout(10_000) { model.awaitReady() }
            check(VpnRuntimeState.snapshot.value.state == ConnectionState.DISCONNECTED)
            onMainBounded {
                WeaveVpnService.start(context)
                started = true
            }
            val waiting = withTimeout(8_000) {
                VpnRuntimeState.snapshot.first { it.state == ConnectionState.CONNECTING &&
                    it.pathStatus == NetworkPathStatus.WAITING_NETWORK }
            }
            for (mode in listOf(Ipv6Mode.IPV4_ONLY, Ipv6Mode.DUAL_STACK, Ipv6Mode.IPV4_ONLY)) {
                onMainBounded { model.setIpv6Mode(mode) }
                withTimeout(3_000) { model.networkPreferences.first { it.ipv6Mode == mode } }
                assertEquals(mode, settings.networkPreferences().ipv6Mode)
            }
            assertTrue(tunnels.isEmpty())
            wifi(true)
            withTimeout(22_000) {
                VpnRuntimeState.snapshot.first { it.state == ConnectionState.CONNECTED && it.installedTunIpMode == Ipv6Mode.IPV4_ONLY }
            }
            // Allow a redundant queued reload or a network-change debounce to finish.
            delay(NetworkRecoveryPolicy.debounceMs + 1_000L)
            val stable = VpnRuntimeState.snapshot.value
            Log.i("WeaveStartupSaves", "VPN networks=${tunnels.size} revision delta=${stable.revision - waiting.revision}")
            assertEquals(ConnectionState.CONNECTED, stable.state)
            assertEquals(Ipv6Mode.IPV4_ONLY, stable.installedTunIpMode)
            assertEquals(setOf(cm.activeNetwork), tunnels.toSet())
            val first = requireNotNull(cm.getLinkProperties(cm.activeNetwork))
            assertEquals(setOf(first.interfaceName), interfaces.toSet())
            assertFalse(first.linkAddresses.any { it.address is Inet6Address })
            // Android can keep the same Network across an atomic TUN replacement.
            onMainBounded { model.setIpv6Mode(Ipv6Mode.DUAL_STACK) }
            withTimeout(12_000) {
                VpnRuntimeState.snapshot.first { it.revision > stable.revision && it.state == ConnectionState.CONNECTED &&
                    it.installedTunIpMode == Ipv6Mode.DUAL_STACK }
            }
            withTimeout(5_000) { while (interfaces.size < 2) delay(100) }
            val second = requireNotNull(cm.getLinkProperties(cm.activeNetwork))
            Log.i("WeaveStartupSaves", "VPN networks=${tunnels.size} TUN interfaces=$interfaces")
            assertTrue(second.linkAddresses.any { it.address is Inet6Address })
            assertTrue(second.interfaceName != first.interfaceName)
            assertEquals(setOf(first.interfaceName, second.interfaceName), interfaces.toSet())
            // Alternate four more times. Android can recycle an old name once its fd closes.
            var previousInterface = second.interfaceName
            repeat(4) { index ->
                val mode = if (index % 2 == 0) Ipv6Mode.IPV4_ONLY else Ipv6Mode.DUAL_STACK
                val revision = VpnRuntimeState.snapshot.value.revision
                onMainBounded { model.setIpv6Mode(mode) }
                withTimeout(12_000) {
                    VpnRuntimeState.snapshot.first { it.revision > revision && it.state == ConnectionState.CONNECTED &&
                        it.installedTunIpMode == mode }
                }
                val link = requireNotNull(cm.getLinkProperties(cm.activeNetwork))
                assertTrue(link.interfaceName != previousInterface)
                assertEquals(mode.ipv6Enabled, link.linkAddresses.any { it.address is Inet6Address })
                previousInterface = link.interfaceName
            }
            Log.i("WeaveStartupSaves", "Five changes: VPN networks=${tunnels.size}, TUN interfaces=$interfaces")
            onMainBounded {
                WeaveVpnService.stop(context)
                WeaveVpnService.reload(context)
            }
            withTimeout(12_000) { VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED } }
            delay(500)
            assertEquals(ConnectionState.DISCONNECTED, VpnRuntimeState.snapshot.value.state)
            withTimeout(5_000) { while (tunnels.any { cm.getNetworkCapabilities(it) != null }) delay(100) }
            assertFalse(settings.hasResumableConnection())
        } finally {
            try {
                if (started && VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED) {
                    onMainBounded { WeaveVpnService.stop(context) }
                    withTimeout(12_000) { VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED } }
                }
            } finally {
                cm.unregisterNetworkCallback(callback)
                if (attached) onMainBounded { CoreClient.detach() }
                settings.setRoutingMode(oldMode)
                settings.setIpv6Mode(oldIp)
                wifi(false)
            }
        }
    }

    @Test(timeout = 100_000)
    fun radioLossDuringReloadAppliesSavesOnTheFirstRetry() = exerciseOfflineRecovery(OfflineAction.RESTORE)

    @Test(timeout = 100_000)
    fun manualStopWhileWaitingCancelsAutomaticRecovery() = exerciseOfflineRecovery(OfflineAction.STOP)

    @Test(timeout = 100_000)
    fun revokedConsentReleasesTheOfflineVpnBeforeRetry() = exerciseOfflineRecovery(OfflineAction.REVOKE)

    @Test(timeout = 100_000)
    fun rejectedReloadRetainsOfflinePathAndInstalledMode() = exerciseOfflineRecovery(OfflineAction.REJECT)

    @Test(timeout = 90_000)
    fun explicitTraceSurvivesVisitingAnotherApp() {
        assumeTrue(InstrumentationRegistry.getArguments().containsKey("weaveTracePort"))
        exerciseOfflineRecovery(OfflineAction.TRACE)
    }

    private enum class OfflineAction { RESTORE, STOP, REVOKE, REJECT, TRACE }

    private suspend fun checkRejectedReload(
        context: Context,
        settings: RuntimeSettingsStore,
        ownsOriginal: () -> Boolean,
        model: AppViewModel,
    ) {
        val notifications = context.getSystemService(NotificationManager::class.java)
        suspend fun awaitStatus(text: String) {
            if (InstrumentationRegistry.getArguments().getString("weaveCheckNotification") != "true") return
            check(notifications.areNotificationsEnabled())
            val expected = localizeWeaveText(text, settings.language())
            withTimeout(5_000) {
                while (notifications.activeNotifications.none {
                    it.notification.channelId == WeaveVpnService.CONNECTION_NOTIFICATION_CHANNEL_ID &&
                        it.notification.extras.getCharSequence(Notification.EXTRA_TEXT)?.toString() == expected
                }) delay(100)
            }
            Log.i("WeaveOfflineRoute", "Notification confirmed: $text")
        }
        check(SubscriptionRepository(context).loadMetadata().isEmpty() && settings.defaultRouteTarget() == null)
        val revision = VpnRuntimeState.snapshot.value.revision
        onMainBounded {
            model.selectMode(RoutingMode.GLOBAL)
            model.setBlockUdpStun(true)
            model.setDnsProfile(DnsProfile.FAMILY)
            model.setIpv6Mode(Ipv6Mode.IPV4_ONLY)
        }
        val retained = withTimeout(12_000) {
            VpnRuntimeState.snapshot.first { it.revision > revision && it.state == ConnectionState.CONNECTED &&
                it.message?.contains("未通过校验") == true }
        }
        Log.i("WeaveOfflineRoute", "Rejected reload: path=${retained.pathStatus}, installed=${retained.installedTunIpMode}")
        assertEquals(NetworkPathStatus.WAITING_NETWORK, retained.pathStatus)
        assertEquals(Ipv6Mode.DUAL_STACK, retained.installedTunIpMode)
        assertTrue(ownsOriginal())
        assertFalse(retained.isCurrentTun(retained.revision))
        assertEquals(VpnShortcutAction.DISCONNECT, VpnShortcutAction.forSession(retained.state, false))
        val previous = RetainedConfiguration(RoutingMode.DIRECT, RuntimeFailure.NO_SUBSCRIPTION.message)
        assertEquals(previous, retained.retainedConfiguration)
        assertEquals(RoutingMode.GLOBAL, settings.routingMode())
        suspend fun awaitDashboard(path: NetworkPathStatus) {
            withTimeout(5_000) {
                model.dashboard.first { it.routingMode == RoutingMode.GLOBAL && it.networkPathStatus == path &&
                    it.retainedConfiguration == previous }
            }
        }
        onMainBounded { model.dismissMessage() }
        awaitDashboard(NetworkPathStatus.WAITING_NETWORK)
        fun report() = model.privacyReport().observations.associateBy { it.id }
        val offline = report()
        assertEquals(ObservatoryState.ATTENTION, offline.getValue("vpn").state)
        assertEquals(ObservatoryState.NOT_TESTED, offline.getValue("webrtc").state)
        assertEquals(DirectExposure.ALL.detail, offline.getValue("direct").detail)
        awaitStatus("等待底层网络恢复")
        wifi(true)
        val recovered = withTimeout(15_000) {
            VpnRuntimeState.snapshot.first { it.revision > retained.revision && it.isCurrentTun(it.revision) }
        }
        assertTrue(ownsOriginal())
        assertEquals(Ipv6Mode.DUAL_STACK, recovered.appliedTunIpMode())
        assertEquals(previous, recovered.retainedConfiguration)
        awaitDashboard(recovered.pathStatus)
        val online = report()
        assertEquals(previous.reason, online.getValue("retained").detail)
        assertEquals(DirectExposure.ALL.detail, online.getValue("direct").detail)
        assertEquals(ObservatoryState.NOT_TESTED, online.getValue("dns-filter").state)
        assertEquals(ObservatoryState.UNKNOWN, online.getValue("webrtc").state)
        assertEquals(DnsProfile.PRIVACY, recovered.installedPrivacy?.dnsProfile)
        assertEquals(DnsProfile.FAMILY, model.networkPreferences.value.dnsProfile)
        assertTrue(model.networkPreferences.value.blockUdpStun)
        awaitStatus("已连接 · 直连规则")
        assertEquals(Ipv6Mode.IPV4_ONLY, settings.networkPreferences().ipv6Mode)

        // A real successful apply, not merely the return of Wi-Fi, clears the warning.
        onMainBounded { model.selectMode(RoutingMode.DIRECT) }
        withTimeout(15_000) {
            val applied = VpnRuntimeState.snapshot.first {
                it.revision > recovered.revision && it.appliedTunIpMode() == Ipv6Mode.IPV4_ONLY
            }
            assertEquals(null, applied.retainedConfiguration)
            model.dashboard.first {
                it.routingMode == RoutingMode.DIRECT && it.connectionState == ConnectionState.CONNECTED &&
                    it.retainedConfiguration == null
            }
        }
        val updated = report()
        assertFalse("retained" in updated)
        for (id in listOf("webrtc", "dns-filter", "ipv6")) {
            assertEquals(ObservatoryState.CONFIGURED, updated.getValue(id).state)
        }
    }

    private fun exerciseOfflineRecovery(action: OfflineAction) = runBlocking<Unit> {
        val settings = disposableSettings("weaveOfflineRecovery")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(BuildConfig.DEBUG && context.packageName == "io.weave.client.next.acceptance")
        val cm = context.getSystemService(ConnectivityManager::class.java)
        fun hasVpn() = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        check(!hasVpn() && !settings.hasResumableConnection())
        val oldMode = settings.routingMode()
        val originalPreferences = settings.networkPreferences()
        var attached = false
        var started = false
        var revoked = false
        try {
            if (action == OfflineAction.REJECT) {
                settings.setDnsProfile(DnsProfile.PRIVACY)
                settings.setBlockUdpStun(false)
            }
            settings.setRoutingMode(RoutingMode.DIRECT)
            settings.setIpv6Mode(Ipv6Mode.DUAL_STACK)
            val model = foregroundModel(context)
            onMainBounded {
                CoreClient.attach(context)
                attached = true
            }
            check(CoreClient.awaitConnected(5_000))
            withTimeout(10_000) { model.awaitReady() }
            val initial = VpnRuntimeState.snapshot.value
            check(initial.state == ConnectionState.DISCONNECTED)
            onMainBounded {
                WeaveVpnService.start(context)
                started = true
            }
            val connected = awaitNewConnection(initial.revision, 20_000)
            check(connected.state == ConnectionState.CONNECTED && !connected.systemManagedSession && hasVpn())
            val original = requireNotNull(cm.activeNetwork)
            val first = requireNotNull(cm.getLinkProperties(original))
            check(first.linkAddresses.any { it.address is Inet6Address })
            fun ownsOriginal(): Boolean {
                val link = cm.getLinkProperties(original) ?: return false
                return cm.getNetworkCapabilities(original)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true &&
                    link.interfaceName == first.interfaceName && link.routes.any { it.isDefaultRoute }
            }
            if (action == OfflineAction.TRACE) {
                val port = InstrumentationRegistry.getArguments().getString("weaveTracePort")!!.toInt()
                check(Build.HARDWARE == "ranchu" && port in 1024..65535)
                onMainBounded {
                    check(CoreClient.startTrace())
                    CoreClient.detach()
                    attached = false
                }
                try {
                    emulatorCommand("input keyevent KEYCODE_HOME")
                    withTimeout(6_000) {
                        while (!onMainBounded {
                            ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.STOPPED)
                                .any { it is MainActivity }
                        }) delay(100)
                    }
                    assertTrue("Switching apps dropped the recording", CoreClient.connectionReady.value)
                    withContext(Dispatchers.IO) {
                        Socket(Proxy.NO_PROXY).use { socket ->
                            socket.soTimeout = 4_000
                            socket.connect(InetSocketAddress("10.0.2.2", port), 4_000)
                            socket.getOutputStream().write(42)
                            assertEquals(42, socket.getInputStream().read())
                            // Keep the test socket active across a sample in direct mode.
                            delay(2_500)
                        }
                    }
                    foregroundModel(context)
                    assertTrue(ownsOriginal())
                    val rows = requireNotNull(CoreClient.traceSnapshot())
                    assertTrue("Missing the test connection", rows.any {
                        it.uid == android.os.Process.myUid() && it.port == port && it.protocol == 6
                    })
                    onMainBounded { check(CoreClient.clearTrace()) }
                    assertTrue(requireNotNull(CoreClient.traceSnapshot()).isEmpty())
                    onMainBounded {
                        check(CoreClient.stopTrace())
                        check(CoreClient.traceDeadline.value == 0L)
                        check(CoreClient.startTrace())
                        check(!CoreClient.startTrace())
                    }
                    onMainBounded { WeaveVpnService.stop(context) }
                    withTimeout(12_000) {
                        VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED }
                        CoreClient.traceDeadline.first { it == 0L }
                        // ConnectivityService retires the Android route asynchronously after TUN close.
                        while (hasVpn() || ownsOriginal()) delay(50)
                    }
                    assertFalse(hasVpn())
                    assertFalse(ownsOriginal())
                    check(!onMainBounded { CoreClient.startTrace() })
                } finally {
                    onMainBounded {
                        CoreClient.attach(context)
                        attached = true
                        CoreClient.stopTrace()
                    }
                    check(CoreClient.awaitConnected(6_000))
                }
                return@runBlocking
            }
            wifi(false)
            withTimeout(12_000) {
                VpnRuntimeState.snapshot.first { it.state == ConnectionState.CONNECTED &&
                    it.pathStatus == NetworkPathStatus.WAITING_NETWORK }
            }
            assertTrue("Radio loss alone must not release the established VPN", ownsOriginal())
            if (action == OfflineAction.REJECT) {
                checkRejectedReload(context, settings, ::ownsOriginal, model)
                return@runBlocking
            }
            // A delayed reload can arrive after Android has withdrawn the underlying network.
            onMainBounded { WeaveVpnService.reload(context) }
            // Offline validation also preserves WAITING_NETWORK. Wait for the actual
            // retry stage before saving again, stopping the service or revoking consent.
            val waiting = withTimeout(12_000) {
                VpnRuntimeState.snapshot.first { it.state == ConnectionState.ERROR ||
                    (it.state == ConnectionState.CONNECTING && it.pathStatus == NetworkPathStatus.WAITING_NETWORK &&
                        it.message == "底层网络暂时不可用，网络恢复后将自动重连") }
            }
            assertEquals(ConnectionState.CONNECTING, waiting.state)
            onMainBounded { model.setIpv6Mode(Ipv6Mode.IPV4_ONLY) }
            withTimeout(4_000) { model.networkPreferences.first { it.ipv6Mode == Ipv6Mode.IPV4_ONLY } }
            assertEquals(Ipv6Mode.IPV4_ONLY, settings.networkPreferences().ipv6Mode)
            // ConnectivityService processes descriptor closure asynchronously.
            delay(1_000)
            Log.i("WeaveOfflineRoute", "Original VPN present during reload wait: ${ownsOriginal()}")
            assertTrue("An offline reload dropped the existing VPN route before replacement", ownsOriginal())
            if (action != OfflineAction.RESTORE) {
                assertEquals(VpnShortcutAction.DISCONNECT, VpnShortcutAction.forSession(waiting.state, false))
                if (action == OfflineAction.STOP) {
                    onMainBounded { WeaveVpnService.stop(context) }
                    withTimeout(12_000) { VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED } }
                } else {
                    check("ACTIVATE_VPN: allow" in emulatorCommand("cmd appops get ${context.packageName} ACTIVATE_VPN"))
                    revoked = true
                    emulatorCommand("cmd appops set ${context.packageName} ACTIVATE_VPN ignore")
                }
                wifi(true)
                if (revoked) {
                    withTimeout(12_000) { VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED } }
                    assertTrue(VpnService.prepare(context) != null)
                }
                withTimeout(15_000) {
                    while (cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) != true) delay(100)
                }
                delay(NetworkRecoveryPolicy.debounceMs)
                assertFalse(hasVpn())
                assertFalse(ownsOriginal())
                assertFalse(settings.hasResumableConnection())
                assertEquals(ConnectionState.DISCONNECTED, VpnRuntimeState.snapshot.value.state)
            } else {
                wifi(true)
                val restored = withTimeout(25_000) {
                    VpnRuntimeState.snapshot.first { it.revision > waiting.revision &&
                        it.state == ConnectionState.CONNECTED && it.installedTunIpMode != null }
                }
                assertEquals(Ipv6Mode.IPV4_ONLY, restored.installedTunIpMode)
                assertTrue(hasVpn())
                withTimeout(5_000) { while (ownsOriginal()) delay(100) }
                val second = requireNotNull(cm.getLinkProperties(cm.activeNetwork))
                Log.i("WeaveOfflineRoute", "TUN ${first.interfaceName} to ${second.interfaceName}, same network=${cm.activeNetwork == original}")
                assertTrue(second.interfaceName != first.interfaceName)
                assertTrue(second.linkAddresses.any { it.address is Inet4Address })
                assertFalse(second.linkAddresses.any { it.address is Inet6Address })
                assertEquals(ConnectionState.CONNECTING, waiting.state)
                assertEquals(NetworkPathStatus.WAITING_NETWORK, waiting.pathStatus)
            }
        } finally {
            try {
                if (started && (hasVpn() || VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED)) {
                    onMainBounded { WeaveVpnService.stop(context) }
                    withTimeout(12_000) { VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED } }
                }
            } finally {
                if (attached) onMainBounded { CoreClient.detach() }
                settings.setRoutingMode(oldMode)
                settings.setIpv6Mode(originalPreferences.ipv6Mode)
                if (action == OfflineAction.REJECT) {
                    settings.setDnsProfile(originalPreferences.dnsProfile)
                    settings.setBlockUdpStun(originalPreferences.blockUdpStun)
                }
                if (revoked) emulatorCommand("cmd appops set ${context.packageName} ACTIVATE_VPN allow")
                wifi(true)
            }
        }
    }

    /** Opt-in only. Exercises the activity's model, encrypted store, :vpn service and Android route. */
    @Test(timeout = 100_000)
    fun removingLastProxyWaitsForServiceAndReleasesAndroidRoute() = exerciseLastProxyRemoval(reload = false)

    @Test(timeout = 100_000)
    fun failedReloadDoesNotRestoreTheDeletedProvider() = exerciseLastProxyRemoval(reload = true)

    private fun exerciseLastProxyRemoval(reload: Boolean) = runBlocking<Unit> {
        val settings = disposableSettings("weaveLastProxyDeletion")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(BuildConfig.DEBUG && context.packageName == "io.weave.client.next.acceptance")
        val cm = context.getSystemService(ConnectivityManager::class.java)
        fun hasVpn() = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        val repo = SubscriptionRepository(context)
        check(!hasVpn() && repo.loadMetadata().isEmpty() && !settings.hasResumableConnection())
        check(settings.defaultRouteTarget() == null)
        val oldMode = settings.routingMode()
        val saved = repo.importText("Disposable", "socks5://127.0.0.1:1080#Fixture")
        var started = false
        var attached = false
        try {
            settings.setRoutingMode(RoutingMode.GLOBAL)
            val model = foregroundModel(context)
            onMainBounded {
                CoreClient.attach(context)
                attached = true
            }
            check(CoreClient.awaitConnected(5_000))
            withTimeout(10_000) { model.awaitReady() }
            val initial = VpnRuntimeState.snapshot.value
            check(initial.state == ConnectionState.DISCONNECTED)
            onMainBounded {
                check(model.openSubscriptionEditor(saved.id))
                WeaveVpnService.start(context)
                started = true
            }
            val connected = awaitNewConnection(initial.revision, 30_000)
            assertEquals(connected.message, ConnectionState.CONNECTED, connected.state)
            check(!connected.systemManagedSession && connected.systemAlwaysOn == false && hasVpn())
            if (reload) {
                // Exercise the revalidation path independently of Android's Always-on setting.
                repo.deleteLocal(saved.id)
                onMainBounded { WeaveVpnService.reload(context) }
                val updated = awaitNewConnection(connected.revision, 12_000)
                assertEquals(updated.message, ConnectionState.ERROR, updated.state)
            } else {
                val removed = CompletableDeferred<Boolean>()
                withTimeout(10_000) { model.editorState.first { it.editor?.id == saved.id } }
                onMainBounded { model.deleteSubscription(saved.id) { removed.complete(it) } }
                assertTrue(withTimeout(10_000) { removed.await() })
                withTimeout(12_000) {
                    VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED && it.revision > connected.revision }
                }
            }
            withTimeout(12_000) { while (hasVpn()) delay(100) }
            assertTrue(repo.loadMetadata().isEmpty())
            assertFalse("A removed proxy must not remain eligible for automatic resume", settings.hasResumableConnection())
        } finally {
            try {
                if (started && (hasVpn() || VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED)) {
                    onMainBounded { WeaveVpnService.stop(context) }
                    withTimeout(12_000) { VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED } }
                }
            } finally {
                if (attached) onMainBounded { CoreClient.detach() }
                settings.setRoutingMode(oldMode)
                if (repo.loadMetadata().any { it.id == saved.id }) repo.deleteLocal(saved.id)
            }
        }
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

    @Test(timeout = 130_000)
    fun countdownRejectsStaleCommandsAndReleasesVpn() = runBlocking<Unit> {
        val settings = disposableSettings("weaveRapidStartStop")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val cm = context.getSystemService(ConnectivityManager::class.java)
        fun vpn() = cm.getNetworkCapabilities(cm.activeNetwork)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        check(!vpn())
        val mode = settings.routingMode()
        var attached = false
        var issued = false
        try {
            settings.setRoutingMode(RoutingMode.DIRECT)
            onMainBounded {
                context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                CoreClient.attach(context)
                attached = true
            }
            withTimeout(15_000) { while (!onMainBounded { resumedWeaveActivity() }) delay(100) }
            check(CoreClient.awaitConnected(5_000))
            val revision = VpnRuntimeState.snapshot.value.revision
            onMainBounded { WeaveVpnService.start(context); issued = true }
            val active = awaitNewConnection(revision, 30_000)
            check(!active.systemManagedSession && vpn())
            val token = requireNotNull(CoreClient.timer()).first
            val first = requireNotNull(CoreClient.timer(token, 2))
            check(CoreClient.timer(token, 0) == null)
            val cancelled = requireNotNull(CoreClient.timer(first.first, 0))
            assertEquals(0L, cancelled.second)
            val last = requireNotNull(CoreClient.timer(cancelled.first, 1))
            onMainBounded { WeaveVpnService.start(context) }
            delay(600)
            assertEquals(last, CoreClient.timer())
            withTimeout(75_000) {
                VpnRuntimeState.snapshot.first { it.state == ConnectionState.DISCONNECTED && it.revision > active.revision }
                check(android.os.SystemClock.elapsedRealtime() >= last.second)
                while (vpn()) delay(100)
            }
            issued = false
        } finally {
            if (issued) onMainBounded { WeaveVpnService.stop(context) }
            if (attached) onMainBounded { CoreClient.detach() }
            settings.setRoutingMode(mode)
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
