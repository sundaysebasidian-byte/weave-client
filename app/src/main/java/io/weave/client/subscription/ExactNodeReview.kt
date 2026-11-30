package io.weave.client.subscription

import java.io.DataOutputStream
import java.io.OutputStream
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** One ephemeral key per explicitly opened review. Tokens never reach the UI or disk. */
internal class ExactNodeReview {
    private val mac = Mac.getInstance("HmacSHA256").apply {
        init(SecretKeySpec(ByteArray(32).also(SecureRandom()::nextBytes), "HmacSHA256"))
    }
    private class DigestKey(private val bytes: ByteArray) {
        private val hash = bytes.contentHashCode()
        override fun hashCode() = hash
        override fun equals(other: Any?) = other is DigestKey && bytes.contentEquals(other.bytes)
    }
    private val tokens = LinkedHashMap<DigestKey, MutableList<Origin>>()
    private var examined = 0
    private var skipped = 0
    class Origin(
        val sourceId: String, val sourceLabel: String, val nodeLabel: String,
        val identity: TagIdentity? = null,
    )
    /** From the same locked read as the encrypted node configuration. No connection data. */
    class TagIdentity(val nodeId: String, val epoch: String, val sourceGeneration: String, val label: String?,
        val tagRevision: Long)
    data class Report(val groups: List<List<Origin>>, val examined: Int, val skipped: Int, val truncated: Boolean)

    // The scanner is confined to one synchronous review. Reuse the sink across all rows.
    private val out = DataOutputStream(object : OutputStream() {
        override fun write(b: Int) = mac.update(b.toByte())
        override fun write(b: ByteArray, off: Int, len: Int) = mac.update(b, off, len)
    })

    fun add(sourceId: String, sourceLabel: String, node: Map<*, *>, identity: TagIdentity? = null) {
        if (examined >= MAX_NODES) return
        examined++
        val name = (node["name"] as? String)?.takeIf { it.isNotBlank() && it.length <= 256 }
        if (name == null || node["type"] !in PROTOCOLS || node["server"] !is String || node["port"] !is Number ||
            node.keys.any { it !in FIELDS }) { skipped++; return }
        mac.reset()
        // Fixed, positive whitelist means every included field is local and self-contained.
        // An unfamiliar field, timeout, named interface, dialer reference or nested TLS object
        // means "not comparable", never "probably equivalent".
        for (key in FIELDS) {
            if (key == "name" || !node.containsKey(key)) continue
            out.writeUTF(key)
            when (val v = node[key]) {
                is String -> { if (v.length > 2048) { skipped++; return }; out.writeByte(1); out.writeUTF(v) }
                is Int -> { out.writeByte(2); out.writeInt(v) }
                is Long -> { out.writeByte(3); out.writeLong(v) }
                is Boolean -> { out.writeByte(4); out.writeBoolean(v) }
                else -> { skipped++; return }
            }
        }
        tokens.getOrPut(DigestKey(mac.doFinal())) { mutableListOf() }.add(Origin(sourceId, sourceLabel, name, identity))
    }

    fun report(truncated: Boolean): Report = Report(tokens.values.filter { group ->
        group.size > 1 && group.any { it.sourceId != group[0].sourceId }
    }.map { it.toList() }, examined, skipped, truncated)

    companion object {
        const val MAX_NODES = 4000
        private val PROTOCOLS = setOf("http", "socks5", "ss", "trojan", "vmess", "vless")
        private val FIELDS = setOf("name", "type", "server", "port", "username", "password", "udp", "tls",
            "sni", "servername", "skip-cert-verify", "cipher", "uuid", "alterId", "network", "flow", "packet-encoding")
    }
}
