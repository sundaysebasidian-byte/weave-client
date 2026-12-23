package io.weave.client.core.engine

/**
 * `dialer-proxy` naming another node of the same subscription.
 *
 * The core looks the name up among top-level outbounds only, while Weave's nodes live in providers
 * under prefixed names. The named nodes are therefore repeated as top-level outbounds. A name that
 * is no node of the subscription, such as one of its groups, is kept: the core then refuses to dial
 * instead of reaching the server without the intended first hop.
 */
internal class SiblingDialers(private val prefix: String, private val nodes: List<Map<String, Any?>>) {
    private val byName by lazy(LazyThreadSafetyMode.NONE) {
        buildMap { for (node in nodes) node["name"]?.toString()?.let { putIfAbsent(it, node) } }
    }
    private val aliases = LinkedHashMap<String, Map<String, Any?>>()

    val outbounds: List<Map<String, Any?>> get() = aliases.values.toList()

    fun resolve(): List<Map<String, Any?>> =
        if (nodes.none { KEY in it }) nodes else nodes.map { node -> resolve(node, setOf(node["name"].toString())) }

    private fun resolve(node: Map<String, Any?>, visited: Set<String>): Map<String, Any?> {
        val target = node[KEY]?.toString() ?: return node
        val sibling = byName[target] ?: return node
        // Nodes that dial through each other can never connect; do not copy them forever.
        if (target in visited) return node
        val alias = "dialer:$prefix$target"
        if (alias !in aliases) aliases[alias] = resolve(sibling, visited + target) + ("name" to alias)
        return node + (KEY to alias)
    }

    private companion object { const val KEY = "dialer-proxy" }
}
