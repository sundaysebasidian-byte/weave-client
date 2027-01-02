package io.weave.client.core.engine

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.compose.runtime.Immutable
import io.weave.client.core.bridge.NativeBridge
import io.weave.client.core.control.CoreControlStatus
import io.weave.client.core.control.ExitSignal
import io.weave.client.core.control.exitSignal
import io.weave.client.core.bridge.NativeTunCallback
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.vpn.RuntimeFailure
import io.weave.client.core.vpn.RuntimeFailureException
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.SessionTraffic
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

@Immutable
data class EngineRuntimeSnapshot(
    val nodeName: String,
    val protocol: String,
    val latencyMs: Int?,
    val uploadBytesPerSecond: Long,
    val downloadBytesPerSecond: Long,
    val attributedAppConnections: Long,
    val sessionTraffic: SessionTraffic? = null,
    val exitSignal: ExitSignal = ExitSignal.FINE,
    val fallbackToken: String? = null,
)

/** The core resets both cumulative counters on teardown. Never integrate the sampled rates. */
internal fun sessionTraffic(counters: LongArray): SessionTraffic? {
    if (counters.size < 2) return null
    val (upload, download) = counters
    if (upload < 0 || download < 0) return null
    return SessionTraffic(upload, download)
}

@Immutable
data class NodeHealthSnapshot(
    val name: String,
    val protocol: String,
    val latencyMs: Int?,
    /** Number of rounds with an observation for this node. */
    val samples: Int = 1,
    /** Number of rounds that returned a usable delay. */
    val successfulSamples: Int = latencyMs?.let { 1 } ?: 0,
    /** Average absolute change between consecutive successful probes. */
    val jitterMs: Int? = null,
    /** Percentage of probe rounds that did not return a usable delay. */
    val packetLossPercent: Int = if (latencyMs == null) 100 else 0,
    /** 95th percentile of the successful probe delays. */
    val p95LatencyMs: Int? = latencyMs,
) {
    /** A stable, explainable ordering score; lower is better. */
    val qualityScoreMs: Int?
        get() = latencyMs?.let {
            it + (jitterMs ?: 0) * 2 + packetLossPercent * 4
        }
}

/** Pure aggregation logic kept separate so the multi-round probe can be regression-tested. */
internal object NodeHealthAggregator {
    fun aggregate(rounds: List<List<NodeHealthSnapshot>>): List<NodeHealthSnapshot> {
        if (rounds.isEmpty()) return emptyList()
        val byName = HashMap<String, ProbeSamples>()
        val observedInRound = HashMap<String, NodeHealthSnapshot?>()
        for (round in rounds) {
            observedInRound.clear()
            for (snapshot in round) {
                // The controller identifies rows by name. Two rows for one name in this
                // round cannot establish which observation belongs to the catalog node.
                observedInRound[snapshot.name] = if (snapshot.name in observedInRound) null else snapshot
            }
            for ((name, snapshot) in observedInRound) {
                if (snapshot == null) continue
                val samples = byName.getOrPut(name) { ProbeSamples(snapshot.protocol, minOf(3, rounds.size)) }
                samples.observed++
                samples.protocol = snapshot.protocol
                LatencySamplePolicy.sanitize(snapshot.latencyMs)?.let(samples::add)
            }
        }
        return byName.map { (name, samples) ->
            val successful = samples.size
            samples.sort()
            NodeHealthSnapshot(
                name = name,
                protocol = samples.protocol,
                latencyMs = if (successful == 0) null else samples[successful / 2],
                samples = samples.observed,
                successfulSamples = successful,
                jitterMs = if (successful < 2) null else (samples.jitterTotal.toDouble() / (successful - 1)).toInt(),
                packetLossPercent = (samples.observed - successful) * 100 / samples.observed,
                p95LatencyMs = if (successful == 0) null else samples[((successful - 1) * 95 + 99) / 100],
            )
        }.sortedBy { it.name }
    }

    private class ProbeSamples(var protocol: String, capacity: Int) {
        var observed = 0
        private var delays = IntArray(capacity)
        var size = 0
            private set
        var jitterTotal = 0
            private set

        fun add(delay: Int) {
            // Jitter uses arrival order. Preserve repeated rows even when the array must grow.
            if (size > 0) jitterTotal += abs(delay - delays[size - 1])
            if (size == delays.size) delays = delays.copyOf(size * 2)
            delays[size++] = delay
        }

        operator fun get(index: Int): Int = delays[index]

        fun sort() = java.util.Arrays.sort(delays, 0, size)
    }
}

/**
 * Narrow, fail-closed adapter around the pinned CMFA/Mihomo native bridge.
 */
class MihomoEngineAdapter(context: Context) : EngineAdapter {
    private val appContext = context.applicationContext
    private val mutableState = MutableStateFlow(ConnectionState.DISCONNECTED)
    // NativeBridge is process-global, so all adapter instances (service and UI probe) must share
    // one lifecycle gate. Per-instance mutexes would allow health checks to race a config reload.
    private val lifecycleMutex = CORE_LIFECYCLE_MUTEX
    private val profileFile = NativeProfileFile(appContext.cacheDir)
    private var validatedConfig: String? = null

    override val state: StateFlow<ConnectionState> = mutableState.asStateFlow()
    // A lightweight install check is enough for the UI. Loading libclash here would map the
    // native engine while the user is only browsing settings, costing tens of megabytes of RSS.
    // The first validate/start operation performs the real load and initialization.
    override val isAvailable: Boolean
        get() = NativeBridge.isInstalled(appContext)

    /** Loads the core ahead of [validate], which reports any failure and tries again. */
    internal suspend fun warmUp() {
        if (isAvailable) lifecycleMutex.withLock { NativeBridge.initialize(appContext) }
    }

    override suspend fun validate(config: String): Result<Unit> = lifecycleMutex.withLock {
        // A failed replacement must invalidate the previous validation token.
        validatedConfig = null
        if (!isAvailable) {
            return@withLock Result.failure(RuntimeFailureException(RuntimeFailure.CORE_UNAVAILABLE, CORE_UNAVAILABLE))
        }
        try {
            NativeBridge.initialize(appContext).getOrThrow()
            profileFile.withTimedProfile(config, CONFIG_OPERATION_TIMEOUT_MS) { directory ->
                NativeBridge.validateConfiguration(directory).getOrThrow()
            }
            validatedConfig = config
            Result.success(Unit)
        } catch (cancelled: CancellationException) {
            if (!currentCoroutineContext().isActive) throw cancelled
            Result.failure(cancelled)
        } catch (error: Throwable) {
            Result.failure(error)
        }
    }

    override suspend fun start(
        tunFd: Int,
        config: String,
        protectSocket: (Int) -> Boolean,
        querySocketUid: (protocol: Int, source: String, target: String) -> Int,
        installedApps: List<Pair<Int, String>>,
        ipMode: io.weave.client.domain.Ipv6Mode,
        requiredNodeGroups: Set<String>,
        onTunConsumed: () -> Unit,
    ): Result<Unit> {
        ACTIVE_HEALTH_CHECK.getAndSet(null)?.cancel()
        return lifecycleMutex.withLock {
            if (!isAvailable) {
                mutableState.value = ConnectionState.ERROR
                return@withLock Result.failure(RuntimeFailureException(RuntimeFailure.CORE_UNAVAILABLE, CORE_UNAVAILABLE))
            }
            val validated = validatedConfig
            validatedConfig = null
            if (config != validated) {
                mutableState.value = ConnectionState.ERROR
                return@withLock Result.failure(
                    IllegalStateException("配置在校验后发生变化，已拒绝建立 TUN"),
                )
            }

            mutableState.value = ConnectionState.CONNECTING
            var nativeStartAttempted = false
            try {
                // Other adapter instances share this directory. Check the actual file under the
                // lifecycle lock, not only the caller's copy of the configuration.
                profileFile.withTimedProfile(config, CONFIG_OPERATION_TIMEOUT_MS) { directory ->
                    NativeBridge.loadConfiguration(directory).getOrThrow()
                }
                // Inline providers are validated and loaded synchronously by the pinned core.
                // Never present COMPATIBLE (a synthetic DIRECT fallback) as a connected proxy.
                ensureRequiredNodeGroups(requiredNodeGroups)
                val protectFailed = AtomicBoolean(false)
                val routedUids = installedApps.mapTo(mutableSetOf(), Pair<Int, String>::first)
                ATTRIBUTION_QUERIES.set(0)
                ATTRIBUTION_MATCHES.set(0)
                NativeBridge.notifyInstalledAppsChanged(
                    installedApps
                        .distinct()
                        .sortedWith(compareBy<Pair<Int, String>> { it.first }.thenBy { it.second })
                        .joinToString(",") { "${it.first}:${it.second}" },
                )
                nativeStartAttempted = true
                val addresses = MihomoTunDefaults.addresses(ipMode)
                val result = NativeBridge.startTun(
                    fd = tunFd,
                    // Match CMFA's Android default. The system stack avoids the extra userspace
                    // translation layer on Android and follows the platform's socket lifecycle
                    // during Wi-Fi/cellular handover.
                    stack = MihomoTunDefaults.STACK,
                    gateway = addresses.joinToString(",") { "${it.gateway}/${it.prefix}" },
                    portal = addresses.joinToString(",") { it.dns },
                    // CMFA enables DNS hijacking for any resolver destination. Restricting this to
                    // only the virtual Android DNS address lets raw/private DNS packets hit Weave's
                    // port-53 reject rules instead of reaching Mihomo's resolver.
                    dns = addresses.joinToString(",") { it.defaultRoute },
                    callback = object : NativeTunCallback {
                        override fun markSocket(fd: Int) {
                            if (!protectSocket(fd) && protectFailed.compareAndSet(false, true)) {
                                Log.e(LOG_TAG, "VpnService.protect rejected outbound fd=$fd")
                                // Do not call nativeStopTun from this callback. The CMFA core can
                                // invoke markSocket on one of its own worker threads while
                                // nativeStartTun is still unwinding; stopping the process-global core
                                // re-entrantly races its TUN teardown and is a common SIGSEGV source.
                                // The serialized adapter path below (or the service recovery loop for
                                // a late callback) performs the stop after the native call boundary.
                                mutableState.value = ConnectionState.ERROR
                            }
                        }

                        override fun querySocketUid(
                            protocol: Int,
                            source: String,
                            target: String,
                        ): Int {
                            ATTRIBUTION_QUERIES.incrementAndGet()
                            return querySocketUid(protocol, source, target).also { uid ->
                                if (uid in routedUids) {
                                    ATTRIBUTION_MATCHES.incrementAndGet()
                                }
                            }
                        }
                    },
                )
                if (result == 0) {
                    // Go's NativeTun now owns the detached TUN fd and closes it in stopTun().
                    onTunConsumed()
                }
                check(result == 0) { "Mihomo TUN 启动失败，错误码 $result" }
                if (protectFailed.get()) {
                    // The single rollback below owns teardown.
                    error("系统拒绝保护 Mihomo 出站 socket")
                }
                mutableState.value = ConnectionState.CONNECTED
                Result.success(Unit)
            } catch (cancelled: CancellationException) {
                if (nativeStartAttempted) {
                    runCatching { NativeBridge.stopTun() }
                }
                if (!currentCoroutineContext().isActive) throw cancelled
                mutableState.value = ConnectionState.ERROR
                Result.failure(cancelled)
            } catch (error: Throwable) {
                // A failed native start can leave worker state or DNS caches behind even though the
                // Kotlin call returned an error. Stop only after entering startTun; validation/load
                // failures must not tear down a healthy runtime owned by another operation.
                if (nativeStartAttempted) {
                    runCatching { NativeBridge.stopTun() }
                }
                mutableState.value = ConnectionState.ERROR
                Result.failure(error)
            }
        }
    }

    override suspend fun reload(config: String): Result<Unit> = validate(config)

    private suspend fun ensureRequiredNodeGroups(names: Set<String>) {
        if (names.isEmpty()) return
        repeat(5) {
            if (names.all(::isReadyGroup)) return
            delay(100)
        }
        val missing = names.filterNot(::isReadyGroup)
        if (missing.isEmpty()) return
        Log.w(
            LOG_TAG,
            "Loaded profile has no real node in required groups: " +
                missing.joinToString { readinessDiagnostic(it) },
        )
        throw RuntimeFailureException(
            RuntimeFailure.NODES_NOT_LOADED,
            "订阅节点未成功载入：所选出口没有实际节点，已停止连接",
        )
    }

    private fun isReadyGroup(name: String): Boolean {
        val group = queryGroupJson(name)
        val memberNames = groupMemberNames(group)
        return RuntimeProxyGroupReadiness.isReady(
            group?.optString("now"), memberNames, group?.optString("type"),
        )
    }

    /** Parse the pinned CMFA JSON contract without letting a malformed response crash start(). */
    private fun queryGroupJson(name: String): JSONObject? =
        NativeBridge.queryGroup(name)?.let { raw ->
            runCatching { JSONObject(raw) }.getOrNull()
        }

    /**
     * CMFA returns an array of proxy objects.  A few repackaged/older Mihomo bridges return plain
     * strings instead, while standard Mihomo's HTTP shape calls the same list `all`; accepting
     * all three forms makes the readiness gate a compatibility check rather than a false
     * negative.  Group entries are ignored so an empty provider can never pass as a node.
     */
    private fun groupMemberNames(group: JSONObject?): Set<String> {
        if (group == null) return emptySet()
        val names = linkedSetOf<String>()
        fun collect(arrayKey: String) {
            val values = group.optJSONArray(arrayKey) ?: return
            for (index in 0 until values.length()) {
                val value = values.opt(index)
                val candidate = when (value) {
                    is JSONObject -> value.optString("name")
                    is String -> value
                    else -> ""
                }.trim()
                if (candidate.isNotEmpty()) {
                    val isGroup = value is JSONObject && value.optBoolean("isGroup")
                    if (!isGroup) names += candidate
                }
            }
        }
        collect("proxies")
        collect("all")
        return names
    }

    private fun readinessDiagnostic(name: String): String {
        val group = queryGroupJson(name)
            ?: return "$name=missing"
        val members = groupMemberNames(group)
        val selected = group.optString("now").trim()
        val selectedKind = when {
            selected.isEmpty() -> "blank"
            RuntimeProxyGroupReadiness.isSynthetic(selected) -> "synthetic"
            else -> "real"
        }
        val type = group.optString("type").ifBlank { "unknown" }
        val shape = when {
            group.has("proxies") -> "proxies"
            group.has("all") -> "all"
            else -> "none"
        }
        return "$name type=$type members=${members.size} selected=$selectedKind shape=$shape"
    }

    private fun readExitSignal(coreName: String): ExitSignal = runCatching {
        NativeBridge.control(null)?.let(CoreControlStatus::parse)
            ?.let { exitSignal(it.nodes, coreName, System.currentTimeMillis()) }
    }.getOrNull() ?: ExitSignal.FINE

    private fun readLiveExit(): LiveExit? = LiveExitReader.read(NativeBridge::queryGroup)

    fun queryRuntime(includeSessionTotal: Boolean): EngineRuntimeSnapshot? = runCatching {
        val owner = VpnRuntimeState.snapshot.value
        val exit = if (owner.state == ConnectionState.CONNECTED) {
            LIVE_EXIT_CACHE.get(owner.revision, ::readLiveExit)
        } else {
            LIVE_EXIT_CACHE.clear()
            readLiveExit()
        } ?: return null
        val traffic = NativeBridge.queryTraffic(total = false)
        val cumulative = if (includeSessionTotal) sessionTraffic(NativeBridge.queryTraffic(total = true)) else null
        val current = VpnRuntimeState.snapshot.value
        if (owner.state == ConnectionState.CONNECTED &&
            (current.state != ConnectionState.CONNECTED || current.revision != owner.revision)
        ) return null
        EngineRuntimeSnapshot(
            nodeName = exit.name,
            protocol = exit.protocol,
            latencyMs = exit.delay,
            uploadBytesPerSecond = traffic.getOrElse(0) { 0L },
            downloadBytesPerSecond = traffic.getOrElse(1) { 0L },
            attributedAppConnections = ATTRIBUTION_MATCHES.get(),
            sessionTraffic = cumulative,
            exitSignal = if (includeSessionTotal && exit.coreName.isNotEmpty()) readExitSignal(exit.coreName) else ExitSignal.FINE,
        )
    }.getOrNull()

    suspend fun querySubscriptionHealth(subscriptionId: String): List<NodeHealthSnapshot>? =
        lifecycleMutex.withLock {
            querySubscriptionHealthUnlocked(subscriptionId)
        }

    private fun querySubscriptionHealthUnlocked(
        subscriptionId: String,
        observedOnly: Boolean = false,
    ): List<NodeHealthSnapshot>? = runCatching {
        val prefix = nodePrefix(subscriptionId)
        val group = queryGroupJson(automaticGroup(subscriptionId))
            ?: return null
        val proxies = group.optJSONArray("proxies") ?: return emptyList()
        (0 until proxies.length()).mapNotNull { index ->
            val value = proxies.opt(index)
            val proxy = value as? JSONObject
            val internalName = when (value) {
                is JSONObject -> value.optString("name")
                is String -> value
                else -> ""
            }
            if (proxy?.optBoolean("isGroup") == true || !internalName.startsWith(prefix)) {
                return@mapNotNull null
            }
            val delay = proxy?.optInt("delay", Int.MIN_VALUE)?.takeUnless { it == Int.MIN_VALUE }
            // A name-only row cannot say whether a probe failed. Explicit sentinels can.
            if (observedOnly && delay == null) return@mapNotNull null
            NodeHealthSnapshot(
                name = internalName.removePrefix(prefix),
                protocol = proxy?.optString("type").orEmpty().ifBlank { "Mihomo" },
                latencyMs = LatencySamplePolicy.sanitize(delay),
            )
        }
    }.getOrNull()

    suspend fun healthCheckSubscription(
        subscriptionId: String,
    ): Result<List<NodeHealthSnapshot>> = try {
        coroutineScope {
            // A child job: preempting it must end this test, not the caller that reports the result.
            val check = async(start = CoroutineStart.LAZY) { measureSubscription(subscriptionId) }
            // Testing another subscription replaces the test in progress instead of queueing behind it.
            ACTIVE_HEALTH_CHECK.getAndSet(check)?.cancel()
            try {
                Result.success(check.await())
            } finally {
                ACTIVE_HEALTH_CHECK.compareAndSet(check, null)
            }
        }
    } catch (timeout: TimeoutCancellationException) {
        currentCoroutineContext().ensureActive()
        Result.failure(IllegalStateException("节点检测失败，已保留上次结果", timeout))
    } catch (cancelled: CancellationException) {
        currentCoroutineContext().ensureActive()
        // Disconnect, reload or a network handover took the core back.
        Result.failure(IllegalStateException("网络已变化，请重新测速", cancelled))
    } catch (error: Throwable) {
        Result.failure(error)
    }

    private suspend fun measureSubscription(subscriptionId: String): List<NodeHealthSnapshot> {
        val group = automaticGroup(subscriptionId)
        val rounds = ArrayList<List<NodeHealthSnapshot>>(NodeHealthBudget.MAX_ROUNDS)
        val started = SystemClock.elapsedRealtime()
        while (true) {
            val roundStarted = SystemClock.elapsedRealtime()
            // A controller/readback failure is not evidence of network loss. Do not silently
            // discard that round and present a shorter, deceptively healthy sample series.
            rounds += lifecycleMutex.withLock {
                val loaded = checkNotNull(queryGroupJson(group)) {
                    "该订阅未被当前运行配置加载，请先把它设为默认出口或应用出口"
                }
                val nodes = (loaded.optJSONArray("proxies") ?: loaded.optJSONArray("all"))?.length() ?: 0
                withTimeout(NodeHealthBudget.roundTimeoutMs(nodes)) {
                    NativeBridge.healthCheck(group).getOrThrow()
                }
                checkNotNull(awaitSettledSubscriptionHealthUnlocked(subscriptionId)) {
                    "测速完成后无法读取节点状态"
                }
            }
            val now = SystemClock.elapsedRealtime()
            if (!NodeHealthBudget.shouldRepeat(rounds.size, now - started, now - roundStarted)) break
            // Release lifecycleMutex between rounds so disconnect/reload can run
            // immediately instead of waiting behind multi-round backoff.
            delay(NodeHealthBudget.ROUND_GAP_MS)
        }
        return NodeHealthAggregator.aggregate(rounds)
    }

    /**
     * Some core builds publish the health-check completion just before the proxy-history JSON is
     * replaced. Poll briefly when every value is still an invalid sentinel. This is bounded and
     * only affects an all-failed/all-uninitialised result, so ordinary probes return immediately.
     */
    private suspend fun awaitSettledSubscriptionHealthUnlocked(
        subscriptionId: String,
    ): List<NodeHealthSnapshot>? {
        var latest = querySubscriptionHealthUnlocked(subscriptionId, observedOnly = true)
        repeat(HEALTH_RESULT_POLL_ATTEMPTS - 1) {
            if (latest?.any { it.latencyMs != null } == true) return latest
            delay(HEALTH_RESULT_POLL_GAP_MS)
            latest = querySubscriptionHealthUnlocked(subscriptionId, observedOnly = true)
        }
        return latest
    }

    /** Retire DNS transports tied to the old radio without dropping unrelated TCP flows. */
    internal suspend fun resetDnsAfterHandover(current: () -> Boolean) {
        // Delays measured across two networks are meaningless, and the reset must not wait for them.
        if (current()) ACTIVE_HEALTH_CHECK.getAndSet(null)?.cancel()
        lifecycleMutex.withLock {
            if (state.value == ConnectionState.CONNECTED && current()) NativeBridge.resetDnsTransports()
        }
    }

    internal suspend fun trimMemory() = lifecycleMutex.withLock {
        LIVE_EXIT_CACHE.clear()
        if (state.value == ConnectionState.CONNECTED) NativeBridge.releaseIdleMemory()
    }

    override suspend fun stop() = stopNative(preserveValidation = false)

    /** Do not hide a NativeBridge stop failure from installer admission. */
    internal suspend fun stopForInstaller() = stopNative(preserveValidation = false, requireTunClose = true)

    /** Candidate configuration was validated immediately before stopping the previous tunnel. */
    internal suspend fun stopForReconfiguration() = stopNative(preserveValidation = true)

    private suspend fun forgetNetworkRecord() {
        withTimeoutOrNull(RECORD_CLEAR_TIMEOUT_MS) { CoreApi(appContext).stopRecording() }
    }

    private suspend fun stopNative(preserveValidation: Boolean, requireTunClose: Boolean = false) {
        // Preempt any in-flight multi-round health check so disconnect/onRevoke/onDestroy
        // cannot starve behind minutes of probing and exceed TEARDOWN_TIMEOUT_MS.
        ACTIVE_HEALTH_CHECK.getAndSet(null)?.cancel()
        lifecycleMutex.withLock {
            if (NativeBridge.isLoaded) {
                // Network records belong to one connection; a reconfiguration keeps them.
                if (!preserveValidation) forgetNetworkRecord()
                if (requireTunClose) NativeBridge.stopTun() else runCatching { NativeBridge.stopTun() }
                // DNS and fake-IP caches live in the process-wide Mihomo core. Clear them between
                // candidate profiles so switching to a filtering resolver cannot retain mappings
                // created by the previous DNS profile.
                runCatching { NativeBridge.reset() }
            }
            if (!preserveValidation) validatedConfig = null
            mutableState.value = ConnectionState.DISCONNECTED
            runCatching { profileFile.cleanStale() }
                .onFailure { Log.w(LOG_TAG, "Unable to remove legacy or incomplete runtime profiles") }
        }
    }

    private companion object {
        const val CORE_UNAVAILABLE = "Mihomo 原生库无法加载或初始化"
        const val LOG_TAG = "WeaveEngine"
        const val HEALTH_RESULT_POLL_ATTEMPTS = 4
        const val HEALTH_RESULT_POLL_GAP_MS = 50L
        const val CONFIG_OPERATION_TIMEOUT_MS = 15_000L
        const val RECORD_CLEAR_TIMEOUT_MS = 500L
        val ATTRIBUTION_QUERIES = AtomicLong()
        val ATTRIBUTION_MATCHES = AtomicLong()
        val CORE_LIFECYCLE_MUTEX = Mutex()
        val ACTIVE_HEALTH_CHECK = AtomicReference<Job?>(null)
        val LIVE_EXIT_CACHE = LiveExitCache<LiveExit>(SystemClock::elapsedRealtime, maxAgeMs = 2_500)


        fun automaticGroup(subscriptionId: String) = "sub.$subscriptionId.auto"

        fun nodePrefix(subscriptionId: String) = "weave:${subscriptionId.take(8)}:"
    }
}
