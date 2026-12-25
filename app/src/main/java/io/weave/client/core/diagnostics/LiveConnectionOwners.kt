package io.weave.client.core.diagnostics

import androidx.annotation.RequiresApi
import java.net.InetSocketAddress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ensureActive
import org.json.JSONObject
import kotlin.coroutines.CoroutineContext

/** One foreground session. Never key by local port, which another app can reuse. */
internal class ConnectionOwnerCache {
    private data class Entry(val start: String, val uid: Int)
    private val entries = LinkedHashMap<String, Entry>(128, 0.75f, true)
    @Volatile private var active = true

    // Only IO readers take this lock. An app-close read can overlap a display refresh.
    @Synchronized
    fun resolve(id: String, start: String, lookup: () -> Int?): Int {
        if (!active) return 0
        entries[id]?.takeIf { it.start == start }?.let { return it.uid }
        if (ConnectionStartTime.parse(start) == null) return 0
        val uid = lookup()?.coerceAtLeast(0) ?: return 0 // null defers work to a later frame
        if (!active) return 0
        if (entries.size >= 8192) entries.remove(entries.keys.first())
        entries[id] = Entry(start, uid)
        return uid
    }

    fun stop() { active = false }
}

internal typealias OwnerLookup = (String, String, JSONObject) -> Int

/** Only original TUN endpoints can be submitted to Android. A resolved IP is not a fake IP. */
@RequiresApi(29)
internal fun ConnectionOwnerCache.reader(
    context: CoroutineContext, all: Boolean,
    query: (Int, InetSocketAddress, InetSocketAddress) -> Int,
): OwnerLookup {
    var remaining = if (all) Int.MAX_VALUE else 128
    return { id, start, data ->
        context.ensureActive()
        resolve(id, start) {
            if (data.text("type") != "Tun") return@resolve 0
            when (data.text("dnsMode")) {
                // Sniffing can reset dnsMode after a fake-IP mapping. A literal retains no host.
                "normal" -> if (data.text("host").isNotEmpty()) return@resolve 0
                "redir-host" -> Unit
                else -> return@resolve 0
            }
            if (remaining == 0) return@resolve null
            PrivateCoreConnections.socketOwner(data) { protocol, source, destination ->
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
