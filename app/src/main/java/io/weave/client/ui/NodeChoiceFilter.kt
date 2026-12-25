package io.weave.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.NodeRef

/** Share and hop pickers display provider order. The reserved hop list contains at most eight refs. */
internal fun filterNodeChoices(
    nodes: List<ProxyNode>, query: String, reserved: List<NodeRef> = emptyList(), checkActive: () -> Unit = {},
): List<ProxyNode> {
    val needle = query.trim()
    if (reserved.isEmpty() && needle.isEmpty()) return nodes
    // Two or fewer reserved hops are cheaper to compare directly. Longer chains need only
    // one scoped lookup per candidate instead of rechecking every hop.
    val byProvider = if (reserved.size < 3) null else buildMap<String, MutableSet<String>> {
        for (ref in reserved) getOrPut(ref.subscriptionId) { HashSet() }.add(ref.nodeId)
    }
    val folded = CaseFoldNeedle(needle)
    return nodes.filterIndexed { index, node ->
        if (index % 128 == 0) checkActive()
        (needle.isEmpty() || folded.foundIn(node.name) || node.alias?.let(folded::foundIn) == true) &&
            if (byProvider == null) reserved.none { it.subscriptionId == node.subscriptionId && it.nodeId == node.id }
            else byProvider[node.subscriptionId]?.contains(node.id) != true
    }
}

@Composable
internal fun rememberNodeChoices(
    nodes: List<ProxyNode>, query: String, reserved: List<NodeRef> = emptyList(),
): List<ProxyNode>? {
    val picker = remember(nodes, reserved) {
        RankedPickerNodes(Any(), nodes) { rows, term, check -> filterNodeChoices(rows, term, reserved, check) }
    }
    if (reserved.isEmpty() || query.isNotBlank()) return rememberFilteredPickerNodes(picker, query)
    val project = remember(picker) { picker.Search("")::run }
    return rememberNodeProjection(nodes.size, picker.scope, project)
}
