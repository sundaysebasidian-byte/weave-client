package io.weave.client.core.diagnostics

import android.app.KeyguardManager
import android.content.Context
import android.net.ConnectivityManager
import android.net.LocalSocket
import android.net.LocalSocketAddress
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Process
import android.os.SystemClock
import io.weave.client.core.engine.mihomoNodePrefix
import io.weave.client.core.engine.mihomoProviderName
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.data.LanShareGrantStore
import androidx.compose.runtime.Immutable
import java.io.InputStream
import java.net.URLEncoder
import java.time.Clock
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

@Immutable
data class CoreConnection(
    val id: String,
    val uid: Int,
    val process: String,
    val network: String,
    /** Hostname or IP:port; shown only on screen, never persisted or exported. */
    val destination: String,
    val rule: String,
    val chain: List<String>,
    val uploadBytes: Long,
    val downloadBytes: Long,
    val startedAt: String,
    val hasMeasuredCounters: Boolean = false,
    val observedTerminal: String? = null,
    val observedRule: String = "",
    val bytesPerSecond: Long? = null,
) {
    // A speed-only copy shares the immutable parsed lifetime instead of parsing
    // ISO time again. Ordinary copies with a new startedAt get a fresh cache.
    @Volatile private var parsedStart: Any? = null
    internal val startedAtInstant: java.time.Instant?
        get() {
            val cached = parsedStart
            if (cached is java.time.Instant) return cached
            if (cached === InvalidStart) return null
            return ConnectionStartTime.parse(startedAt).also { parsedStart = it ?: InvalidStart }
        }

    internal fun withBytesPerSecond(rate: Long): CoreConnection =
        copy(bytesPerSecond = rate).also { it.parsedStart = parsedStart }

    private object InvalidStart
}

internal fun CoreConnection.bidirectionalUdpOn(terminal: String): Boolean =
    network.equals("udp", ignoreCase = true) && hasMeasuredCounters &&
        observedTerminal == terminal && uploadBytes > 0L && downloadBytes > 0L

@Immutable
data class CoreConnectionsSnapshot(
    val connections: List<CoreConnection>,
    val uploadTotal: Long,
    val downloadTotal: Long,
    val uninspected: Int = 0,
)

internal fun List<CoreConnection>.latestFirst(): List<CoreConnection> {
    val rows = iterator()
    if (!rows.hasNext()) return this
    var previous = rows.next().startedAtInstant
    while (rows.hasNext()) {
        val current = rows.next().startedAtInstant
        if (current != null && (previous == null || current > previous)) {
            return sortedByDescending { it.startedAtInstant }
        }
        previous = current
    }
    return this
}

internal fun connectionRuleLabel(rule: String, payload: String): String {
    val limit = 160
    val separator = " · "
    // Preserve the existing UTF-16 length cap, but never create a lone surrogate.
    fun safeEnd(text: String, length: Int): Int {
        val end = minOf(text.length, length)
        return if (end > 0 && end < text.length && Character.isHighSurrogate(text[end - 1]) &&
            Character.isLowSurrogate(text[end])) end - 1 else end
    }
    if (rule.isBlank()) return if (payload.isBlank()) "" else payload.take(safeEnd(payload, limit))
    if (rule.length >= limit || payload.isBlank()) return rule.take(safeEnd(rule, limit))
    val remaining = limit - rule.length - separator.length
    if (remaining <= 0) return rule
    val payloadEnd = safeEnd(payload, remaining)
    if (payloadEnd == 0) return rule
    return buildString(rule.length + separator.length + payloadEnd) {
        append(rule)
        append(separator)
        append(payload, 0, payloadEnd)
    }
}

internal suspend fun closeSharedConnections(ids: List<String>, close: suspend (String) -> Boolean): Boolean =
    coroutineScope {
        val next = AtomicInteger()
        List(minOf(ids.size, 4)) {
            async {
                var successful = true
                while (true) {
                    val index = next.getAndIncrement()
                    if (index >= ids.size) break
                    if (!close(ids[index])) successful = false
                }
                successful
            }
        }.awaitAll().all { it }
    }

@Immutable
data class CoreLogLine(val level: String, val message: String, val time: java.time.LocalTime? = null)

internal fun parseCoreLogLine(event: JSONObject, clock: Clock = Clock.systemDefaultZone()): CoreLogLine? {
    val structured = event.has("message")
    val payload = event.text(if (structured) "message" else "payload")
    val level = event.text(if (structured) "level" else "type")
    if (payload.isEmpty() || level.isBlank()) return null
    return CoreLogLine(
        if (level == "warn") "warning" else level, payload,
        if (structured) coreLogReceiptTime(event.text("time"), clock) else null,
    )
}

/**
 * Local controller client over the core's private Unix socket (see PrivateCoreConnections).
 * Works from either process; nothing read here is written to disk.
 */
class CoreApi(private val context: Context) {
    @Volatile private var liveOwners: ConnectionOwnerCache? = null

    internal fun observeOwners(revision: Long?) {
        liveOwners?.stop()
        liveOwners = revision?.let { ConnectionOwnerCache(it) }
    }

    private fun onOurVpn(cache: ConnectionOwnerCache, manager: ConnectivityManager): Boolean {
        // Android 10 can check a literal socket, but cannot confirm the VPN owner this way.
        if (Build.VERSION.SDK_INT < 30 || cache !== liveOwners || !VpnRuntimeState.acceptsEvidence(cache.revision)) return false
        return try {
            val lock = context.getSystemService(KeyguardManager::class.java) ?: return false
            if (lock.isKeyguardLocked || lock.isDeviceLocked) return false
            val network = manager.activeNetwork ?: return false
            val caps = manager.getNetworkCapabilities(network) ?: return false
            caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) && caps.ownerUid == Process.myUid() &&
                manager.activeNetwork == network
        } catch (_: RuntimeException) {
            false
        }
    }

    private suspend fun ownerLookup(all: Boolean): OwnerLookup? {
        if (Build.VERSION.SDK_INT < 29) return null
        val cache = liveOwners ?: return null
        val manager = context.getSystemService(ConnectivityManager::class.java) ?: return null
        if (cache.needsAnswers && onOurVpn(cache, manager)) {
            cache.loadAnswers {
                try {
                    withTimeoutOrNull(150L) {
                        val result = networkRecord()
                        if (onOurVpn(cache, manager)) result else null
                    } ?: NetworkRecord()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    NetworkRecord()
                }
            }
        }
        return cache.reader(kotlin.coroutines.coroutineContext, all,
            currentVpn = { onOurVpn(cache, manager) }, query = manager::getConnectionOwnerUid)
    }

    suspend fun connections(latestFirst: Boolean = false): CoreConnectionsSnapshot = withContext(Dispatchers.IO) {
        val body = request("GET", "/connections", MAX_RESPONSE_BYTES)
        val snapshot = parseConnections(
            JSONObject(body), liveTable = latestFirst, lookup = if (latestFirst) ownerLookup(all = false) else null,
        )
        if (!latestFirst) return@withContext snapshot
        val ordered = snapshot.connections.latestFirst()
        if (ordered === snapshot.connections) snapshot else snapshot.copy(connections = ordered)
    }

    /** The loaded core's self-reported revision, not a cryptographic measurement. */
    internal suspend fun reportedMihomoRevision(): String? = withContext(Dispatchers.IO) {
        try {
            val report = JSONObject(request("GET", "/version", 1024, success = 200..200))
            parseMihomoRevision(report.opt("meta"), report.opt("version"))
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }

    internal suspend fun sharedDevices(): List<SharedDevice> = sharedDeviceSnapshot().devices

    internal suspend fun sharedDeviceSnapshot(): SharedDeviceSnapshot = withContext(Dispatchers.IO) {
        LanShareTopology.readSnapshot(JSONObject(request("GET", "/connections/share", MAX_RESPONSE_BYTES)))
    }

    /** Local socket only; a version response proves controller liveness, not internet access. */
    internal suspend fun controllerReady(): Boolean = withContext(Dispatchers.IO) {
        controllerAction("GET", "/version")
    }

    internal suspend fun flushDnsCache(): Boolean = withContext(Dispatchers.IO) {
        controllerAction("POST", "/cache/dns/flush")
    }

    internal suspend fun resetAdaptiveDns() = withContext(Dispatchers.IO) {
        closePath("/dns/weave-quality")
    }

    internal suspend fun suspendTrustedSharing(): Boolean = withContext(Dispatchers.IO) {
        closePath("/connections/share-trusted")
    }

    internal suspend fun resumeTrustedSharing(): Boolean = withContext(Dispatchers.IO) {
        controllerAction("POST", "/connections/share-trusted")
    }

    /** The core takes over [descriptor], which is a number in this process, so only `:vpn` can call this. */
    internal suspend fun attachHotspot(
        name: String, descriptor: Int, inet4: String, inet6: String?, mtu: Int, limit: Long, fresh: Boolean,
    ) = withContext(Dispatchers.IO) {
        val options = JSONObject().put("name", name).put("fd", descriptor).put("inet4", inet4).put("mtu", mtu)
            .put("limit", limit).put("fresh", fresh)
        inet6?.let { options.put("inet6", it) }
        request("POST", HOTSPOT, 16 * 1024, body = options.toString())
    }

    internal suspend fun limitHotspot(limit: Long) = withContext(Dispatchers.IO) {
        request("PATCH", HOTSPOT, 16 * 1024, body = JSONObject().put("limit", limit).toString())
    }

    /** All interfaces, or only [name]. */
    internal suspend fun detachHotspot(name: String? = null): Boolean = withContext(Dispatchers.IO) {
        controllerAction("DELETE", if (name == null) HOTSPOT else "$HOTSPOT?name=$name")
    }

    /** Bytes sent and received by all hotspot devices together. */
    internal suspend fun hotspotTraffic(): Pair<Long, Long> = withContext(Dispatchers.IO) {
        JSONObject(request("GET", HOTSPOT, 16 * 1024)).let { it.getLong("upload") to it.getLong("download") }
    }

    internal suspend fun revokeSharedGrant(user: String): Boolean = withContext(Dispatchers.IO) {
        require(LanShareGrantStore.USER.matches(user))
        closePath("/connections/share/$user")
    }

    internal suspend fun disconnectSharedDevice(key: SharedDeviceKey, expectedRevision: Long? = null): Boolean =
        withContext(Dispatchers.IO) {
            fun current(): Boolean = expectedRevision == null ||
                io.weave.client.core.vpn.VpnRuntimeState.acceptsEvidence(expectedRevision)
            if (!current()) return@withContext false
            val snapshot = sharedDeviceSnapshot()
            if (!current()) return@withContext false
            closeSharedDeviceInSnapshot(snapshot, key) { ids ->
                closeSharedConnections(ids) { id -> current() && close(id) } && current()
            }
        }

    internal data class DnsAttempt(
        val endpoint: String,
        val transport: String,
        val elapsedMs: Long?,
        val outcome: String,
        val selected: Boolean,
    )

    internal data class DnsPath(
        val elapsedMs: Long,
        val answered: Boolean,
        val attempts: List<DnsAttempt>,
    )

    internal suspend fun probeActiveDns(ipv6Only: Boolean): DnsPath = withContext(Dispatchers.IO) {
        val result = JSONObject(request("GET", "/dns/weave-path?ipv6=$ipv6Only", 32 * 1024, timeoutMillis = 5_000))
        val rows = result.optJSONArray("attempts")
        val attempts = (0 until minOf(16, rows?.length() ?: 0)).mapNotNull { index ->
            val row = rows?.optJSONObject(index) ?: return@mapNotNull null
            DnsAttempt(
                endpoint = row.optString("endpoint").take(240),
                transport = row.optString("transport").take(12),
                elapsedMs = row.optLong("elapsedMs").takeIf { it > 0 },
                outcome = row.optString("outcome"),
                selected = row.optBoolean("selected"),
            )
        }
        DnsPath(result.getLong("elapsedMs"), result.getBoolean("answered"), attempts)
    }

    internal suspend fun probeDoQ(endpoint: String, ipv6Only: Boolean): Long? = withContext(Dispatchers.IO) {
        require(endpoint.length in 1..1024)
        val encoded = URLEncoder.encode(endpoint, Charsets.UTF_8.name())
        val result = JSONObject(request(
            "GET", "/dns/weave-doq?ipv6=$ipv6Only&endpoint=$encoded", 4 * 1024, timeoutMillis = 5_000,
        ))
        result.getLong("elapsedMs").takeIf { result.getBoolean("answered") }
    }

    internal data class PathProbe(val roundTripMs: Long?, val udpAdvertised: Boolean?)

    internal suspend fun probeProxy(alias: String): PathProbe? = withContext(Dispatchers.IO) {
        val path = "/proxies/" + encodeSegment(alias, 128)
        probeProxyPath(path, "$path/delay")
    }

    internal suspend fun activeProxyMember(alias: String): String? = withContext(Dispatchers.IO) {
        proxyMetadata("/proxies/" + encodeSegment(alias, 128))?.optString("now")?.takeIf(String::isNotBlank)
    }

    internal suspend fun repairChainIngress(alias: String): Boolean = withContext(Dispatchers.IO) {
        val path = "/group/" + encodeSegment(alias, 128)
        val url = URLEncoder.encode("http://www.gstatic.com/generate_204", Charsets.UTF_8.name())
        try {
            JSONObject(request("GET", "$path/delay?url=$url&timeout=5000&expected=204", 32 * 1024, timeoutMillis = 6_000))
                .length() > 0
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    internal suspend fun probeProviderProxy(provider: String, member: String): PathProbe? = withContext(Dispatchers.IO) {
        val path = "/providers/proxies/" + encodeSegment(provider, 128) + "/" + encodeSegment(member, 512)
        probeProxyPath(path, "$path/healthcheck")
    }

    internal suspend fun checkScenario(provider: String, member: String, service: String?): PathProbe? =
        withContext(Dispatchers.IO) {
            val path = "/providers/proxies/" + encodeSegment(provider, 128) + "/" + encodeSegment(member, 512)
            if (service == null) return@withContext proxyMetadata(path)?.let { PathProbe(null, it.opt("udp") as? Boolean) }
            val endpoint = CommonEndpointProbe.COMMON_ENDPOINTS.single { it.id == service }
            require(service == "gpt" || service == "claude" || endpoint.kind == CommonEndpointKind.UNLOCK_ENTRY)
            probeProxyPath(path, "$path/healthcheck", endpoint.url, 200)
        }

    private fun encodeSegment(value: String, limit: Int): String {
        require(value.length in 1..limit && value.none(Char::isISOControl))
        return URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
    }

    private suspend fun proxyMetadata(path: String): JSONObject? = try {
        JSONObject(request("GET", path, 256 * 1024))
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    }

    private suspend fun probeProxyPath(
        proxy: String, check: String, address: String = "https://www.gstatic.com/generate_204", expected: Int = 204,
    ): PathProbe? {
        val metadata = proxyMetadata(proxy) ?: return null
        val start = SystemClock.elapsedRealtime()
        val delay = try {
            val url = URLEncoder.encode(address, Charsets.UTF_8.name())
            val reply = JSONObject(
                request("GET", "$check?url=$url&timeout=5000&expected=$expected", 32 * 1024, timeoutMillis = 6_000),
            )
            (SystemClock.elapsedRealtime() - start).coerceAtLeast(1).takeIf { reply.optInt("delay") > 0 }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        return PathProbe(delay, metadata.opt("udp") as? Boolean)
    }

    internal suspend fun networkRecord(): NetworkRecord = withContext(Dispatchers.IO) {
        NetworkRecord.parse(JSONObject(request("GET", "/connections/weave-record", MAX_RESPONSE_BYTES)))
    }

    internal suspend fun startRecording(): Boolean = withContext(Dispatchers.IO) {
        controllerAction("POST", "/connections/weave-record")
    }

    /** Ends recording and forgets every row. */
    internal suspend fun stopRecording(): Boolean = withContext(Dispatchers.IO) {
        closePath("/connections/weave-record")
    }

    internal suspend fun captureStatus(): PacketCapture = capture("GET", "")

    internal suspend fun startCapture(uid: Int, bytes: Long, seconds: Int): PacketCapture =
        capture("POST", "?uid=$uid&bytes=$bytes&seconds=$seconds")

    internal suspend fun stopCapture(): PacketCapture = capture("DELETE", "")

    private suspend fun capture(method: String, query: String): PacketCapture = withContext(Dispatchers.IO) {
        PacketCapture.parse(JSONObject(request(method, "/connections/weave-capture$query", 16 * 1024)))
    }

    internal suspend fun ruleUsage(): RuleUsage = withContext(Dispatchers.IO) {
        RuleUsage.parse(JSONObject(request("GET", "/rules/weave-usage", MAX_RESPONSE_BYTES)))
    }

    /** Runs over the live rules and nodes, so it contacts the target and, for a proxy, gstatic.com. */
    internal suspend fun diagnose(target: DiagnosisTarget, uid: Int, packageName: String): ConnectionDiagnosis =
        withContext(Dispatchers.IO) {
            fun encode(value: String) = URLEncoder.encode(value, Charsets.UTF_8.name())
            val path = "/connections/weave-diagnose?host=${encode(target.host)}&port=${target.port}" +
                "&uid=${uid.coerceAtLeast(0)}&process=${encode(packageName.take(255))}"
            val reply = JSONObject(request("GET", path, 32 * 1024, timeoutMillis = 20_000))
            ConnectionDiagnosis.parse(reply, DiagnosticNetwork.physicalValidated(context))
        }

    internal suspend fun measureLatency(line: MeasureLine, target: DiagnosisTarget, samples: Int): LatencyReport {
        val path = if (target.host == MeasureEndpoints.LATENCY_HOST) "/generate_204" else "/"
        return LatencyReport.parse(measure("latency", line, "host" to target.host, "port" to target.port.toString(),
            "path" to path, "samples" to samples.toString()))
    }

    internal suspend fun measureSpeed(line: MeasureLine, url: String, upload: Boolean, bytes: Long): SpeedReport =
        SpeedReport.parse(measure("speed", line, "url" to url, "upload" to upload.toString(), "bytes" to bytes.toString()))

    internal suspend fun measureUdp(line: MeasureLine, stun: List<String>, quic: String): UdpReport =
        UdpReport.parse(measure("udp", line, "stun" to stun.joinToString(","), "quic" to quic))

    internal suspend fun inspectTls(line: MeasureLine, target: DiagnosisTarget): TlsReport =
        TlsReport.parse(measure("tls", line, "host" to target.host, "port" to target.port.toString()))

    /** [node] traces to that node's own server; without one the typed host is used. */
    internal suspend fun traceRoute(node: MeasureLine?, host: String): TraceReport =
        TraceReport.parse(measure("trace", node ?: MeasureLine.RULES, "host" to host))

    internal suspend fun pathMtu(node: MeasureLine?, host: String): MtuReport =
        MtuReport.parse(measure("mtu", node ?: MeasureLine.RULES, "host" to host))

    /** The running configuration holds only the nodes its exits need. */
    internal suspend fun nodeLoaded(line: MeasureLine): Boolean = withContext(Dispatchers.IO) {
        proxyMetadata("/providers/proxies/" + encodeSegment(mihomoProviderName(line.subscriptionId), 128) + "/" +
            encodeSegment(mihomoNodePrefix(line.subscriptionId) + line.node, 512)) != null
    }

    private suspend fun measure(kind: String, line: MeasureLine, vararg query: Pair<String, String>): JSONObject =
        withContext(Dispatchers.IO) {
            val exit = when (line.kind) {
                MeasureLine.Kind.RULES -> emptyList()
                MeasureLine.Kind.DIRECT -> listOf("proxy" to "DIRECT")
                MeasureLine.Kind.NODE -> listOf("provider" to mihomoProviderName(line.subscriptionId),
                    "proxy" to mihomoNodePrefix(line.subscriptionId) + line.node)
            }
            val path = (exit + query).joinToString("&", "/connections/weave-measure/$kind?") { (name, value) ->
                "$name=" + URLEncoder.encode(value, Charsets.UTF_8.name())
            }
            val reply = JSONObject(request("GET", path, 256 * 1024, timeoutMillis = 45_000))
            FailureReason.of(reply.text("reason"))?.let { throw MeasureFailure(it) }
            reply
        }

    internal suspend fun appConnections(uid: Int): CoreConnectionsSnapshot = withContext(Dispatchers.IO) {
        require(uid > 0)
        val body = request("GET", "/connections", MAX_RESPONSE_BYTES)
        parseConnections(JSONObject(body), owner = uid, lookup = ownerLookup(all = true))
    }

    suspend fun close(id: String): Boolean = withContext(Dispatchers.IO) {
        require(ID.matches(id)) { "invalid connection id" }
        closePath("/connections/$id")
    }

    suspend fun closeAll(): Boolean = withContext(Dispatchers.IO) {
        closePath("/connections")
    }

    private suspend fun closePath(path: String): Boolean = controllerAction("DELETE", path)

    private suspend fun controllerAction(method: String, path: String): Boolean = try {
        request(method, path, 16 * 1024)
        true
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        false
    }

    /**
     * Streams core log events until cancelled. Mihomo publishes every event to controller
     * subscribers independently of the profile's (quiet) log-level, so no reload is needed.
     */
    suspend fun streamLogs(level: String, onLine: (CoreLogLine) -> Unit) {
        require(level in LEVELS) { "invalid level" }
        streamRows("/logs?level=$level&format=structured") { event ->
            parseCoreLogLine(event)?.let(onLine)
        }
    }

    /** Resident memory of the VPN process that hosts the core, once a second until cancelled. */
    suspend fun streamMemory(onBytes: (Long) -> Unit) = streamRows("/memory") { row ->
        // The first row is a placeholder that is always zero.
        row.optLong("inuse").takeIf { it > 0 }?.let(onBytes)
    }

    private suspend fun streamRows(path: String, onRow: (JSONObject) -> Unit) {
        withContext(Dispatchers.IO) {
            suspendCancellableCoroutine { continuation ->
                val socket = LocalSocket()
                val closeLock = Any()
                var cancelled = false
                var connected = false
                continuation.invokeOnCancellation {
                    val shouldClose = synchronized(closeLock) {
                        cancelled = true
                        connected
                    }
                    if (shouldClose) closeControllerSocket(socket)
                }
                if (!continuation.isActive) return@suspendCancellableCoroutine
                val result = runCatching {
                    connectControllerSocket(socket, context, 3_000)
                    val abortAfterConnect = synchronized(closeLock) {
                        connected = true
                        cancelled
                    }
                    if (abortAfterConnect) {
                        closeControllerSocket(socket)
                        return@runCatching
                    }
                    socket.outputStream.write(
                        "GET $path HTTP/1.0\r\nHost: localhost\r\n\r\n".toByteArray(Charsets.US_ASCII),
                    )
                    socket.outputStream.flush()
                    val reader = socket.inputStream.reader(Charsets.UTF_8)
                    val logLines = BoundedLogLineReader(reader, MAX_LOG_LINE)
                    // The core sends its headers together with the first row, so a quiet log looks unanswered.
                    socket.soTimeout = 0
                    logLines.readHttpHeaders()
                    while (continuation.isActive) {
                        val line = logLines.readLine() ?: break
                        if (line.isEmpty()) continue
                        onRow(runCatching { JSONObject(line) }.getOrNull() ?: continue)
                    }
                }
                closeControllerSocket(socket)
                if (continuation.isActive) {
                    continuation.resumeWith(result.map { })
                }
            }
        }
    }

    private suspend fun request(method: String, path: String, limit: Int, timeoutMillis: Int = 3_000, success: IntRange = 200..299,
        body: String = ""): String =
        suspendCancellableCoroutine { continuation ->
            val socket = LocalSocket()
            val closeLock = Any()
            var cancelled = false
            var connected = false
            continuation.invokeOnCancellation {
                val shouldClose = synchronized(closeLock) {
                    cancelled = true
                    connected
                }
                if (shouldClose) closeControllerSocket(socket)
            }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            val result = runCatching {
                try {
                    connectControllerSocket(socket, context, timeoutMillis)
                    val abortAfterConnect = synchronized(closeLock) {
                        connected = true
                        cancelled
                    }
                    if (abortAfterConnect) throw CancellationException("CoreApi request cancelled")
                    val payload = body.toByteArray()
                    val length = if (payload.isEmpty()) "" else "Content-Length: ${payload.size}\r\n"
                    socket.outputStream.write(
                        "$method $path HTTP/1.0\r\nHost: localhost\r\n${length}Connection: close\r\n\r\n".toByteArray(Charsets.US_ASCII) + payload,
                    )
                    socket.outputStream.flush()
                    readControllerResponse(socket.inputStream, limit, success)
                } finally {
                    closeControllerSocket(socket)
                }
            }
            if (continuation.isActive) {
                continuation.resumeWith(result)
            }
        }

    companion object {
        private const val HOTSPOT = "/connections/weave-hotspot"
        private const val MAX_RESPONSE_BYTES = 4 * 1024 * 1024
        private const val MAX_LOG_LINE = 8 * 1024
        internal val ID = Regex("[A-Za-z0-9-]{1,64}")
        val LEVELS = listOf("debug", "info", "warning", "error")

        internal fun parseConnections(
            json: JSONObject, liveTable: Boolean = false, owner: Int? = null, lookup: OwnerLookup? = null,
        ): CoreConnectionsSnapshot {
            val array = json.optJSONArray("connections")
            // The one-shot app action must include matching rows beyond the live display window.
            val limit = when {
                owner != null -> array?.length() ?: 0
                liveTable -> 4096
                else -> MAX_CONNECTIONS
            }
            // A display may deduplicate first-wins. An app-specific DELETE must not
            // accept an ID for which a second row names another owner or endpoint.
            // Exact positive-owner duplicates of the same lifetime/socket remain one row.
            val conflicting = HashSet<String>()
            val occurrenceCounts = HashMap<String, Int>()
            if (owner != null && array != null) {
                val identities = HashMap<String, CloseIdentity>()
                for (index in 0 until array.length()) {
                    val value = array.optJSONObject(index) ?: continue
                    val id = value.text("id")
                    if (!isConnectionId(id)) continue
                    val metadata = value.optJSONObject("metadata")
                    val strictUid = actionUid(metadata?.opt("uid"))
                    if (strictUid == null) conflicting += id
                    val identity = CloseIdentity(
                        value.text("start"), strictUid ?: -1,
                        metadata?.text("type").orEmpty(), metadata?.text("dnsMode").orEmpty(),
                        metadata?.text("network").orEmpty(), metadata?.text("sourceIP").orEmpty(),
                        metadata?.optString("sourcePort").orEmpty(), metadata?.text("host").orEmpty(),
                        metadata?.text("destinationIP").orEmpty(), metadata?.optString("destinationPort").orEmpty(),
                    )
                    occurrenceCounts[id] = (occurrenceCounts[id] ?: 0) + 1
                    val previous = identities.putIfAbsent(id, identity)
                    if (previous != null && (identity.uid <= 0 || identity.start.isBlank() || previous != identity)) {
                        conflicting += id
                    }
                }
            }
            val seen = HashSet<String>()
            val connections = (0 until minOf(array?.length() ?: 0, limit)).mapNotNull { index ->
                val value = array?.optJSONObject(index) ?: return@mapNotNull null
                val id = value.text("id")
                if (!isConnectionId(id) || id in conflicting || !seen.add(id)) return@mapNotNull null
                val metadata = value.optJSONObject("metadata")
                val start = value.text("start")
                val reported = if (owner == null) metadata?.optInt("uid", -1) ?: -1
                    else actionUid(metadata?.opt("uid")) ?: return@mapNotNull null
                val uid = if (reported <= 0 && metadata != null && lookup != null) lookup(id, start, metadata, array) else reported
                if (owner != null && uid != owner) return@mapNotNull null
                val chains = value.optJSONArray("chains")
                val rule = value.text("rule")
                val host = metadata?.text("host")?.ifBlank { metadata.text("destinationIP") }.orEmpty()
                val port = when (val raw = metadata?.opt("destinationPort")) {
                    is String -> raw
                    is Number -> raw.toString()
                    else -> ""
                }
                CoreConnection(
                    id = id,
                    uid = uid,
                    process = metadata?.text("process").orEmpty().take(120),
                    network = metadata?.text("network").orEmpty().take(16),
                    destination = (if (port.isBlank() || host.isBlank()) host else ConnectionEndpoint.withPort(host, port)).take(260),
                    rule = connectionRuleLabel(rule, value.text("rulePayload")),
                    chain = chains.summary(),
                    uploadBytes = value.optLong("upload").coerceAtLeast(0),
                    downloadBytes = value.optLong("download").coerceAtLeast(0),
                    startedAt = start.take(40),
                    hasMeasuredCounters = isNonNegativeLong(value.opt("upload")) && isNonNegativeLong(value.opt("download")),
                    observedTerminal = (chains?.opt(0) as? String)?.takeIf { it.length in 1..256 },
                    observedRule = rule.take(40),
                )
            }
            return CoreConnectionsSnapshot(connections, json.optLong("uploadTotal").coerceAtLeast(0),
                json.optLong("downloadTotal").coerceAtLeast(0),
                ((array?.length() ?: 0) - limit).coerceAtLeast(0) + conflicting.sumOf { occurrenceCounts[it] ?: 0 })
        }

        // Android JSONObject.optInt also coerces strings and fractions. A destructive
        // action must never turn malformed evidence into a positive app UID.
        private fun actionUid(raw: Any?): Int? = when (raw) {
            null, JSONObject.NULL -> -1
            is Int -> raw.takeIf { it > 0 } ?: -1
            is Long -> if (raw in Int.MIN_VALUE.toLong()..Int.MAX_VALUE.toLong()) {
                raw.toInt().takeIf { it > 0 } ?: -1
            } else null
            else -> null
        }

        private data class CloseIdentity(
            val start: String, val uid: Int, val type: String, val mode: String, val network: String,
            val source: String, val sourcePort: String, val host: String, val destination: String, val destinationPort: String,
        )

        /** Same as [ID] matching the whole id, without running a regex for every row of every poll. */
        internal fun isConnectionId(id: String): Boolean {
            if (id.length !in 1..64) return false
            for (c in id) {
                if (c !in 'A'..'Z' && c !in 'a'..'z' && c !in '0'..'9' && c != '-') return false
            }
            return true
        }

        private fun isNonNegativeLong(value: Any?): Boolean = when (value) {
            is Int -> value >= 0
            is Long -> value >= 0L
            else -> false
        }

        private const val MAX_CONNECTIONS = 500
    }
}

internal fun connectControllerSocket(socket: LocalSocket, context: Context, timeoutMillis: Int) {
    socket.connect(LocalSocketAddress(PrivateCoreConnections.socketPath(context), LocalSocketAddress.Namespace.FILESYSTEM))
    socket.soTimeout = timeoutMillis
}

/** Wakes a thread blocked in AF_UNIX recvmsg on Android before releasing the fd. */
internal fun closeControllerSocket(socket: LocalSocket) {
    runCatching { socket.shutdownInput() }
    runCatching { socket.shutdownOutput() }
    runCatching { socket.close() }
}

internal fun readControllerResponse(input: InputStream, limit: Int, success: IntRange = 200..299): String =
    BoundedCoreResponse.readControllerBody(input, limit, success.first, success.last)

internal fun JSONObject.text(key: String): String = (opt(key) as? String).orEmpty()

internal fun org.json.JSONArray?.summary(): List<String> {
    if (this == null) return emptyList()
    return (0 until minOf(length(), 12)).mapNotNull { index ->
        (opt(index) as? String)?.take(160)?.takeIf(String::isNotBlank)
    }
}

/** Masks IP addresses in log text for sharing; hostnames stay so rules can be debugged. */
object LogRedactor {
    private val IPV4 = Regex("""\b(\d{1,3})\.(\d{1,3})\.\d{1,3}\.\d{1,3}\b""")
    // Includes compressed forms ("2001:db8::1"); a timestamp glued to a letter is not matched.
    private val IPV6 = Regex("""(?<![\w:])(?=[0-9a-fA-F:]*[0-9a-fA-F])(?:[0-9a-fA-F]{0,4}:){2,7}[0-9a-fA-F]{0,4}(?![\w:])""")
    private val URL_QUERY = Regex("""(?i)(https?://[^\s?#]+)[?#]\S*""")
    private val CREDENTIAL = Regex("""(?i)(password|passwd|token|uuid|secret|key)=\S+""")

    private val URL_USER_INFO = Regex("""(?i)(https?://)[^\s/@?#]+@""")
    private val AUTHORIZATION = Regex("""(?i)(authorization\s*:\s*(?:bearer|basic)\s+)\S+""")

    fun redact(value: String): String {
        // Earlier replacements never introduce a marker absent from the original row.
        // Keep the replacement order: URL userinfo/query before credentials, then IPs.
        // Each regex runs only when a necessary condition for a match holds in the original row;
        // replacements only shorten or mask text, so they never create a new match.
        val colon = ':' in value
        val equals = '=' in value
        // The case-insensitive keywords are ASCII. Platform regex case folding can also map a
        // few non-ASCII letters (Kelvin sign, long s) onto them, so such rows keep the regex.
        val asciiOnly = isAscii(value)
        var redacted = value
        if (colon) {
            if ("//" in value) {
                if ('@' in value) redacted = redacted.replace(URL_USER_INFO, "$1")
                if ('?' in value || '#' in value) redacted = redacted.replace(URL_QUERY, "$1?…")
            }
            if (!asciiOnly || value.contains("authorization", ignoreCase = true)) {
                redacted = redacted.replace(AUTHORIZATION, "$1[redacted]")
            }
        }
        if (equals && (!asciiOnly || hasCredentialKey(value))) redacted = redacted.replace(CREDENTIAL, "$1=[redacted]")
        if (hasDigitDotDigit(value)) redacted = redacted.replace(IPV4, "$1.$2.x.x")
        if (colon && hasHexGroupBetweenColons(value)) redacted = redacted.replace(IPV6, "[ipv6]")
        return redacted
    }

    private val CREDENTIAL_KEYS = arrayOf("password", "passwd", "token", "uuid", "secret", "key")

    private fun isAscii(value: String): Boolean {
        for (index in value.indices) if (value[index].code > 0x7F) return false
        return true
    }

    /** Some '=' directly follows one of the credential keys, ignoring ASCII case. */
    private fun hasCredentialKey(value: String): Boolean {
        var equals = value.indexOf('=')
        while (equals >= 0) {
            for (key in CREDENTIAL_KEYS) {
                val start = equals - key.length
                if (start >= 0 && value.regionMatches(start, key, 0, key.length, ignoreCase = true)) return true
            }
            equals = value.indexOf('=', equals + 1)
        }
        return false
    }

    /** An IPv4 match needs a digit on both sides of some '.'; regex digits include all Nd digits. */
    private fun hasDigitDotDigit(value: String): Boolean {
        var dot = value.indexOf('.', 1)
        while (dot in 1 until value.length - 1) {
            if (Character.isDigit(value[dot - 1]) && Character.isDigit(value[dot + 1])) return true
            dot = value.indexOf('.', dot + 1)
        }
        return false
    }

    /** An IPv6 match needs ':' followed by at most four hex digits and another ':'. */
    private fun hasHexGroupBetweenColons(value: String): Boolean {
        var colon = value.indexOf(':')
        while (colon >= 0) {
            var next = colon + 1
            while (next < value.length && next - colon <= 5 && isHex(value[next])) next++
            if (next < value.length && next - colon <= 5 && value[next] == ':') return true
            colon = value.indexOf(':', colon + 1)
        }
        return false
    }

    private fun isHex(c: Char): Boolean = c in '0'..'9' || c in 'a'..'f' || c in 'A'..'F'
}
