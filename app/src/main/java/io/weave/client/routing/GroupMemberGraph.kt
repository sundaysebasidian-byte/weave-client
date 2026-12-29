package io.weave.client.routing

/** Literal predicates only. They never become a regex or YAML fragment. */
data class MemberFilter(val subscriptionId: String, val include: String = "", val exclude: String = "", val protocol: String = "") {
    fun valid() = subscriptionId.length in 1..128 && listOf(subscriptionId,include,exclude,protocol).none { it.any(Char::isISOControl) } &&
        include.length <= 64 && exclude.length <= 64 && protocol.length <= 24
    fun matches(name: String, kind: String) = name.contains(include, ignoreCase = true) &&
        (exclude.isEmpty() || !name.contains(exclude, ignoreCase = true)) &&
        (protocol.isEmpty() || kind.equals(protocol, ignoreCase = true))
}

internal data class GroupNode(val id: String, val name: String, val protocol: String, val hidden: Boolean = false)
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
            val selected = catalog(f.subscriptionId).values.asSequence().filter { !it.hidden && f.matches(it.name, it.protocol) }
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

/** Keep explicit selections and single forwarding hops fixed. Never drop a required chain. */
internal fun CustomProxyGroup.eligibleForAutomaticUse(excluded: (NodeRef) -> Boolean): CustomProxyGroup {
    if (strategy == CustomGroupStrategy.SELECT || members.isEmpty()) return this
    val eligible = members.filterNot(excluded)
    if (entryFallbacks.isEmpty()) return copy(members = eligible)
    val candidates = entryCandidates.filterNot(excluded)
    if (candidates.isEmpty()) return copy(members = emptyList())
    return copy(members = eligible, entry = candidates.first(), entryFallbacks = candidates.drop(1))
}

/** Metadata-only index: runtime payloads, secrets and user destinations never enter a filter. */
internal fun groupGraph(groups: List<CustomProxyGroup>, nodes: List<io.weave.client.domain.ProxyNode>,
    usable: Set<String>? = null, checkActive: () -> Unit = {}): GroupMemberGraph {
    val providers = buildSet {
        for (group in groups) {
            group.memberFilter?.let { add(it.subscriptionId) }
            for (ref in group.nodeRefs) add(ref.subscriptionId)
        }
    }
    val required = if (usable == null) providers else providers intersect usable
    if (required.isEmpty()) return GroupMemberGraph(groups) { emptyMap() }
    val table = HashMap<String, MutableMap<String, GroupNode>>(required.size)
    if (groups.any { it.memberFilter?.subscriptionId in required }) {
        // Dynamic filters need final metadata for their own providers only. Fixed-only
        // providers are queried for existence, including when a different provider is dynamic.
        val dynamic = groups.mapNotNullTo(HashSet()) { group ->
            group.memberFilter?.subscriptionId?.takeIf { it in required }
        }
        val fixed = if (dynamic.size == required.size) null else HashMap<String, MutableSet<String>>().apply {
            for (group in groups) for ((provider, id) in group.nodeRefs) {
                if (provider in required && provider !in dynamic) getOrPut(provider) { HashSet() }.add(id)
            }
        }
        for ((index, node) in nodes.withIndex()) {
            if (index % 128 == 0) checkActive()
            val provider = node.subscriptionId
            if (fixed != null && provider !in dynamic) {
                val pending = fixed[provider] ?: continue
                if (!pending.remove(node.id)) continue
            } else if (provider !in required) continue
            // Preserve insertion order and last duplicate value for all dynamically filtered providers.
            table.getOrPut(provider) { LinkedHashMap() }[node.id] =
                GroupNode(node.id, node.name, node.protocol, node.hidden || node.aboveMultiplierLimit)
        }
    } else {
        val remaining = HashMap<String, MutableSet<String>>(required.size)
        for (group in groups) for ((provider, id) in group.nodeRefs) {
            if (provider in required) remaining.getOrPut(provider) { HashSet() }.add(id)
        }
        if (remaining.isNotEmpty()) for ((index, node) in nodes.withIndex()) {
            if (index % 128 == 0) checkActive()
            val provider = node.subscriptionId
            val pending = remaining[provider] ?: continue
            if (!pending.remove(node.id)) continue
            // Fixed members and forwarding hops query only whether the scoped ID exists.
            table.getOrPut(provider) { HashMap() }[node.id] = GroupNode(node.id, node.name, node.protocol, node.hidden || node.aboveMultiplierLimit)
            if (pending.isEmpty()) {
                remaining.remove(provider)
                if (remaining.isEmpty()) break
            }
        }
    }
    checkActive()
    return GroupMemberGraph(groups) { table[it].orEmpty() }
}
