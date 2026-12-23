package io.weave.client.core.engine

import io.weave.client.core.vpn.RuntimeFailure
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.NodeRef
import io.weave.client.subscription.ClashYamlCodec
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps nodes that the bundled core refuses out of the configuration.
 *
 * The core loads all nodes or none: a single wrong key or an unknown protocol would otherwise make
 * every other node unusable. Weave does not repeat the core's checks. When the core refuses a
 * configuration because of its nodes, this asks it about them and remembers the refused ones until
 * the process ends or the subscription changes. Nothing is asked while a configuration is accepted.
 */
internal class CoreNodeScreen(private val now: () -> Long = System::nanoTime) {
    /** Refused nodes by subscription. A changed node is no longer equal and gets a new chance. */
    private val refused = ConcurrentHashMap<String, Set<Map<String, Any?>>>()

    fun hasRefused(subscriptionId: String): Boolean = refused.containsKey(subscriptionId)

    fun usable(subscriptionId: String, nodes: List<Map<String, Any?>>): List<Map<String, Any?>> {
        val excluded = refused[subscriptionId] ?: return nodes
        return nodes.filterNot(excluded::contains)
    }

    /** Asks the core about [nodes]; false when nothing new was found, so the failure has another cause. */
    suspend fun screen(
        nodes: Map<String, List<Map<String, Any?>>>,
        validate: suspend (String) -> Result<Unit>,
    ): Boolean {
        val deadline = now() + BUDGET_NANOS
        var found = false
        for ((id, all) in nodes) {
            val candidates = usable(id, all).distinct()
            val refusedHere = Search(validate, deadline).refused(candidates)
            if (refusedHere.isEmpty()) continue
            refused.merge(id, refusedHere) { old, new -> old + new }
            found = true
        }
        return found
    }

    private inner class Search(val validate: suspend (String) -> Result<Unit>, val deadline: Long) {
        private val found = LinkedHashSet<Map<String, Any?>>()

        suspend fun refused(nodes: List<Map<String, Any?>>): Set<Map<String, Any?>> {
            search(nodes)
            return found
        }

        private suspend fun search(nodes: List<Map<String, Any?>>) {
            var rest = nodes
            while (rest.isNotEmpty() && now() - deadline < 0) {
                val failure = validate(probe(rest)).exceptionOrNull() ?: return
                // Without a verdict about the nodes, blaming one of them would be a guess.
                if (RuntimeFailure.of(failure) != RuntimeFailure.NODE_CONFIGURATION) return
                val message = failure.message.orEmpty()
                val index = REFUSED_INDEX.find(message)?.groupValues?.get(1)?.toIntOrNull()?.takeIf { it in rest.indices }
                if (index == null) {
                    if (rest.size == 1) { found += rest; return }
                    val half = rest.size / 2
                    search(rest.subList(0, half))
                    search(rest.subList(half, rest.size))
                    return
                }
                // Everything before the reported node was accepted.
                val node = rest[index]
                found += node
                rest = rest.subList(index + 1, rest.size)
                if (UNKNOWN_TYPE in message) {
                    val (same, others) = rest.partition { it["type"] == node["type"] }
                    found += same
                    rest = others
                }
            }
        }
    }

    companion object {
        private const val BUDGET_NANOS = 20_000_000_000L
        /** Both are the pinned core's own words; without them the search only takes more steps. */
        private val REFUSED_INDEX = Regex("proxy (\\d+) error")
        private const val UNKNOWN_TYPE = "unsupport proxy type"

        /** Smallest configuration that makes the core parse these nodes and nothing else. */
        internal fun probe(nodes: List<Map<String, Any?>>): String = ClashYamlCodec.write(mapOf(
            "mode" to "rule",
            "log-level" to "error",
            "geodata-mode" to true,
            "geodata-loader" to "memconservative",
            "proxies" to listOf(mapOf("name" to "probe-direct", "type" to "direct")),
            "proxy-providers" to mapOf("probe" to mapOf(
                "type" to "inline",
                // The core looks at only the first of several nodes with the same name.
                "payload" to nodes.mapIndexed { index, node -> node + ("name" to "probe-$index") },
            )),
            "rules" to listOf("MATCH,DIRECT"),
        ))
    }
}

/** Members that still work keep the group alive; a broken chain stays broken and is blocked later. */
internal fun CustomProxyGroup.without(refused: (NodeRef) -> Boolean): CustomProxyGroup {
    if (nodeRefs.none(refused)) return this
    val entries = entryCandidates.filterNot(refused)
    return copy(
        members = members.filterNot(refused).ifEmpty { members },
        entry = entries.firstOrNull() ?: entry,
        entryFallbacks = if (entries.isEmpty()) entryFallbacks else entries.drop(1),
    )
}
