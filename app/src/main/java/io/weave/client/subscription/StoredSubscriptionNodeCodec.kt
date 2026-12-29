package io.weave.client.subscription

import io.weave.client.lowerHex
import io.weave.client.subscription.convert.uniqueNodeNames
import java.security.MessageDigest
import java.util.Base64

private val nodeEncoder = Base64.getUrlEncoder().withoutPadding()
private val nodeDecoder = Base64.getUrlDecoder()
// Node indexes typically repeat the same protocol thousands of times. Only reuse fixed, public tokens.
private val encodedProtocols = listOf("vless", "vmess", "trojan", "ss", "ssr", "http", "socks5", "hysteria",
    "hysteria2", "tuic", "wireguard", "anytls").associateWith { nodeEncoder.encodeToString(it.toByteArray(Charsets.UTF_8)) }
private val decodedProtocols = encodedProtocols.entries.associate { it.value to it.key }

internal fun encodeStoredSubscriptionNode(node: StoredNode): String {
    val name = nodeEncoder.encodeToString(node.name.toByteArray(Charsets.UTF_8))
    val protocol = encodedProtocols[node.protocol] ?: nodeEncoder.encodeToString(node.protocol.toByteArray(Charsets.UTF_8))
    return "${node.id}.$name.$protocol"
}

/** Do not let malformed UTF-8 silently turn into a different node name or lookup key. */
private fun decodeNodeText(value: String): String {
    val bytes = nodeDecoder.decode(value)
    val text = bytes.toString(Charsets.UTF_8)
    // Valid, intentionally entered replacement characters must remain portable.
    require('\uFFFD' !in text || text.toByteArray(Charsets.UTF_8).contentEquals(bytes))
    return text
}

internal fun decodeStoredSubscriptionNode(encoded: String): StoredNode? {
    val first = encoded.indexOf('.')
    if (first < 0) return null
    val second = encoded.indexOf('.', first + 1)
    if (second < 0) return null
    return runCatching {
        StoredNode(
            encoded.substring(0, first),
            decodeNodeText(encoded.substring(first + 1, second)),
            encoded.substring(second + 1).let { decodedProtocols[it] ?: decodeNodeText(it) },
        )
    }.getOrNull()
}

/**
 * Older versions stored repeated names as they were, while imports number them since. Gives such
 * rows the names that their nodes have in [update], so that they count as the same nodes and keep
 * the IDs that routes and groups refer to.
 */
internal fun List<StoredNode>.numberedAs(update: List<ParsedNode>): List<StoredNode> {
    val names = map(StoredNode::name)
    val numbered = uniqueNodeNames(names)
    if (numbered === names) return this
    val offered = update.mapTo(HashSet()) { it.name to it.protocol.lowercase() }
    return mapIndexed { i, node ->
        if (numbered[i] != node.name && numbered[i] to node.protocol.lowercase() in offered) node.copy(name = numbered[i]) else node
    }
}

internal fun subscriptionNodeId(digest: MessageDigest, fingerprint: String, occurrence: Int): String {
    // The fingerprint's UTF-8 bytes end before an ASCII NUL, so this split preserves
    // the previous exact encoding, including the replacement for an unpaired surrogate.
    digest.update(fingerprint.toByteArray(Charsets.UTF_8))
    digest.update(0.toByte())
    if (occurrence in 0..9) {
        digest.update(('0'.code + occurrence).toByte())
    } else {
        var number = occurrence.toLong()
        if (number < 0) {
            digest.update('-'.code.toByte())
            number = -number
        }
        var place = 1L
        while (place <= number / 10) place *= 10
        while (place > 0) {
            digest.update(('0'.code + (number / place).toInt()).toByte())
            number %= place
            place /= 10
        }
    }
    return digest.digest().lowerHex(8)
}

internal fun indexRuntimeSubscriptionNodes(nodes: List<StoredNode>): Map<String, StoredNode> =
    buildMap(nodes.size) {
        for (node in nodes) {
            val previous = putIfAbsent(node.id, node)
            // Older indexes can repeat an ID. Preserve the first node in the former stable name order.
            if (previous != null && node.name.lowercase() < previous.name.lowercase()) {
                put(node.id, node)
            }
        }
    }

/** Runtime and chained routing address provider nodes by name, not by storage ID. */
internal fun restoreCheckpointNodeIds(saved: List<StoredNode>, restored: List<ParsedNode>): List<StoredNode> {
    val byName = saved.associateBy(StoredNode::name)
    check(byName.size == saved.size && restored.mapTo(hashSetOf(), ParsedNode::name).size == restored.size) {
        "恢复点含同名节点，无法安全恢复节点引用"
    }
    check(saved.size == restored.size && saved.mapTo(hashSetOf(), StoredNode::id).size == saved.size &&
        saved.none { it.id.isBlank() }) { "恢复点节点索引不完整" }
    return restored.map { node ->
        val historical = byName[node.name]
        check(historical != null && historical.protocol.equals(node.protocol, ignoreCase = true)) { "恢复点节点索引不完整" }
        StoredNode(historical.id, node.name, node.protocol)
    }
}
