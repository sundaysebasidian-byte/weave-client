package io.weave.client.core.diagnostics

import io.weave.client.core.engine.mihomoNodePrefix
import io.weave.client.domain.ProxyNode
import java.time.LocalDate
import java.util.UUID

/** Persist only an opaque identity. A provider prefix collision must not assign another node's bytes. */
internal class TrafficNodes(nodes: List<ProxyNode>) {
    private val terminals = HashMap<String, String?>()
    private val names = HashMap<String, String>()

    init {
        for (node in nodes) {
            val terminal = mihomoNodePrefix(node.subscriptionId) + node.name
            val key = UUID.nameUUIDFromBytes("${node.subscriptionId}\u0000${node.id}".encodeToByteArray()).toString()
            terminals[terminal] = if (terminal in terminals) null else key
            names[key] = node.displayName
        }
    }

    fun key(row: CoreConnection): String? = row.observedTerminal?.let(terminals::get)
    fun label(key: String): String = names[key] ?: "…${key.takeLast(8)}"
}

internal fun csvField(value: String): String {
    val clean = value.replace('\r', ' ').replace('\n', ' ').replace('\t', ' ')
    val first = clean.firstOrNull { !it.isWhitespace() && !it.isISOControl() && it.category != CharCategory.FORMAT }
    val prefix = if (first != null && first in "=+-@＝＋－＠") "'" else ""
    return "\"$prefix${clean.replace("\"", "\"\"")}\""
}

internal fun trafficCsv(rows: List<TrafficDay>, nodeName: (String) -> String): String = buildString {
    append("\uFEFFdate,dimension,category,upload_bytes,download_bytes,new_connections\r\n")
    for ((day, key, count) in rows) {
        val label = if (key.axis == EvidenceAxis.NODE) nodeName(key.name) else key.name
        append(LocalDate.ofEpochDay(day)).append(',').append(key.axis).append(',').append(csvField(label))
        append(',').append(count.up).append(',').append(count.down).append(',').append(count.appearances).append("\r\n")
    }
}

/** Same allowlist boundary as SupportDiagnostics. No substring of an arbitrary core message is exported. */
internal fun diagnosticLog(lines: List<CoreLogLine>): String = buildString {
    for (line in lines) {
        val level = line.level.takeIf { it in CoreApi.LEVELS } ?: "unknown"
        val event = when {
            line.message.contains("timeout", true) -> "timeout"
            line.message.contains("connection refused", true) -> "refused"
            line.message.contains("no route to host", true) -> "unreachable"
            line.message.contains("connection reset", true) -> "reset"
            line.message.contains("certificate", true) -> "certificate"
            line.message.contains("handshake", true) -> "handshake"
            line.message.contains("DNS", true) -> "dns"
            line.message.contains("UDP", true) -> "udp"
            line.message.contains("TCP", true) -> "tcp"
            else -> "other"
        }
        appendLine("[$level] $event")
    }
}
