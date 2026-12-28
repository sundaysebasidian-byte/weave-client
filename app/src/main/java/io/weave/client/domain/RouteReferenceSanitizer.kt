package io.weave.client.domain

/**
 * Prevents stale references from silently choosing a different exit.
 *
 * Subscription deletion normally reconciles these references immediately. This second, startup
 * boundary also covers interrupted deletes, old app versions, and a node disappearing during a
 * subscription refresh. Invalid app exits are blocked instead of silently changing egress.
 * Invalid default targets are retained for strict configuration validation.
 */
object RouteReferenceSanitizer {
    fun routes(
        routes: List<AppRoute>,
        subscriptions: List<Subscription>,
        nodes: List<ProxyNode>,
        groups: Map<String, String> = emptyMap(),
    ): List<AppRoute> {
        if (routes.isEmpty()) return routes
        val subscriptionIds = subscriptions.asSequence().filter { it.hasRuntimePayload }.map { it.id }.toSet()
        val automaticIds = if (routes.any { it.target.kind == RouteKind.AUTO }) {
            subscriptions.asSequence().filter(Subscription::hasAutomaticRuntimePayload).map(Subscription::id).toSet()
        } else emptySet()
        val fixedNodes = fixedNodeMatches(routes, subscriptionIds, nodes)
        val seenPackages = HashSet<String>()
        return routes.mapNotNull { route ->
            if (!seenPackages.add(route.packageName)) return@mapNotNull null
            val target = route.target
            val refreshed = target.refreshLabel(groups, appRule = true,
                usable = { target.subscriptionId in if (target.kind == RouteKind.AUTO) automaticIds else subscriptionIds },
                fixed = { fixedNodes[target.subscriptionId]?.get(target.nodeId) })
            if (refreshed === target) route else route.copy(target = refreshed)
        }
    }

    private inline fun RouteTarget.refreshLabel(
        groups: Map<String, String>, appRule: Boolean,
        usable: () -> Boolean, fixed: () -> ProxyNode?,
    ): RouteTarget {
        val updated = when (kind) {
            RouteKind.DIRECT -> "直连"
            RouteKind.BLOCK -> if (appRule) blockedDisplayLabel() else return this
            RouteKind.GROUP -> groups[groupId]
            RouteKind.AUTO -> if (usable()) "自动选择" else null
            RouteKind.FIXED -> if (usable()) fixed()?.let {
                // App rules persist their label in backups. Aliases belong only to the local catalog.
                if (appRule) NodeDisplayName.core(it.name) else it.displayName
            } else null
        }
        // Keep the default reference for strict validation. Only per-app rules become blocks.
        val nextKind = if (appRule && updated == null) RouteKind.BLOCK else kind
        val nextLabel = updated ?: INVALID_EXIT
        return if (nextKind == kind && nextLabel == label) this else copy(kind = nextKind, label = nextLabel)
    }

    private fun fixedNodeMatches(
        routes: List<AppRoute>,
        subscriptionIds: Set<String>,
        nodes: List<ProxyNode>,
    ): Map<String, Map<String, ProxyNode?>> {
        val matches = mutableMapOf<String, MutableMap<String, ProxyNode?>>()
        var unmatched = 0
        for (route in routes) {
            val target = route.target
            if (target.kind != RouteKind.FIXED) continue
            val subscriptionId = target.subscriptionId ?: continue
            val nodeId = target.nodeId ?: continue
            if (subscriptionId !in subscriptionIds) continue
            val byId = matches.getOrPut(subscriptionId) { mutableMapOf() }
            if (!byId.containsKey(nodeId)) {
                byId[nodeId] = null
                unmatched++
            }
        }
        if (unmatched == 0) return emptyMap()
        for (node in nodes) {
            val byId = matches[node.subscriptionId] ?: continue
            if (!byId.containsKey(node.id) || byId[node.id] != null) continue
            byId[node.id] = node
            if (--unmatched == 0) break
        }
        return matches
    }

    fun defaultTarget(
        target: RouteTarget?,
        subscriptions: List<Subscription>,
        nodes: List<ProxyNode>,
        groups: Map<String, String> = emptyMap(),
    ): RouteTarget? = target?.refreshLabel(groups, appRule = false,
        usable = { subscriptions.any {
            it.id == target.subscriptionId &&
                (if (target.kind == RouteKind.AUTO) it.hasAutomaticRuntimePayload() else it.hasRuntimePayload)
        } },
        fixed = { nodes.firstOrNull { it.subscriptionId == target.subscriptionId && it.id == target.nodeId } })
}

private const val INVALID_EXIT = "出口已失效，请重新选择"

/** A preserved reference distinguishes an invalid exit from a user's explicit block. */
internal fun RouteTarget.blockedDisplayLabel(): String =
    if (nodeId != null || subscriptionId != null || groupId != null) INVALID_EXIT else "阻止联网"
