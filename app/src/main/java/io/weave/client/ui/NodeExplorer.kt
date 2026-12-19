package io.weave.client.ui

import androidx.compose.runtime.*
import io.weave.client.R
import io.weave.client.domain.ProxyNode

private val ProxyNode.regionHint: String?
    get() = region.takeIf { it.isNotBlank() } ?: io.weave.client.domain.ExitMonogram.of(name)

internal enum class ProbeFilter { ALL, OK, LOSS, TIMEOUT, UNKNOWN }

internal fun probeFilterFor(result: io.weave.client.core.engine.NodeHealthSnapshot?, checked: Boolean): ProbeFilter = when {
    result == null -> ProbeFilter.UNKNOWN
    result.latencyMs == null -> if (checked) ProbeFilter.TIMEOUT else ProbeFilter.UNKNOWN
    checked && result.packetLossPercent > 0 -> ProbeFilter.LOSS
    else -> ProbeFilter.OK
}

internal data class NodeFilter(
    val probe: ProbeFilter = ProbeFilter.ALL,
    val region: String? = null,
    val protocol: String? = null,
) {
    fun project(
        nodes: List<ProxyNode>, health: NodeHealthIndex, checked: Boolean, check: () -> Unit,
    ): List<ProxyNode> {
        val rows = ArrayList<ProxyNode>()
        nodes.forEachIndexed { index, node ->
            if (index % 128 == 0) check()
            if ((region == null || region == node.regionHint) &&
                (probe == ProbeFilter.ALL || probe == probeFilterFor(health[node.name], checked)) &&
                (protocol == null || protocol == node.protocol)) rows.add(node)
        }
        return rows
    }
}

@Composable
internal fun exploredNodes(
    rows: List<ProxyNode>?, filter: NodeFilter, health: NodeHealthIndex, checked: Boolean,
): List<ProxyNode>? {
    if (rows == null || filter == NodeFilter()) return rows
    val project = remember(rows, filter, health, checked) {
        { check: () -> Unit -> filter.project(rows, health, checked, check) }
    }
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
                    node.regionHint?.let(regions::add)
                    if (node.protocol.isNotBlank()) protocols.add(node.protocol)
                }
                regions.toList() to protocols.toList()
            }
        }
        val facets = rememberNodeProjection(nodes.size, project, project)
        ToolChoices(R.string.library_probe, ProbeFilter.entries, draft.probe, {
            when (it) {
                ProbeFilter.ALL -> R.string.library_all
                ProbeFilter.OK -> R.string.library_ok
                ProbeFilter.LOSS -> R.string.library_loss
                ProbeFilter.TIMEOUT -> R.string.library_timeout
                ProbeFilter.UNKNOWN -> R.string.library_unknown
            }
        }) { update(draft.copy(probe = it)) }
        ToolMenu(R.string.library_region, facets?.first.orEmpty(), draft.region) { update(draft.copy(region = it)) }
        ToolMenu(R.string.library_protocol, facets?.second.orEmpty(), draft.protocol) { update(draft.copy(protocol = it)) }
    }
}
