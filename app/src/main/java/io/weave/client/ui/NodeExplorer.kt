package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.domain.ProxyNode
import io.weave.client.subscription.multiplierLabel
import io.weave.client.subscription.nodeMultiplier

internal val ProxyNode.regionHint: String?
    get() = region.takeIf { it.isNotBlank() } ?: io.weave.client.domain.ExitMonogram.of(name)

internal enum class ProbeFilter { ALL, OK, LOSS, TIMEOUT, UNKNOWN }

internal fun probeFilterFor(result: io.weave.client.core.engine.NodeHealthSnapshot?, checked: Boolean): ProbeFilter = when {
    result == null -> ProbeFilter.UNKNOWN
    result.latencyMs == null -> if (checked) ProbeFilter.TIMEOUT else ProbeFilter.UNKNOWN
    checked && result.packetLossPercent > 0 -> ProbeFilter.LOSS
    else -> ProbeFilter.OK
}

internal enum class NodeOrder { DEFAULT, LATENCY, JITTER, P95, NAME }

internal data class NodeFilter(
    val order: NodeOrder = NodeOrder.DEFAULT,
    val probe: ProbeFilter = ProbeFilter.ALL,
    val region: String? = null,
    val protocol: String? = null,
    val multiplier: Double? = null,
) : java.io.Serializable {
    fun project(
        nodes: List<ProxyNode>, health: NodeHealthIndex, checked: Boolean, check: () -> Unit,
    ): List<ProxyNode> {
        val rows = ArrayList<ProxyNode>()
        nodes.forEachIndexed { index, node ->
            if (index % 128 == 0) check()
            if ((region == null || region == node.regionHint) &&
                (probe == ProbeFilter.ALL || probe == probeFilterFor(health[node.name], checked)) &&
                (protocol == null || protocol == node.protocol) &&
                (multiplier == null || nodeMultiplier(node.name) == multiplier)) rows.add(node)
        }
        check()
        when (order) {
            NodeOrder.DEFAULT -> Unit
            NodeOrder.NAME -> rows.sortWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.alias ?: it.name })
            else -> {
                // An owned zero- or one-row result is already sorted. Retain the
                // numeric branch's key, pre/post-sort and output cancellation polls.
                if (rows.size < 2) {
                    if (rows.isNotEmpty()) check()
                    check()
                    check()
                    if (rows.isNotEmpty()) check()
                    return rows
                }
                // At most 31 bits for a List index and 33 for signed Int score plus null.
                // Flip the sign bit before the signed primitive sort to obtain unsigned order.
                val keys = LongArray(rows.size)
                rows.forEachIndexed { index, node ->
                    if (index % 128 == 0) check()
                    val sample = health[node.name]
                    val metric = when (order) {
                        NodeOrder.LATENCY -> sample?.latencyMs
                        NodeOrder.JITTER -> sample?.jitterMs
                        NodeOrder.P95 -> sample?.p95LatencyMs
                        else -> null
                    }
                    val rank = metric?.let { it.toLong() - Int.MIN_VALUE } ?: (1L shl 32)
                    keys[index] = ((rank shl 31) or index.toLong()) xor Long.MIN_VALUE
                }
                check()
                keys.sort()
                check()
                return List(keys.size) { index ->
                    if (index % 128 == 0) check()
                    rows[(keys[index] and Int.MAX_VALUE.toLong()).toInt()]
                }
            }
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
                val rates = sortedSetOf<Double>()
                nodes.forEachIndexed { index, node ->
                    if (index % 128 == 0) check()
                    node.regionHint?.let(regions::add)
                    nodeMultiplier(node.name)?.let(rates::add)
                    if (node.protocol.isNotBlank()) protocols.add(node.protocol)
                }
                Triple(regions.toList(), protocols.toList(), rates.map(::multiplierLabel))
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
        ToolChoices(R.string.library_sort, NodeOrder.entries, draft.order, {
            when (it) {
                NodeOrder.DEFAULT -> R.string.library_default
                NodeOrder.LATENCY -> R.string.library_latency
                NodeOrder.JITTER -> R.string.library_jitter
                NodeOrder.P95 -> R.string.library_p95
                NodeOrder.NAME -> R.string.library_name
            }
        }) { update(draft.copy(order = it)) }
        ToolMenu(R.string.node_multiplier, facets?.third.orEmpty(), draft.multiplier?.let(::multiplierLabel)) {
            update(draft.copy(multiplier = it?.removeSuffix("×")?.toDoubleOrNull()))
        }
        ToolMenu(R.string.library_region, facets?.first.orEmpty(), draft.region) { update(draft.copy(region = it)) }
        ToolMenu(R.string.library_protocol, facets?.second.orEmpty(), draft.protocol) { update(draft.copy(protocol = it)) }
    }
}

@Composable
internal fun CompareNodes(
    selected: List<ProxyNode>,
    names: Map<String, String>,
    health: NodeHealthIndex,
    checked: Boolean,
    dismiss: () -> Unit,
    remove: (ProxyNode) -> Unit,
) {
    WeaveFormSheet(
        onDismissRequest = dismiss,
        title = { Text(stringResource(R.string.library_compare), translate = false) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                for (node in selected) {
                    val result = health[node.name]
                    val name = pickerDisplayName(node, names)
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(name, modifier = Modifier.weight(1f), translate = false)
                        IconButton(onClick = { remove(node) }) {
                            Icon(Icons.Rounded.Close, stringResource(R.string.library_remove, name))
                        }
                    }
                    NodeHealthEvidence(node.protocol, result, checked)
                    val metrics = listOf(
                        R.string.library_latency to result?.latencyMs,
                        R.string.library_jitter to result?.jitterMs,
                        R.string.library_p95 to result?.p95LatencyMs,
                    )
                    for ((label, delay) in metrics) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(stringResource(label), modifier = Modifier.weight(1f), translate = false)
                            Text(delay?.let { "$it ms" } ?: "—", translate = false)
                        }
                    }
                    HorizontalDivider()
                }
            }
        },
        confirmButton = {
            TextButton(onClick = dismiss) { Text(stringResource(android.R.string.ok), translate = false) }
        },
    )
}
