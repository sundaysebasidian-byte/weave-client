package io.weave.client.core.vpn

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import io.weave.client.MainActivity
import io.weave.client.R
import io.weave.client.core.bridge.NativeBridge
import io.weave.client.core.control.AppControlRuntime
import io.weave.client.core.control.LiveControls
import io.weave.client.core.hotspot.HotspotShare
import io.weave.client.core.share.GuideScope
import io.weave.client.core.share.ShareGuideServer
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.engine.MihomoConfigAssembler
import io.weave.client.core.engine.MihomoEngineAdapter
import io.weave.client.core.engine.AssembledMihomoConfig
import io.weave.client.core.engine.MihomoTunDefaults
import io.weave.client.data.AppRouteStore
import io.weave.client.data.RecoveryVault
import io.weave.client.data.NetworkProfileStore
import io.weave.client.routing.RuleClock
import io.weave.client.routing.remaining
import io.weave.client.routing.ActiveNetworkProfile
import io.weave.client.routing.NetworkProfiles
import io.weave.client.routing.LinkClass
import java.time.ZonedDateTime
import io.weave.client.data.RuntimeSettingsStore
import io.weave.client.domain.SkippedNodeNotice
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.RetainedConfiguration
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.localizeWeaveText
import java.net.InetSocketAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Owns the complete Android VPN lifecycle and transfers the detached TUN fd to Mihomo.
 */
class WeaveVpnService : VpnService() {
    // Keep Android's route independent of the native core. During an offline reload the
    // old core and listeners must stop, but the VPN must not disappear between attempts.
    private val tunRoute = NetworkRecoveryPolicy.Handover<ParcelFileDescriptor>()
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO).also { scope ->
        scope.coroutineContext.job.invokeOnCompletion { tunRoute.close() }
    }
    private val engine by lazy { MihomoEngineAdapter(this) }
    private val configAssembler by lazy { MihomoConfigAssembler(this) }
    private val routeStore by lazy { AppRouteStore(this) }
    private val guard by lazy { ConnectionGuard(this) }
    private val shareGuide by lazy { ShareGuideServer(this) }
    private var offlineRecord: Job? = null
    private val settingsStore by lazy { RuntimeSettingsStore(this) }
    private val recoveryVault by lazy { RecoveryVault(this) }
    private val connectivityManager by lazy {
        getSystemService(ConnectivityManager::class.java)
    }
    private val underlyingNetworkMonitor: UnderlyingNetworkMonitor by lazy {
        UnderlyingNetworkMonitor(
            connectivityManager = connectivityManager,
            onNetworkChanged = ::onUnderlyingNetworksChanged,
            onUnavailable = ::onUnderlyingNetworksChanged,
            onBackupAvailable = {
                // A new candidate may rescue an already failed connection, but is not a reason
                // to restart a healthy tunnel with the same preferred physical network.
                if (!shutdownRequested && lastSuccessfulRuntime != null &&
                    (VpnRuntimeState.snapshot.value.state == ConnectionState.ERROR ||
                        engine.state.value == ConnectionState.ERROR)
                ) scheduleOutboundRecovery()
            },
            onProfileChanged = {
                wifiEvent()
                reconsiderProfile()
                controls.refresh()
            },
            onPathChanged = { network ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) checkBackgroundPath(network, changed = true)
            },
        )
    }
    private val fallback by lazy {
        FallbackMonitor(this, serviceScope, ready = {
            !shutdownRequested && !startInProgress && lastSuccessfulRuntime?.let { it.mode != RoutingMode.DIRECT } == true
        }, updateNotification = ::refreshConnectedNotification, reload = ::requestRuntimeReload)
    }

    private val controls: AppControlRuntime by lazy {
        AppControlRuntime(this, serviceScope, network = {
            underlyingNetworkMonitor.currentNetworks().firstOrNull()?.let { network ->
                network.networkHandle to (connectivityManager.getNetworkCapabilities(network)?.isMetered() ?: true)
            }
        })
    }

    /** Limits change without a reconnect, unless the app now has to come back into the tunnel. */
    private suspend fun controlsChanged() {
        controls.reload()
        val outside = lastSuccessfulRuntime?.bypassPackages.orEmpty()
        if (outside.isEmpty()) return
        val limited = controls.controlledUids()
        if (installedAppMappings(outside).any { (uid, _) -> uid in limited }) requestRuntimeReload()
    }

    private val networkProfiles by lazy { NetworkProfileStore(this) }
    @Volatile private var sceneWifi: TrustedWifiId? = null
    private var profileChange: Job? = null
    private var timedChange: Job? = null

    private fun resolveProfile(profiles: NetworkProfiles, network: Network?): ActiveNetworkProfile {
        val caps = network?.let(connectivityManager::getNetworkCapabilities)
        val link = caps?.profileLink() ?: LinkClass.OTHER
        val trusted = network != null && (link == LinkClass.WIFI || link == LinkClass.METERED) &&
            observedTrustedLinks.any { it.networkHandle == network.networkHandle && it.id == sceneWifi }
        val resolvedLink = if (trusted) LinkClass.TRUSTED else link
        val clock = RuleClock.now(this)
        return profiles.resolve(resolvedLink, clock.wall, ZonedDateTime.now().hour, clock)
    }

    @Synchronized private fun reconsiderProfile() {
        val runtime = lastSuccessfulRuntime ?: return
        if (shutdownRequested || runtime.profiles == NetworkProfiles()) return
        profileChange?.cancel()
        profileChange = serviceScope.launch {
            delay(NetworkRecoveryPolicy.debounceMs)
            if (shutdownRequested || runtime !== lastSuccessfulRuntime) return@launch
            val link = preferredUnderlyingNetwork
            if (resolveProfile(runtime.profiles, link) != runtime.activeProfile) requestRuntimeReload()
            else scheduleProfileChange(runtime)
        }
    }

    @Synchronized private fun scheduleProfileChange(prepared: PreparedRuntime) {
        if (prepared !== lastSuccessfulRuntime || shutdownRequested) return
        timedChange?.cancel()
        val now = ZonedDateTime.now()
        val clock = RuleClock.now(this)
        val expiry = prepared.activeProfile.rules.filter { it.until > 0 }.minOfOrNull { clock.wall + it.remaining(clock) }
        val boundary = prepared.profiles.nextBoundary(now)
        val next = listOfNotNull(expiry, boundary).minOrNull() ?: return
        timedChange = serviceScope.launch {
            delay((next - System.currentTimeMillis()).coerceAtLeast(1))
            if (!shutdownRequested && prepared === lastSuccessfulRuntime) requestRuntimeReload()
        }
    }

    private val wifiEvents = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val manualWifi = ManualWifiSession()
    @Volatile private var pausedForWifi = false
    @Volatile private var rejectedPauseNetwork: Network? = null
    @Volatile private var pausePin: TrustedWifiId? = null
    private val pauseStore by lazy { io.weave.client.data.TrustedLanStore(this, forPause = true) }

    private fun wifiEvent() {
        wifiEvents.trySend(Unit)
    }

    private fun canPauseWifi(): Boolean {
        val network = preferredUnderlyingNetwork ?: return false
        if (network == rejectedPauseNetwork) return false
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S || hasSystemManagedSession() ||
            isAlwaysOn || isLockdownEnabled ||
            checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED ||
            !getSystemService(android.location.LocationManager::class.java).isLocationEnabled
        ) return false
        val link = trustedShareLink(pausePin, observedTrustedLinks) ?: return false
        if (manualWifi.keepsVpn(link)) return false
        val caps = connectivityManager.getNetworkCapabilities(network) ?: return false
        return link.networkHandle == network.networkHandle && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) && !caps.needsSignIn()
    }

    private suspend fun awaitWifiDeparture(generation: Long) {
        // Wi-Fi can remain associated after Android moves the default route to cellular.
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) = wifiEvent()
            override fun onLost(network: Network) = wifiEvent()
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = wifiEvent()
        }
        val expected = preferredUnderlyingNetwork ?: return
        try {
            connectivityManager.registerDefaultNetworkCallback(callback)
            while (ownsPause(pausedForWifi, shutdownRequested, generation, commandGeneration) && canPauseWifi()) {
                val actual = connectivityManager.activeNetwork
                if (actual != expected) {
                    // During teardown the old VPN can briefly remain the default.
                    val retiring = actual != null && connectivityManager.getNetworkCapabilities(actual)
                        ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
                    if (!retiring) {
                        rejectedPauseNetwork = expected
                        break
                    }
                }
                resumeWifi.receive()
            }
        } catch (error: RuntimeException) {
            if (error !is CancellationException) rejectedPauseNetwork = expected
            throw error
        } finally {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        }
    }

    private suspend fun reconcileWifi() {
        if (shutdownRequested || pausePin == null || !runCatching { canPauseWifi() }.getOrDefault(false)) return
        val generation = synchronized(lifecycleLock) {
            if (shutdownRequested || startInProgress || outboundRecoveryJob?.isActive == true ||
                lastSuccessfulRuntime == null || VpnRuntimeState.snapshot.value.state != ConnectionState.CONNECTED
            ) return
            startInProgress = true
            commandGeneration
        }
        launchRuntimeWork {
            var restarting = false
            try {
                val pin = pausePin ?: return@launchRuntimeWork
                if (runCatching { pauseStore.policy().wifi }.getOrNull() != pin) {
                    pausePin = null
                    return@launchRuntimeWork
                }
                if (shutdownRequested || generation != commandGeneration || pausePin != pin ||
                    !runCatching { canPauseWifi() }.getOrDefault(false)) return@launchRuntimeWork
                pathCheckJob?.cancel()
                networkRecoveryJob?.cancel()
                watchdogJob?.cancel()
                lastSuccessfulRuntime = null
                pausedForWifi = true
                val message = getString(R.string.auto_paused)
                VpnRuntimeState.pauseForWifi(message)
                runCatching { notifyStatus(message) }
                try {
                    stopSession()
                    awaitWifiDeparture(generation)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Log.w(LOG_TAG, "Wi-Fi pause interrupted")
                }
                if (ownsPause(pausedForWifi, shutdownRequested, generation, commandGeneration)) {
                    pausedForWifi = false
                    SystemVpnProtection.changed()
                    restarting = true
                    val manual = trustedShareLink(pausePin, observedTrustedLinks)?.let(manualWifi::keepsVpn) == true
                    startRuntime(automatic = !manual)
                }
            } finally {
                pausedForWifi = false
                if (!restarting) finishOperation()
            }
        }
    }

    private val resumeWifi = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)
    private val trustedShareChanges = Mutex()
    private val trustedLanStore by lazy { io.weave.client.data.TrustedLanStore(this) }
    @Volatile
    private var trustedWifiId: TrustedWifiId? = null
    @Volatile
    private var observedTrustedLinks: List<TrustedWifiLink> = emptyList()
    @Volatile private var hotspotOnly = false
    @Volatile private var observedHotspot: HotspotBinding? = null
    private var hotspotWatcher: AutoCloseable? = null
    private fun currentShareLink(): ShareBinding? =
        if (hotspotOnly) observedHotspot else trustedShareLink(trustedWifiId, observedTrustedLinks)

    private val trustedWifiWatcher by lazy {
        TrustedWifiWatcher(connectivityManager, onIdentity = manualWifi::observed) { links ->
            val pinned = trustedWifiId
            val before = trustedShareLink(pinned, observedTrustedLinks)
            observedTrustedLinks = links
            wifiEvent()
            if (sceneWifi != null) reconsiderProfile()
            val after = trustedShareLink(pinned, links)
            if (before != after) {
                serviceScope.launch { applyTrustedWifiChange(before) }
            }
        }
    }

    private suspend fun applyTrustedWifiChange(before: ShareBinding?) {
        trustedShareChanges.withLock {
            if (shutdownRequested) return
            val api = CoreApi(this)
            if (before != null && !api.suspendTrustedSharing()) {
                if (lastSuccessfulRuntime?.trustedLink != null) requestRuntimeReload()
            }
            // A delayed loss callback must reconcile the newest binding after suspension.
            val after = currentShareLink() ?: return
            val installedLink = lastSuccessfulRuntime?.trustedLink
            val sameBindings = if (installedLink is TrustedWifiLink && after is TrustedWifiLink)
                installedLink.id == after.id && installedLink.addresses == after.addresses else installedLink == after
            if (!startInProgress && sameBindings && lastSuccessfulRuntime?.let(::shareGrantsStillAuthorized) == true && api.resumeTrustedSharing()) {
                if (after != currentShareLink() && !api.suspendTrustedSharing()) {
                    requestRuntimeReload()
                }
            } else {
                requestRuntimeReload()
            }
        }
    }

    private fun requestRuntimeReload() {
        val reload = synchronized(lifecycleLock) {
            if (shutdownRequested) false
            else if (startInProgress) {
                reloadPending = true
                false
            } else if (VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED) {
                startInProgress = true
                true
            } else false
        }
        if (reload) launchRuntimeWork { reloadRuntime() }
    }

    private val trimBudget = TrimBudget()
    private val uidAttributionCache = SocketUidAttributionCache()
    private val lifecycleLock = Any()
    private val automaticStart = AutomaticVpnStart()
    private val startOwnership = VpnStartOwnership()
    // Commands delivered during a manual stop must run after teardown, not race it.
    private var queuedStartAfterStop: Intent? = null
    @Volatile private var updateStop: UpdatePauseTicket? = null
    @Volatile private var updateRecoveryVeto = false
    @Volatile private var manualDisarm: Job? = null
    private var revocationInProgress = false
    private var runtimeWorker: Job? = null

    private fun launchRuntimeWork(block: suspend () -> Unit) = synchronized(lifecycleLock) {
        if (!shutdownRequested) runtimeWorker = serviceScope.launch { block() }
    }
    @Volatile private var startInProgress = false
    @Volatile
    private var reloadPending = false
    private val stopState = VpnStopState()
    private val shutdownRequested: Boolean get() = stopState.requested
    @Volatile
    private var commandGeneration = 0L
    @Volatile
    private var latestStartId = -1
    @Volatile
    private var cachedLanguage: WeaveLanguage = WeaveLanguage.fromSystem()
    private var probeSubscriptionIds: Set<String> = emptySet()
    @Volatile private var pathCheckJob: Job? = null
    @Volatile private var networkRecoveryJob: Job? = null
    @Volatile
    private var outboundRecoveryJob: Job? = null
    @Volatile private var recoveryAttemptAt = 0L
    private var watchdogJob: Job? = null
    @Volatile
    private var lastSuccessfulRuntime: PreparedRuntime? = null
    @Volatile
    private var preferredUnderlyingNetwork: Network? = null
    @Volatile
    private var connectedStatus = "已连接"
    private var trafficNotificationJob: Job? = null
    private var screenReceiverRegistered = false
    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                ACTION_WIFI_POLICY -> {
                    manualWifi.reset()
                    rejectedPauseNetwork = null
                    pausePin = null
                    wifiEvent()
                    requestRuntimeReload()
                }
                android.location.LocationManager.MODE_CHANGED_ACTION -> wifiEvent()
                ACTION_EXPIRE -> if (intent.getStringExtra("timer") == timerId) expireDisconnect()
                ACTION_CANCEL_TIMER -> if (intent.getStringExtra("timer") == timerId) {
                    cancelDisconnect()
                    refreshTimerNotification()
                }
                ACTION_FALLBACK -> intent.getStringExtra("offer")?.let { fallback.restart(it) }
                ACTION_FALLBACK_CHANGED -> fallback.restart()
                Intent.ACTION_SCREEN_OFF -> {
                    WeaveStatusWidget.interactive(false)
                    stopTrafficNotification()
                    watchdogJob?.cancel()
                }
                Intent.ACTION_TIME_CHANGED, Intent.ACTION_TIMEZONE_CHANGED -> reconsiderProfile()
                Intent.ACTION_SCREEN_ON -> {
                    wifiEvent()
                    expireDisconnect()
                    // Coroutine delays stop while the device sleeps. A timed rule or quiet period that
                    // ended overnight must not stay installed until enough awake time has passed.
                    reconsiderProfile()
                    automaticStart.changed()
                    startTunnelWatchdog()
                    WeaveStatusWidget.interactive(true)
                    startTrafficNotification()
                }
                WeaveStatusWidget.ACTION_INSTANCES_CHANGED,
                NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED,
                NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED,
                NotificationManager.ACTION_NOTIFICATION_CHANNEL_GROUP_BLOCK_STATE_CHANGED -> startTrafficNotification()
            }
        }
    }

    override fun attachBaseContext(newBase: android.content.Context) {
        super.attachBaseContext(io.weave.client.WeaveLocales.wrap(newBase))
    }

    override fun onCreate() {
        super.onCreate()
        timerOwner = java.lang.ref.WeakReference(this)
        cachedLanguage = WeaveLanguage.fromSystem(resources.configuration.locales[0])
        WeaveStatusWidget.interactive(getSystemService(PowerManager::class.java)?.isInteractive != false)
        WeaveStatusWidget.observe(this)
        ContextCompat.registerReceiver(
            this,
            screenReceiver,
            IntentFilter().apply {
                addAction(ACTION_WIFI_POLICY)
                addAction(android.location.LocationManager.MODE_CHANGED_ACTION)
                addAction(ACTION_EXPIRE)
                addAction(ACTION_CANCEL_TIMER)
                addAction(ACTION_FALLBACK)
                addAction(ACTION_FALLBACK_CHANGED)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(WeaveStatusWidget.ACTION_INSTANCES_CHANGED)
                addAction(NotificationManager.ACTION_APP_BLOCK_STATE_CHANGED)
                addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_BLOCK_STATE_CHANGED)
                addAction(NotificationManager.ACTION_NOTIFICATION_CHANNEL_GROUP_BLOCK_STATE_CHANGED)
            },
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        screenReceiverRegistered = true
        SystemVpnProtection.attach(this)
        if (teardown == null && !NativeBridge.isLoaded) {
            // A fresh :vpn process. Anything left in the runtime cache belongs to a process that
            // was killed before it could clean up, and may contain decrypted provider payloads.
            val cleanup = TEARDOWN_SCOPE.launch { engine.stop() }
            teardown = cleanup
            // The core takes as long to load as a configuration to assemble, so do both at once.
            serviceScope.launch {
                cleanup.join()
                engine.warmUp()
            }
        }
        underlyingNetworkMonitor.start()
        serviceScope.launch {
            for (event in wifiEvents) {
                if (pausedForWifi) resumeWifi.trySend(Unit)
                else reconcileWifi()
            }
        }
        serviceScope.launch {
            engine.state.collectLatest { state ->
                if (
                    state == ConnectionState.ERROR &&
                    lastSuccessfulRuntime != null &&
                    VpnRuntimeState.snapshot.value.state in setOf(
                        ConnectionState.CONNECTED,
                        ConnectionState.ERROR,
                    )
                ) {
                    // A late socket-protect failure is usually a Wi-Fi/cellular handover race.
                    // Serialize recovery of the last known-good profile with native operations;
                    // the callback itself must never tear down the core re-entrantly.
                    scheduleOutboundRecovery()
                }
            }
        }
    }

    @Volatile private var timerId = java.util.UUID.randomUUID().toString()
    @Volatile private var deadline = 0L
    private var disconnectJob: Job? = null

    private val timerStore by lazy { getSharedPreferences("vpn_deadline", MODE_PRIVATE) }

    private fun timerIntent(action: String, token: String) = PendingIntent.getBroadcast(
        this, token.hashCode(), Intent(action).setPackage(packageName).putExtra("timer", token),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun cancelDisconnect(clear: Boolean = true) {
        if (deadline != 0L) {
            getSystemService(android.app.AlarmManager::class.java).cancel(timerIntent(ACTION_EXPIRE, timerId))
        }
        if (clear) timerStore.edit().clear().apply()
        disconnectJob?.cancel()
        disconnectJob = null
        deadline = 0L
        timerId = java.util.UUID.randomUUID().toString()
        SystemVpnProtection.changed()
    }

    private fun armDisconnect(at: Long) {
        deadline = at
        SystemVpnProtection.changed()
        val token = timerId
        getSystemService(android.app.AlarmManager::class.java).setAndAllowWhileIdle(
            android.app.AlarmManager.ELAPSED_REALTIME_WAKEUP, at, timerIntent(ACTION_EXPIRE, token),
        )
        disconnectJob = serviceScope.launch(Dispatchers.Main) {
            while (timerId == token) {
                val left = at - SystemClock.elapsedRealtime()
                if (left <= 0) break
                delay(left)
            }
            if (timerId == token) expireDisconnect()
        }
    }

    private suspend fun restoreTimer(): Boolean {
        val now = RuleClock.now(this)
        val at = restoredDeadline(timerStore.getLong("at", 0), timerStore.getInt("boot", -1), now)
        return withContext(Dispatchers.Main.immediate) {
            if (shutdownRequested) return@withContext false
            if (at == 0L || hasSystemManagedSession()) return@withContext true
            if (at <= SystemClock.elapsedRealtime()) {
                requestStop(latestStartId)
                return@withContext false
            }
            armDisconnect(at)
            true
        }
    }

    // Main-thread only. Never start a new service to deliver a stale stop command.
    private fun expireDisconnect() {
        if (deadline == 0L || SystemClock.elapsedRealtime() < deadline) return
        if (!shutdownRequested && !hasSystemManagedSession()) requestStop(latestStartId)
        else cancelDisconnect()
    }

    private suspend fun timer(token: String?, minutes: Int): Pair<String, Long> {
        check(!shutdownRequested && !hasSystemManagedSession() &&
            (VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED || (deadline > 0 && minutes <= 0)))
        if (minutes != -1) {
            require(token == timerId && minutes in 0..1440)
            val now = RuleClock.now(this)
            check(minutes == 0 || now.boot >= 0)
            cancelDisconnect(clear = minutes == 0)
            if (minutes > 0) {
                val at = now.elapsed + minutes * 60_000L
                timerStore.edit().putLong("at", at).putInt("boot", now.boot).apply()
                armDisconnect(at)
            }
            refreshTimerNotification()
            // Wait for the preceding apply before acknowledging the change across processes.
            check(withContext(Dispatchers.IO) { timerStore.edit().commit() })
        }
        return timerId to deadline
    }

    private fun refreshTimerNotification() {
        when {
            shutdownRequested -> return
            pausedForWifi -> notifyStatus(getString(R.string.auto_paused))
            else -> refreshConnectedNotification()
        }
    }

    private fun requestUpdateStop(startId: Int, sessionId: Int): Int {
        latestStartId = startId
        if (sessionId < 0 || shutdownRequested || hasSystemManagedSession()) {
            if (stopState.idle && !tunRoute.hasRoute && !startInProgress && lastSuccessfulRuntime == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val generation = commandGeneration
        serviceScope.launch {
            val ticket = guard.claimUpdatePause(sessionId) ?: return@launch
            val accepted = withContext(Dispatchers.Main.immediate) {
                if (commandGeneration != generation || shutdownRequested || hasSystemManagedSession() || updateRecoveryVeto) {
                    false
                } else {
                    requestStop(latestStartId, ticket)
                    true
                }
            }
            if (!accepted) guard.rejectUpdateStop(ticket)
        }
        return START_NOT_STICKY
    }

    private fun requestStop(startId: Int, ticket: UpdatePauseTicket? = null): Int {
        cancelDisconnect()
        val stopGeneration = synchronized(lifecycleLock) {
            queuedStartAfterStop = null
            latestStartId = startId
            if (ticket == null) {
                // Explicit stop takes precedence even if the update worker already owns closing.
                updateRecoveryVeto = true
                updateStop = null
            }
            if (shutdownRequested) {
                null
            } else {
                updateStop = ticket
                stopState.request()
                manualWifi.reset()
                VpnRuntimeState.reportInstalledTunIpMode(null)
                reloadPending = false
                probeSubscriptionIds = emptySet()
                ++commandGeneration
            }
        }
        val disarm = if (ticket == null) {
            val previous = manualDisarm
            serviceScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                previous?.join()
                runCatching { settingsStore.setResumableConnection(false) }
                guard.disconnected(revoked = false)
            }.also { job ->
                manualDisarm = job
                job.start()
            }
        } else null
        if (stopGeneration == null) {
            if (stopState.idle && disarm != null) {
                serviceScope.launch {
                    disarm.join()
                    withContext(Dispatchers.Main.immediate) {
                        if (stopState.idle && latestStartId == startId) stopSelf(startId)
                    }
                }
            }
            return START_NOT_STICKY
        }
        automaticStart.changed()
        pathCheckJob?.cancel()
        networkRecoveryJob?.cancel()
        outboundRecoveryJob?.cancel()
        serviceScope.launch {
            disarm?.join()
            shutdown("已断开", stopGeneration, ticket = ticket)
        }
        return START_NOT_STICKY
    }

    private fun portalPresent(network: Network): Boolean = runCatching {
        connectivityManager.getNetworkCapabilities(network)?.needsSignIn() == true &&
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !isAlwaysOn && !isLockdownEnabled
    }.getOrDefault(false)

    private fun pauseForSignIn(network: Network, startId: Int): Int {
        latestStartId = startId
        val generation = synchronized(lifecycleLock) {
            if (shutdownRequested || lastSuccessfulRuntime == null) {
                if (stopState.idle && !startInProgress) stopSelf(startId)
                return START_NOT_STICKY
            }
            if (startInProgress || outboundRecoveryJob?.isActive == true || !allowPortalPause(
                    VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED, hasSystemManagedSession(),
                    SystemVpnProtection.activeAlwaysOn(), SystemVpnProtection.lockdownEnabled()
                )) return START_STICKY
            startInProgress = true
            commandGeneration
        }
        launchRuntimeWork {
            var restarting = false
            try {
                if (shutdownRequested || !portalPresent(network)) return@launchRuntimeWork
                pathCheckJob?.cancel()
                networkRecoveryJob?.cancel()
                watchdogJob?.cancel()
                lastSuccessfulRuntime = null
                val message = getString(R.string.portal_wait)
                VpnRuntimeState.update(ConnectionState.CONNECTING, message)
                val end = SystemClock.elapsedRealtime() + 180_000L
                try {
                    runCatching { notifyStatus(message) }.onFailure { Log.w(LOG_TAG, "Sign-in notification unavailable") }
                    stopSession()
                    while (!shutdownRequested && SystemClock.elapsedRealtime() < end && portalPresent(network)) delay(2_000)
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { Log.w(LOG_TAG, "Sign-in pause interrupted") }
                // Explicit stop or permission revocation owns teardown, including during sign-in.
                if (!shutdownRequested && commandGeneration == generation) {
                    restarting = true
                    startRuntime(automatic = true)
                }
            } finally {
                if (!restarting) finishOperation()
            }
        }
        return START_STICKY
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_PORTAL) {
            // Older Android versions cannot confirm both always-on and lockdown.
            val network = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                runCatching { Network.fromNetworkHandle(intent.getLongExtra("wifi", 0)) }.getOrNull()
            } else null
            if (network != null) return pauseForSignIn(network, startId)
            if (lastSuccessfulRuntime == null && !startInProgress) stopSelf(startId)
            return START_NOT_STICKY
        }
        // AOSP 8/9 uses SERVICE_INTERFACE for startAlwaysOnVpn; our own entry points use
        // explicit app actions. A null intent is also delivered on sticky app restarts.
        val platform = platformAlwaysOn()
        val explicitSystemStart = intent?.action == SERVICE_INTERFACE
        val repeated = flags and (START_FLAG_REDELIVERY or START_FLAG_RETRY) != 0
        val updateRecovery = intent?.action == ACTION_START && intent.getBooleanExtra(EXTRA_RECOVER_UPDATE, false)
        val updateSessionId = intent?.getIntExtra(EXTRA_UPDATE_SESSION_ID, -1) ?: -1
        val freshConnect = intent?.action == ACTION_START && !updateRecovery && !repeated
        if (updateRecovery && (updateSessionId < 0 || updateRecoveryVeto ||
                startOwnership.isSystemManaged(platform) || !guard.canRecoverUpdatePause(updateSessionId))
        ) {
            latestStartId = startId
            if (stopState.idle && !startInProgress && !tunRoute.hasRoute && lastSuccessfulRuntime == null) stopSelf(startId)
            return START_NOT_STICKY
        }
        val systemManaged = synchronized(lifecycleLock) {
            if (freshConnect || explicitSystemStart) {
                updateStop = null
                updateRecoveryVeto = true
            }
            if ((explicitSystemStart || freshConnect || updateRecovery && !updateRecoveryVeto) &&
                stopState.reopen()
            ) revocationInProgress = false
            if (!shutdownRequested) startOwnership.observeStart(explicitSystemStart)
            startOwnership.isSystemManaged(platform)
        }
        if (explicitSystemStart) automaticStart.changed()
        if (explicitSystemStart || systemManaged) {
            manualWifi.reset()
            pausePin = null
            wifiEvent()
        }
        if (explicitSystemStart || (systemManaged && intent?.action == ACTION_STOP)) {
            // A launcher may still hold a click action drawn before Android changed ownership.
            SystemVpnProtection.changed()
        }
        val action = commandForSession(intent, systemManaged)
        if (explicitSystemStart || systemManaged) cancelDisconnect()
        if (intent?.getBooleanExtra(EXTRA_FOR_UPDATE, false) == true && intent.action == ACTION_STOP) {
            if (systemManaged) {
                latestStartId = startId
                return START_STICKY  // Android owns this tunnel; never coerce it into an app stop.
            }
            return requestUpdateStop(startId, updateSessionId)
        }
        if (action == ACTION_STOP) return requestStop(startId)
        val reloading = action == ACTION_RELOAD || action == ACTION_RELOAD_IF_RUNNING
        val resume = when {
            systemManaged || explicitSystemStart -> null
            action == ACTION_RESUME_AFTER_BOOT -> ResumeTrigger.BOOT
            action == ACTION_RESUME_AFTER_UPDATE -> ResumeTrigger.UPDATE
            action == null || action == ACTION_RECOVER_PROCESS -> ResumeTrigger.RECREATE
            else -> null
        }
        val recoverStart = action == ACTION_START && (repeated || updateRecovery)
        val automatic = resume != null || explicitSystemStart || systemManaged || recoverStart
        if (!shutdownRequested && isManualConnect(action, systemManaged, recoverStart)) {
            val handle = (preferredUnderlyingNetwork ?: underlyingNetworkMonitor.currentNetworks().firstOrNull())?.networkHandle
            manualWifi.connect(handle, observedTrustedLinks.firstOrNull { it.networkHandle == handle }?.id)
            // A paused session still owns the worker. Wake it instead of starting a second TUN.
            if (pausedForWifi) wifiEvent()
        }
        val requestedProbe = if (reloading) intent?.getStringArrayExtra(EXTRA_PROBE_SUBSCRIPTION_IDS) else null
        val alreadyRunningOrDone = synchronized(lifecycleLock) {
            val state = VpnRuntimeState.snapshot.value.state
            val connected = lastSuccessfulRuntime != null && state == ConnectionState.CONNECTED
            latestStartId = startId // even an ignored reload advances Android's start-id
            if (shutdownRequested && !reloading) {
                // Only a fresh explicit start can undo a stop. Neither an old boot broadcast
                // nor a null sticky restart is a user request to reconnect.
                if (freshConnect || explicitSystemStart) {
                    queuedStartAfterStop = Intent(requireNotNull(intent))
                    return@synchronized 0
                }
                if (updateRecovery && !updateRecoveryVeto && updateStop?.sessionId == updateSessionId) {
                    if (queuedStartAfterStop == null) queuedStartAfterStop = Intent(requireNotNull(intent))
                    return@synchronized 0
                }
                return@synchronized -1
            }
            if (reloading && (shutdownRequested || (!connected && !startInProgress))) {
                // A delayed settings/scheduled refresh may arrive during the offline wait
                // between retries. It must not stop the foreground service it meant to reload.
                if (!shutdownRequested && lastSuccessfulRuntime != null) {
                    reloadPending = true
                    return@synchronized 0
                }
                return@synchronized -1
            }
            if (reloading) {
                if (!requestedProbe.isNullOrEmpty()) probeSubscriptionIds = requestedProbe.toSet()
                // The active worker already owns the foreground notification. Queue before it
                // can finish, without rebroadcasting a start for each save.
                if (startInProgress) {
                    reloadPending = true
                    return@synchronized 0
                }
            } else {
                // Backoff releases the native worker but still owns the user's connection request.
                if (connected || startInProgress || (state == ConnectionState.CONNECTING && lastSuccessfulRuntime != null)) {
                    return@synchronized 0
                }
                ++commandGeneration
            }
            startInProgress = true
            if (!updateRecovery && !reloading) updateRecoveryVeto = false
            1
        }
        if (alreadyRunningOrDone == -1) {
            // A settings write can finish after a disconnect. Never turn its reload into a start.
            if (stopState.idle) stopSelf(startId)
            return START_NOT_STICKY
        }
        if (alreadyRunningOrDone == 0) return START_STICKY
        getSystemService(NotificationManager::class.java)?.cancel(INTERRUPTED_ID)

        if (!reloading) {
            if (resume != ResumeTrigger.RECREATE) cancelDisconnect()
            outboundRecoveryJob?.cancel()
        }
        sendBroadcast(Intent(ACTION_SERVICE_STARTED).setPackage(packageName))

        createNotificationChannel()
        val notification = buildNotification(
            if (reloading) "正在应用新规则" else "正在验证配置",
        )
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(
                NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE,
            )
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        launchRuntimeWork {
            var finished = false
            try {
                awaitPreviousTeardown()
                if (freshConnect || explicitSystemStart) guard.retireUpdatePause()
                if (resume == ResumeTrigger.RECREATE && !restoreTimer()) return@launchRuntimeWork
                if (reloading) {
                    finished = true
                    reloadRuntime()
                } else {
                    if (!shutdownRequested) {
                        finished = true
                        startRuntime(automatic = automatic, resume = resume,
                            updateRecoveryId = updateSessionId.takeIf { updateRecovery })
                    }
                }
            } finally {
                if (!finished) finishOperation()
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // Swiping recents removes the UI, not the user's VPN request. The existing foreground
        // service owns recovery even without Always-on. Force-stop/revoke must not restart it.
        super.onTaskRemoved(rootIntent)
        Log.i(LOG_TAG, "Task removed; retaining the existing VPN service")
        preferredUnderlyingNetwork?.let { checkBackgroundPath(it, changed = false) }
    }

    override fun onRevoke() {
        val revokeGeneration = synchronized(lifecycleLock) {
            // Android's callback can race the consent check immediately before a retry.
            if (revocationInProgress) return
            revocationInProgress = true
            updateRecoveryVeto = true
            updateStop = null
            startOwnership.clear()
            queuedStartAfterStop = null
            stopState.request()
            manualWifi.reset()
            VpnRuntimeState.reportInstalledTunIpMode(null)
            reloadPending = false
            probeSubscriptionIds = emptySet()
            ++commandGeneration
        }
        serviceScope.launch(Dispatchers.Main.immediate) { cancelDisconnect() }
        Log.w(LOG_TAG, "Android revoked the VpnService authorization")
        automaticStart.changed()
        SystemVpnProtection.changed()
        pathCheckJob?.cancel()
        networkRecoveryJob?.cancel()
        outboundRecoveryJob?.cancel()
        serviceScope.launch {
            runCatching { settingsStore.setResumableConnection(false) }
            guard.disconnected(revoked = true)
            shutdown("系统或其他 VPN 已接管连接；请关闭其他 VPN 或代理应用后重试", revokeGeneration)
            notifyInterrupted(getString(R.string.guard_revoked))
        }
        // VpnService's default implementation calls stopSelf() immediately. Our shutdown
        // must first disarm boot-resume and release resources; it calls stopSelf() itself.
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!trimBudget.acquire(level, android.os.SystemClock.elapsedRealtime())) return
        serviceScope.launch {
            uidAttributionCache.trimExpired()
            if (!shutdownRequested && lastSuccessfulRuntime != null) engine.trimMemory()
        }
    }

    override fun onDestroy() {
        if (timerOwner?.get() === this) timerOwner = null
        cancelDisconnect(clear = false)
        synchronized(lifecycleLock) {
            startOwnership.clear()
            stopState.request()
            VpnRuntimeState.reportInstalledTunIpMode(null)
        }
        if (screenReceiverRegistered) {
            unregisterReceiver(screenReceiver)
            screenReceiverRegistered = false
        }
        stopTrafficNotification()
        WeaveStatusWidget.interactive(true)
        SystemVpnProtection.detach(this)
        io.weave.client.core.diagnostics.AppConnectionTrace.stop()
        underlyingNetworkMonitor.stop()
        hotspotWatcher?.close()
        hotspotWatcher = null
        trustedWifiWatcher.close()
        pathCheckJob?.cancel()
        networkRecoveryJob?.cancel()
        outboundRecoveryJob?.cancel()
        serviceScope.cancel()
        shareGuide.close()
        // Never block the main thread here: engine.stop() waits for the core lifecycle lock,
        // which a running health check can hold for many seconds. The next start in this process
        // waits for this job, so a quick reconnect cannot race the old teardown.
        val previous = teardown
        teardown = TEARDOWN_SCOPE.launch {
            previous?.join()
            controls.stop()
            HotspotShare.of(applicationContext).vpnStopped()
            withTimeoutOrNull(TEARDOWN_TIMEOUT_MS) {
                engine.stop()
            } ?: Log.w(LOG_TAG, "Runtime teardown timed out")
        }
        super.onDestroy()
    }

    private suspend fun awaitPreviousTeardown() {
        teardown?.join()
    }

    @Synchronized
    private fun checkBackgroundPath(
        network: Network,
        changed: Boolean,
        pathPublished: Boolean = false,
        handover: Boolean = false,
    ) {
        if (shutdownRequested || preferredUnderlyingNetwork != network || lastSuccessfulRuntime == null) return
        val state = VpnRuntimeState.snapshot.value.state
        if (state != ConnectionState.CONNECTED && state != ConnectionState.ERROR) return
        if (state == ConnectionState.ERROR || engine.state.value == ConnectionState.ERROR) {
            scheduleOutboundRecovery()
            return
        }
        // A simultaneous task removal must not cancel the handover's DNS reset.
        if (!changed && pathCheckJob?.isActive == true) return
        if (changed && !pathPublished) VpnRuntimeState.pathChanged(NetworkPathStatus.RECOVERING)
        val revision = VpnRuntimeState.snapshot.value.revision
        val generation = commandGeneration
        fun current() = !shutdownRequested && generation == commandGeneration &&
            network == preferredUnderlyingNetwork && VpnRuntimeState.snapshot.value.let {
                it.state == ConnectionState.CONNECTED && it.revision == revision
            }

        pathCheckJob?.cancel()
        pathCheckJob = serviceScope.launch {
            val result = NetworkRecoveryPolicy.checkPath(::current, ::systemVpnRoute, awaitSecondRoute = {
                handover && underlyingNetworkMonitor.awaitSecondRoute(network, ::current)
            })
            if (!isActive || !current()) return@launch
            when (result) {
                NetworkRecoveryPolicy.PathCheck.STALE, NetworkRecoveryPolicy.PathCheck.UNKNOWN -> Unit
                NetworkRecoveryPolicy.PathCheck.READY -> {
                    if (changed) engine.resetDnsAfterHandover(::current)
                    if (isActive && current() && VpnRuntimeState.pathRestored(revision)) {
                        guard.restored(RecoveryMethod.NETWORK) { !shutdownRequested && preferredUnderlyingNetwork == network }
                        refreshConnectedNotification()
                    }
                }
                NetworkRecoveryPolicy.PathCheck.RECONNECT -> scheduleOutboundRecovery(generation, revision)
            }
        }
    }

    /** Runs only while the screen is on: nobody waits for apps on a sleeping phone. */
    @Synchronized private fun startTunnelWatchdog() {
        watchdogJob?.cancel()
        if (shutdownRequested || getSystemService(PowerManager::class.java)?.isInteractive == false) return
        val owner = watchdog.currentOwner()
        watchdogJob = serviceScope.launch {
            delay(TunnelWatchdog.FIRST_MS)
            while (isActive && !shutdownRequested) {
                if (tunnelHealthy()) {
                    val verdict = watchdog.check(owner)
                    if (!isActive || !watchdog.isCurrentOwner(owner)) return@launch
                    when (verdict) {
                        TunnelWatchdog.Verdict.FINE -> Unit
                        TunnelWatchdog.Verdict.STALLED -> {
                            Log.w(LOG_TAG, "The tunnel stopped answering; replacing it")
                            scheduleOutboundRecovery(stalled = true)
                            leaveIfStuck()
                        }
                        TunnelWatchdog.Verdict.BLOCKED -> return@launch endBlockedSession()
                    }
                }
                delay(TunnelWatchdog.INTERVAL_MS)
            }
        }
    }

    private fun tunnelHealthy() = !shutdownRequested && !startInProgress && outboundRecoveryJob?.isActive != true &&
        engine.state.value == ConnectionState.CONNECTED &&
        VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED

    // Kept while the screen is off, so that a tunnel lost meanwhile is still noticed.
    private val watchdog = TunnelWatchdog(::tunnelHealthy, { attempt ->
        lastSuccessfulRuntime?.ipMode?.let { mode ->
            val tunnels = MihomoTunDefaults.addresses(mode)
            TunnelWatchdog.ask(tunnels[attempt % tunnels.size])
        } ?: TunnelWatchdog.Answer.NO_ROUTE
    })

    /**
     * Android sometimes keeps a filter for the tunnel of the previous version after an update. It drops
     * everything sent to Weave and only a restart of the phone removes it, so say that instead of
     * showing a connection on which nothing works.
     */
    private fun endBlockedSession() {
        val generation = synchronized(lifecycleLock) {
            if (!tunnelHealthy()) return
            stopState.request()
            ++commandGeneration
        }
        Log.e(LOG_TAG, "Android drops every packet for this app; the phone needs a restart")
        val message = RuntimeFailure.SYSTEM_FILTER.message
        automaticStart.changed()
        serviceScope.launch {
            shutdown(message, generation, ConnectionState.ERROR)
            notifyInterrupted(localizeWeaveText(message, cachedLanguage))
        }
    }

    /** A core that no longer reads its tunnel may not stop either. Only a new process helps then. */
    private suspend fun leaveIfStuck() {
        val repair = outboundRecoveryJob ?: return
        while (repair.isActive && !shutdownRequested) {
            delay(5_000)
            val attempt = recoveryAttemptAt
            if (repair.isActive && startInProgress && attempt > 0 &&
                SystemClock.elapsedRealtime() - attempt > STUCK_CORE_MS) {
                Log.e(LOG_TAG, "The core does not stop; restarting the VPN process")
                android.os.Process.killProcess(android.os.Process.myPid())
            }
        }
    }

    private fun scheduleNetworkRecovery() {
        if (shutdownRequested) return
        Log.i(LOG_TAG, "Underlying network changed; runtime=${VpnRuntimeState.snapshot.value.state}")
        val runtimeState = VpnRuntimeState.snapshot.value.state
        if (runtimeState != ConnectionState.CONNECTED && runtimeState != ConnectionState.ERROR) return
        if (runtimeState == ConnectionState.ERROR && lastSuccessfulRuntime != null) {
            scheduleOutboundRecovery()
            return
        }
        if (engine.state.value == ConnectionState.ERROR && lastSuccessfulRuntime != null) {
            scheduleOutboundRecovery()
            return
        }
        networkRecoveryJob?.cancel()
        networkRecoveryJob = serviceScope.launch {
            delay(NetworkRecoveryPolicy.debounceMs)
            if (shutdownRequested || VpnRuntimeState.snapshot.value.state != ConnectionState.CONNECTED) return@launch
            if (engine.state.value == ConnectionState.ERROR && lastSuccessfulRuntime != null) {
                scheduleOutboundRecovery()
                return@launch
            }
            val shouldReload = synchronized(lifecycleLock) {
                if (startInProgress) {
                    reloadPending = true
                    false
                } else {
                    startInProgress = true
                    true
                }
            }
            if (!shouldReload) {
                Log.i(LOG_TAG, "Network recovery queued behind an active runtime operation")
            } else {
                Log.i(LOG_TAG, "Starting debounced network recovery")
                // Decouple execution from the debounce timer so a transient onLost cancelling
                // networkRecoveryJob cannot cancel an in-flight reload/rollback.
                launchRuntimeWork { reloadRuntime() }
            }
        }
    }

    @Synchronized
    private fun onUnderlyingNetworksChanged(networks: List<Network>) {
        automaticStart.changed()
        val previous = preferredUnderlyingNetwork
        val preferred = networks.firstOrNull()
        if (preferred != null) reconsiderProfile()
        if (preferred == previous) {
            // LinkProperties/DHCP callbacks can refresh an unchanged Network. Android 8/9 need
            // that refresh pushed back into the VPN metadata. On Android 10+ protected sockets
            // follow the platform default network and the metadata setter is intentionally a no-op
            // (the same split used by CMFA).
            if (
                preferred != null &&
                VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED
            ) {
                val updated = updateVpnUnderlyingNetworks(arrayOf(preferred))
                if (!updated && VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED) {
                    Log.w(LOG_TAG, "System rejected underlying-network refresh; scheduling recovery")
                    scheduleNetworkRecovery()
                }
            }
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
                scheduleNetworkRecovery()
            } else if (
                (VpnRuntimeState.snapshot.value.state == ConnectionState.ERROR ||
                    engine.state.value == ConnectionState.ERROR) &&
                lastSuccessfulRuntime != null
            ) {
                scheduleOutboundRecovery()
            }
            return
        }
        preferredUnderlyingNetwork = preferred
        rejectedPauseNetwork = null
        wifiEvent()
        controls.refresh()
        offlineRecord?.cancel()
        if (preferred == null && VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED) {
            val generation = commandGeneration
            val lostAt = System.currentTimeMillis()
            val lostElapsed = SystemClock.elapsedRealtime()
            offlineRecord = serviceScope.launch {
                delay(NetworkRecoveryPolicy.debounceMs)
                guard.offline(lostAt, lostElapsed) { !shutdownRequested && commandGeneration == generation && preferredUnderlyingNetwork == null }
            }
        }
        if (VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED &&
            (preferred == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)) {
            VpnRuntimeState.pathChanged(if (preferred == null) NetworkPathStatus.WAITING_NETWORK
                else NetworkPathStatus.TUN_READY)
        }
        if (preferred == null) {
            markUnderlyingNetworkUnavailable()
            return
        }
        if (
            VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED
        ) {
            // Do not pin individual Mihomo sockets. New protected sockets follow the Android
            // default; existing transport connections cannot necessarily migrate their IP.
            val updated = updateVpnUnderlyingNetworks(arrayOf(preferred))
            if (!updated && VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED) {
                Log.w(LOG_TAG, "System rejected underlying-network update; scheduling recovery")
                scheduleNetworkRecovery()
            }
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            scheduleNetworkRecovery()
        } else {
            // Protected sockets can follow the new default without rebuilding a healthy TUN.
            // Do not assume that Android retained the route just because the core has no error.
            checkBackgroundPath(preferred, changed = true, handover = true)
        }
    }

    private fun markUnderlyingNetworkUnavailable() {
        pathCheckJob?.cancel()
        Log.i(LOG_TAG, "All usable non-VPN networks became unavailable")
        if (
            VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED &&
            Build.VERSION.SDK_INT < Build.VERSION_CODES.Q
        ) {
            // Empty means explicitly no upstream; traffic remains inside the VPN instead of
            // falling back to an unvalidated default network.
            updateVpnUnderlyingNetworks(emptyArray())
        }
        networkRecoveryJob?.cancel()
        refreshConnectedNotification()
    }

    /**
     * A missing route can heal while this work is queued. Keep that observation tied to the
     * original connected revision until a replacement is actually established. A failed native
     * engine, unlike an unresponsive diagnostics socket, needs repair even if the route remains.
     */
    private fun scheduleOutboundRecovery(
        tunGeneration: Long = commandGeneration,
        missingRouteRevision: Long? = null,
        stalled: Boolean = false,
    ) {
        if (shutdownRequested || outboundRecoveryJob?.isActive == true) return
        fun current() = !shutdownRequested && commandGeneration == tunGeneration &&
            VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED && lastSuccessfulRuntime != null
        val worker = serviceScope.launch(start = CoroutineStart.LAZY) {
            var pendingRoute = missingRouteRevision
            fun stillCurrent(): Boolean {
                val revision = pendingRoute
                val state = VpnRuntimeState.snapshot.value
                return isActive && current() && (revision == null ||
                    (state.state == ConnectionState.CONNECTED && state.revision == revision))
            }
            // Called again immediately before Builder.establish(), after profile validation,
            // not just when the loss was observed or before waiting for a network.
            fun mayReplace(): Boolean {
                if (!stillCurrent()) return false
                if (prepare(this@WeaveVpnService) != null) {
                    onRevoke()
                    return false
                }
                if (pendingRoute == null) return stillCurrent()
                val decision = NetworkRecoveryPolicy.beforeReplacement(
                    ::stillCurrent, engine.state.value == ConnectionState.ERROR, ::systemVpnRoute,
                )
                if (decision == NetworkRecoveryPolicy.PathCheck.READY && stillCurrent()) {
                    preferredUnderlyingNetwork?.let { checkBackgroundPath(it, changed = true) }
                }
                return decision == NetworkRecoveryPolicy.PathCheck.RECONNECT
            }
            fun failRecovery(message: String) {
                synchronized(lifecycleLock) {
                    // A queued observation must never close a successor's descriptor.
                    if (!stillCurrent() || startInProgress) return
                    tunRoute.close()
                    VpnRuntimeState.update(ConnectionState.ERROR, message)
                }
                notifyStatus(message)
            }
            fun recoveryAllowed(): Boolean {
                if (!stillCurrent()) return false
                if (!recoveryVault.snapshot().safeMode) return stillCurrent()
                if (pendingRoute == null) failRecovery(RuntimeFailure.SAFE_MODE.message)
                return false
            }
            if (!recoveryAllowed()) return@launch
            if (pendingRoute == null) {
                val snapshot = VpnRuntimeState.snapshot.value
                when (snapshot.state) {
                    ConnectionState.CONNECTED -> if (!stalled && engine.state.value != ConnectionState.ERROR) return@launch
                    ConnectionState.CONNECTING -> if (snapshot.pathStatus != NetworkPathStatus.WAITING_NETWORK) return@launch
                    ConnectionState.DISCONNECTED -> return@launch
                    ConnectionState.ERROR -> Unit
                }
                if (snapshot.pathStatus != NetworkPathStatus.WAITING_NETWORK || snapshot.state != ConnectionState.CONNECTING) {
                    VpnRuntimeState.update(ConnectionState.CONNECTING, "正在恢复代理连接")
                    notifyStatus("正在恢复代理连接")
                }
            }
            var failure = RuntimeFailure.UNKNOWN.message
            var index = -1
            while (true) {
                automaticStart.pauseBeforeRetry(++index)
                // A passive waiter cannot lose an "online" event as a prior attempt exits.
                automaticStart.await(
                    current = ::stillCurrent,
                    hasNetwork = { underlyingNetworkMonitor.currentNetworks().isNotEmpty() },
                    onWaiting = {
                        if (pendingRoute == null && stillCurrent() &&
                            VpnRuntimeState.snapshot.value.pathStatus != NetworkPathStatus.WAITING_NETWORK
                        ) {
                            notifyStatus("等待底层网络恢复")
                            VpnRuntimeState.waitingForNetwork("底层网络暂时不可用，网络恢复后将自动重连")
                        }
                    },
                ) { Unit } ?: return@launch
                if (!recoveryAllowed() || !mayReplace()) return@launch
                synchronized(lifecycleLock) {
                    if (!stillCurrent()) return@launch
                    if (startInProgress) {
                        // A pending path check must not queue a blind destructive settings reload.
                        if (pendingRoute == null) reloadPending = true
                        return@launch
                    }
                    startInProgress = true
                }
                recoveryAttemptAt = SystemClock.elapsedRealtime()
                val runtime = lastSuccessfulRuntime ?: run {
                    finishOperation()
                    return@launch
                }
                var installed = false
                val result = try {
                    val refresh = synchronized(lifecycleLock) {
                        if (pendingRoute != null) false else reloadPending.also { reloadPending = false }
                    }
                    val next = validatedRuntime(NetworkRecoveryPolicy.runtimeForRetry(
                        runtime,
                        refresh || index > 0 || runtime.lanSharing || runtime.sharePolicy.restricted || runtime.profiles != NetworkProfiles(),
                        ::prepareCurrentRuntime,
                    ))
                    val replacing = Replacement(::mayReplace) {
                        installed = true
                        pendingRoute = null
                        notifyStatus("正在恢复代理连接")
                        VpnRuntimeState.update(ConnectionState.CONNECTING, "正在恢复代理连接（第 ${index + 1} 次）")
                    }
                    if (!launchPreparedRuntime(next, alreadyValidated = true, replacement = replacing)) {
                        finishOperation()
                        return@launch
                    }
                    Result.success(next)
                } catch (cancelled: CancellationException) {
                    finishOperation()
                    throw cancelled
                } catch (error: Throwable) {
                    Result.failure(error)
                }
                if (!stillCurrent()) {
                    finishOperation()
                    return@launch
                }
                val recovered = result.getOrNull()
                if (recovered != null) {
                    lastSuccessfulRuntime = recovered
                    publishConnected(recovered, "网络已恢复，代理已重新连接", tunGeneration)
                    finishOperation()
                    return@launch
                }
                val cause = requireNotNull(result.exceptionOrNull())
                failure = safeError(cause)
                Log.w(LOG_TAG, "Outbound recovery attempt ${index + 1} failed: ${safeFailureCode(cause)}")
                if (!configAssembler.sourcesStillPresent(runtime.assembled)) {
                    stopUnsafeRollback(cause, staleProfile = true)
                    finishOperation()
                    return@launch
                }
                if (!RuntimeFailure.of(cause).mayPass) {
                    if (installed) runCatching { engine.stop() }
                    synchronized(lifecycleLock) { startInProgress = false }
                    break
                }
                // Before establishment the previous tunnel is still owned by the core. Never
                // stop it because validation, a route observation or a Builder call failed.
                if (installed) runCatching { engine.stop() }
                if (!mayReplace()) {
                    finishOperation()
                    return@launch
                }
                if (pendingRoute == null) {
                    notifyStatus("正在等待下一次网络重试")
                    VpnRuntimeState.update(ConnectionState.CONNECTING, "正在等待下一次网络重试")
                }
                synchronized(lifecycleLock) { startInProgress = false }
            }
            failRecovery(failure)
        }
        val reserved = synchronized(lifecycleLock) {
            if (!current() || outboundRecoveryJob?.isCompleted == false) false
            else { outboundRecoveryJob = worker; true }
        }
        if (reserved) worker.start() else worker.cancel()
    }

    private suspend fun startRuntime(
        automatic: Boolean = false,
        resume: ResumeTrigger? = null,
        updateRecoveryId: Int? = null,
    ) {
        VpnRuntimeState.update(ConnectionState.CONNECTING)
        uidAttributionCache.clear()
        // Stable stage identifiers survive R8 and never contain a server, node name or token.
        val tunGeneration = synchronized(lifecycleLock) { commandGeneration }
        var startupStage = "S01"
        fun current() = !shutdownRequested && commandGeneration == tunGeneration
        try {
            if (recoveryVault.snapshot().safeMode) fail(RuntimeFailure.SAFE_MODE)
            if (!engine.isAvailable) fail(RuntimeFailure.CORE_UNAVAILABLE)
            val recoverable = resume == null || guard.permitsResume(resume)
            fun permitted(): Boolean {
                if (prepare(this) != null) return false
                if (updateRecoveryId != null) {
                    return !updateRecoveryVeto && !startOwnership.isSystemManaged(platformAlwaysOn()) &&
                        settingsStore.hasResumableConnection() && guard.canRecoverUpdatePause(updateRecoveryId)
                }
                if (resume == null || startOwnership.isSystemManaged(platformAlwaysOn())) return true
                return recoverable && when (resume) {
                    ResumeTrigger.BOOT -> settingsStore.canResumeAfterBoot()
                    ResumeTrigger.RECREATE, ResumeTrigger.UPDATE -> settingsStore.hasResumableConnection()
                }
            }
            suspend fun attempt(): PreparedRuntime? = automaticStart.startOnStableRoute(
                automatic = automatic,
                current = { current() && permitted() },
                hasNetwork = { underlyingNetworkMonitor.currentNetworks().isNotEmpty() },
                stopPartial = { engine.stop() },
            ) {
                startupStage = "S02"
                val runtime = validatedRuntime(prepareCurrentRuntime()) { startupStage = it }
                launchPreparedRuntime(runtime, alreadyValidated = true) { startupStage = it }
                runtime
            }
            // Re-check consent and opt-in after a long offline wait, before opening a TUN.
            val prepared = automaticStart.await(
                maxOfflineMs = if (automatic) null else 20_000L,
                current = { current() && permitted() },
                hasNetwork = { underlyingNetworkMonitor.currentNetworks().isNotEmpty() },
                onWaiting = {
                    startupStage = "S04"
                    VpnRuntimeState.waitingForNetwork("等待底层网络恢复")
                    notifyStatus("等待底层网络恢复")
                },
                attempt = ::attempt,
            )
            if (prepared == null) {
                withContext(Dispatchers.Main.immediate) {
                    if (current()) {
                        tunRoute.close()
                        VpnRuntimeState.update(ConnectionState.DISCONNECTED)
                        stopForeground(STOP_FOREGROUND_REMOVE)
                        stopSelf(latestStartId)
                    }
                }
                return
            }
            if (!current()) return
            lastSuccessfulRuntime = prepared
            runCatching { settingsStore.setResumableConnection(true, ::current) }
            guard.connected(::current, updated = resume == ResumeTrigger.UPDATE, automatic = automatic)
            recoveryVault.recordHealthy("${prepared.assembled.usableSubscriptions} subscriptions")
            publishConnected(prepared, prepared.assembled.refusedNodes.notice(), tunGeneration)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            if (!current()) return
            Log.e(
                LOG_TAG,
                "Runtime start failed [$startupStage:${safeFailureCode(error)}] " +
                    error.javaClass.simpleName + "\n" +
                    error.stackTrace.take(12).joinToString("\n"),
            )
            stopSession()
            if (!current()) return
            if (error !is RuntimeFailureException || error.failure != RuntimeFailure.UNDERLYING_NETWORK) {
                recoveryVault.recordFailure("$startupStage:${safeFailureCode(error)}")
            }
            VpnRuntimeState.update(
                ConnectionState.ERROR,
                "${safeError(error)} [$startupStage]",
            )
            if (automatic) notifyInterrupted(localizeWeaveText(safeError(error), cachedLanguage))
            stopSelf()
        } finally {
            finishOperation()
        }
    }

    private suspend fun reloadRuntime() {
        val tunGeneration = commandGeneration
        val readyOn = synchronized(this) {
            val before = VpnRuntimeState.snapshot.value
            if (before.pathStatus == NetworkPathStatus.WAITING_NETWORK && preferredUnderlyingNetwork == null) {
                VpnRuntimeState.waitingForNetwork("正在安全应用新规则")
            } else {
                VpnRuntimeState.update(ConnectionState.CONNECTING, "正在安全应用新规则")
            }
            preferredUnderlyingNetwork.takeIf { before.isCurrentTun(before.revision) }
        }
        val previous = lastSuccessfulRuntime
        if (previous == null || VpnRuntimeState.snapshot.value.state == ConnectionState.DISCONNECTED) {
            startRuntime()
            return
        }

        var recoverOnNewNetwork = false
        try {
            val candidate = try {
                // All providers are inline; validation does not modify the running core.
                validatedRuntime(prepareCurrentRuntime())
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                if (unsafeToRetain(previous)) {
                    stopUnsafeRollback(error, staleProfile = true)
                    return
                }
                if (previous.lanSharing && runCatching {
                        !settingsStore.networkPreferences().lanSharing || !shareGrantsStillAuthorized(previous) ||
                            trustedLanStore.policy().let { policy ->
                                policy != previous.sharePolicy || policy.restricted &&
                                    (if (policy.hotspotOnly) observedHotspot else trustedShareLink(policy.wifi, observedTrustedLinks)) != previous.trustedLink
                            }
                    }.getOrDefault(true)
                ) {
                    stopUnsafeRollback(error)
                    return
                }
                recoveryVault.recordFailure("candidate_validation_failed:${safeFailureCode(error)}")
                // Validation did not replace the TUN. Its installed mode remains known
                // even when the path is offline and cannot accept reachability evidence.
                val retained = previous.afterRejectedReload(error)
                publishConnected(
                    retained, "新配置未通过校验，已保留原配置",
                    tunGeneration, restored = true, readyOn = readyOn,
                )
                return
            }

            val candidateFailure = try {
                engine.stopForReconfiguration()
                launchPreparedRuntime(candidate, alreadyValidated = true)
                null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                error
            }
            if (candidateFailure == null) {
                lastSuccessfulRuntime = candidate
                recoveryVault.recordHealthy("${candidate.assembled.usableSubscriptions} subscriptions")
                publishConnected(candidate,
                    candidate.assembled.refusedNodes.notice() ?: "新配置已安全生效", tunGeneration)
                return
            }

            if (candidateFailure is RuntimeFailureException &&
                (candidateFailure.failure == RuntimeFailure.UNDERLYING_NETWORK ||
                    candidateFailure.failure == RuntimeFailure.VPN_ROUTE_NOT_READY)) {
                // A profile transition can coincide with the radio going away. Retrying the
                // previous profile on the same missing link would incorrectly trip safe mode.
                engine.stop()
                if (!shutdownRequested && commandGeneration == tunGeneration) {
                    VpnRuntimeState.waitingForNetwork("底层网络暂时不可用，网络恢复后将自动重连")
                    recoverOnNewNetwork = true
                }
                return
            }
            if (unsafeToRetain(previous) || previous.activeProfile.rules != candidate.activeProfile.rules) {
                stopUnsafeRollback(candidateFailure, staleProfile = true)
                return
            }
            if (previous.lanSharing && (!candidate.lanSharing || previous.sharePolicy != candidate.sharePolicy ||
                    previous.trustedLink != candidate.trustedLink || !shareGrantsStillAuthorized(previous))) {
                stopUnsafeRollback(candidateFailure)
                return
            }
            val rollbackSucceeded = try {
                engine.stop()
                launchPreparedRuntime(previous)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Throwable) {
                false
            }
            if (rollbackSucceeded) {
                val retained = previous.afterRejectedReload(candidateFailure)
                recoveryVault.recordFailure("candidate_start_failed;previous_runtime_restored")
                publishConnected(
                    retained,
                    "新配置启动失败，已恢复原配置",
                    tunGeneration,
                    restored = true,
                )
            } else {
                // A partially launched rollback must not leave its listeners active.
                stopSession()
                lastSuccessfulRuntime = null
                recoveryVault.recordFailure("candidate_and_rollback_failed")
                recoveryVault.enableSafeMode("候选配置与上一份配置均无法启动")
                VpnRuntimeState.update(
                    ConnectionState.ERROR,
                    "新配置与原配置均无法启动，VPN 已安全关闭",
                )
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        } finally {
            finishOperation()
            if (recoverOnNewNetwork && !shutdownRequested && commandGeneration == tunGeneration) {
                reloadPending = true
                scheduleOutboundRecovery(tunGeneration)
            }
        }
    }

    // Keep the warning on retries of this exact configuration. A fresh read clears it.
    private fun PreparedRuntime.afterRejectedReload(error: Throwable): PreparedRuntime {
        val failure = RuntimeFailure.of(error)
        val reason = if (failure == RuntimeFailure.UNKNOWN) "请在恢复中心查看最近的失败记录" else failure.message
        return copy(reloadFailure = reason)
    }

    // Validation failure must not revive a removed provider or an expired network exception.
    private fun unsafeToRetain(runtime: PreparedRuntime): Boolean {
        val installed = runtime.activeProfile.rules
        if (installed != resolveProfile(runtime.profiles, preferredUnderlyingNetwork).rules) return true
        val temporary = installed.filter { it.until > 0 }
        if (temporary.isNotEmpty()) {
            val saved = runCatching { networkProfiles.read().profiles.appRules }.getOrNull() ?: return true
            if (!saved.containsAll(temporary)) return true
        }
        return !configAssembler.sourcesStillPresent(runtime.assembled)
    }

    private suspend fun stopUnsafeRollback(error: Throwable, staleProfile: Boolean = false) {
        stopSession()
        lastSuccessfulRuntime = null
        if (error is RuntimeFailureException && error.failure == RuntimeFailure.NO_SUBSCRIPTION) {
            runCatching { settingsStore.setResumableConnection(false) }
            guard.disconnected(revoked = false)
        }
        val reason = if (staleProfile) "stale_profile" else "disabled_sharing_reload_failed"
        recoveryVault.recordFailure("$reason:${safeFailureCode(error)}")
        VpnRuntimeState.update(ConnectionState.ERROR, safeError(error))
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun finishOperation() {
        val runQueuedReload = synchronized(lifecycleLock) {
            if (
                !shutdownRequested &&
                reloadPending &&
                VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED
            ) {
                reloadPending = false
                true
            } else {
                reloadPending = false
                startInProgress = false
                false
            }
        }
        if (!runQueuedReload && !pausedForWifi && pausePin != null) wifiEvent()
        if (runQueuedReload) {
            launchRuntimeWork { reloadRuntime() }
        }
    }

    private fun prepareCurrentRuntime(): PreparedRuntime {
        // The fresh snapshot includes earlier saves (e.g. while waiting for Wi-Fi). Later
        // requests, including a new probe, belong to the next pass in finishOperation().
        val probeIds = synchronized(lifecycleLock) {
            reloadPending = false
            probeSubscriptionIds.also { probeSubscriptionIds = emptySet() }
        }
        return readRuntime(probeIds)
    }

    private fun readRuntime(probeIds: Set<String>, withOverride: Boolean = true): PreparedRuntime = io.weave.client.data.ProfileStorage.access(this) {
        cachedLanguage = settingsStore.language()
        val (mode, defaultTarget, base) = settingsStore.runtimeRoutingSnapshot()
        val profiles = networkProfiles.read().profiles
        val trust = trustedLanStore.policy()
        sceneWifi = trust.wifi?.takeIf {
            LinkClass.TRUSTED in profiles.scenes || profiles.appRules.any { rule -> rule.link == LinkClass.TRUSTED }
        }
        val network = underlyingNetworkMonitor.currentNetworks().firstOrNull()
        val active = resolveProfile(profiles, network)
        val networkPreferences = active.scene?.apply(base) ?: base
        hotspotOnly = networkPreferences.lanSharing && trust.hotspotOnly
        if (hotspotOnly && !shutdownRequested && hotspotWatcher == null) {
            hotspotWatcher = observeHotspotShare(this) { observed ->
                val next = observed.binding
                val prior = observedHotspot
                observedHotspot = next
                if (hotspotOnly && prior != next) serviceScope.launch { applyTrustedWifiChange(prior) }
            }
        } else if (!hotspotOnly) {
            hotspotWatcher?.close()
            hotspotWatcher = null
            observedHotspot = null
        }
        trustedWifiId = trust.wifi.takeIf { networkPreferences.lanSharing }
        pausePin = if (hasSystemManagedSession()) null else runCatching { pauseStore.policy().wifi }.getOrNull()
        manualWifi.policy(pausePin)
        if (trustedWifiId != null || sceneWifi != null || pausePin != null) {
            runCatching { trustedWifiWatcher.start() }
        } else {
            trustedWifiWatcher.close()
            observedTrustedLinks = emptyList()
        }
        val trustedLink = currentShareLink()
        val sharing = networkPreferences.lanSharing && (!trust.restricted || trustedLink != null)
        val routes = if (mode == RoutingMode.RULE) routeStore.loadForRouting() else emptyList()
        val exceptions = if (mode == RoutingMode.RULE) active.rules.map { it.app }.filter(String::isNotEmpty).toSet() else emptySet()
        val installedApps = installedAppMappings((routes.map { it.packageName } + exceptions).distinct())
        // A UID shared by multiple packages cannot identify an individual application.
        for ((uid, name) in installedApps) if (name in exceptions) {
            check(packageManager.getPackagesForUid(uid)?.singleOrNull() == name)
        }
        // An app outside the tunnel cannot be limited or counted.
        val limited = controls.controlledUids()
        val installedPackages = installedApps.filter { it.first !in limited }.mapTo(mutableSetOf()) { it.second }
        return@access PreparedRuntime(
            mode = mode,
            profiles = profiles, activeProfile = active,
            assembled = configAssembler.assemble(
                routes = routes,
                mode = mode,
                defaultTarget = defaultTarget,
                packageUids = installedApps.associate { (uid, packageName) ->
                    packageName to uid
                },
                networkPreferences = networkPreferences.copy(lanSharing = sharing),
                additionalSubscriptionIds = probeIds,
                trustedShareAddresses = if (trust.restricted) trustedLink?.addresses.orEmpty() else null,
                hotspotOnlyShare = trust.hotspotOnly,
                profile = active,
                withOverride = withOverride,
            ),
            installedApps = installedApps,
            // Only explicit per-app DIRECT rules in rule mode; global/direct modes route every app
            // through the core so the mode switch keeps meaning what it says.
            bypassPackages = if (
                networkPreferences.bypassDirectApps && networkPreferences.ipv6Mode.ipv4Enabled &&
                mode == RoutingMode.RULE
            ) {
                routes.filter { it.target.kind == io.weave.client.domain.RouteKind.DIRECT }
                    .map { it.packageName }
                    .filter { it in installedPackages && it != packageName && it !in exceptions }
            } else {
                emptyList()
            },
            httpProxyPort = MihomoConfigAssembler.MIXED_PORT.takeIf { networkPreferences.systemHttpProxy },
            lanSharing = sharing,
            trustedLink = trustedLink,
            sharePolicy = trust,
        )
    }

    private fun shareGrantsStillAuthorized(runtime: PreparedRuntime): Boolean =
        shareGrantSnapshotAuthorized(runtime.assembled.installedShareGrantUsers) {
            io.weave.client.data.LanShareGrantStore(this).active().mapTo(mutableSetOf()) { it.user }
        }

    private class Replacement(
        val mayEstablish: () -> Boolean,
        val installed: () -> Unit,
    )

    private fun List<String>.notice(): String? = SkippedNodeNotice.of(size, this)?.encode()

    /** A node that the core refuses costs that node, not the connection. */
    private suspend fun validatedRuntime(prepared: PreparedRuntime, onStage: (String) -> Unit = {}): PreparedRuntime {
        onStage("S03")
        val failure = engine.validate(prepared.assembled.yaml).exceptionOrNull() ?: return prepared
        // Say so when it is the user's own configuration that the core refuses. Never start without it.
        if (prepared.assembled.overridden && engine.validate(readRuntime(emptySet(), withOverride = false).assembled.yaml).isSuccess) {
            fail(RuntimeFailure.OVERRIDE_CONFIGURATION)
        }
        if (RuntimeFailure.of(failure) != RuntimeFailure.NODE_CONFIGURATION ||
            !configAssembler.excludeRefusedNodes(prepared.assembled, engine::validate)
        ) throw failure
        return prepareCurrentRuntime().also { engine.validate(it.assembled.yaml).getOrThrow() }
    }

    private suspend fun launchPreparedRuntime(
        prepared: PreparedRuntime,
        alreadyValidated: Boolean = false,
        replacement: Replacement? = null,
        onStage: (String) -> Unit = {},
    ): Boolean {
        val pinnedLink = prepared.trustedLink
        check(pinnedLink == null || pinnedLink == currentShareLink()) {
            "The trusted sharing network changed before activation"
        }
        onStage("S03")
        if (!alreadyValidated) engine.validate(prepared.assembled.yaml).getOrThrow()
        onStage("S04")
        if (!configAssembler.sourcesStillPresent(prepared.assembled)) {
            throw RuntimeFailureException(RuntimeFailure.SUBSCRIPTION_MISSING, "订阅已删除")
        }
        if (prepared.activeProfile.rules.any { it.until > 0 }) {
            val clock = RuleClock.now(this)
            check(prepared.activeProfile.rules.none { it.remaining(clock) == 0L })
        }
        check(shareGrantsStillAuthorized(prepared)) { "Sharing authorization changed before activation" }
        controls.prepare()
        val descriptor = establishTun(prepared, replacement?.mayEstablish) ?: return false
        // establish() has switched the route. Only the duplicate passes to the native core.
        val tunFd = tunRoute.takeOver(descriptor, retireCore = {
            if (replacement != null) {
                replacement.installed()
                engine.stopForReconfiguration()
                uidAttributionCache.clear()
            }
        }) { ParcelFileDescriptor.dup(it.fileDescriptor).detachFd() }
        var handedToCore = false
        try {
            onStage("S05")
            engine.start(
                tunFd = tunFd,
                config = prepared.assembled.yaml,
                protectSocket = ::protectCoreSocket,
                querySocketUid = ::querySocketUid,
                installedApps = prepared.installedApps,
                ipMode = prepared.ipMode,
                requiredNodeGroups = prepared.assembled.requiredNodeGroups,
                onTunConsumed = { handedToCore = true },
            ).getOrThrow()
            handedToCore = true
            if (pinnedLink != null && pinnedLink != currentShareLink()) {
                check(CoreApi(this).suspendTrustedSharing()) { "Could not revoke the trusted sharing listeners" }
            }
            onStage("S06")
            awaitSystemVpnRoute()
            if (!configAssembler.sourcesStillPresent(prepared.assembled)) {
                engine.stop()
                throw RuntimeFailureException(RuntimeFailure.SUBSCRIPTION_MISSING, "订阅已删除")
            }
            if (!shareGrantsStillAuthorized(prepared)) {
                // May have changed during native startup; never advertise or retain stale listeners.
                engine.stop()
                error("Sharing authorization changed during activation")
            }
            HotspotShare.of(this).coreStarted(prepared.ipMode.ipv6Enabled)
            shareGuide.update(if (!prepared.lanSharing) null else GuideScope(
                addresses = if (prepared.sharePolicy.restricted) prepared.trustedLink?.addresses.orEmpty() else null,
                hotspotOnly = prepared.sharePolicy.hotspotOnly, wifi = prepared.sharePolicy.wifi?.ssid,
            ))
            return true
        } finally {
            if (!handedToCore) {
                // Native startup rejected the duplicate. The service still owns the route.
                runCatching { ParcelFileDescriptor.adoptFd(tunFd).close() }
                    .onFailure { Log.w(LOG_TAG, "Failed to close rejected TUN fd", it) }
            }
        }
    }

    /**
     * establish() and nativeStartTun() can return before ConnectivityService publishes the VPN
     * as this UID's default network. Do not let a successful core start trigger probes on the
     * physical network or claim protection during that interval. No remote request is needed.
     */
    private fun systemVpnRoute(): Boolean? {
        return try {
            val network = connectivityManager.activeNetwork ?: return false
            connectivityManager.getNetworkCapabilities(network)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } catch (_: SecurityException) {
            null // Unknown is not proof the route was removed.
        }
    }

    private suspend fun awaitSystemVpnRoute() {
        val deadline = SystemClock.elapsedRealtime() + 5_000L
        do {
            if (systemVpnRoute() == true) return
            delay(10)
        } while (SystemClock.elapsedRealtime() < deadline)
        fail(RuntimeFailure.VPN_ROUTE_NOT_READY)
    }

    private fun publishConnected(
        prepared: PreparedRuntime,
        message: String?,
        tunGeneration: Long,
        restored: Boolean = false,
        readyOn: Network? = preferredUnderlyingNetwork,
    ) {
        // Serialize with onUnderlyingNetworksChanged. A network can return while
        // validation runs, when the callback cannot yet check a CONNECTING session.
        synchronized(this) {
            val network = preferredUnderlyingNetwork
            val path = when {
                network == null -> NetworkPathStatus.WAITING_NETWORK
                network != readyOn -> NetworkPathStatus.RECOVERING
                else -> NetworkPathStatus.TUN_READY
            }
            synchronized(lifecycleLock) {
                if (shutdownRequested || commandGeneration != tunGeneration) return
                if (restored) lastSuccessfulRuntime = prepared
                VpnRuntimeState.tunnelConnected(
                    message, path, prepared.ipMode, prepared.assembled.configuredGrantReceipts,
                    installedPrivacy = prepared.assembled.privacy,
                    ruleStats = prepared.assembled.takeIf { !restored && it.firstLocalRule >= 0 }?.let {
                        InstalledRuleStats(SystemClock.elapsedRealtime(), it.firstLocalRule, it.localRuleIds, it.localRevision)
                    },
                    retainedConfiguration = prepared.reloadFailure?.let { RetainedConfiguration(prepared.mode, it) },
                )
            }
            if (network != null && path == NetworkPathStatus.RECOVERING) {
                checkBackgroundPath(network, changed = true, pathPublished = true)
            }
        }
        if (preferredUnderlyingNetwork != null) guard.restored(RecoveryMethod.AUTOMATIC) {
            !shutdownRequested && commandGeneration == tunGeneration &&
                VpnRuntimeState.snapshot.value.pathStatus == NetworkPathStatus.TUN_READY
        }
        fallback.restart()
        scheduleProfileChange(prepared)
        if (!restored) reconsiderProfile()
        watchdog.reset()
        startTunnelWatchdog()
        connectedStatus = if (prepared.assembled.usableSubscriptions == 0) {
            "已连接 · 直连规则"
        } else {
            "已连接 · ${prepared.assembled.usableSubscriptions} 个订阅"
        }
        refreshConnectedNotification()
    }

    @Synchronized
    private fun refreshConnectedNotification() {
        val current = VpnRuntimeState.snapshot.value
        if (shutdownRequested || current.state != ConnectionState.CONNECTED) return
        val status = when (current.pathStatus) {
            NetworkPathStatus.WAITING_NETWORK -> "等待底层网络恢复"
            NetworkPathStatus.RECOVERING -> "正在恢复代理连接"
            else -> connectedStatus
        }
        notifyStatus(status)
        if (status == connectedStatus) startTrafficNotification()
    }

    private fun notifyStatus(status: String) {
        if (status != connectedStatus) stopTrafficNotification()
        getSystemService(NotificationManager::class.java).notify(
            NOTIFICATION_ID, buildNotification(status),
        )
    }

    /**
     * Sample a connected, interactive tunnel while the widget or notification needs it.
     * Widget-only samples update the exit name without formatting or posting a notification.
     */
    @Synchronized
    private fun startTrafficNotification() {
        stopTrafficNotification()
        if (trafficSurface() == TrafficSurface.NONE) return
        trafficNotificationJob = serviceScope.launch {
            val policy = TrafficNotificationPolicy()
            var nextDelay = TrafficNotificationPolicy.ACTIVE_INTERVAL_MS
            while (isActive) {
                delay(nextDelay)
                nextDelay = policy.sample(
                    surface = { if (isActive) trafficSurface() else TrafficSurface.NONE },
                    query = { engine.queryRuntime(includeSessionTotal = false) },
                ) { runtime, node ->
                    val (upload, download) = policy.formatRates(runtime.uploadBytesPerSecond, runtime.downloadBytesPerSecond)
                    val detail = getString(R.string.notification_speed, upload, download)
                    val exitKey = node?.let { "${it.length}:$it" } ?: "-"
                    policy.publishIfChanged("${connectedStatus.length}:$connectedStatus$exitKey$detail") {
                        getSystemService(NotificationManager::class.java).notify(
                            NOTIFICATION_ID, buildNotification(connectedStatus, detail, exit = node),
                        )
                    }
                } ?: break
            }
        }
    }

    @Synchronized
    private fun stopTrafficNotification() {
        trafficNotificationJob?.cancel()
        trafficNotificationJob = null
    }

    private fun trafficSurface(): TrafficSurface {
        val manager = getSystemService(NotificationManager::class.java)
        return TrafficNotificationPolicy.surface(
            connected = !shutdownRequested && VpnRuntimeState.snapshot.value.let { it.isCurrentTun(it.revision) },
            interactive = getSystemService(PowerManager::class.java)?.isInteractive == true,
            notificationVisible = TrafficNotificationPolicy.notificationVisible(
                enabled = { manager?.areNotificationsEnabled() == true },
                importance = { manager?.getNotificationChannel(CONNECTION_NOTIFICATION_CHANNEL_ID)?.importance },
                blocked = NotificationManager.IMPORTANCE_NONE,
            ),
            hasWidget = { WeaveStatusWidget.hasInstances(this) },
        )
    }

    private fun safeError(error: Throwable?): String = RuntimeFailure.of(error).message

    /**
     * Persist only an allowlisted failure category. Exception messages can contain a node host,
     * SNI, socket address or provider path, so they must never be written to RecoveryVault.
     */
    private fun safeFailureCode(error: Throwable?): String = RuntimeFailure.code(error)

    private fun establishTun(prepared: PreparedRuntime, mayEstablish: (() -> Boolean)?): ParcelFileDescriptor? {
        val preferred = synchronized(this) {
            // Do not overwrite a newer callback with a snapshot taken on a worker thread.
            underlyingNetworkMonitor.currentNetworks().firstOrNull().also { preferredUnderlyingNetwork = it }
        }
        if (preferred == null) fail(RuntimeFailure.UNDERLYING_NETWORK)
        val builder = Builder()
            .setSession("Weave")
            .setMtu(MihomoTunDefaults.MTU)
            .setBlocking(false)
        for (address in MihomoTunDefaults.addresses(prepared.ipMode)) {
            builder
                .addAddress(address.gateway, address.prefix)
                .addRoute(address.defaultRoute, 0)
                .addDnsServer(address.dns)
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            // Match CMFA on Android 8/9. On newer releases Android moves protected sockets with
            // the current default physical network; supplying an old Network here can pin the
            // VPN to a handle that is already being retired by Wi‑Fi/cellular handover.
            builder.setUnderlyingNetworks(arrayOf(preferred))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
            prepared.httpProxyPort?.let { port ->
                builder.setHttpProxy(android.net.ProxyInfo.buildDirectProxy("127.0.0.1", port))
            }
        }
        if (io.weave.client.BuildConfig.DEBUG && io.weave.client.BuildConfig.SELF_ONLY_TEST) {
            // A physical test using a local fixture must never receive traffic from unrelated apps.
            builder.addAllowedApplication(packageName)
        } else prepared.bypassPackages.forEach { packageName ->
            // A package can be uninstalled between planning and establish(); skip it rather than
            // failing the whole tunnel.
            runCatching { builder.addDisallowedApplication(packageName) }
        }
        builder.setConfigureIntent(
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            ),
        )
        if (mayEstablish != null && !mayEstablish()) return null
        return builder.establish() ?: fail(RuntimeFailure.VPN_INTERFACE)
    }

    private fun updateVpnUnderlyingNetworks(networks: Array<Network>): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) return true
        return runCatching { setUnderlyingNetworks(networks) }
            .onFailure {
                Log.w(LOG_TAG, "Android rejected VPN underlying-network update")
            }
            .getOrDefault(false)
    }

    /** Protects the core socket from VPN recursion without binding to a retiring network. */
    private fun protectCoreSocket(fd: Int): Boolean {
        // Keep this callback as small as CMFA's vpn::protect. ConnectivityManager.bindSocket()
        // pins a socket to a stale Network during Wi-Fi/cellular handover and can make Mihomo
        // tear down an otherwise healthy TUN. protect() is sufficient to prevent VPN recursion;
        // Android then routes the socket through the current default physical network.
        return protect(fd)
    }

    private fun installedAppMappings(packageNames: List<String>): List<Pair<Int, String>> =
        packageNames.mapNotNull { packageName ->
            runCatching {
                val uid = if (Build.VERSION.SDK_INT >= 33) {
                    packageManager.getPackageUid(
                        packageName,
                        android.content.pm.PackageManager.PackageInfoFlags.of(0),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    packageManager.getPackageUid(packageName, 0)
                }
                uid to packageName
            }.getOrNull()
        }

    private fun querySocketUid(protocol: Int, source: String, target: String): Int {
        if (Build.VERSION.SDK_INT < 29) return -1
        val lookupOnly = controls.lookupOnly
        if (lookupOnly && !controls.observingOwners) return -1
        val sourceAddress = parseSocketAddress(source) ?: return -1
        val targetAddress = parseSocketAddress(target) ?: return -1
        val detectedUid = runCatching {
            connectivityManager.getConnectionOwnerUid(protocol, sourceAddress, targetAddress)
        }.getOrDefault(-1)
        val resolvedUid = if (lookupOnly || controls.lookupOnly) detectedUid else uidAttributionCache.resolve(protocol, source, detectedUid)
        if (io.weave.client.core.diagnostics.AppConnectionTrace.enabled) {
            io.weave.client.core.diagnostics.AppConnectionTrace.record(resolvedUid, protocol, targetAddress.port)
        }
        return resolvedUid
    }

    @androidx.annotation.RequiresApi(29)
    private fun parseSocketAddress(value: String): InetSocketAddress? = runCatching {
        val host: String
        val portText: String
        if (value.startsWith("[")) {
            val closing = value.indexOf(']')
            require(closing > 1 && value.getOrNull(closing + 1) == ':')
            host = value.substring(1, closing)
            portText = value.substring(closing + 2)
        } else {
            val separator = value.lastIndexOf(':')
            require(separator > 0)
            host = value.substring(0, separator)
            portText = value.substring(separator + 1)
        }
        InetSocketAddress(android.net.InetAddresses.parseNumericAddress(host), portText.toInt())
    }.getOrNull()

    private suspend fun stopSession(forInstaller: Boolean = false) {
        shareGuide.close()
        HotspotShare.of(this).vpnStopped()
        controls.stop()
        try {
            if (forInstaller) engine.stopForInstaller() else engine.stop()
        } finally {
            if (forInstaller) tunRoute.closeForUpdate() else tunRoute.close()
        }
    }

    private suspend fun shutdown(
        message: String,
        generation: Long,
        state: ConnectionState = ConnectionState.DISCONNECTED,
        ticket: UpdatePauseTicket? = null,
    ) {
        Log.i(LOG_TAG, "Shutting down runtime: $message")
        withContext(NonCancellable) {
            val oldWork = synchronized(lifecycleLock) { runtimeWorker }
            oldWork?.cancel()
            oldWork?.join()
            outboundRecoveryJob?.join()
            if (commandGeneration != generation) return@withContext
            val closed = try {
                stopSession(forInstaller = ticket != null)
                // Android can retain the former routing filter briefly after both descriptors
                // close. Require the framework's confirmed absence before handing off.
                ticket == null || (withTimeoutOrNull(4_000L) {
                    while (!noPublishedVpnRoute(connectivityManager)) delay(150)
                    true
                } ?: false).also { if (!it) guard.rejectUpdateStop(ticket) }
            } catch (failure: Exception) {
                if (ticket == null) throw failure
                // Unknown closure never launches the installer. Do not reopen automatically.
                Log.w(LOG_TAG, "Cannot acknowledge update tunnel close: ${safeFailureCode(failure)}")
                guard.rejectUpdateStop(ticket)
                false
            }
            manualDisarm?.join()
            if (commandGeneration != generation) return@withContext
            fun ownsUpdate() = ticket != null && updateStop === ticket && !updateRecoveryVeto &&
                commandGeneration == generation && !startOwnership.isSystemManaged(platformAlwaysOn())
            if (closed && ticket != null && ownsUpdate()) guard.finishUpdatePause(ticket, ::ownsUpdate)
            withContext(Dispatchers.Main.immediate) finish@{
                val recovery = if (closed && ticket != null && ownsUpdate() &&
                    withContext(Dispatchers.IO) { settingsStore.hasResumableConnection() &&
                        guard.canRecoverUpdatePause(ticket.sessionId) }
                ) updateRecoveryIntent(this@WeaveVpnService, ticket.sessionId) else null
                val candidate = synchronized(lifecycleLock) {
                    if (commandGeneration != generation) return@finish
                    queuedStartAfterStop ?: recovery
                }
                // Binder can race onRevoke(), which increments the generation. Never call
                // prepare() under the lifecycle lock or reuse its result for a changed command.
                val consent = candidate != null && prepare(this@WeaveVpnService) == null
                val restart = synchronized(lifecycleLock) {
                    if (commandGeneration != generation) return@finish
                    val pending = candidate?.takeIf {
                        consent && (queuedStartAfterStop === it || queuedStartAfterStop == null &&
                            it === recovery && !updateRecoveryVeto)
                    }
                    queuedStartAfterStop = null
                    updateStop = null
                    lastSuccessfulRuntime = null
                    startInProgress = false
                    uidAttributionCache.clear()
                    VpnRuntimeState.update(if (closed) state else ConnectionState.ERROR, message)
                    stopState.finish(restarting = pending != null)
                    if (pending != null) revocationInProgress = false
                    pending
                }
                if (restart == null) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    if (latestStartId >= 0) stopSelf(latestStartId) else stopSelf()
                } else {
                    onStartCommand(restart, 0, latestStartId)
                }
            }
        }
    }

    /** The connection ended without the user asking for it. The ongoing notification is gone by now. */
    private fun notifyInterrupted(reason: String) {
        val connect = connectFromNotification(this)
        val notification = NotificationCompat.Builder(this, CONNECTION_NOTIFICATION_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_weave)
            .setColor(NOTIFICATION_ACCENT)
            .setContentTitle("Weave · " + getString(R.string.tile_disconnected))
            .setContentText(reason)
            .setStyle(NotificationCompat.BigTextStyle().bigText(reason))
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setAutoCancel(true)
            .setContentIntent(openFromNotification(this))
            .addAction(0, getString(R.string.action_connect), connect)
            .build()
        try {
            getSystemService(NotificationManager::class.java)?.notify(INTERRUPTED_ID, notification)
        } catch (_: SecurityException) {
            // Notifications are optional.
        }
    }

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CONNECTION_NOTIFICATION_CHANNEL_ID,
            getString(R.string.vpn_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = getString(R.string.vpn_channel_description)
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun platformAlwaysOn(): Boolean? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) isAlwaysOn else null

    internal fun hasSystemManagedSession(): Boolean =
        !shutdownRequested && startOwnership.isSystemManaged(platformAlwaysOn())

    private fun buildNotification(status: String, detail: String? = null, exit: String? = null): Notification =
        connectionNotification(
            this, cachedLanguage, status, detail, exit,
            connectedSince = if (status == connectedStatus) VpnRuntimeState.snapshot.value.connectedSince else 0L,
            canDisconnect = !startOwnership.isSystemManaged(platformAlwaysOn()),
            pausedOnWifi = pausedForWifi,
            offer = fallback.offer.takeIf { status == connectedStatus },
            deadline = deadline,
            cancelTimer = if (deadline > 0) timerIntent(ACTION_CANCEL_TIMER, timerId) else null,
        )

    companion object {
        internal const val ACTION_WIFI_POLICY = "io.weave.client.action.WIFI_POLICY"
        private const val ACTION_EXPIRE = "io.weave.client.action.TIMER_ELAPSED"
        private const val ACTION_CANCEL_TIMER = "io.weave.client.action.CANCEL_TIMER"
        internal fun observeConnectionOwners(enabled: Boolean) {
            val service = timerOwner?.get() ?: return
            service.controls.observeOwners(
                enabled && !service.shutdownRequested && service.lastSuccessfulRuntime?.assembled?.processLookupOff == true,
            )
        }

        internal fun timerDeadline() = timerOwner?.get()?.deadline ?: 0L
        private const val ACTION_PORTAL = "io.weave.client.action.WIFI_SIGN_IN"

        internal fun pauseForPortal(context: Context, network: Network) {
            checkNotNull(context.startService(Intent(context, WeaveVpnService::class.java)
                .setAction(ACTION_PORTAL).putExtra("wifi", network.networkHandle)))
        }

        private const val ACTION_FALLBACK = "io.weave.client.action.USE_BACKUP_NODE"
        private const val ACTION_FALLBACK_CHANGED = "io.weave.client.action.BACKUP_NODE_CHANGED"

        // The VPN itself can be marked unmetered even on mobile data. Ask about the physical path.
        internal fun metered(): Boolean {
            val service = timerOwner?.get() ?: return true
            val network = service.preferredUnderlyingNetwork ?: return true
            return service.connectivityManager.getNetworkCapabilities(network)?.isMetered() ?: true
        }

        internal fun fallbackOffer() = timerOwner?.get()?.fallback?.offer

        internal fun useFallback(context: Context, offer: String) =
            context.sendBroadcast(Intent(ACTION_FALLBACK).setPackage(context.packageName).putExtra("offer", offer))

        internal fun fallbackChanged(context: Context) =
            context.sendBroadcast(Intent(ACTION_FALLBACK_CHANGED).setPackage(context.packageName))

        @Volatile private var timerOwner: java.lang.ref.WeakReference<WeaveVpnService>? = null

        internal suspend fun disconnectTimer(token: String?, minutes: Int): Pair<String, Long> =
            checkNotNull(timerOwner?.get()).timer(token, minutes)

        /** Null while no session runs; the saved settings then apply to the next one. */
        internal suspend fun controls(changed: Boolean): LiveControls? {
            val service = timerOwner?.get()?.takeIf { it.lastSuccessfulRuntime != null && !it.shutdownRequested } ?: return null
            if (changed) service.controlsChanged()
            return service.controls.live()
        }

        const val ACTION_START = "io.weave.client.action.START"
        const val ACTION_STOP = "io.weave.client.action.STOP"
        const val ACTION_RELOAD = "io.weave.client.action.RELOAD"
        internal const val ACTION_SERVICE_STARTED = "io.weave.client.action.VPN_SERVICE_STARTED"
        internal const val ACTION_RELOAD_IF_RUNNING = "io.weave.client.action.RELOAD_IF_RUNNING"
        private const val ACTION_RECOVER_PROCESS = "io.weave.client.action.RECOVER_PROCESS"
        private const val ACTION_RESUME_AFTER_UPDATE = "io.weave.client.action.RESUME_AFTER_UPDATE"
        private const val ACTION_RESUME_AFTER_BOOT = "io.weave.client.action.RESUME_AFTER_BOOT"
        private const val EXTRA_PROXY_DELETED = "proxy_deleted"
        private const val EXTRA_FOR_UPDATE = "for_update"
        private const val EXTRA_RECOVER_UPDATE = "recover_update"
        private const val EXTRA_UPDATE_SESSION_ID = "update_session_id"
        private const val EXTRA_PROBE_SUBSCRIPTION_IDS = "probe_subscription_ids"
        internal const val CONNECTION_NOTIFICATION_CHANNEL_ID = "proxy_connection"
        private const val NOTIFICATION_ID = 1107
        private const val INTERRUPTED_ID = 1112
        private const val STUCK_CORE_MS = 60_000L
        private const val LOG_TAG = "WeaveVpnService"
        private const val TEARDOWN_TIMEOUT_MS = 20_000L
        private const val REQUEST_DISCONNECT = 11
        private const val REQUEST_CHOOSE_EXIT = 12
        private const val REQUEST_OPEN_NOTIFICATION = 1108
        private const val REQUEST_RECONNECT = 1113
        private const val NOTIFICATION_ACCENT = 0xFF2F4858.toInt()
        // Process-wide: outlives a destroyed service instance until its core stop completes.
        private val TEARDOWN_SCOPE = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        @Volatile private var teardown: Job? = null

        internal fun connectionNotification(
            context: Context,
            language: WeaveLanguage,
            status: String,
            detail: String?,
            exit: String?,
            connectedSince: Long,
            canDisconnect: Boolean = true,
            offer: String? = null,
            deadline: Long = 0L,
            cancelTimer: PendingIntent? = null,
            pausedOnWifi: Boolean = false,
        ): Notification {
            val title = localizeWeaveText(status, language)
            val connected = connectedSince > 0L
            val builder = NotificationCompat.Builder(context, CONNECTION_NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_weave)
                .setColor(NOTIFICATION_ACCENT)
                .setContentTitle(
                    when {
                        connected && exit != null -> localizeWeaveText("已连接", language) + " · " + exit
                        detail == null -> "Weave"
                        else -> title
                    },
                )
                .setContentText(detail ?: title)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setShowWhen(connected)
                .setUsesChronometer(connected)
                .setSilent(true)
                .setCategory(NotificationCompat.CATEGORY_SERVICE)
            val counting = deadline > 0 && cancelTimer != null && canDisconnect
            if (counting) {
                builder.setWhen(System.currentTimeMillis() + (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0))
                    .setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
                    .setSubText(context.getString(R.string.power_timer))
                    .addAction(0, context.getString(R.string.power_unschedule), cancelTimer)
            }
            if (connected) {
                if (!counting) builder.setWhen(connectedSince)
                if (offer != null) {
                    builder.addAction(0, context.getString(R.string.node_switch), PendingIntent.getBroadcast(
                        context, offer.hashCode(),
                        Intent(ACTION_FALLBACK).setPackage(context.packageName).putExtra("offer", offer),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_ONE_SHOT,
                    ))
                }
                if (!counting || offer == null) builder.addAction(
                    0,
                    context.getString(R.string.action_choose_exit),
                    PendingIntent.getActivity(
                        context,
                        REQUEST_CHOOSE_EXIT,
                        Intent(context, MainActivity::class.java)
                            .setAction(MainActivity.ACTION_CHOOSE_EXIT)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            }
            if (canDisconnect && pausedOnWifi) {
                builder.addAction(0, context.getString(R.string.action_connect), connectFromNotification(context))
            }
            if (canDisconnect) {
                builder.addAction(
                    0,
                    context.getString(R.string.action_disconnect),
                    PendingIntent.getService(
                        context,
                        REQUEST_DISCONNECT,
                        Intent(context, WeaveVpnService::class.java).setAction(ACTION_STOP),
                        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                    ),
                )
            }
            return builder.setContentIntent(openFromNotification(context)).build()
        }

        private fun connectFromNotification(context: Context): PendingIntent =
            PendingIntent.getActivity(
                context, REQUEST_RECONNECT,
                Intent(context, MainActivity::class.java).setAction(MainActivity.ACTION_CONNECT)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        internal fun openFromNotification(context: android.content.Context): PendingIntent =
            PendingIntent.getActivity(
                context,
                REQUEST_OPEN_NOTIFICATION,
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )

        fun start(context: Context) {
            ContextCompat.startForegroundService(context,
                Intent(context, WeaveVpnService::class.java).setAction(ACTION_START))
        }

        private fun updateRecoveryIntent(context: Context, sessionId: Int) =
            Intent(context, WeaveVpnService::class.java).setAction(ACTION_START)
                .putExtra(EXTRA_RECOVER_UPDATE, true).putExtra(EXTRA_UPDATE_SESSION_ID, sessionId)

        internal fun resume(context: Context, trigger: ResumeTrigger) {
            val action = when (trigger) {
                ResumeTrigger.BOOT -> ACTION_RESUME_AFTER_BOOT
                ResumeTrigger.UPDATE -> ACTION_RESUME_AFTER_UPDATE
                ResumeTrigger.RECREATE -> ACTION_RECOVER_PROCESS
            }
            ContextCompat.startForegroundService(
                context,
                Intent(context, WeaveVpnService::class.java).setAction(action),
            )
        }

        // Ownership may change between the UI snapshot and delivery. A deletion still
        // requires revalidation, but never reinterpret an ordinary stop as a reload.
        internal fun commandForSession(intent: Intent?, systemManaged: Boolean): String? {
            if (!systemManaged || intent?.action != ACTION_STOP) return intent?.action
            return if (intent.getBooleanExtra(EXTRA_PROXY_DELETED, false)) ACTION_RELOAD_IF_RUNNING else null
        }

        /** Authority is the VPN process, not the potentially stale UI mirror. */
        internal fun updateRoute(context: Context): UpdateRoute {
            val service = timerOwner?.get()
            if (service != null) {
                if (service.hasSystemManagedSession() || service.shutdownRequested && !service.stopState.idle) {
                    return UpdateRoute.UNCONFIRMED
                }
                if (service.tunRoute.hasRoute || service.startInProgress || service.lastSuccessfulRuntime != null) {
                    return UpdateRoute.APP
                }
            }
            if (teardown?.isCompleted == false) return UpdateRoute.UNCONFIRMED
            val manager = context.getSystemService(ConnectivityManager::class.java) ?: return UpdateRoute.UNCONFIRMED
            return if (noPublishedVpnRoute(manager)) UpdateRoute.IDLE else UpdateRoute.UNCONFIRMED
        }

        private fun noPublishedVpnRoute(manager: ConnectivityManager): Boolean = manager.allNetworks.none {
            manager.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) != false
        }

        /** The caller owns one install and may only launch it after its exact close ACK. */
        internal suspend fun pauseForUpdate(context: Context, sessionId: Int): UpdateInstallPermit? {
            val guard = ConnectionGuard(context)
            val phase = withContext(Dispatchers.IO) { guard.updatePausePhase(sessionId) }
            if (phase == UpdatePausePhase.PAUSED) return UpdateInstallPermit.TUN_CLOSED
            if (phase == null) {
                when (io.weave.client.core.ipc.CoreClient.queryUpdateRoute()) {
                    UpdateRoute.IDLE -> return UpdateInstallPermit.IDLE.takeIf {
                        withContext(Dispatchers.IO) { guard.isUpdatePauseIdle() }
                    }
                    UpdateRoute.UNCONFIRMED -> return null
                    UpdateRoute.APP -> Unit
                }
                if (!withContext(Dispatchers.IO) { guard.reserveUpdatePause(sessionId) }) return null
            }
            if (withContext(Dispatchers.IO) { guard.updatePausePhase(sessionId) } == UpdatePausePhase.REQUESTED) {
                val command = Intent(context, WeaveVpnService::class.java).setAction(ACTION_STOP)
                    .putExtra(EXTRA_FOR_UPDATE, true).putExtra(EXTRA_UPDATE_SESSION_ID, sessionId)
                if (context.startService(command) == null) return null
            }
            return withContext(Dispatchers.IO) {
                withTimeoutOrNull(TEARDOWN_TIMEOUT_MS + 5_000L) {
                    var current = guard.updatePausePhase(sessionId)
                    while (current == UpdatePausePhase.REQUESTED || current == UpdatePausePhase.STOPPING) {
                        delay(150)
                        current = guard.updatePausePhase(sessionId)
                    }
                    UpdateInstallPermit.TUN_CLOSED.takeIf { current == UpdatePausePhase.PAUSED }
                }
            }
        }

        internal suspend fun canLaunchInstaller(
            context: Context,
            sessionId: Int,
            permit: UpdateInstallPermit,
        ): Boolean = when (permit) {
            UpdateInstallPermit.IDLE ->
                io.weave.client.core.ipc.CoreClient.queryUpdateRoute() == UpdateRoute.IDLE &&
                    withContext(Dispatchers.IO) { ConnectionGuard(context).isUpdatePauseIdle() }
            UpdateInstallPermit.TUN_CLOSED ->
                withContext(Dispatchers.IO) { ConnectionGuard(context).updatePausePhase(sessionId) == UpdatePausePhase.PAUSED }
        }

        internal fun resumeAfterFailedUpdate(context: Context, sessionId: Int) {
            if (ConnectionGuard(context).cancelUpdatePause(sessionId) && prepare(context) == null &&
                RuntimeSettingsStore(context).hasResumableConnection()
            ) ContextCompat.startForegroundService(context, updateRecoveryIntent(context, sessionId))
        }

        fun stop(context: android.content.Context, afterProxyDeletion: Boolean = false) {
            val intent = Intent(context, WeaveVpnService::class.java).setAction(ACTION_STOP)
            if (afterProxyDeletion) intent.putExtra(EXTRA_PROXY_DELETED, true)
            checkNotNull(context.startService(intent)) { "VPN stop service unavailable" }
        }

        /** Check the UI mirror after committing, then let the service reject stale requests. */
        internal fun reloadAfterSave(context: Context): Boolean {
            when (VpnRuntimeState.snapshot.value.state) {
                ConnectionState.DISCONNECTED, ConnectionState.ERROR -> return false
                ConnectionState.CONNECTING, ConnectionState.CONNECTED -> reload(context)
            }
            return true
        }

        fun reload(context: android.content.Context, probeSubscriptionIds: Set<String> = emptySet()) {
            val intent = Intent(context, WeaveVpnService::class.java)
                .setAction(ACTION_RELOAD)
            if (probeSubscriptionIds.isNotEmpty()) intent.putExtra(EXTRA_PROBE_SUBSCRIPTION_IDS, probeSubscriptionIds.toTypedArray())
            // A null component also means Android did not dispatch the request.
            checkNotNull(context.startService(intent)) { "VPN reload service unavailable" }
        }

        /**
         * Applies refreshed subscriptions to a running tunnel. A plain startService() is allowed
         * only while the VPN foreground service keeps the app in the foreground; otherwise there
         * is nothing to reload and the background-start rejection is expected.
         */
        fun reloadIfRunning(context: android.content.Context) {
            runCatching {
                context.startService(
                    Intent(context, WeaveVpnService::class.java).setAction(ACTION_RELOAD_IF_RUNNING),
                )
            }
        }

        fun clearRecoverySafeMode(context: android.content.Context) {
            RecoveryVault(context).clearSafeMode()
            VpnRuntimeState.update(
                ConnectionState.DISCONNECTED,
                "安全模式已解除，可以重新连接",
            )
        }
    }

    private data class PreparedRuntime(
        val mode: RoutingMode,
        val profiles: NetworkProfiles,
        val activeProfile: ActiveNetworkProfile,
        val assembled: AssembledMihomoConfig,
        val installedApps: List<Pair<Int, String>>,
        val bypassPackages: List<String> = emptyList(),
        val httpProxyPort: Int? = null,
        val lanSharing: Boolean = false,
        val trustedLink: ShareBinding? = null,
        val sharePolicy: io.weave.client.data.TrustedLanPolicy,
        val reloadFailure: String? = null,
    ) {
        val ipMode: Ipv6Mode get() = assembled.privacy.ipv6Mode
    }
}
