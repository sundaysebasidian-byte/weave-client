package io.weave.client.subscription.convert

import io.weave.client.subscription.SubscriptionImportException

/** Why one entry of a subscription was left out. The order is persisted; only append. */
enum class SkipReason {
    /** The entry cannot be read as a node at all. */
    MALFORMED,
    /** A protocol that neither the importer nor the bundled core knows. */
    PROTOCOL,
    /** A server, port, password or similar is missing or unusable. */
    INCOMPLETE,
    /** Known protocol, but an option without which it cannot connect is not available in the core. */
    OPTION,
}

/** [name] is the label the provider gave the node, or null when none could be read. Never raw text. */
data class SkippedNode(val name: String?, val reason: SkipReason)

/** One entry cannot be used. Readers record it and carry on with the rest of the subscription. */
internal class NodeRejected(val reason: SkipReason, message: String) : SubscriptionImportException(message)

internal class ConvertedNodes(
    val nodes: List<Map<String, Any?>>,
    val skipped: List<SkippedNode> = emptyList(),
) {
    fun withUniqueNames(): ConvertedNodes {
        val names = nodes.map { it["name"].toString() }
        val unique = uniqueNodeNames(names)
        if (unique === names) return this
        return ConvertedNodes(nodes.mapIndexed { i, node -> if (unique[i] == names[i]) node else node + ("name" to unique[i]) }, skipped)
    }
}

/**
 * The core finds nodes by name and silently drops every later node with a name it already has.
 * The first keeps its name, so references such as `dialer-proxy` still mean the same node.
 */
internal fun uniqueNodeNames(names: List<String>): List<String> {
    val written = names.toHashSet()
    if (written.size == names.size) return names
    val seen = HashSet<String>()
    return names.map { name ->
        if (seen.add(name)) return@map name
        var number = 2
        while (!written.add("$name ($number)")) number++
        "$name ($number)"
    }
}

/** Collects usable nodes; a subscription without a single one fails with its first real reason. */
internal class NodeCollector {
    private val nodes = ArrayList<Map<String, Any?>>()
    private val skipped = ArrayList<SkippedNode>()
    private var firstFailure: SubscriptionImportException? = null

    inline fun collect(name: String?, convert: () -> List<ProxyNode>) {
        try {
            convert().mapTo(nodes, ProxyNode::toMap)
        } catch (rejected: SubscriptionImportException) {
            skip(name, rejected)
        }
    }

    fun skip(name: String?, failure: SubscriptionImportException) {
        if (firstFailure == null) firstFailure = failure
        val reason = (failure as? NodeRejected)?.reason ?: SkipReason.MALFORMED
        skipped += SkippedNode(name?.let(::readableText)?.trim()?.take(MAX_LABEL)?.ifEmpty { null }, reason)
    }

    fun finish(emptyMessage: String): ConvertedNodes {
        if (nodes.isEmpty()) throw firstFailure ?: SubscriptionImportException(emptyMessage)
        return ConvertedNodes(nodes, skipped)
    }

    private companion object { const val MAX_LABEL = 80 }
}
