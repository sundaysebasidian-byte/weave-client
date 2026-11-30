package io.weave.client.subscription

import io.weave.client.lowerHex
import java.security.MessageDigest
import java.util.Base64

private val nodeEncoder = Base64.getUrlEncoder().withoutPadding()
private val nodeDecoder = Base64.getUrlDecoder()

internal fun encodeStoredSubscriptionNode(node: StoredNode): String {
    val name = nodeEncoder.encodeToString(node.name.toByteArray(Charsets.UTF_8))
    val protocol = nodeEncoder.encodeToString(node.protocol.toByteArray(Charsets.UTF_8))
    return "${node.id}.$name.$protocol"
}

internal fun decodeStoredSubscriptionNode(encoded: String): StoredNode? {
    val first = encoded.indexOf('.')
    if (first < 0) return null
    val second = encoded.indexOf('.', first + 1)
    if (second < 0) return null
    return runCatching {
        StoredNode(
            encoded.substring(0, first),
            nodeDecoder.decode(encoded.substring(first + 1, second)).toString(Charsets.UTF_8),
            nodeDecoder.decode(encoded.substring(second + 1)).toString(Charsets.UTF_8),
        )
    }.getOrNull()
}

internal fun subscriptionNodeId(digest: MessageDigest, fingerprint: String, occurrence: Int): String =
    digest.digest("$fingerprint\u0000$occurrence".toByteArray(Charsets.UTF_8)).lowerHex(8)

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
