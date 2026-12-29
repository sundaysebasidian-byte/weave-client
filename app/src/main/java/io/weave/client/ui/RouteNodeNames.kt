package io.weave.client.ui

import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef

/** Keep raw labels and the last match for each provider-scoped ref. Null indexes every row. */
internal fun routeNodeNames(
    nodes: List<ProxyNode>, selection: List<NodeRef>?, checkActive: (() -> Unit)? = null,
): Map<NodeRef, String> {
    if (selection == null) return nodes.associate { NodeRef(it.subscriptionId, it.id) to (it.alias ?: it.name) }
    if (selection.isEmpty()) return emptyMap()
    // Share grants and single-hop labels need no intermediate provider index.
    if (selection.size == 1) {
        val target = selection[0]
        return buildMap {
            var index = 0
            for (node in nodes) {
                if (checkActive != null && index++ % 128 == 0) checkActive()
                if (node.subscriptionId == target.subscriptionId && node.id == target.nodeId) {
                    put(target, node.alias ?: node.name)
                }
            }
        }
    }
    // Only lookup uses this index. Keep the last selected ref without intermediate group lists.
    val bySubscription = HashMap<String, MutableMap<String, NodeRef>>()
    for (ref in selection) {
        bySubscription.getOrPut(ref.subscriptionId) { HashMap() }[ref.nodeId] = ref
    }
    return buildMap {
        var index = 0
        for (node in nodes) {
            if (checkActive != null && index++ % 128 == 0) checkActive()
            // Look up the selected ref without allocating one for every unrelated catalog row.
            val target = bySubscription[node.subscriptionId]?.get(node.id)
            if (target != null) put(target, node.alias ?: node.name)
        }
    }
}

/** A selected hop remains selected while a new catalog or its display name is being loaded. */
internal fun NodeRef.displayNameOrId(names: Map<NodeRef, String>): String =
    names[this]?.let(NodeDisplayName::core) ?: nodeId

/** A missing fixed exit is never equivalent to an automatic grant, even while labels load. */
internal fun grantExitLabel(
    groupId: String?, node: NodeRef?, names: Map<NodeRef, String>?, groups: Map<String, String>, copy: (String) -> String,
): String = when {
    groupId != null -> groups[groupId] ?: copy("策略组引用的节点已不存在")
    node == null -> copy("自动选择")
    names == null -> node.nodeId
    else -> names[node]?.let(NodeDisplayName::core) ?: copy(INVALID_EXIT_LABEL)
}
