package io.weave.client.core.hotspot

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkRequest
import android.os.Build
import android.os.Bundle
import android.os.DeadObjectException
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.util.Log
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.data.HotspotStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import rikka.shizuku.Shizuku

internal enum class HotspotStage {
    OFF, STARTING,
    /** Everything is ready but the phone's hotspot is off; it carries Weave as soon as it is on. */
    READY,
    ON,
    FAILED,
}

internal data class HotspotDevice(val mac: String, val name: String?, val address: String?)

internal data class HotspotWifi(val ssid: String, val passphrase: String?, val security: Int, val blocked: List<String>)

internal data class HotspotStatus(
    val stage: HotspotStage = HotspotStage.OFF,
    val problem: HotspotProblem? = null,
    val code: Int = 0,
    val devices: List<HotspotDevice> = emptyList(),
    val upload: Long = 0,
    val download: Long = 0,
    val wifi: HotspotWifi? = null,
    val access: AccessState = AccessState.NONE,
)

/**
 * Keeps the phone's hotspot behind Weave while the VPN runs.
 *
 * The session outlives core restarts: its interfaces stay up without a reader, so attached devices
 * wait instead of leaking. It also outlives the helper; see [HotspotHelper] for how.
 */
internal class HotspotShare private constructor(private val context: Context) {
    private class Lane(
        val name: String, val inet4: String, val inet6: String?, val descriptor: ParcelFileDescriptor,
        val keepAlive: ConnectivityManager.NetworkCallback,
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO + CoroutineExceptionHandler { _, e ->
        // The hotspot must never take the VPN down with it.
        Log.w(LOG_TAG, "Hotspot task failed: ${e.javaClass.simpleName}")
    })
    private val store = HotspotStore(context)
    private val api = CoreApi(context)
    private val connectivity = context.getSystemService(ConnectivityManager::class.java)
    private val lock = Mutex()
    private val lanes = mutableListOf<Lane>()
    private var helper: IHotspotHelper? = null
    private var death: IBinder.DeathRecipient? = null
    private var retry: Job? = null
    private var attempts = 0
    private var requested = false
    @Volatile private var coreReady = false
    private var ipv6 = false
    private var fresh = true
    private var wifi: HotspotWifi? = null
    @Volatile private var state = HotspotStatus()

    private val shizukuArrived = Shizuku.OnBinderReceivedListener { if (waitingForAccess()) refresh() }
    /** Shizuku shows its own question; the answer continues the session. */
    fun askForAccess() {
        runCatching { Shizuku.requestPermission(0) }
    }

    private val shizukuAnswered = Shizuku.OnRequestPermissionResultListener { _, _ -> if (waitingForAccess()) refresh() }

    init {
        if (supported) runCatching {
            Shizuku.addBinderReceivedListenerSticky(shizukuArrived)
            Shizuku.addRequestPermissionResultListener(shizukuAnswered)
        }
    }

    private fun waitingForAccess() = helper == null && coreReady

    /** The core runs [ipv6Enabled] or not; its listeners are gone after every configuration change. */
    fun coreStarted(ipv6Enabled: Boolean) {
        coreReady = true
        scope.launch {
            lock.withLock {
                if (!coreReady) return@withLock
                if (ipv6 != ipv6Enabled && lanes.isNotEmpty()) close()
                ipv6 = ipv6Enabled
                try {
                    attachAll()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (e: Exception) {
                    // The devices wait on interfaces nobody reads; a new session replaces them.
                    Log.w(LOG_TAG, "Hotspot reattach failed: ${e.javaClass.simpleName}")
                    val wasOn = state.stage == HotspotStage.ON
                    close()
                    requested = requested || wasOn
                }
                reconcile()
            }
        }
    }

    /** The user changed the settings, or access may have appeared. */
    fun refresh() {
        scope.launch {
            lock.withLock {
                attempts = 0
                if (coreReady && lanes.isNotEmpty()) runCatching { api.limitHotspot(store.read().limit) }
                    .onFailure { Log.w(LOG_TAG, "Hotspot limit failed: ${it.javaClass.simpleName}") }
                reconcile()
            }
        }
    }

    /** Turns the phone's hotspot on, now or as soon as the helper is there. */
    fun turnOn() {
        scope.launch {
            lock.withLock {
                attempts = 0
                requested = true
                reconcile()
                if (requested) helper?.let { active ->
                    requested = false
                    runCatching { active.start() }
                }
            }
        }
    }

    suspend fun setBlocked(mac: String, blocked: Boolean): Boolean = lock.withLock {
        val current = wifi?.blocked.orEmpty()
        val next = if (blocked) (current + mac).distinct() else current - mac
        val done = runCatching { helper?.setBlocked(next.toTypedArray()) }.getOrNull() == true
        readWifi()
        done && (wifi?.blocked?.contains(mac) == blocked)
    }

    suspend fun status(): HotspotStatus {
        val access = if (supported) HotspotAccess.state() else AccessState.NONE
        val current = state
        val traffic = if (current.stage == HotspotStage.ON || current.stage == HotspotStage.READY)
            runCatching { api.hotspotTraffic() }.getOrNull() else null
        return current.copy(access = access, wifi = wifi, upload = traffic?.first ?: 0, download = traffic?.second ?: 0)
    }

    /** The VPN is going away, so the hotspot goes too. Does not make the disconnect wait for it. */
    fun vpnStopped() {
        coreReady = false
        scope.launch { lock.withLock { if (!coreReady) reconcile() } }
    }

    private suspend fun reconcile() {
        if (!coreReady || !store.read().enabled) {
            retry?.cancel()
            close()
            return
        }
        if (!supported) return report(HotspotStage.FAILED, HotspotProblem.UNSUPPORTED)
        if (helper?.asBinder()?.pingBinder() == true) return
        helper = null
        val access = HotspotAccess.state()
        if (access == AccessState.NONE || access == AccessState.SHIZUKU_ASK) {
            // With the interfaces still in place the devices stay online; only the watch is missing.
            if (lanes.isEmpty()) report(HotspotStage.FAILED,
                if (access == AccessState.NONE) HotspotProblem.NO_ACCESS else HotspotProblem.NOT_ALLOWED)
            return
        }
        if (lanes.isEmpty()) report(HotspotStage.STARTING)
        val next = HotspotAccess.connect(context, access)
        if (next == null) {
            if (lanes.isEmpty()) report(HotspotStage.FAILED, HotspotProblem.NOT_ALLOWED)
            return retryLater()
        }
        open(next)
    }

    private suspend fun open(next: IHotspotHelper) {
        val adopting = lanes.isNotEmpty()
        try {
            val reply = next.open(HotspotAccess.owner, events, lanes.map { it.name }.toTypedArray(), ipv6)
            reply.classLoader = javaClass.classLoader
            val refused = reply.getString(HotspotWire.PROBLEM)
            if (refused != null) {
                Log.w(LOG_TAG, "Hotspot helper refused: $refused ${reply.getString(HotspotWire.NAME)}")
                runCatching { next.destroy() }
                return report(HotspotStage.FAILED, HotspotProblem.valueOf(refused))
            }
            @Suppress("DEPRECATION")
            val created = reply.getParcelableArrayList<Bundle>(HotspotWire.LANES).orEmpty().map(::lane)
            // The interface of the previous helper went away with it.
            val names = created.map { it.name }
            for (gone in lanes.filter { it.name !in names && it !== lanes.first() }) {
                release(gone)
                api.detachHotspot(gone.name)
            }
            lanes += created
            if (!adopting) fresh = true
            val recipient = IBinder.DeathRecipient { scope.launch { helperDied(next) } }
            next.asBinder().linkToDeath(recipient, 0)
            helper = next
            death = recipient
            attempts = 0
            attachAll()
            readWifi()
            // Without a wish the hotspot stays as it is; it is behind Weave once the user turns it on.
            if (requested || store.shouldReturn()) next.start()
            requested = false
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            Log.w(LOG_TAG, "Hotspot session failed: ${e.javaClass.simpleName}")
            runCatching { next.destroy() }
            helper = null
            if (lanes.isEmpty()) report(HotspotStage.FAILED, if (e is DeadObjectException) HotspotProblem.HELPER_LOST else HotspotProblem.CORE)
            retryLater()
        }
    }

    @Suppress("DEPRECATION")
    private fun lane(from: Bundle): Lane {
        from.classLoader = javaClass.classLoader
        val callback = object : ConnectivityManager.NetworkCallback() {}
        connectivity.requestNetwork(checkNotNull(from.getParcelable<NetworkRequest>(HotspotWire.REQUEST)), callback)
        return Lane(
            checkNotNull(from.getString(HotspotWire.INTERFACE)), checkNotNull(from.getString(HotspotWire.INET4)),
            from.getString(HotspotWire.INET6), checkNotNull(from.getParcelable(HotspotWire.DESCRIPTOR)), callback,
        )
    }

    private suspend fun attachAll() {
        val limit = store.read().limit
        for (lane in lanes) {
            // The core closes what it is given, so it gets a descriptor of its own.
            val descriptor = lane.descriptor.dup().detachFd()
            api.attachHotspot(lane.name, descriptor, lane.inet4, lane.inet6, HotspotWire.MTU, limit, fresh)
            fresh = false
        }
    }

    private suspend fun helperDied(which: IHotspotHelper) = lock.withLock {
        if (helper !== which) return@withLock
        helper = null
        death = null
        // The remaining interface keeps the devices online.
        state = state.copy(problem = HotspotProblem.HELPER_LOST)
        reconcile()
    }

    private fun retryLater() {
        retry?.cancel()
        if (attempts >= RETRIES.size) return
        val wait = RETRIES[attempts++]
        retry = scope.launch {
            delay(wait)
            lock.withLock { reconcile() }
        }
    }

    /**
     * The interfaces are what keeps the traffic in, so they are released only once the hotspot is
     * off. Without a helper nobody can turn it off: then they stay, and the devices have no network.
     */
    private suspend fun close() {
        if (state.stage == HotspotStage.ON) store.rememberOn(true, closing = true)
        if (lanes.isNotEmpty() && helper?.asBinder()?.pingBinder() != true) {
            helper = HotspotAccess.connect(context)?.takeIf { next ->
                runCatching {
                    next.open(HotspotAccess.owner, events, lanes.map { it.name }.toTypedArray(), ipv6)
                        .getString(HotspotWire.PROBLEM) == null
                }.getOrDefault(false)
            }
        }
        val current = helper
        helper = null
        death?.let { recipient -> runCatching { current?.asBinder()?.unlinkToDeath(recipient, 0) } }
        death = null
        val off = lanes.isEmpty() || runCatching { current?.stop() }.getOrNull() == true
        // A helper that failed keeps trying until the hotspot is off, then leaves.
        current?.let { runCatching { it.destroy() } }
        if (!off) return report(HotspotStage.FAILED, HotspotProblem.STUCK)
        if (lanes.isNotEmpty() && coreReady) runCatching { api.detachHotspot() }
        lanes.toList().forEach(::release)
        lanes.clear()
        wifi = null
        report(HotspotStage.OFF)
    }

    private fun release(lane: Lane) {
        lanes.remove(lane)
        runCatching { connectivity.unregisterNetworkCallback(lane.keepAlive) }
        runCatching { lane.descriptor.close() }
    }

    private fun readWifi() {
        val bundle = runCatching { helper?.wifi() }.getOrNull() ?: return
        val ssid = bundle.getString(HotspotWire.SSID) ?: return
        wifi = HotspotWifi(ssid, bundle.getString(HotspotWire.PASSPHRASE), bundle.getInt(HotspotWire.SECURITY),
            bundle.getStringArray(HotspotWire.BLOCKED).orEmpty().toList())
    }

    private fun report(stage: HotspotStage, problem: HotspotProblem? = null, code: Int = 0) {
        state = HotspotStatus(stage, problem, code)
    }

    private val events = object : IHotspotEvents.Stub() {
        @Suppress("DEPRECATION")
        override fun changed(news: Bundle) {
            news.classLoader = javaClass.classLoader
            val problem = news.getString(HotspotWire.PROBLEM)?.let { runCatching { HotspotProblem.valueOf(it) }.getOrNull() }
            val on = news.getBoolean(HotspotWire.ON)
            val carried = lanes.any { it.name == news.getString(HotspotWire.UPSTREAM) }
            val before = state
            state = HotspotStatus(
                stage = when {
                    problem != null -> HotspotStage.FAILED
                    on && carried -> HotspotStage.ON
                    on || before.stage == HotspotStage.STARTING -> HotspotStage.STARTING
                    else -> HotspotStage.READY
                },
                problem = problem,
                code = news.getInt(HotspotWire.CODE),
                devices = news.getParcelableArrayList<Bundle>(HotspotWire.DEVICES).orEmpty().mapNotNull {
                    HotspotDevice(it.getString(HotspotWire.MAC) ?: return@mapNotNull null,
                        it.getString(HotspotWire.NAME)?.takeIf(String::isNotBlank)?.take(64), it.getString(HotspotWire.ADDRESS))
                },
            )
            if (state.stage != before.stage) {
                if (state.stage == HotspotStage.ON) store.rememberOn(true)
                else if (state.stage == HotspotStage.READY && before.stage == HotspotStage.ON) store.rememberOn(false)
            }
            // The name and password may have been changed while the hotspot was off.
            if (state.stage == HotspotStage.ON && before.stage != HotspotStage.ON) scope.launch { lock.withLock { readWifi() } }
        }
    }

    companion object {
        @Volatile private var instance: HotspotShare? = null

        /** One per `:vpn` process: the session may outlast a service instance. */
        fun of(context: Context): HotspotShare = instance ?: synchronized(this) {
            instance ?: HotspotShare(context.applicationContext).also { instance = it }
        }

        private const val LOG_TAG = "WeaveHotspot"
        private val RETRIES = longArrayOf(2_000, 5_000, 15_000, 60_000)

        /** Preferring a test network as the upstream came with Android 13. */
        val supported: Boolean get() = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
    }
}
