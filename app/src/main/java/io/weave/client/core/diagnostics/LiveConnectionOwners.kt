package io.weave.client.core.diagnostics

import androidx.annotation.RequiresApi
import java.net.InetSocketAddress
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject
import kotlin.coroutines.CoroutineContext

internal data class OwnerSocketIdentity(
    val mode: String, val network: String, val source: String, val sourcePort: String,
    val host: String, val destination: String, val destinationPort: String,
)

/** One foreground session. Never key by local port, which another app can reuse. */
internal class ConnectionOwnerCache(val revision: Long = -1L) {
    private data class Entry(val start: String, val endpoint: OwnerSocketIdentity?, val uid: Int)
    private class Session {
        val entries = LinkedHashMap<String, Entry>(128, 0.75f, true)
        @Volatile var requested = false
        @Volatile var answers: RecordedFakeIps? = null
    }

    private val loading = Mutex()
    @Volatile private var session: Session? = Session()

    // Merely mark the first frame. The next read can consult the private controller once.
    fun requestAnswers() { session?.requested = true }
    val needsAnswers get() = session?.let { it.requested && it.answers == null } == true
    val answers get() = session?.answers

    suspend fun loadAnswers(read: suspend () -> NetworkRecord) {
        loading.withLock {
            val current = session ?: return
            if (current.requested && current.answers == null) current.answers = RecordedFakeIps(read())
        }
    }

    // Only IO readers take this lock. An app-close read can overlap a display refresh.
    @Synchronized
    fun resolve(id: String, start: String, endpoint: OwnerSocketIdentity? = null, lookup: (Instant) -> Int?): Int {
        val current = session ?: return 0
        val entries = current.entries
        entries[id]?.takeIf { it.start == start && it.endpoint == endpoint }?.let { return it.uid }
        val started = ConnectionStartTime.parse(start) ?: return 0
        val uid = lookup(started)?.coerceAtLeast(0) ?: return 0 // null defers work to a later frame
        if (session !== current) return 0
        if (entries.size >= 8192 && id !in entries) entries.remove(entries.keys.first())
        entries[id] = Entry(start, endpoint, uid)
        return uid
    }

    fun stop() { session = null }
}

internal typealias OwnerLookup = (String, String, JSONObject, JSONArray) -> Int

// When the same socket appears twice during turnover, Android cannot tell the two IDs apart.
private data class FakeEndpoint(
    val network: String, val source: String, val sourcePort: Int, val host: String, val destinationPort: Int,
)

private fun JSONObject.fakeEndpoint() = FakeEndpoint(
    text("network"), text("sourceIP"), optInt("sourcePort"), text("host").lowercase(), optInt("destinationPort"),
)

private fun ambiguousEndpoints(rows: JSONArray, context: CoroutineContext): Set<FakeEndpoint> {
    val seen = HashSet<FakeEndpoint>()
    val duplicates = HashSet<FakeEndpoint>()
    for (index in 0 until rows.length()) {
        if (index % 128 == 0) context.ensureActive()
        val data = rows.optJSONObject(index)?.optJSONObject("metadata") ?: continue
        if (data.text("type") != "Tun" || data.text("dnsMode") != "fake-ip") continue
        val endpoint = data.fakeEndpoint()
        if (!seen.add(endpoint)) duplicates.add(endpoint)
    }
    return duplicates
}

internal class FakeOwnerBudget(private val nanos: () -> Long = System::nanoTime) {
    private val started = nanos()
    private var remaining = 32
    fun acquire(): Boolean {
        if (remaining == 0 || nanos() - started >= 60_000_000L) return false
        remaining--
        return true
    }
}

/** Only original TUN endpoints can be submitted to Android. A resolved IP is not a fake IP. */
@RequiresApi(29)
internal fun ConnectionOwnerCache.reader(
    context: CoroutineContext, all: Boolean,
    currentVpn: () -> Boolean = { false },
    budget: FakeOwnerBudget = FakeOwnerBudget(),
    query: (Int, InetSocketAddress, InetSocketAddress) -> Int,
): OwnerLookup {
    var remaining = if (all) Int.MAX_VALUE else 128
    var ambiguous: Set<FakeEndpoint>? = null
    return lookup@{ id, start, data, rows ->
        context.ensureActive()
        if (data.text("type") != "Tun") return@lookup 0
        val mode = data.text("dnsMode")
        when (mode) {
            "fake-ip" -> {
                if (data.text("host").isBlank()) return@lookup 0
                if (answers == null) requestAnswers()
                if (answers?.isEmpty != false || !currentVpn()) return@lookup 0
                val conflicts = ambiguous ?: ambiguousEndpoints(rows, context).also { ambiguous = it }
                if (data.fakeEndpoint() in conflicts) return@lookup 0
            }
            "normal" -> if (data.text("host").isNotEmpty()) return@lookup 0
            "redir-host" -> Unit
            else -> return@lookup 0
        }
        val endpoint = OwnerSocketIdentity(mode, data.text("network"), data.text("sourceIP"),
            data.optString("sourcePort"), data.text("host"), data.text("destinationIP"), data.optString("destinationPort"))
        resolve(id, start, endpoint) { started ->
            if (remaining == 0) return@resolve null
            val fakeIp = when (mode) {
                "fake-ip" -> {
                    val ip = answers?.destination(data.text("host"), data.text("sourceIP"), started) ?: return@resolve 0
                    if (!budget.acquire() || !currentVpn()) return@resolve null
                    ip
                }
                // Sniffing can reset dnsMode after a fake-IP mapping. A literal retains no host.
                "normal" -> if (data.text("host").isEmpty()) null else return@resolve 0
                "redir-host" -> null
                else -> return@resolve 0
            }
            PrivateCoreConnections.socketOwner(data, fakeIp) { protocol, source, destination ->
                remaining--
                try {
                    query(protocol, source, destination)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: RuntimeException) {
                    0 // VPN revoked or the system service is no longer available.
                }
            }
        }
    }
}
