package io.weave.client.routing

/** Literal predicates only. They never become a regex or YAML fragment. */
data class MemberFilter(val subscriptionId: String, val include: String = "", val exclude: String = "", val protocol: String = "") {
    fun valid() = subscriptionId.length in 1..128 && listOf(subscriptionId,include,exclude,protocol).none { it.any(Char::isISOControl) } &&
        include.length <= 64 && exclude.length <= 64 && protocol.length <= 24
    fun matches(name: String, kind: String) = name.contains(include, ignoreCase = true) &&
        (exclude.isEmpty() || !name.contains(exclude, ignoreCase = true)) &&
        (protocol.isEmpty() || kind.equals(protocol, ignoreCase = true))
}

internal data class GroupNode(val id: String, val name: String, val protocol: String)
internal data class CompiledGroup(val group: CustomProxyGroup, val groupIds: Set<String>, val subscriptions: Set<String>,
    val leaves: Set<NodeRef>, val depth: Int)

/** A nested group stays a group; its strategy, entry hops and fail-closed behavior are not flattened. */
internal class GroupMemberGraph(groups: List<CustomProxyGroup>, private val catalog: (String) -> Map<String, GroupNode>) {
    private val byId = groups.associateBy(CustomProxyGroup::id)
    private val cache = mutableMapOf<String,CompiledGroup?>()
    private val visiting = mutableSetOf<String>()

    fun resolve(id: String): CompiledGroup? {
        if (id in cache) return cache[id]
        val g = byId[id] ?: return null
        if (!visiting.add(id)) return null
        val result = try { build(g) } finally { visiting.remove(id) }
        cache[id] = result
        return result
    }

    private fun build(g: CustomProxyGroup): CompiledGroup? {
        val f = g.memberFilter
        val children = g.childGroups
        if (children.isNotEmpty()) {
            if (f != null || g.members.isNotEmpty() || g.forwardingHops.isNotEmpty() ||
                children.size > 8 || children.toSet().size != children.size) return null
            val deps = children.map { resolve(it) ?: return null }
            val depth = 1 + deps.maxOf(CompiledGroup::depth)
            val leaves = deps.flatMapTo(linkedSetOf()) { it.leaves }
            if (depth > 4 || leaves.size > CustomProxyGroupValidator.MAX_MEMBERS) return null
            return CompiledGroup(g, deps.flatMapTo(linkedSetOf()) { it.groupIds } + g.id,
                deps.flatMapTo(linkedSetOf()) { it.subscriptions }, leaves, depth)
        }
        val members = if (f == null) g.members else {
            if (!f.valid() || g.members.isNotEmpty() || g.forwardingHops.isNotEmpty()) return null
            val selected = catalog(f.subscriptionId).values.asSequence().filter { f.matches(it.name,it.protocol) }
                .take(CustomProxyGroupValidator.MAX_MEMBERS + 1).map { NodeRef(f.subscriptionId,it.id) }.toList()
            if (selected.size > CustomProxyGroupValidator.MAX_MEMBERS) return null
            selected
        }
        if (members.isEmpty() || members.size > CustomProxyGroupValidator.MAX_MEMBERS) return null
        if ((members + g.forwardingHops).any { it.nodeId !in catalog(it.subscriptionId) }) return null
        val runtime = if (f == null) g else g.copy(members = members, memberFilter = null)
        return CompiledGroup(runtime,setOf(g.id),runtime.subscriptionIds,members.toSet(),1)
    }
}

/** Metadata-only index: runtime payloads, secrets and user destinations never enter a filter. */
internal fun groupGraph(groups: List<CustomProxyGroup>, nodes: List<io.weave.client.domain.ProxyNode>,
    usable: Set<String>? = null, checkActive: () -> Unit = {}): GroupMemberGraph {
    val filteredProviders = HashSet<String>()
    val referencedIds = HashMap<String, MutableSet<String>>()
    for (group in groups) {
        group.memberFilter?.let { if (usable == null || it.subscriptionId in usable) filteredProviders.add(it.subscriptionId) }
        for ((provider, id) in group.nodeRefs) {
            if (usable == null || provider in usable) referencedIds.getOrPut(provider) { HashSet() }.add(id)
        }
    }
    for (provider in filteredProviders) referencedIds.remove(provider)
    if (filteredProviders.isEmpty() && referencedIds.isEmpty()) return GroupMemberGraph(groups) { emptyMap() }

    val table = HashMap<String, MutableMap<String, GroupNode>>()
    for ((index, node) in nodes.withIndex()) {
        if (index % 128 == 0) checkActive()
        val provider = node.subscriptionId
        if (provider in filteredProviders) {
            // A filter sees the full provider, preserving first insertion order and the last
            // value for a duplicate ID, even when that changes whether the ID matches.
            table.getOrPut(provider) { LinkedHashMap() }[node.id] = GroupNode(node.id, node.name, node.protocol)
        } else {
            val pending = referencedIds[provider] ?: continue
            if (!pending.remove(node.id)) continue
            // Fixed members and forwarding hops use IDs only, never this row's label/protocol.
            table.getOrPut(provider) { HashMap() }[node.id] = GroupNode(node.id, node.name, node.protocol)
            if (pending.isEmpty()) {
                referencedIds.remove(provider)
                if (referencedIds.isEmpty() && filteredProviders.isEmpty()) break
            }
        }
    }
    checkActive()
    return GroupMemberGraph(groups) { table[it].orEmpty() }
}
