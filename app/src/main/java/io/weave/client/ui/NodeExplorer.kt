package io.weave.client.ui

import androidx.compose.runtime.*
import io.weave.client.R
import io.weave.client.domain.ProxyNode

internal data class NodeFilter(
    val region: String? = null,
    val protocol: String? = null,
) {
    fun project(nodes: List<ProxyNode>, check: () -> Unit): List<ProxyNode> {
        val rows = ArrayList<ProxyNode>()
        nodes.forEachIndexed { index, node ->
            if (index % 128 == 0) check()
            if ((region == null || region == node.region) &&
                (protocol == null || protocol == node.protocol)) rows.add(node)
        }
        return rows
    }
}

@Composable
internal fun exploredNodes(rows: List<ProxyNode>?, filter: NodeFilter): List<ProxyNode>? {
    if (rows == null || filter == NodeFilter()) return rows
    val project = remember(rows, filter) { { check: () -> Unit -> filter.project(rows, check) } }
    return rememberNodeProjection(rows.size, project, project)
}

@Composable
internal fun NodeTools(nodes: List<ProxyNode>, current: NodeFilter, apply: (NodeFilter) -> Unit) {
    LibraryTools("node-tools", current, NodeFilter(), apply) { draft, update ->
        val project = remember(nodes) {
            { check: () -> Unit ->
                val regions = sortedSetOf<String>()
                val protocols = sortedSetOf<String>()
                nodes.forEachIndexed { index, node ->
                    if (index % 128 == 0) check()
                    if (node.region.isNotBlank()) regions.add(node.region)
                    if (node.protocol.isNotBlank()) protocols.add(node.protocol)
                }
                regions.toList() to protocols.toList()
            }
        }
        val facets = rememberNodeProjection(nodes.size, project, project)
        ToolMenu(R.string.library_region, facets?.first.orEmpty(), draft.region) { update(draft.copy(region = it)) }
        ToolMenu(R.string.library_protocol, facets?.second.orEmpty(), draft.protocol) { update(draft.copy(protocol = it)) }
    }
}
