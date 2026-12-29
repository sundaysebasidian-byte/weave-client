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
        if (nodes.none { KEY in it }) nodes else nodes.map(::resolve)

    private class Pending(val node: Map<String, Any?>, val alias: String)

    private fun resolve(node: Map<String, Any?>): Map<String, Any?> {
        // A subscription may contain thousands of sibling dialers. Use an operation-local
        // explicit path instead of one JVM call frame and copied visited set for each hop.
        val visited = hashSetOf(node["name"].toString())
        val pending = ArrayDeque<Pending>()
        var current = node
        while (true) {
            val target = current[KEY]?.toString() ?: break
            val sibling = byName[target] ?: break
            // Preserve the old unresolved reference at the exact cycle boundary.
            if (!visited.add(target)) break
            val alias = "dialer:$prefix$target"
            if (alias in aliases) {
                current = current + (KEY to alias)
                break
            }
            pending.addLast(Pending(current, alias))
            current = sibling
        }
        // The former recursive function published aliases on return, deepest first.
        while (pending.isNotEmpty()) {
            val frame = pending.removeLast()
            aliases[frame.alias] = current + ("name" to frame.alias)
            current = frame.node + (KEY to frame.alias)
        }
        return current
    }

    private companion object { const val KEY = "dialer-proxy" }
}
