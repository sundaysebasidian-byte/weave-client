package io.weave.client.core.diagnostics

import io.weave.client.core.engine.mihomoNodePrefix
import io.weave.client.domain.ProxyNode
import java.time.LocalDate
import java.security.MessageDigest
import java.security.NoSuchAlgorithmException
import java.util.UUID

/** Persist only an opaque identity. A provider prefix collision must not assign another node's bytes. */
internal class TrafficNodes(nodes: List<ProxyNode>) {
    private val terminals = HashMap<String, String?>()
    private val names = HashMap<String, String>()

    init {
        // UUID.nameUUIDFromBytes creates an MD5 instance per call. The existing opaque v3
        // identity is unchanged; each catalog owns one digest and only the last provider prefix.
        var digest: MessageDigest? = null
        var previousProvider: String? = null
        var providerBytes = ByteArray(0)
        for (node in nodes) {
            val terminal = mihomoNodePrefix(node.subscriptionId) + node.name
            val md = digest ?: try {
                MessageDigest.getInstance("MD5").also { digest = it }
            } catch (_: NoSuchAlgorithmException) {
                null
            }
            val key = if (md == null) UUID.nameUUIDFromBytes("${node.subscriptionId}\u0000${node.id}".encodeToByteArray()).toString()
            else {
                if (previousProvider != node.subscriptionId) {
                    providerBytes = node.subscriptionId.encodeToByteArray()
                    previousProvider = node.subscriptionId
                }
                opaqueNodeIdentity(md, providerBytes, node.id)
            }
            terminals[terminal] = if (terminal in terminals) null else key
            names[key] = node.displayName
        }
    }

    fun key(row: CoreConnection): String? = row.observedTerminal?.let(terminals::get)
    fun label(key: String): String = names[key] ?: "…${key.takeLast(8)}"
}

/** Same MD5 version/variant and big-endian halves as UUID.nameUUIDFromBytes. */
private fun opaqueNodeIdentity(digest: MessageDigest, provider: ByteArray, id: String): String {
    digest.reset()
    digest.update(provider)
    digest.update(0.toByte())
    val bytes = digest.digest(id.encodeToByteArray())
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x30).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    fun half(start: Int): Long {
        var value = 0L
        for (index in start until start + 8) value = (value shl 8) or (bytes[index].toLong() and 0xffL)
        return value
    }
    return UUID(half(0), half(8)).toString()
}

internal fun csvField(value: String): String = buildString { appendCsvField(value) }

/** Serialize the label directly into the export: no intermediate sanitized/quoted row string. */
private fun StringBuilder.appendCsvField(value: String) {
    var significantSeen = false
    var prefix = false
    var escaped = false
    for (ch in value) {
        if (!significantSeen && !ch.isWhitespace() && !ch.isISOControl() && ch.category != CharCategory.FORMAT) {
            significantSeen = true
            prefix = ch in "=+-@＝＋－＠"
        }
        if (ch == '"' || ch == '\r' || ch == '\n' || ch == '\t') escaped = true
    }
    append('"')
    if (prefix) append('\'')
    if (!escaped) append(value)
    else for (ch in value) when (ch) {
        '\r', '\n', '\t' -> append(' ')
        '"' -> append("\"\"")
        else -> append(ch)
    }
    append('"')
}

/** Calendar-specific export: only fixed measured route classes from the chosen day. */
internal fun calendarTrafficRoutes(rows: List<TrafficDay>, day: Long): List<TrafficDay> =
    rows.filter { it.epochDay == day && it.key.axis == EvidenceAxis.ROUTE && it.key.valid() }

internal fun trafficCsv(rows: List<TrafficDay>, nodeName: (String) -> String): String = buildString {
    append("\uFEFFdate,dimension,category,upload_bytes,download_bytes,new_connections\r\n")
    for ((day, key, count) in rows) {
        val label = if (key.axis == EvidenceAxis.NODE) nodeName(key.name) else key.name
        append(LocalDate.ofEpochDay(day)).append(',').append(key.axis).append(',')
        appendCsvField(label)
        append(',').append(count.up).append(',').append(count.down).append(',').append(count.appearances).append("\r\n")
    }
}
