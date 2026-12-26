package io.weave.client.core.diagnostics

import android.content.Context
import android.net.ConnectivityManager
import android.net.InetAddresses
import android.net.LocalSocket
import android.system.Os
import io.weave.client.routing.LocalRouteRuleValidator
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URLEncoder
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject

/** Unix socket inside an explicitly 0700 app-private directory; never a TCP control port. */
object PrivateCoreConnections {
    fun socketPath(context: Context): String {
        val directory = File(context.cacheDir, "core-observation")
        check(directory.isDirectory || directory.mkdirs())
        Os.chmod(directory.absolutePath, 448) // 0700; core creates the socket itself with 0666.
        return File(directory, "api.sock").absolutePath
    }

    data class Entry(val app: String, val protocol: String, val rule: String, val chain: List<String>)

    /** One explicit local snapshot. Never retain destination, rule payload, source IP or hostname. */
    fun read(context: Context): List<Entry> {
        val connections = request(context, "/connections", 1024 * 1024).optJSONArray("connections")
            ?: return emptyList()
        return (0 until minOf(connections.length(), 40)).mapNotNull { index ->
            val value = connections.optJSONObject(index) ?: return@mapNotNull null
            val metadata = value.optJSONObject("metadata")
            val uid = metadata?.optInt("uid", -1) ?: -1
            val app = if (uid > 0) metadata?.text("process").orEmpty().ifBlank { "UID $uid" } else ""
            Entry(app.take(120),
                metadata?.text("network").orEmpty().take(16), value.text("rule").take(80),
                value.optJSONArray("chains").summary())
        }
    }

    /** Binding a socket to the TUN alone does not rule out a DIRECT routing rule.
     * Verify this TCP flow before writing a subscription URL. Do not retain the snapshot. */
    internal fun usesProxy(context: Context, socket: java.net.Socket): Boolean {
        val rows = request(context, "/connections", 1024 * 1024).optJSONArray("connections") ?: return false
        return proxyFlow(rows, socket.localPort, socket.inetAddress, socket.port)
    }

    internal fun proxyFlow(rows: JSONArray, sourcePort: Int, destination: InetAddress, port: Int): Boolean {
        var matched = false
        for (index in 0 until rows.length()) {
            val row = rows.optJSONObject(index) ?: continue
            val data = row.optJSONObject("metadata") ?: continue
            if (data.text("type") != "Tun" || data.text("network") != "tcp" ||
                data.optInt("sourcePort") != sourcePort || data.optInt("destinationPort") != port) continue
            val ip = data.text("destinationIP")
            val address = numericControllerAddress(ip) ?: return false
            if (address != destination) continue
            val exit = row.optJSONArray("chains")?.opt(0) as? String ?: return false
            // Only provider and chain exits emitted by MihomoConfigAssembler are eligible.
            if (matched || !(exit.startsWith("weave:") || exit.startsWith("chain:"))) return false
            matched = true
        }
        return matched
    }

    /** The native UID callback is conditional on rule evaluation. For unattributed TUN
     * sockets ask Android directly, without enabling process discovery for all traffic. */
    @androidx.annotation.RequiresApi(29)
    internal fun sampleTrace(context: Context, from: Instant, until: Instant): List<AppConnectionTrace.Entry> {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val rows = request(context, "/connections", 1024 * 1024).optJSONArray("connections") ?: return emptyList()
        return traceEntries(rows, from, until) { protocol, source, target ->
            manager.getConnectionOwnerUid(protocol, source, target)
        }
    }

    @androidx.annotation.RequiresApi(29)
    internal fun traceEntries(
        rows: JSONArray,
        from: Instant,
        until: Instant,
        owner: (Int, InetSocketAddress, InetSocketAddress) -> Int,
    ): List<AppConnectionTrace.Entry> = buildList {
        var lookups = 0
        for (index in 0 until rows.length()) {
            if (lookups == AppConnectionTrace.CAPACITY) break
            val row = rows.optJSONObject(index) ?: continue
            val data = row.optJSONObject("metadata") ?: continue
            if (data.text("type") != "Tun" || data.optInt("uid", 0) > 0) continue
            val start = ConnectionStartTime.parse(row.text("start")) ?: continue
            if (start < from || start >= until) continue
            socketOwner(data) { protocol, source, destination ->
                lookups++
                val uid = owner(protocol, source, destination)
                if (uid > 0) add(AppConnectionTrace.Entry(uid, protocol, destination.port, start.toEpochMilli()))
                uid
            }
        }
        sortBy { it.atMillis }
    }

    @androidx.annotation.RequiresApi(29)
    internal fun socketOwner(
        data: JSONObject, fakeIp: String? = null, owner: (Int, InetSocketAddress, InetSocketAddress) -> Int,
    ): Int {
        val protocol = when (data.text("network")) {
            "tcp" -> 6
            "udp" -> 17
            else -> return 0
        }
        val source = data.socket("sourceIP", "sourcePort") ?: return 0
        val destination = data.socket("destinationIP", "destinationPort", fakeIp) ?: return 0
        if (source.address.isAnyLocalAddress || destination.address.isAnyLocalAddress) return 0
        return owner(protocol, source, destination)
    }

    @androidx.annotation.RequiresApi(29)
    private fun JSONObject.socket(addressKey: String, portKey: String, original: String? = null): InetSocketAddress? {
        val host = original ?: text(addressKey)
        val port = optString(portKey).toIntOrNull() ?: return null
        if (port !in 1..65535 || !InetAddresses.isNumericAddress(host)) return null
        return InetSocketAddress(InetAddresses.parseNumericAddress(host), port)
    }

    /** The core's query API returns upstream addresses, not the DNS server's fake-IP mapping. */
    fun resolve(context: Context, hostname: String): Array<InetAddress> {
        val host = URLEncoder.encode(hostname, Charsets.UTF_8.name())
        fun queryFamily(type: String, code: Int): List<InetAddress> = runCatching {
            val reply = request(context, "/dns/query?name=$host&type=$type", 65_536)
            check(reply.getInt("Status") == 0) { "Core DNS query failed" }
            val records = reply.optJSONArray("Answer") ?: return@runCatching emptyList()
            check(records.length() <= 64) { "Too many core DNS answers" }
            (0 until records.length()).mapNotNull { index ->
                val record = records.getJSONObject(index)
                if (record.getInt("type") != code) return@mapNotNull null
                val literal = record.getString("data")
                check((code == 1) == (':' !in literal)) { "Invalid core DNS address family" }
                checkNotNull(numericControllerAddress(literal)) { "Invalid core DNS address" }
            }
        }.getOrDefault(emptyList())
        // Run AAAA lookup in parallel with A lookup so dual-stack resolution finishes in ~1 RTT.
        val aaaaResult = java.util.concurrent.atomic.AtomicReference<List<InetAddress>>(emptyList())
        val aaaaThread = Thread({ aaaaResult.set(queryFamily("AAAA", 28)) }, "Weave core DNS AAAA").apply {
            isDaemon = true
            start()
        }
        val aRecords = queryFamily("A", 1)
        runCatching { aaaaThread.join(2_500) }
        val answers = aRecords + aaaaResult.get() // One usable address family is sufficient.
        check(answers.isNotEmpty()) { "Core DNS returned no addresses" }
        return answers.distinct().toTypedArray()
    }

    private fun request(context: Context, path: String, limit: Int): JSONObject = LocalSocket().use { socket ->
        connectControllerSocket(socket, context, 2_000)
        socket.outputStream.write("GET $path HTTP/1.0\r\nHost: localhost\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
        socket.outputStream.flush()
        JSONObject(readControllerResponse(socket.inputStream, limit, 200..200))
    }
}

/** Numeric controller data must never invoke the device resolver, even when malformed. */
internal fun numericControllerAddress(literal: String): InetAddress? {
    if (literal.length !in 2..45) return null
    val bytes = if (':' in literal) LocalRouteRuleValidator.parseIpv6Address(literal) ?: return null else {
        val address = LocalRouteRuleValidator.parseIpv4Address(literal, literal.length) ?: return null
        ByteArray(4) { (address ushr ((3 - it) * 8)).toByte() }
    }
    return InetAddress.getByAddress(bytes)
}

internal fun java.io.InputStream.readBytesBounded(limit: Int): ByteArray =
    BoundedCoreResponse.readBytes(this, limit)
