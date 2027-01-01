package io.weave.client.core.ipc

import android.app.Service
import android.content.Intent
import android.os.Binder
import android.os.Build
import android.os.PowerManager
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import io.weave.client.core.diagnostics.AppConnectionTrace
import io.weave.client.core.diagnostics.PrivateCoreConnections
import io.weave.client.core.engine.MihomoEngineAdapter
import io.weave.client.core.ipc.CoreIpc.putLockdown
import io.weave.client.core.vpn.SystemVpnProtection
import io.weave.client.core.vpn.TrafficNotificationPolicy
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.domain.ConnectionState
import java.time.Instant
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch

// Independent of the Service and its Handler. Holding this token cannot retain a dead Service.
private val processLifetime = Binder()

/**
 * Bound control surface of the `:vpn` process. The UI mirrors runtime state and asks for engine
 * observations here, so a UI crash or memory pressure in the main process no longer takes the
 * tunnel and the native core down with it.
 */
class CoreControlService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val traceHandler = Handler(Looper.getMainLooper())
    private val expireTrace = Runnable { stopTrace() }
    private var sampler: Job? = null
    private var sampleFailed = false
    private val engine by lazy { MihomoEngineAdapter(this) }
    private val clients = CopyOnWriteArrayList<Messenger>()
    private lateinit var messenger: Messenger
    private var liveClient: Messenger? = null
    private var liveRevision = -1L

    private fun stopLiveOwners() {
        if (liveClient == null) return
        liveClient = null
        liveRevision = -1L
        WeaveVpnService.observeConnectionOwners(false)
    }

    override fun onCreate() {
        super.onCreate()
        messenger = Messenger(Handler(Looper.getMainLooper()) { message -> handle(message); true })
        scope.launch(Dispatchers.Main.immediate) {
            combine(VpnRuntimeState.snapshot, SystemVpnProtection.policyChanges) { _, _ -> Unit }
                .collect {
                    val snapshot = VpnRuntimeState.snapshot.value
                    if (snapshot.state != ConnectionState.CONNECTED) stopTrace()
                    if (snapshot.state != ConnectionState.CONNECTED || snapshot.revision != liveRevision) stopLiveOwners()
                    broadcastState()
                }
        }
    }

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun restartSampler() {
        sampler?.cancel()
        sampleFailed = false
        if (Build.VERSION.SDK_INT < 29 || !AppConnectionTrace.enabled) return
        val power = getSystemService(PowerManager::class.java)
        var from = Instant.now()
        sampler = scope.launch(Dispatchers.Main.immediate) {
            while (isActive) {
                delay(1_000)
                if (!AppConnectionTrace.active()) break
                val until = Instant.now()
                if (power.isInteractive && until > from) {
                    // Cancellation on clear, stop or expiry discards any in-flight result.
                    val rows = withContext(Dispatchers.IO) {
                        try {
                            PrivateCoreConnections.sampleTrace(this@CoreControlService, from, until)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            null
                        }
                    }
                    sampleFailed = rows == null
                    rows?.forEach { AppConnectionTrace.record(it.uid, it.protocol, it.port, it.atMillis) }
                }
                from = until
            }
        }
    }

    private fun stopTrace() {
        sampler?.cancel()
        sampler = null
        sampleFailed = false
        traceHandler.removeCallbacks(expireTrace)
        AppConnectionTrace.stop()
    }

    override fun onUnbind(intent: Intent?): Boolean {
        clients.clear()
        stopTrace()
        stopLiveOwners()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        scope.cancel()
        clients.clear()
        stopTrace()
        stopLiveOwners()
        super.onDestroy()
    }

    private fun handle(message: Message) {
        // Message instances are recycled after this call returns; copy what async work needs.
        val requestId = message.arg1
        val replyTo = message.replyTo
        val data = Bundle(message.data)
        when (message.what) {
            CoreIpc.MSG_REGISTER -> replyTo?.let { client ->
                if (clients.none { it.binder == client.binder }) clients += client
                send(client, CoreIpc.MSG_STATE, stateBundle())
            }
            CoreIpc.MSG_UNREGISTER -> replyTo?.let { client ->
                val removed = clients.removeAll { it.binder == client.binder }
                if (removed && clients.isEmpty()) stopTrace()
                if (liveClient?.binder == client.binder) stopLiveOwners()
            }
            CoreIpc.MSG_LIVE_OWNERS -> if (Build.VERSION.SDK_INT >= 29 && isRegistered(replyTo)) {
                val revision = data.getLong(CoreIpc.KEY_REVISION, -1L)
                val snapshot = VpnRuntimeState.snapshot.value
                if (revision == snapshot.revision && snapshot.state == ConnectionState.CONNECTED) {
                    liveClient = replyTo
                    liveRevision = revision
                    WeaveVpnService.observeConnectionOwners(true)
                } else if (revision == -1L && liveClient?.binder == replyTo.binder) {
                    stopLiveOwners()
                }
            }
            CoreIpc.MSG_TIMER -> reply(replyTo, requestId) {
                withContext(Dispatchers.Main.immediate) {
                    check(isRegistered(replyTo))
                    val (token, at) = io.weave.client.core.vpn.WeaveVpnService.disconnectTimer(
                        data.getString("token"), data.getInt("minutes", -1),
                    )
                    Bundle().apply { putString("token", token); putLong("deadline", at) }
                }
            }
            CoreIpc.MSG_CONTROLS -> reply(replyTo, requestId) {
                CoreIpc.encodeControls(io.weave.client.core.vpn.WeaveVpnService.controls(data.getBoolean("changed")))
            }
            CoreIpc.MSG_HOTSPOT -> reply(replyTo, requestId) {
                val hotspot = io.weave.client.core.hotspot.HotspotShare.of(this)
                when (data.getString("action")) {
                    "refresh" -> hotspot.refresh()
                    "turn_on" -> hotspot.turnOn()
                    "ask" -> hotspot.askForAccess()
                    "block" -> hotspot.setBlocked(checkNotNull(data.getString("mac")), data.getBoolean("blocked"))
                }
                CoreIpc.encodeHotspot(hotspot.status())
            }
            CoreIpc.MSG_CONFIRM_REACHABLE -> VpnRuntimeState.confirmReachable(data.getLong(CoreIpc.KEY_REVISION))
            // A queued command from a detached window must not affect the next binding.
            CoreIpc.MSG_TRACE_START -> if (isRegistered(replyTo)) {
                val until = data.getLong(CoreIpc.KEY_TRACE_DEADLINE)
                val remaining = until - SystemClock.elapsedRealtime()
                if (Build.VERSION.SDK_INT >= 29 && remaining in 1..AppConnectionTrace.DURATION_MS &&
                    VpnRuntimeState.snapshot.value.state == ConnectionState.CONNECTED
                ) {
                    stopTrace()
                    AppConnectionTrace.start(until, SystemClock::elapsedRealtime)
                    restartSampler()
                    traceHandler.postDelayed(expireTrace, remaining)
                }
            }
            CoreIpc.MSG_TRACE_STOP -> if (isRegistered(replyTo)) stopTrace() else Unit
            CoreIpc.MSG_TRACE_CLEAR -> if (isRegistered(replyTo)) {
                AppConnectionTrace.clear()
                restartSampler()
            }
            CoreIpc.MSG_TRACE_SNAPSHOT -> if (isRegistered(replyTo)) {
                val entries = AppConnectionTrace.snapshot()
                val failed = sampleFailed && entries.isEmpty()
                reply(replyTo, requestId) {
                    check(!failed) { "无法读取内核连接；请确认 VPN 已连接。" }
                    CoreIpc.encodeTrace(entries)
                }
            } else Unit
            CoreIpc.MSG_METERED -> reply(replyTo, requestId) {
                Bundle().apply { putBoolean("metered", io.weave.client.core.vpn.WeaveVpnService.metered()) }
            }
            CoreIpc.MSG_QUERY_UPDATE_ROUTE -> reply(replyTo, requestId) {
                withContext(Dispatchers.Main.immediate) {
                    check(isRegistered(replyTo))
                    Bundle().apply {
                        putString("route", WeaveVpnService.updateRoute(this@CoreControlService).name)
                    }
                }
            }
            CoreIpc.MSG_QUERY_RUNTIME -> reply(replyTo, requestId) {
                // A still-bound dashboard can outlive screen-off. Do not sample the native
                // group, speed and totals for a frame the user cannot see.
                val visible = getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
                val runtime = TrafficNotificationPolicy.dashboardSample(visible) { engine.queryRuntime(includeSessionTotal = true) }
                val offer = io.weave.client.core.vpn.WeaveVpnService.fallbackOffer()
                CoreIpc.encodeRuntime(if (offer == null) runtime else runtime?.copy(fallbackToken = offer)).apply {
                    putLockdown(SystemVpnProtection.lockdownEnabled())
                }
            }
            CoreIpc.MSG_QUERY_HEALTH -> reply(replyTo, requestId) {
                CoreIpc.encodeHealth(engine.querySubscriptionHealth(data.subscriptionId()))
            }
            CoreIpc.MSG_RUN_HEALTH_CHECK -> reply(replyTo, requestId) {
                CoreIpc.encodeHealth(engine.healthCheckSubscription(data.subscriptionId()).getOrThrow())
            }
        }
    }

    private fun isRegistered(client: Messenger?): Boolean =
        client != null && clients.any { it.binder == client.binder }

    private fun Bundle.subscriptionId(): String =
        requireNotNull(getString(CoreIpc.KEY_SUBSCRIPTION_ID)) { "missing subscription" }

    private fun reply(replyTo: Messenger?, requestId: Int, work: suspend () -> Bundle) {
        if (replyTo == null) return
        scope.launch {
            val payload = try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Engine errors are already user-facing, endpoint-free messages.
                Bundle().apply { putString(CoreIpc.KEY_ERROR, error.message ?: error.javaClass.simpleName) }
            }
            send(replyTo, CoreIpc.MSG_REPLY, payload, requestId)
        }
    }

    private fun stateBundle(): Bundle {
        val snapshot = VpnRuntimeState.snapshot.value
        val managed = snapshot.state != ConnectionState.DISCONNECTED && SystemVpnProtection.hasSystemManagedSession()
        return CoreIpc.encodeState(snapshot.copy(
            systemManagedSession = managed,
            disconnectAt = if (managed) 0 else io.weave.client.core.vpn.WeaveVpnService.timerDeadline(),
            trustedPause = snapshot.trustedPause && !managed,
        ),
            SystemVpnProtection.lockdownEnabled(), SystemVpnProtection.activeAlwaysOn()).apply {
            if (snapshot.state == ConnectionState.CONNECTED && !managed) {
                putBinder(CoreIpc.KEY_PROCESS, processLifetime)
                putInt(CoreIpc.KEY_PID, android.os.Process.myPid())
            }
        }
    }

    private fun broadcastState() {
        if (clients.isEmpty()) return
        val bundle = stateBundle()
        clients.forEach { client ->
            if (!send(client, CoreIpc.MSG_STATE, bundle)) {
                clients.remove(client)
                if (liveClient?.binder == client.binder) stopLiveOwners()
            }
        }
    }

    private fun send(target: Messenger, what: Int, data: Bundle, requestId: Int = 0): Boolean =
        try {
            target.send(Message.obtain(null, what, requestId, 0).apply { this.data = data })
            true
        } catch (_: RemoteException) {
            false
        }
}
