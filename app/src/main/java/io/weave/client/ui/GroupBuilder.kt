package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.weave.client.routing.*

private enum class GroupSource(val title: Int) {
    MANUAL(R.string.power_select), FAVORITES(R.string.power_saved), REGIONS(R.string.library_region),
    QUALITY(R.string.library_probe), REPAIR(R.string.power_repair),
}

internal fun ProxyNode.groupRef() = NodeRef(subscriptionId, id)

@Composable
internal fun GroupTools(vm: AppViewModel, close: () -> Unit) {
    val epoch = remember { vm.groupProfileEpoch.value }
    val subscriptions = vm.displaySubscriptions()
    val raw = remember { vm.nodes.value }
    val names = remember(subscriptions) { subscriptions.filter { it.hasRuntimePayload }.associate { it.id to it.name } }
    val nodes by produceState<List<ProxyNode>?>(null, names) {
        value = withContext(Dispatchers.Default) { raw.filter { it.subscriptionId in names }.distinctBy { it.groupRef() } }
    }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(epoch == null) }
    if (nodes == null || epoch == null) {
        PowerSheet(R.string.power_groups, close, error = failed) { if (!failed) item { LinearProgressIndicator() } }
        return
    }
    val favorites = remember { vm.favoriteNodes.value }
    val owner = remember { Any() }
    val health by vm.subscriptionHealth.collectAsStateWithLifecycle()
    DisposableEffect(owner) { onDispose { vm.selectRouteHealthSubscription(owner, null) } }
    val groups = remember { vm.customGroups.value }
    GroupBuilder(nodes.orEmpty(), groups, names, favorites, saving, failed, close, health,
        { vm.selectRouteHealthSubscription(owner, it) }, { vm.checkRouteSubscriptionHealth(owner, it) }) { group, previous ->
        if (!saving) {
            saving = true
            scope.launch {
                val result = vm.saveCustomGroup(epoch, group, previous)
                saving = false
                if (result.isSuccess) close() else failed = true
            }
        }
    }
}

@Composable
internal fun GroupBuilder(
    nodes: List<ProxyNode>, groups: List<CustomProxyGroup>, names: Map<String, String>, favorites: Set<String>, saving: Boolean, failed: Boolean, close: () -> Unit,
    health: SubscriptionHealthState, observe: (String?) -> Unit, probe: (String) -> Unit,
    save: (CustomProxyGroup, CustomProxyGroup?) -> Unit,
) {
    var mode by rememberSaveable { mutableStateOf(GroupSource.MANUAL) }
    val copy = rememberAppOwnedCopy()
    val limit = CustomProxyGroupValidator.MAX_MEMBERS
    var name by rememberSaveable { mutableStateOf("") }
    var strategy by rememberSaveable(mode) { mutableStateOf(if (mode == GroupSource.REGIONS) CustomGroupStrategy.FAILOVER else CustomGroupStrategy.LOWEST_LATENCY) }
    var query by rememberSaveable(mode) { mutableStateOf("") }
    var provider by rememberSaveable(mode) { mutableStateOf<String?>(null) }
    var selected by rememberSaveable(mode, stateSaver = groupMembersSaver) { mutableStateOf(emptySet<NodeRef>()) }
    var review by remember(mode) { mutableStateOf(false) }
    val index = remember(nodes) { nodes.associateBy { it.groupRef() } }
    if (mode == GroupSource.REPAIR) {
        LaunchedEffect(Unit) { observe(null) }
        RepairGroups(groups, index, names, saving, failed, close, { mode = it }, save)
        return
    }
    val regions by produceState<Map<String, List<NodeRef>>?>(null, mode) {
        if (mode == GroupSource.REGIONS) value = withContext(Dispatchers.Default) {
            nodes.filterNot { it.hidden }.mapNotNull { node -> ExitMonogram.of(node.name)?.let { it to node.groupRef() } }
                .groupBy({ it.first }, { it.second }).toSortedMap()
        }
    }
    val pickedFavorites = remember(nodes, favorites) {
        nodes.filter { "${it.subscriptionId}/${it.id}" in favorites }
    }
    var maxDelay by rememberSaveable { mutableIntStateOf(300) }
    var maxLoss by rememberSaveable { mutableIntStateOf(0) }
    val quality = mode == GroupSource.QUALITY
    LaunchedEffect(quality, provider) { observe(provider.takeIf { quality }) }
    val samples = health.takeIf { quality && provider != null && it.subscriptionId == provider && !it.running }
    val scores = remember(samples) { NodeHealthIndex(samples?.nodes.orEmpty()) }
    val rows by produceState<List<ProxyNode>?>(null, mode, query, provider, samples, maxDelay, maxLoss) {
        value = null
        value = withContext(Dispatchers.Default) {
            val pool = if (mode == GroupSource.FAVORITES) pickedFavorites else nodes
            val scoped = pool.filter { !it.hidden && (provider == null || it.subscriptionId == provider) }
            val ranked = if (quality) rankedCandidates(scoped, scores, maxDelay, maxLoss) else scoped
            ranked.filter { it.name.contains(query.trim(), true) || it.alias?.contains(query.trim(), true) == true }
        }
    }
    val visible = rows.orEmpty()
    val show = when {
        review -> selected.mapNotNull(index::get)
        mode == GroupSource.REGIONS -> emptyList()
        else -> visible
    }
    fun providerName(id: String) = "${names[id]} · ${id.takeLast(5)}"
    PowerSheet(R.string.power_groups, close, saving, failed,
        apply = if (name.isNotBlank() && selected.size in 1..limit && review) ({
            save(CustomProxyGroup(name = name, strategy = strategy, members = selected.toList()), null)
        }) else null,
        bar = {
            PowerTabs(GroupSource.entries, mode, { it.title }) { mode = it }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} / $limit")
                PowerButton(if (review) R.string.power_select else R.string.power_review, "review-group", selected.isNotEmpty() || review) {
                    review = !review
                }
                PowerButton(R.string.library_reset, "clear-group") { selected = emptySet(); review = false }
            }
        }) {
        item {
            OutlinedTextField(name, { name = it.take(40) }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.library_name), translate = false) })
        }
        item { PickValue(R.string.power_strategy, CustomGroupStrategy.entries, strategy, { copy(it.label) }) { strategy = it } }
        if (!review && mode == GroupSource.REGIONS) {
            if (regions == null) item { LinearProgressIndicator() }
            if (regions?.isEmpty() == true) item { Text(stringResource(R.string.power_missing), translate = false) }
            regions.orEmpty().forEach { (code, members) ->
                item {
                    val included = members.count { it in selected }
                    val remaining = limit - selected.size
                    val label = java.util.Locale.Builder().setRegion(code).build().displayCountry
                    PickRow("$code · $label", "$included / ${members.size}", included > 0) {
                        selected = if (it) selected + members.take(remaining) else selected - members.toSet()
                    }
                }
            }
        }
        if (mode == GroupSource.FAVORITES && !review) item {
            Text("★ ${pickedFavorites.size} / ${favorites.size}", translate = false)
            PowerButton(R.string.power_seed, "seed-favorites", pickedFavorites.isNotEmpty()) {
                selected = pickedFavorites.take(limit).mapTo(linkedSetOf()) { it.groupRef() }
                review = true
            }
        }
        if (!review && mode != GroupSource.REGIONS) {
            item { ToolMenu(R.string.power_provider, names.keys.map(::providerName), provider?.let(::providerName)) { key ->
                provider = names.keys.singleOrNull { providerName(it) == key }
            } }
            if (quality) item {
                PowerButton(R.string.power_probe, "probe-group", !health.running && provider != null) { provider?.let(probe) }
                if (health.running) LinearProgressIndicator()
                else if (samples?.error != null) Text(stringResource(R.string.power_failed), translate = false)
                Text("≤ $maxDelay ms · ${stringResource(R.string.library_loss)} ≤ $maxLoss%", translate = false)
                Slider(maxDelay.toFloat(), { maxDelay = it.toInt() }, valueRange = 50f..1500f)
                Slider(maxLoss.toFloat(), { maxLoss = it.toInt() }, valueRange = 0f..90f)
            }
            item {
                OutlinedTextField(query, { query = it }, modifier = Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text(stringResource(android.R.string.search_go), translate = false) })
            }
            item {
                if (rows == null) LinearProgressIndicator()
                else PowerButton(R.string.library_all, "all-members", visible.isNotEmpty() && visible.size <= limit &&
                    (selected + visible.map { it.groupRef() }).size <= limit) { selected = selected + visible.map { it.groupRef() } }
            }
        }
        if (mode != GroupSource.REGIONS && show.isEmpty() && rows != null) item { Text(stringResource(R.string.power_missing), translate = false) }
        items(show.size) { i ->
            val node = show[i]
            val ref = node.groupRef()
            if (review && i > 0) {
                PowerButton(R.string.power_promote, "top-$i") { selected = linkedSetOf(ref) + selected }
            }
            val title = (if (review) "${i + 1}. " else "") + (node.alias ?: node.name)
            val metric = if (quality && provider == node.subscriptionId) scores[node.name]?.let {
                " · ${it.latencyMs ?: "—"} ms · ${it.packetLossPercent}%"
            }.orEmpty() else ""
            PickRow(title, "${providerName(node.subscriptionId)} · ${node.protocol}$metric", ref in selected) {
                if (!it) selected = selected - ref else if (selected.size < limit) selected = selected + ref
            }
        }
    }
}

internal fun rankedCandidates(
    nodes: List<ProxyNode>, scores: NodeHealthIndex, maxDelay: Int, maxLoss: Int,
): List<ProxyNode> {
    val counts = nodes.groupingBy { it.name }.eachCount()
    return nodes.filter { node ->
        val score = scores[node.name] ?: return@filter false
        counts[node.name] == 1 && score.successfulSamples > 0 &&
            score.latencyMs != null && score.latencyMs <= maxDelay && score.packetLossPercent <= maxLoss
    }.sortedBy { scores[it.name]?.qualityScoreMs }
}

internal fun repairGroup(group: CustomProxyGroup, swaps: Map<NodeRef, NodeRef>): CustomProxyGroup {
    require(!group.advanced && group.nodeRefs.containsAll(swaps.keys))
    fun replace(ref: NodeRef) = swaps[ref] ?: ref
    val next = group.copy(
        entry = group.entry?.let(::replace), via = group.via.map(::replace),
        entryFallbacks = group.entryFallbacks.map(::replace), members = group.members.map(::replace),
    )
    require(next.nodeRefs.distinct().size == group.nodeRefs.size)
    return CustomProxyGroupValidator.normalize(next)
}

@Composable
private fun RepairGroups(
    groups: List<CustomProxyGroup>, index: Map<NodeRef, ProxyNode>, names: Map<String, String>,
    saving: Boolean, failed: Boolean, close: () -> Unit, switch: (GroupSource) -> Unit,
    save: (CustomProxyGroup, CustomProxyGroup?) -> Unit,
) {
    val broken = remember(groups, index) { groups.filter { g -> !g.advanced && g.nodeRefs.any { it !in index } } }
    var id by remember { mutableStateOf(broken.firstOrNull()?.id) }
    val group = broken.firstOrNull { it.id == id }
    val missing = group?.nodeRefs.orEmpty().filterNot(index::containsKey)
    var swaps by rememberToolDraft(id) { mutableStateOf(emptyMap<NodeRef, NodeRef>()) }
    var search by rememberSaveable(id) { mutableStateOf("") }
    val options = remember(index, group, swaps, search) {
        val used = group?.nodeRefs.orEmpty().toSet() + swaps.values
        index.keys.filter { ref ->
            val node = index.getValue(ref)
            ref !in used && !node.hidden && (node.name.contains(search.trim(), true) ||
                node.alias?.contains(search.trim(), true) == true)
        }
    }
    PowerSheet(R.string.power_repair, close, saving, failed,
        apply = if (group != null && swaps.size == missing.size) ({
            save(repairGroup(group, swaps), group)
        }) else null,
        bar = { PowerTabs(GroupSource.entries, GroupSource.REPAIR, { it.title }, switch) }) {
        if (group == null) item { Text(stringResource(R.string.power_missing) + " · 0", translate = false) }
        else {
            item { PickValue(R.string.power_groups, broken, group, { it.name }) { id = it.id } }
            item {
                OutlinedTextField(search, { search = it }, singleLine = true,
                    label = { Text(stringResource(android.R.string.search_go), translate = false) })
                PowerButton(R.string.library_reset, "reset-swaps") { swaps = emptyMap() }
            }
            items(group.nodeRefs.size) { i ->
                val ref = group.nodeRefs[i]
                val node = index[ref]
                val slot = if (ref in group.members) "→ ${group.members.indexOf(ref) + 1}" else "⇢ ${i + 1}"
                Text("$slot · " + (node?.alias ?: node?.name ?: "${names[ref.subscriptionId].orEmpty()} / …${ref.nodeId.takeLast(8)}"), translate = false)
                if (node == null) PickValue(R.string.power_replace, options + listOfNotNull(swaps[ref]), swaps[ref], {
                    "${names[it.subscriptionId]} · ${index[it]?.alias ?: index[it]?.name} · …${it.nodeId.takeLast(5)}"
                }) { swaps = swaps + (ref to it) }
            }
        }
    }
}
