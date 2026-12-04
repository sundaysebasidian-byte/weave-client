package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef

/** Keep raw labels and the last match for each provider-scoped ref. Null indexes every row. */
internal fun trialRouteNodeNames(
    nodes: List<ProxyNode>, selection: List<NodeRef>?, checkActive: (() -> Unit)? = null,
): Map<NodeRef, String> {
    if (selection == null) return nodes.associate { NodeRef(it.subscriptionId, it.id) to it.name }
    if (selection.isEmpty()) return emptyMap()
    val bySubscription = HashMap<String, MutableMap<String, NodeRef>>()
    for (ref in selection) bySubscription.getOrPut(ref.subscriptionId) { HashMap() }[ref.nodeId] = ref
    return buildMap {
        var index = 0
        for (node in nodes) {
            if (checkActive != null && index++ % 128 == 0) checkActive()
            // Look up the selected ref without allocating one for every unrelated catalog row.
            val target = bySubscription[node.subscriptionId]?.get(node.id)
            if (target != null) put(target, node.name)
        }
    }
}
