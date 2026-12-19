package io.weave.client.ui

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
    MANUAL(R.string.power_select),
}

internal fun ProxyNode.groupRef() = NodeRef(subscriptionId, id)

@Composable
internal fun SubscriptionTools(vm: AppViewModel, close: () -> Unit) {
    val epoch = remember { vm.groupProfileEpoch.value }
    val providers = remember { vm.subscriptions.value.filter { it.hasRuntimePayload } }
    val raw = remember { vm.nodes.value }
    val names = remember { providers.associate { it.id to it.name } }
    val nodes by produceState<List<ProxyNode>?>(null) {
        value = withContext(Dispatchers.Default) { raw.filter { it.subscriptionId in names }.distinctBy { it.groupRef() } }
    }
    val scope = rememberCoroutineScope()
    var saving by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(epoch == null) }
    if (nodes == null || epoch == null) {
        PowerSheet(R.string.power_groups, close, error = failed) { if (!failed) item { LinearProgressIndicator() } }
        return
    }
    GroupBuilder(nodes.orEmpty(), names, saving, failed, close) { group, previous ->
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
    nodes: List<ProxyNode>, names: Map<String, String>, saving: Boolean, failed: Boolean, close: () -> Unit,
    save: (CustomProxyGroup, CustomProxyGroup?) -> Unit,
) {
    var mode by remember { mutableStateOf(GroupSource.MANUAL) }
    val copy = rememberAppOwnedCopy()
    val limit = CustomProxyGroupValidator.MAX_MEMBERS
    var name by remember { mutableStateOf("") }
    var strategy by remember(mode) { mutableStateOf(CustomGroupStrategy.LOWEST_LATENCY) }
    var query by remember(mode) { mutableStateOf("") }
    var provider by remember(mode) { mutableStateOf<String?>(null) }
    var selected by remember(mode) { mutableStateOf(emptySet<NodeRef>()) }
    var review by remember(mode) { mutableStateOf(false) }
    val index = remember(nodes) { nodes.associateBy { it.groupRef() } }
    val rows by produceState<List<ProxyNode>?>(null, mode, query, provider) {
        value = null
        value = withContext(Dispatchers.Default) {
            nodes.filter { (provider == null || it.subscriptionId == provider) && it.name.contains(query.trim(), true) }
        }
    }
    val visible = rows.orEmpty()
    val show = if (review) selected.mapNotNull(index::get) else visible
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
        if (!review) {
            item { ToolMenu(R.string.power_provider, names.keys.map(::providerName), provider?.let(::providerName)) { key ->
                provider = names.keys.singleOrNull { providerName(it) == key }
            } }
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
        if (show.isEmpty() && rows != null) item { Text(stringResource(R.string.power_missing), translate = false) }
        items(show.size) { i ->
            val node = show[i]
            val ref = node.groupRef()
            val title = (if (review) "${i + 1}. " else "") + node.name
            PickRow(title, "${providerName(node.subscriptionId)} · ${node.protocol}", ref in selected) {
                if (!it) selected = selected - ref else if (selected.size < limit) selected = selected + ref
            }
        }
    }
}
