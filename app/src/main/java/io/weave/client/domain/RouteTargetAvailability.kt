package io.weave.client.domain

import io.weave.client.routing.CustomProxyGroup

/** Never replace a specifically chosen stale exit with direct or another provider. */
internal fun RouteTarget.hasLiveSubscriptionExit(
    subscriptions: List<Subscription>,
    nodes: List<ProxyNode>,
    groups: List<CustomProxyGroup> = emptyList(),
): Boolean = when (kind) {
    RouteKind.FIXED, RouteKind.AUTO -> subscriptionId != null &&
        subscriptions.any { it.id == subscriptionId && it.hasRuntimePayload } &&
        (kind == RouteKind.AUTO || nodeId != null && nodes.any { it.subscriptionId == subscriptionId && it.id == nodeId })
    RouteKind.GROUP -> groupId != null &&
        (groups.isEmpty() || groupId in liveGroupNames(groups, subscriptions, nodes))
    RouteKind.DIRECT, RouteKind.BLOCK -> true
}

/** Groups whose every member and optional chain entry still exist in a usable subscription. */
internal fun liveGroupNames(
    groups: List<CustomProxyGroup>,
    subscriptions: List<Subscription>,
    nodes: List<ProxyNode>,
): Map<String, String> {
    if (groups.isEmpty()) return emptyMap()
    val usableSubscriptions = subscriptions.asSequence()
        .filter(Subscription::hasRuntimePayload)
        .mapTo(hashSetOf(), Subscription::id)
    if (groups.any(CustomProxyGroup::advanced)) {
        val graph = io.weave.client.routing.groupGraph(groups,nodes,usableSubscriptions)
        return groups.filter { graph.resolve(it.id) != null }.associate { it.id to it.name }
    }
    val candidates = groups.mapNotNull { group ->
        if (group.members.isEmpty()) return@mapNotNull null
        val refs = group.nodeRefs
        if (refs.any { it.subscriptionId !in usableSubscriptions }) null else group to refs
    }
    if (candidates.isEmpty()) return emptyMap()

    val pending = HashMap<String, MutableSet<String>>()
    var remaining = 0
    for ((_, refs) in candidates) for ((provider, id) in refs) {
        if (pending.getOrPut(provider) { HashSet() }.add(id)) remaining++
    }
    // Only group references are needed; avoid one NodeRef allocation per catalog entry.
    for (node in nodes) {
        if (pending[node.subscriptionId]?.remove(node.id) == true && --remaining == 0) break
    }
    return buildMap(candidates.size) {
        for ((group, refs) in candidates) {
            if (refs.none { it.nodeId in pending.getValue(it.subscriptionId) }) put(group.id, group.name)
        }
    }
}
