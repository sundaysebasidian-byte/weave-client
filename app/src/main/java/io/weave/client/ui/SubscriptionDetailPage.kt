package io.weave.client.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Compare
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DriveFileRenameOutline
import androidx.compose.material.icons.rounded.GridView
import androidx.compose.material.icons.rounded.Link
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Restore
import androidx.compose.material.icons.rounded.Schedule
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.weave.client.R
import io.weave.client.core.engine.QualityMatrixBuilder
import io.weave.client.core.engine.QualityMatrixRow
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionSourceKind
import io.weave.client.subscription.LocalSubscriptionNameLimit
import io.weave.client.subscription.SubscriptionAuditSeverity
import io.weave.client.ui.LocalWeaveLanguage

private enum class DetailPanel { NAME, ADDRESS, QUALITY, ADVICE }

/** One subscription on a page of its own: its picture, then its nodes. What changes it sits in the menu. */
@Composable
internal fun SubscriptionManagerDialog(
    subscription: Subscription,
    nodes: List<ProxyNode>,
    state: SubscriptionEditorState,
    health: SubscriptionHealthState,
    vpnConnected: Boolean,
    onCheckHealth: () -> Unit,
    onDismiss: () -> Unit,
    onRename: (String) -> Unit,
    onReplaceRemote: (String, String) -> Unit,
    onReplaceFile: (String, Uri) -> Unit,
    affectedRouteCount: Int,
    isDefaultRoute: Boolean,
    onDelete: () -> Unit,
    onPreviewCheckpoint: ((String) -> Unit)? = null,
    onEditManualNode: (() -> Unit)? = null,
    onCopyNode: ((ProxyNode) -> Unit)? = null,
    nodesPending: Boolean = false,
    nowMillis: Long = System.currentTimeMillis(),
    onRefresh: (() -> Unit)? = null,
    optionsOwner: AppViewModel? = null,
) {
    val editor = state.editor
    val copy = rememberAppOwnedCopy()
    val displayName = subscriptionDisplayName(subscription.name)
    val committedName = editor?.name ?: subscription.name
    val list = androidx.compose.runtime.key(subscription.id) { rememberLazyListState() }
    var editOptions by rememberSaveable(subscription.id) { mutableStateOf(false) }
    var editCadence by rememberSaveable(subscription.id) { mutableStateOf(false) }
    var editCheckpoint by rememberSaveable(subscription.id) { mutableStateOf(false) }
    var menu by rememberSaveable(subscription.id) { mutableStateOf(false) }
    var panel by rememberSaveable(subscription.id) { mutableStateOf<DetailPanel?>(null) }
    var chosenId by rememberSaveable(subscription.id) { mutableStateOf<String?>(null) }
    var hiddenOnly by rememberSaveable(subscription.id, subscription.hiddenCount > 0) { mutableStateOf(false) }
    val showingHidden = hiddenOnly && subscription.hiddenCount > 0
    val project = remember(nodes, showingHidden) {
        { check: () -> Unit -> nodes.filterIndexed { index, node ->
            if (index % 128 == 0) check()
            node.hidden == showingHidden
        } }
    }
    val displayed = if (subscription.hiddenCount > 0) rememberNodeProjection(nodes.size, project, project) else nodes
    val chosenNode = remember(nodes, chosenId) { chosenId?.let { id -> nodes.firstOrNull { it.id == id } } }
    var historyNode by remember(subscription.id) { mutableStateOf<ProxyNode?>(null) }
    var name by rememberSaveable(subscription.id, committedName) { mutableStateOf(committedName) }
    // Renaming or refreshing details can advance the editor revision without touching the source.
    // Keep the draft only while this provider and its committed source are still the same.
    val committedUrl = editor?.sourceUrl.orEmpty()
    var sourceUrl by rememberToolDraft(subscription.id, editor?.sourceKind, committedUrl) { mutableStateOf(committedUrl) }
    var revealSourceUrl by remember(subscription.id, editor?.sourceKind, committedUrl) { mutableStateOf(false) }
    var nodeQuery by rememberSaveable(subscription.id) { mutableStateOf("") }
    var confirmingDelete by remember(subscription.id) { mutableStateOf(false) }
    val visibleHealth = remember(health, subscription.hiddenCount, nodes) {
        if (subscription.hiddenCount == 0 || health.nodes.isEmpty()) health else {
            val visibleNames = nodes.filterNot { it.hidden }.mapTo(hashSetOf(), ProxyNode::name)
            health.copy(nodes = health.nodes.filter { it.name in visibleNames })
        }
    }
    val healthByName = remember(visibleHealth.nodes) {
        NodeHealthIndex(visibleHealth.nodes)
    }
    val nameHints = rememberPickerNameHints(displayed.orEmpty(), subscription.id)
    var nodeFilter by rememberSaveable(subscription.id) { mutableStateOf(NodeFilter()) }
    var comparing by rememberSaveable(subscription.id) { mutableStateOf(false) }
    var selectedIds by remember(subscription.id) { mutableStateOf(emptyList<String>()) }
    var showComparison by remember(subscription.id) { mutableStateOf(false) }
    val selected = remember(subscription.id, nodes, selectedIds) {
        currentComparisonNodes(subscription.id, nodes, selectedIds)
    }
    // A pending projection is not an authoritative empty catalog. Keep the IDs and
    // comparison intent until this provider's current nodes are resolved.
    val requestedComparisonIds = selectedIds
    LaunchedEffect(subscription.id, requestedComparisonIds, selected, nodesPending) {
        if (nodesPending || selectedIds != requestedComparisonIds) return@LaunchedEffect
        val surviving = selected.map(ProxyNode::id)
        if (selectedIds != surviving) selectedIds = surviving
        if (surviving.isEmpty()) showComparison = false
    }
    if (!nodesPending && showComparison && selected.isNotEmpty() && nameHints != null) {
        CompareNodes(selected, nameHints, healthByName, health.checkedAtMillis != null, { showComparison = false }) {
            selectedIds = selectedIds.filterNot { id -> id == it.id }
            if (selectedIds.isEmpty()) showComparison = false
        }
    }
    val searchedNodes = rememberFilteredPickerNodes(
        rememberRankedPickerNodes(displayed.orEmpty(), healthByName, nameHints = nameHints), nodeQuery,
    )
    val orderedNodes = exploredNodes(searchedNodes, nodeFilter, healthByName, health.checkedAtMillis != null)
    val qualityRows = remember(visibleHealth.nodes) { QualityMatrixBuilder.previewRows(visibleHealth.nodes) }
    // Quality previews reference names, not IDs. Only index collisions and keep long scans off Main.
    val qualityNames = if (qualityRows.isNotEmpty() && nameHints != null) {
        val project = remember(nodes, nameHints) {
            { checkActive: () -> Unit ->
                buildMap {
                    nodes.forEachIndexed { index, node ->
                        if (index % 128 == 0) checkActive()
                        if (node.alias != null || node.id in nameHints) put(node.name, pickerDisplayName(node, nameHints))
                    }
                }
            }
        }
        rememberNodeProjection(nodes.size, project, project)
    } else null
    var pickerUnavailable by remember(subscription.id) { mutableStateOf(false) }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri ->
        uri?.let { onReplaceFile(name, it) }
    }

    if (confirmingDelete) {
        WeaveDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text("删除订阅？", fontWeight = FontWeight.Bold) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(displayName, translate = false)
                    Text("删除后可在 10 秒内撤销")
                    if (affectedRouteCount > 0) {
                        Text(
                            "引用它的 $affectedRouteCount 条应用规则也会删除，这些应用随后使用默认出口。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                    }
                    if (isDefaultRoute) {
                        Text(
                            "默认出口将切换到其他订阅；没有其他订阅时保持断开，避免静默直连。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp,
                        )
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDelete) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) {
                    Text("取消")
                }
            },
        )
    }


    val ready = !state.loading && !nodesPending && displayed != null
    val canProbe = vpnConnected && !health.running && !state.running && ready && !showingHidden && nodes.size > subscription.hiddenCount
    WeaveToolScreen(
        title = displayName,
        translateTitle = false,
        onDismiss = onDismiss,
        secure = true,
        reachPage = true,
        actions = {
            HeaderActionButton(
                Icons.Rounded.Speed,
                localizedContentDescription(if (vpnConnected) "多次测速并排序" else "连接后测速"),
                onClick = onCheckHealth,
                enabled = canProbe,
                busy = health.running,
                modifier = Modifier.testTag("subscription-probe"),
            )
            if (onRefresh != null) HeaderActionButton(
                Icons.Rounded.Sync, localizedContentDescription("更新订阅"), onClick = onRefresh,
                enabled = !state.running, busy = state.running,
                modifier = Modifier.testTag("subscription-detail-refresh"),
            )
            HeaderActionButton(
                Icons.Rounded.MoreHoriz, stringResource(R.string.more_actions), onClick = { menu = true },
                enabled = !state.loading, modifier = Modifier.testTag("subscription-menu"),
            )
        },
    ) {
        LazyColumn(
            state = list,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("subscription-detail-list"),
            contentPadding = PaddingValues(
                start = WeaveUiTokens.screenHorizontal, end = WeaveUiTokens.screenHorizontal, top = 12.dp, bottom = 24.dp,
            ),
        ) {
            spacedItem(key = "picture", contentType = "picture") {
                DetailPicture(subscription, nodes.size.takeIf { ready } ?: subscription.nodeCount, nowMillis, state.running)
            }
            if (subscription.hiddenCount > 0) spacedItem(key = "hidden") {
                FilterChip(showingHidden, {
                    hiddenOnly = !showingHidden
                    nodeQuery = ""
                    nodeFilter = NodeFilter()
                    selectedIds = emptyList()
                    showComparison = false
                    comparing = false
                }, label = { Text(stringResource(R.string.hidden_node_count, subscription.hiddenCount), translate = false) },
                    modifier = Modifier.heightIn(min = 48.dp).testTag("subscription-hidden-count"))
            }
            editor?.importCounts?.takeIf { it.skippedTotal > 0 }?.let { counts -> spacedItem(key = "skipped") { SkippedNodesText(counts) } }
            if (health.error != null) spacedItem(key = "probe-error") {
                Text(health.error, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            val problem = state.error
            if (pickerUnavailable || problem != null) spacedItem(key = "error") {
                Text(
                    if (pickerUnavailable) stringResource(R.string.subscription_file_picker_unavailable) else problem.orEmpty(),
                    color = MaterialTheme.colorScheme.error, fontSize = 13.sp, translate = !pickerUnavailable,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            if (state.audit != null) spacedItem(key = "audit") {
                state.audit?.let { audit ->
                    val auditColor = when (audit.severity) {
                        SubscriptionAuditSeverity.CLEAN -> MaterialTheme.colorScheme.secondary
                        SubscriptionAuditSeverity.REVIEW -> MaterialTheme.colorScheme.tertiary
                        SubscriptionAuditSeverity.BLOCKED -> MaterialTheme.colorScheme.error
                    }
                    LiquidGlassPanel(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(WeaveUiTokens.radiusSmall),
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text("订阅安全审计", color = auditColor, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                            Text(
                                "${audit.summary} · ${audit.oldNodeCount} → ${audit.newNodeCount} 节点",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 16.sp,
                            )
                            audit.findings.take(3).forEach { finding ->
                                Text(
                                    "· ${finding.title}：${finding.detail}",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 16.sp,
                                )
                            }
                        }
                    }
                }
            }
            if (health.checkedAtMillis != null && visibleHealth.nodes.isNotEmpty()) spacedItem(key = "metrics") {
                val summary = remember(visibleHealth.nodes) { SubscriptionProbeSummary.fromNodes(visibleHealth.nodes) }
                val available = summary.availableNodes
                // The same three measured values as before, as compact tiles.
                // A missing value stays "—"; no tile is invented for DNS/TLS.
                WeaveMetricGrid(
                    metrics = listOf(
                        WeaveMetric(
                            label = copy("可用"),
                            value = "$available/${visibleHealth.nodes.size}",
                            tone = when {
                                available == 0 -> WeaveStatusTone.CRITICAL
                                available < visibleHealth.nodes.size -> WeaveStatusTone.CAUTION
                                else -> WeaveStatusTone.POSITIVE
                            },
                        ),
                        WeaveMetric(
                            label = copy("中位延迟"),
                            value = summary.medianLatencyMs?.let { "$it ms" } ?: "—",
                        ),
                        WeaveMetric(label = "P95", value = summary.worstP95Ms?.let { "$it ms" } ?: "—"),
                    ),
                )
            }
            if (!ready) spacedItem(key = "loading") {
                WeaveBusy(Modifier.padding(12.dp).size(24.dp).testTag("subscription-nodes-loading"))
            } else {
                if (nodes.size > 1 || nodeFilter != NodeFilter() || shouldShowSubscriptionNodeSearch(nodes.size, nodeQuery)) {
                    spacedItem(key = "find", contentType = "find") {
                        val focus = androidx.compose.ui.platform.LocalFocusManager.current
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            Box(Modifier.weight(1f)) {
                                LibrarySearchField(
                                    "搜索节点或协议", "subscription-node-search", nodeQuery,
                                    onQueryChange = { nodeQuery = boundedSearchInput(it, 120) },
                                    onSearch = { focus.clearFocus() }, horizontalPadding = 0.dp,
                                )
                            }
                            NodeTools(displayed.orEmpty(), nodeFilter) { nodeFilter = it }
                        }
                    }
                }
                if (orderedNodes == null || nameHints == null) {
                    spacedItem(key = "sorting") { WeaveBusy(Modifier.padding(12.dp).size(24.dp)) }
                } else if (orderedNodes.isEmpty()) {
                    spacedItem(key = "empty", contentType = "subscription-empty") {
                        WeaveStateBlock(title = "没有匹配的节点", icon = WeaveIcons.Servers)
                    }
                } else itemsIndexed(orderedNodes, key = { _, it -> "node.${it.id}" }, contentType = { _, _ -> "subscription-node" }) { index, node ->
                    val chosen = comparing && node in selected
                    DetailNodeRow(
                        node = node,
                        first = index == 0, last = index == orderedNodes.lastIndex,
                        displayName = pickerDisplayName(node, nameHints),
                        health = healthByName[node.name],
                        checked = health.checkedAtMillis != null,
                        chosen = if (comparing) chosen else null,
                        enabled = !comparing || chosen || selected.size < 3,
                        showProtocol = nodeQuery.isNotBlank(),
                        onClick = {
                            if (!comparing) chosenId = node.id
                            else selectedIds = if (chosen) selected.filterNot { it.id == node.id }.map(ProxyNode::id)
                                else (selected.map(ProxyNode::id) + node.id).take(3)
                        },
                    )
                }
            }
        }
        if (comparing) Row(
            Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(
                onClick = { comparing = false; selectedIds = emptyList(); showComparison = false },
                modifier = Modifier.testTag("node-compare-cancel"),
            ) { Text("取消") }
            Button(
                onClick = { showComparison = true }, enabled = !nodesPending && selected.isNotEmpty(),
                modifier = Modifier.weight(1f).heightIn(min = WeaveUiTokens.minTouchTarget).testTag("node-compare-show"),
            ) { Text("${stringResource(R.string.library_compare)} · ${selected.size}/3", translate = false) }
        }
        chosenNode?.let { node ->
            NodeDetailPage(node, pickerDisplayName(node, nameHints.orEmpty()), optionsOwner,
                healthByName[node.name], health, canProbe, onCheckHealth,
                onHistory = { chosenId = null; historyNode = node },
                onCopy = onCopyNode?.takeUnless { state.running }?.let { copyNode ->
                    { chosenId = null; copyNode(node) }
                },
                onEdit = onEditManualNode?.takeIf { subscription.manualNode && !state.running }?.let { edit ->
                    { chosenId = null; edit() }
                },
                close = { chosenId = null })
        }
        historyNode?.let { node ->
            NodeProbeHistoryDialog(subscription.id, node, health.checkedAtMillis) { historyNode = null }
        }
        if (menu) {
            fun leave(action: () -> Unit): () -> Unit = { menu = false; action() }
            val source = when {
                subscription.manualNode -> stringResource(R.string.net_manual)
                editor == null || editor.sourceKind == SubscriptionSourceKind.UNKNOWN -> copy("来源未知")
                else -> copy(editor.sourceKind.label)
            }
            val idle = !state.running
            WeaveSheet({ menu = false }) {
                WeaveActionRow(Icons.Rounded.DriveFileRenameOutline, "订阅名称", leave { panel = DetailPanel.NAME }, enabled = idle)
                if (!subscription.manualNode) WeaveActionRow(
                    Icons.Rounded.Link, stringResource(R.string.subscription_address), leave { panel = DetailPanel.ADDRESS },
                    Modifier.testTag("subscription-source"), supporting = source, enabled = idle,
                    translateTitle = false, translateSupporting = false,
                )
                if (subscription.remote) WeaveActionRow(
                    Icons.Rounded.Schedule, "此订阅的更新周期", leave { editCadence = true }, enabled = idle,
                )
                if (!subscription.manualNode && optionsOwner != null) WeaveActionRow(
                    Icons.Rounded.Tune, "订阅设置", leave { editOptions = true },
                    Modifier.testTag("subscription-options"), enabled = idle,
                )
                if (onPreviewCheckpoint != null) WeaveActionRow(
                    Icons.Rounded.Restore, "本地恢复点", leave { editCheckpoint = true }, enabled = idle,
                )
                if (displayed.orEmpty().size > 1 && ready && !showingHidden) WeaveActionRow(
                    Icons.Rounded.Compare, stringResource(R.string.library_compare),
                    leave { comparing = true; selectedIds = emptyList(); showComparison = false },
                    Modifier.testTag("node-compare"), translateTitle = false,
                )
                if (qualityRows.isNotEmpty()) WeaveActionRow(Icons.Rounded.GridView, "质量矩阵", leave { panel = DetailPanel.QUALITY })
                if (!showingHidden && !displayed.isNullOrEmpty()) WeaveActionRow(WeaveIcons.Sparkle, "手动推荐", leave { panel = DetailPanel.ADVICE })
                WeaveActionRow(Icons.Rounded.DeleteOutline, "删除订阅", leave { confirmingDelete = true }, enabled = idle)
            }
        }
        when (panel) {
            null -> Unit
            DetailPanel.NAME -> WeaveFormSheet(
                onDismissRequest = { panel = null },
                title = { Text("订阅名称") },
                text = {
                    OutlinedTextField(
                        value = name, onValueChange = { name = LocalSubscriptionNameLimit.truncate(it) }, singleLine = true,
                        placeholder = { Text("未命名订阅") },
                        enabled = !state.running, modifier = Modifier.fillMaxWidth().testTag("subscription-name"),
                    )
                },
                confirmButton = {
                    Button(
                        onClick = { panel = null; onRename(name.trim()) },
                        enabled = !state.running && name.isNotBlank() && name.trim() != committedName.trim(),
                    ) { Text("保存名称") }
                },
                dismissButton = { TextButton(onClick = { panel = null }) { Text("取消") } },
            )
            DetailPanel.ADDRESS -> WeaveFormSheet(
                onDismissRequest = { panel = null },
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
                title = { Text(stringResource(R.string.subscription_address), translate = false) },
                text = {
                    Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        PrivateInput {
                            OutlinedTextField(
                                value = sourceUrl,
                                onValueChange = { sourceUrl = it.take(8193) },
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                                supportingText = if (hasWideLinkPunctuation(sourceUrl)) {
                                    { Text("链接中有全角符号，请检查冒号、斜杠等是否为半角。") }
                                } else null,
                                label = {
                                    Text(
                                        if (editor?.sourceKind ==
                                            io.weave.client.domain.SubscriptionSourceKind.REMOTE
                                        ) {
                                            "HTTPS 订阅地址"
                                        } else {
                                            "改为 HTTPS 订阅地址（可选）"
                                        },
                                    )
                                },
                                singleLine = true,
                                enabled = !state.running,
                                visualTransformation = if (revealSourceUrl) {
                                    VisualTransformation.None
                                } else {
                                    PasswordVisualTransformation()
                                },
                                trailingIcon = if (sourceUrl.isNotEmpty()) {
                                    {
                                        IconButton(
                                            onClick = { revealSourceUrl = !revealSourceUrl },
                                        ) {
                                            Icon(
                                                if (revealSourceUrl) {
                                                    WeaveIcons.EyeOff
                                                } else {
                                                    WeaveIcons.Eye
                                                },
                                                contentDescription = if (revealSourceUrl) {
                                                    localizedContentDescription("隐藏订阅地址")
                                                } else {
                                                    localizedContentDescription("显示订阅地址")
                                                },
                                            )
                                        }
                                    }
                                } else {
                                    null
                                },
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        TextButton(
                            modifier = Modifier.flushStart(),
                            onClick = {
                                panel = null
                                pickerUnavailable = false
                                try {
                                    filePicker.launch(SUBSCRIPTION_FILE_TYPES)
                                } catch (_: ActivityNotFoundException) {
                                    pickerUnavailable = true
                                } catch (_: SecurityException) {
                                    pickerUnavailable = true
                                }
                            },
                            enabled = !state.running,
                        ) { Text("选择文件替换") }
                    }
                },
                confirmButton = {
                    Button(
                        onClick = { panel = null; pickerUnavailable = false; onReplaceRemote(committedName, sourceUrl) },
                        enabled = !state.running && editor != null && sourceUrl.isNotBlank(),
                    ) { Text("更新远程订阅") }
                },
                dismissButton = { TextButton(onClick = { panel = null }) { Text("取消") } },
            )
            DetailPanel.QUALITY -> WeaveSheet({ panel = null }, title = "质量矩阵") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    qualityRows.forEach { row -> QualityMatrixEntry(row, qualityNames?.get(row.name) ?: NodeDisplayName.core(row.name)) }
                }
            }
            DetailPanel.ADVICE -> WeaveSheet({ panel = null }, title = "手动推荐") {
                Column(Modifier.padding(horizontal = 14.dp)) { ManualScenarioPanel(subscription, displayed.orEmpty(), visibleHealth) }
            }
        }
        // Windows restored after recreation stack in composition order, so these belong inside the page.
        if (editOptions && optionsOwner != null) SubscriptionOptionsSheet(subscription.id, subscription.remote,
            vpnConnected, optionsOwner::subscriptionOptions, optionsOwner::saveSubscriptionOptions) { editOptions = false }
        if (editCadence) SourceCadenceDialog(subscription.id) { editCadence = false }
        if (editCheckpoint && onPreviewCheckpoint != null) {
            SubscriptionCheckpointDialog(subscription.id, { editCheckpoint = false }, { generation ->
                editCheckpoint = false; onPreviewCheckpoint(generation)
            })
        }
    }
}

/** Compare current provider rows by stable scoped IDs, preserving the user's tap order. */
internal fun currentComparisonNodes(provider: String, nodes: List<ProxyNode>, selectedIds: List<String>): List<ProxyNode> {
    if (selectedIds.isEmpty()) return emptyList()
    return selectedIds.mapNotNull { id -> nodes.firstOrNull { it.subscriptionId == provider && it.id == id && !it.hidden } }
}

/** What is left in the ring, the figures behind it beside it. A plan without a limit shows its nodes instead. */
@Composable
private fun DetailPicture(subscription: Subscription, count: Int, nowMillis: Long, busy: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val copy = rememberAppOwnedCopy()
    val quota = subscription.quota
    val expiry = subscriptionExpiryStatus(quota?.expireAtMillis, nowMillis)
    val left = subscription.remainingBytes?.let(io.weave.client.domain.TrafficFormat::bytes)
    val date = quota?.expireAtMillis?.takeIf { it > 0 }?.let { at ->
        val tag = LocalStagedWeaveLocale.current?.languageTag ?: LocalReleasedAppCopy.current?.renderer?.languageTag
            ?: LocalWeaveLanguage.current.localeTag
        val zone = java.util.TimeZone.getDefault()
        remember(tag, at, zone) {
            java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, java.util.Locale.forLanguageTag(tag))
                .apply { timeZone = zone }.format(java.util.Date(at))
        }
    }
    val tag = LocalStagedWeaveLocale.current?.languageTag ?: LocalReleasedAppCopy.current?.renderer?.languageTag
        ?: LocalWeaveLanguage.current.localeTag
    val zone = java.util.TimeZone.getDefault()
    val updated = remember(subscription.updatedAtMillis, nowMillis, tag, zone) {
        subscriptionLastUpdatedText(subscription.updatedAtMillis, nowMillis, tag, zone)
    }
    LiquidGlassPanel(Modifier.fillMaxWidth().padding(bottom = 8.dp).testTag("subscription-picture")) {
        Row(
            Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(20.dp),
        ) {
            if (left != null) {
                val grown = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceIn(1f, 1.3f)
                SubscriptionRing(quota, nowMillis, Modifier.size(116.dp * grown), subscription.enabled, busy, stroke = 8.dp) {
                    Column(
                        Modifier.semantics(mergeDescendants = true) {}.padding(horizontal = 12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(stringResource(R.string.library_left), color = scheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp,
                            maxLines = 1, translate = false)
                        Text(left.substringBefore(' '), style = MaterialTheme.typography.headlineLarge.merge(TabularNumbers).copy(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.Medium),
                            maxLines = 1, translate = false)
                        Text(left.substringAfter(' '), color = scheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp,
                            maxLines = 1, translate = false)
                    }
                }
            }
            if (left == null) NodeOrbit(count, Modifier.size(104.dp), most = 24)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (quota != null && (left != null || quota.usedBytes > 0 || quota.incompleteCounters)) {
                    WeaveFact(copy("已用"), if (quota.incompleteCounters || quota.usedBytes < 0) "—" else io.weave.client.domain.TrafficFormat.bytes(quota.usedBytes))
                }
                if (quota != null && quota.totalBytes > 0) WeaveFact(stringResource(R.string.library_quota), io.weave.client.domain.TrafficFormat.bytes(quota.totalBytes))
                if (date != null) WeaveFact(
                    copy(if (expiry == SubscriptionExpiryStatus.EXPIRED) "已到期" else "到期"), date,
                    when (expiry) {
                        SubscriptionExpiryStatus.EXPIRED -> scheme.error
                        SubscriptionExpiryStatus.EXPIRING_SOON -> scheme.tertiary
                        else -> scheme.onSurface
                    },
                )
                if (left == null) WeaveFact(copy("节点"), count.toString())
                if (subscription.remote || subscription.updatedAtMillis != null) {
                    WeaveFact(stringResource(R.string.library_last_updated),
                        updated ?: stringResource(R.string.library_unknown))
                }
            }
        }
    }
}

/** Everything above the nodes keeps a gap below it; the nodes themselves join into one card. */
private fun androidx.compose.foundation.lazy.LazyListScope.spacedItem(key: Any, contentType: Any? = null, content: @Composable () -> Unit) =
    item(key, contentType) { Box(Modifier.fillMaxWidth().padding(bottom = 8.dp)) { content() } }

/** The same row as in the exit picker: a name and a line as long as its delay. */
@Composable
private fun DetailNodeRow(
    node: ProxyNode,
    first: Boolean,
    last: Boolean,
    displayName: String,
    health: io.weave.client.core.engine.NodeHealthSnapshot?,
    checked: Boolean,
    chosen: Boolean?,
    enabled: Boolean,
    showProtocol: Boolean,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val language = LocalWeaveLanguage.current
    val staged = LocalStagedWeaveLocale.current
    val released = LocalReleasedAppCopy.current
    val evidence = remember(health, checked, language, staged, released) {
        nodeProbeResultText(health, checked, language, staged, released).replace('\n', ' ')
    }
    Row(
        Modifier
            .fillMaxWidth()
            .listPiece(first, last, chosen == true)
            .then(
                if (chosen == null) Modifier.clickable(role = Role.Button, onClick = onClick)
                else Modifier.toggleable(chosen, enabled = enabled, role = Role.Checkbox, onValueChange = { onClick() }).testTag("compare-${node.id}"),
            )
            .semantics { stateDescription = "${node.protocol} $evidence" }
            .heightIn(min = 54.dp)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                displayName, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 20.sp, maxLines = 3,
                color = if (chosen == true) weaveOnSelectedColor() else scheme.onSurface.copy(alpha = if (enabled) 1f else 0.45f),
                overflow = TextOverflow.Ellipsis, translate = false,
            )
            if (showProtocol) Text(node.protocol, color = scheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, translate = false)
        }
        Spacer(Modifier.width(10.dp))
        DelayLine(health, checked)
    }
}

@Composable
private fun QualityMatrixEntry(row: QualityMatrixRow, displayName: String) {
    val copy = rememberAppOwnedCopy()
    val scoreColor = when {
        row.stabilityScore == null -> MaterialTheme.colorScheme.onSurfaceVariant
        row.stabilityScore >= 85 -> MaterialTheme.colorScheme.secondary
        row.stabilityScore >= 65 -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.error
    }
    LiquidGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(WeaveUiTokens.radiusSmall),
        elevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 11.dp, vertical = 9.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            // The stability label is a trailing node status too; it now sits under the full-width
            // name rather than competing with it for the Row.
            Text(
                displayName,
                translate = false,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth(),
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                // The ranking score is already a 0–100 value; the bar draws exactly that value
                // and is omitted when the core produced no score.
                row.stabilityScore?.let { score ->
                    WeaveMeterBar(
                        fraction = score / 100f,
                        color = scoreColor,
                        modifier = Modifier.width(44.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(
                    row.stabilityScore?.let { "$it · ${row.stabilityLabel}" } ?: "未完成",
                    color = scoreColor,
                    fontWeight = FontWeight.SemiBold,
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                )
            }
            Text(
                buildString {
                    append(row.protocol)
                    append(" · ")
                    append(copy("中位"))
                    append(" ${row.medianLatencyMs ?: "—"} ms")
                    append(" · ")
                    append(row.p95LatencyMs?.let { "P95 ${it}ms" } ?: "P95—")
                    append(" · ")
                    append(copy("抖动"))
                    append(" ")
                    append(row.jitterMs?.toString() ?: "—")
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                translate = false,
            )
            Text(
                probeResultText(
                    row.totalSamples,
                    row.successfulSamples,
                    LocalWeaveLanguage.current,
                    staged = LocalStagedWeaveLocale.current,
                    released = LocalReleasedAppCopy.current,
                ),
                translate = false, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
