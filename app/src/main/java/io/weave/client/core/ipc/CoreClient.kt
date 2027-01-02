package io.weave.client.core.ipc

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import android.util.Log
import io.weave.client.core.control.LiveControls
import io.weave.client.core.hotspot.HotspotStatus
import io.weave.client.core.diagnostics.AppConnectionTrace
import io.weave.client.core.engine.EngineRuntimeSnapshot
import io.weave.client.core.engine.NodeHealthBudget
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.core.ipc.CoreIpc.lockdown
import io.weave.client.core.vpn.ConnectionGuard
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.domain.ConnectionState
import io.weave.client.subscription.withRefreshBinding
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * UI-process side of [CoreControlService]. Binding is reference counted by visible UI surfaces;
 * while bound, the `:vpn` runtime state is mirrored into [VpnRuntimeState].
 */
object CoreClient {
    private const val LOG_TAG = "WeaveCoreClient"
    private const val CONNECT_TIMEOUT_MS = 3_000L
    private const val QUERY_TIMEOUT_MS = 5_000L

    private data class Messengers(val service: Messenger, val reply: Messenger)
    private val binding = CoreReplyBinding<Messengers>()
    private val stateMirror = MonotonicStateMirror()
    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Bundle>>()
    private val nextRequestId = AtomicInteger(1)
    private val connected = MutableStateFlow(false)
    internal val connectionReady = connected.asStateFlow()

    private val mutableLockdown = MutableStateFlow<Boolean?>(null)
    internal val lockdown = mutableLockdown.asStateFlow()
    val lockdownEnabled: Boolean? get() = lockdown.value
    private val traceHandler by lazy { Handler(Looper.getMainLooper()) }
    private val expireTrace = Runnable { stopTrace() }
    private val mutableTraceDeadline = MutableStateFlow(0L)
    internal val traceDeadline = mutableTraceDeadline.asStateFlow()
    private var bindCount = 0
    private var connection: ControlConnection? = null

    private class ControlConnection(val context: Context) : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            if (connection !== this || binder == null) return
            if (binding.current != null) {
                stopTrace()
                if (connection !== this) return
                send(CoreIpc.MSG_UNREGISTER)
                resetMirror()
            }
            binding.replace { token ->
                val reply = Messenger(Handler(Looper.getMainLooper()) { message ->
                    if (binding.accepts(token)) handle(message)
                    true
                })
                Messengers(Messenger(binder), reply)
            }
            send(CoreIpc.MSG_REGISTER)
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            if (connection !== this) return
            // Android may reconnect this same binding when the process restarts.
            lostConnection(processDied = true)
        }

        override fun onBindingDied(name: ComponentName?) {
            if (connection !== this) return
            releaseBinding(this)
            lostConnection(processDied = false)
            if (bindCount > 0) bind(context)
        }

        override fun onNullBinding(name: ComponentName?) {
            if (connection !== this) return
            releaseBinding(this)
            lostConnection(processDied = false)
        }
    }

    /** Main thread only. */
    fun attach(context: Context) {
        VpnRuntimeState.reachabilityForwarder = { revision ->
            send(CoreIpc.MSG_CONFIRM_REACHABLE, Bundle().apply { putLong(CoreIpc.KEY_REVISION, revision) })
        }
        bindCount++
        expireTraceIfNeeded()
        if (connection == null) bind(context.applicationContext)
    }

    /** Main thread only. */
    fun detach() {
        if (bindCount == 0 || --bindCount > 0) return
        send(CoreIpc.MSG_UNREGISTER)
        connection?.let(::releaseBinding)
        VpnRuntimeState.reachabilityForwarder = null
        resetMirror()
    }

    private fun bind(context: Context) {
        val next = ControlConnection(context)
        connection = next
        val bound = try {
            context.bindService(Intent(context, CoreControlService::class.java), next, Context.BIND_AUTO_CREATE)
        } catch (_: IllegalStateException) {
            false
        } catch (_: SecurityException) {
            false
        }
        if (!bound) {
            releaseBinding(next)
            lostConnection(processDied = false)
            Log.w(LOG_TAG, "Unable to bind the VPN control service")
        }
    }

    private fun releaseBinding(retired: ControlConnection) {
        connection = null
        runCatching { retired.context.unbindService(retired) }
    }

    private fun resetMirror() {
        binding.clear()
        stateMirror.reset()
        VpnRuntimeState.mirror(VpnRuntimeState.snapshot.value.copy(
            systemAlwaysOn = null, systemManagedSession = false, installedTunIpMode = null, installedPrivacy = null,
        ))
        connected.value = false
        mutableLockdown.value = null
        failPending()
    }

    private fun lostConnection(processDied: Boolean) {
        resetMirror()
        stopTrace()
        if (VpnRuntimeState.snapshot.value.state != ConnectionState.DISCONNECTED) {
            if (processDied) VpnRuntimeState.update(ConnectionState.DISCONNECTED, "VPN 进程已停止，请重新连接")
            else VpnRuntimeState.update(ConnectionState.ERROR)
        }
    }

    /** True once the `:vpn` control service is bound and has sent its first state. */
    suspend fun awaitConnected(timeoutMs: Long = CONNECT_TIMEOUT_MS): Boolean =
        withTimeoutOrNull(timeoutMs) { connected.first { it } } ?: false

    /** Main thread only. Local UI actions do not need to wake an idle VPN process. */
    internal suspend fun awaitConnectedIfAttached() {
        if (bindCount > 0) awaitConnected()
    }

    internal suspend fun timer(token: String? = null, minutes: Int = -1): Pair<String, Long>? {
        val data = Bundle().apply { putString("token", token); putInt("minutes", minutes) }
        val result = request(CoreIpc.MSG_TIMER, data, QUERY_TIMEOUT_MS)?.getOrNull() ?: return null
        return (result.getString("token") ?: return null) to result.getLong("deadline")
    }

    /** [action] is one of refresh, turn_on, ask and block; null only reads. */
    internal suspend fun hotspot(action: String? = null, mac: String? = null, blocked: Boolean = false): HotspotStatus? =
        request(CoreIpc.MSG_HOTSPOT, Bundle().apply {
            putString("action", action)
            putString("mac", mac)
            putBoolean("blocked", blocked)
        }, QUERY_TIMEOUT_MS)?.getOrNull()?.let(CoreIpc::decodeHotspot)

    /** Applies saved app limits when [changed], then reads them. Null while no VPN session runs. */
    internal suspend fun controls(changed: Boolean = false): LiveControls? =
        request(CoreIpc.MSG_CONTROLS, Bundle().apply { putBoolean("changed", changed) }, QUERY_TIMEOUT_MS)
            ?.getOrNull()?.let(CoreIpc::decodeControls)

    internal suspend fun metered(): Boolean =
        request(CoreIpc.MSG_METERED, timeoutMs = QUERY_TIMEOUT_MS)?.getOrNull()?.getBoolean("metered", true) ?: true

    internal suspend fun queryUpdateRoute(): io.weave.client.core.vpn.UpdateRoute {
        val route = request(CoreIpc.MSG_QUERY_UPDATE_ROUTE, timeoutMs = QUERY_TIMEOUT_MS)
            ?.getOrNull()?.getString("route")
        return io.weave.client.core.vpn.UpdateRoute.entries.firstOrNull { it.name == route }
            ?: io.weave.client.core.vpn.UpdateRoute.UNCONFIRMED
    }

    suspend fun queryRuntime(): EngineRuntimeSnapshot? =
        request(CoreIpc.MSG_QUERY_RUNTIME, timeoutMs = QUERY_TIMEOUT_MS)?.getOrNull()?.let { bundle ->
            mutableLockdown.value = bundle.lockdown()
            CoreIpc.decodeRuntime(bundle)
        }

    suspend fun querySubscriptionHealth(subscriptionId: String): List<NodeHealthSnapshot>? =
        request(CoreIpc.MSG_QUERY_HEALTH, subscriptionBundle(subscriptionId), QUERY_TIMEOUT_MS)
            ?.getOrNull()
            ?.let(CoreIpc::decodeHealth)

    /**
     * Keeps the binding for the bounded length of the test. Leaving the app otherwise drops the
     * reply of a test that still runs in `:vpn` and reports the VPN process as stopped.
     */
    suspend fun healthCheckSubscription(subscriptionId: String): Result<List<NodeHealthSnapshot>> =
        withContext(Dispatchers.Main.immediate) {
            val context = connection?.context
                ?: return@withContext Result.failure(IllegalStateException("节点检测失败，已保留上次结果"))
            withRefreshBinding(Dispatchers.Main.immediate, Dispatchers.IO, { attach(context) }, ::detach) {
                requestHealthCheck(subscriptionId)
            }
        }

    private suspend fun requestHealthCheck(subscriptionId: String): Result<List<NodeHealthSnapshot>> {
        val response = request(
            CoreIpc.MSG_RUN_HEALTH_CHECK,
            subscriptionBundle(subscriptionId),
            NodeHealthBudget.CLIENT_TIMEOUT_MS,
        ) ?: return Result.failure(IllegalStateException("节点检测失败，已保留上次结果"))
        return response.mapCatching { bundle ->
            CoreIpc.decodeHealth(bundle) ?: error("测速完成后无法读取节点状态")
        }
    }

    // Only the explicit recorder keeps a binding while the user visits another app.
    // Start, stop and all binding lifecycle callbacks run on the main thread.
    fun startTrace(): Boolean {
        val client = connection ?: return false
        if (android.os.Build.VERSION.SDK_INT < 29 || traceDeadline.value != 0L || !connected.value ||
            VpnRuntimeState.snapshot.value.state != ConnectionState.CONNECTED
        ) return false
        val until = SystemClock.elapsedRealtime() + AppConnectionTrace.DURATION_MS
        if (!send(CoreIpc.MSG_TRACE_START, Bundle().apply { putLong(CoreIpc.KEY_TRACE_DEADLINE, until) })) return false
        attach(client.context)
        mutableTraceDeadline.value = until
        traceHandler.postDelayed(expireTrace, AppConnectionTrace.DURATION_MS)
        return true
    }

    private fun expireTraceIfNeeded() {
        val until = traceDeadline.value
        if (until > 0 && SystemClock.elapsedRealtime() >= until) stopTrace()
    }

    fun stopTrace(): Boolean {
        if (traceDeadline.value == 0L) return true
        traceHandler.removeCallbacks(expireTrace)
        mutableTraceDeadline.value = 0L
        val sent = send(CoreIpc.MSG_TRACE_STOP)
        detach()
        return sent
    }

    internal fun observeConnectionOwners(revision: Long?) {
        send(CoreIpc.MSG_LIVE_OWNERS, Bundle().apply { putLong(CoreIpc.KEY_REVISION, revision ?: -1L) })
    }

    fun clearTrace() = send(CoreIpc.MSG_TRACE_CLEAR)

    suspend fun traceSnapshot(): List<AppConnectionTrace.Entry>? =
        request(CoreIpc.MSG_TRACE_SNAPSHOT, timeoutMs = QUERY_TIMEOUT_MS)
            ?.getOrNull()
            ?.let(CoreIpc::decodeTrace)

    private fun subscriptionBundle(id: String) = Bundle().apply { putString(CoreIpc.KEY_SUBSCRIPTION_ID, id) }

    /** Returns null when the control service is unreachable or does not answer in time. */
    private suspend fun request(what: Int, data: Bundle = Bundle(), timeoutMs: Long): Result<Bundle>? {
        if (!awaitConnected()) return null
        val recipient = binding.current ?: return null
        val requestId = nextRequestId.getAndIncrement()
        val deferred = CompletableDeferred<Bundle>()
        pending[requestId] = deferred
        try {
            if (binding.current !== recipient || !send(what, data, requestId, recipient)) return null
            val bundle = withTimeoutOrNull(timeoutMs) { deferred.await() } ?: return null
            val error = bundle.getString(CoreIpc.KEY_ERROR)
            return if (error != null) Result.failure(IllegalStateException(error)) else Result.success(bundle)
        } finally {
            pending.remove(requestId)
        }
    }

    private fun send(
        what: Int,
        data: Bundle = Bundle(),
        requestId: Int = 0,
        messengers: Messengers? = binding.current,
    ): Boolean {
        if (messengers == null) return false
        return try {
            messengers.service.send(Message.obtain(null, what, requestId, 0).apply {
                this.data = data
                replyTo = messengers.reply
            })
            true
        } catch (_: RemoteException) {
            false
        }
    }

    private fun handle(message: Message) {
        when (message.what) {
            CoreIpc.MSG_STATE -> {
                val data = message.data
                val decoded = CoreIpc.decodeState(data)
                if (!stateMirror.accept(decoded.revision)) return
                mutableLockdown.value = data.lockdown()
                connection?.let {
                    ProcessExitObserver.observe(it.context, data.getBinder(CoreIpc.KEY_PROCESS), data.getInt(CoreIpc.KEY_PID))
                }
                // The first state after (re)binding replays what :vpn already had.
                VpnRuntimeState.mirror(decoded.copy(replayed = !connected.value))
                connected.value = true
                if (decoded.state != ConnectionState.CONNECTED) stopTrace() else expireTraceIfNeeded()
            }
            CoreIpc.MSG_REPLY -> pending.remove(message.arg1)?.complete(Bundle(message.data))
        }
    }

    private fun failPending() {
        val failed = Bundle().apply { putString(CoreIpc.KEY_ERROR, "VPN 进程已停止，请重新连接") }
        pending.forEach { (requestId, response) ->
            if (pending.remove(requestId, response)) response.complete(failed)
        }
    }
}

/**
 * One passive death callback while the UI process survives. No binding, timer or second
 * service is kept running when the Activity goes away. Android may freeze or kill us too.
 */
private object ProcessExitObserver {
    private var token: IBinder? = null
    private var callback: IBinder.DeathRecipient? = null

    // State messages and token replacement are serialized on the main thread.
    fun observe(app: Context, next: IBinder?, pid: Int) {
        if (android.os.Build.VERSION.SDK_INT < 30 || token === next) return
        callback?.let { token?.unlinkToDeath(it, 0) }
        token = null
        callback = null
        if (next == null || pid <= 0) return
        val recipient = IBinder.DeathRecipient {
            CoroutineScope(Dispatchers.Main).launch {
                if (token !== next) return@launch
                token = null
                callback = null
                // Give the platform's sticky restart priority.
                delay(2_500)
                if (token == null) launch(Dispatchers.IO) { ConnectionGuard(app).retryLostProcess(pid) }
            }
        }
        try {
            next.linkToDeath(recipient, 0)
            token = next
            callback = recipient
        } catch (_: RemoteException) {
            // Already gone before this state could be observed.
        }
    }
}

/** Rejects stale out-of-order MSG_STATE revisions within one binding while preserving same-revision reachability updates. */
internal class MonotonicStateMirror {
    private var lastRevision: Long? = null

    fun accept(revision: Long): Boolean {
        val previous = lastRevision
        if (previous != null && revision < previous) return false
        lastRevision = revision
        return true
    }

    fun reset() {
        lastRevision = null
    }
}
