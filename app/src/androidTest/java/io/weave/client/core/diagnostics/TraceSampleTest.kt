package io.weave.client.core.diagnostics

import android.os.Build
import java.time.Instant
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test

class TraceSampleTest {
    @Test fun onlyFreshUnattributedTunnelSocketsReachAndroid() {
        assumeTrue(Build.VERSION.SDK_INT >= 29)
        val from = Instant.parse("2026-01-01T00:00:00Z")
        val until = from.plusSeconds(1)
        fun row(
            type: String = "Tun", uid: Int = 0, address: String = "192.0.2.1", port: Int = 443,
            network: String = "tcp", start: Instant = from,
        ) = JSONObject().put("start", start.toString()).put("metadata", JSONObject()
            .put("type", type).put("network", network).put("uid", uid)
            .put("sourceIP", "2001:db8::1").put("sourcePort", "4444")
            .put("destinationIP", address).put("destinationPort", port))
        val rows = JSONArray()
            .put(row(type = "Mixed")).put(row(uid = 71)).put(row(network = "icmp"))
            .put(row(start = from.minusNanos(1))).put(row(start = until))
            .put(row(address = "invalid.example")).put(row(port = 65536))
            .put(row(network = "udp", port = 123, start = from.plusMillis(5)))
            .put(row()).put(row(port = 80))
        val visited = mutableListOf<Int>()
        val entries = PrivateCoreConnections.traceEntries(rows, from, until) { _, source, target ->
            assertEquals(4444, source.port)
            visited += target.port
            if (target.port == 80) -1 else 42
        }
        assertEquals(listOf(123, 443, 80), visited)
        assertEquals(listOf(
            AppConnectionTrace.Entry(42, 6, 443, from.toEpochMilli()),
            AppConnectionTrace.Entry(42, 17, 123, from.toEpochMilli() + 5),
        ), entries)
    }
}
