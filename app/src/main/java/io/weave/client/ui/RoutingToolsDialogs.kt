package io.weave.client.ui

import io.weave.client.R

import androidx.compose.ui.res.stringResource

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.core.diagnostics.LensState
import io.weave.client.core.diagnostics.RouteLens
import io.weave.client.core.diagnostics.RouteLensQuery
import io.weave.client.domain.AppRoute
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun LocalRouteRulesDialog(
    state: LocalRouteRuleState,
    onAdd: (LocalRuleType, String, LocalRuleAction, (Boolean) -> Unit) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
    groups: Map<String, String> = emptyMap(),
    onBatch: LocalRuleCommit? = null,
    onGroupAdd: (LocalRuleType, String, String, (Boolean) -> Unit) -> Unit = { _, _, _, done -> done(false) },
) {
    val copy = rememberAppOwnedCopy()
    var workshop by remember { mutableStateOf(false) }
    if (workshop && onBatch != null) RuleWorkshop(state.rules, onBatch) { workshop = false }
    val precedence = remember(state.rules) { io.weave.client.routing.LocalRuleOrder.explain(state.rules) }
    var group by remember { mutableStateOf<String?>(null) }
    var type by remember { mutableStateOf(LocalRuleType.DOMAIN_SUFFIX) }
    var action by remember { mutableStateOf(LocalRuleAction.DIRECT) }
    var draft by remember { mutableStateOf(LocalRuleValueDraft()) }

    WeaveDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("本地域名 / IP 规则", fontWeight = FontWeight.Bold)
                if (onBatch != null) PowerButton(io.weave.client.R.string.power_rules, "rule-workshop") { workshop = true }
                Text(
                    "只在本机生效；应用规则优先于这里的规则",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 580.dp),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                item {
                    Text(
                        "规则按列表从上到下匹配。域名和 CIDR 会在连接前编译为 Mihomo 规则，不解析、不上传输入内容。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
                item {
                    // Every option is visible as a chip; the old buttons cycled blindly through
                    // values. Selection still only changes the local form state.
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("规则类型", style = MaterialTheme.typography.labelLarge)
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            LocalRuleType.entries.forEach { option ->
                                androidx.compose.material3.FilterChip(
                                    selected = type == option,
                                    onClick = { type = option },
                                    label = { Text(option.label) },
                                )
                            }
                        }
                        Text("命中后", style = MaterialTheme.typography.labelLarge)
                        androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            LocalRuleAction.entries.forEach { option ->
                                androidx.compose.material3.FilterChip(
                                    selected = group == null && action == option,
                                    onClick = { group = null; action = option },
                                    label = { Text(option.label) },
                                )
                            }
                            groups.forEach { (id, label) ->
                                androidx.compose.material3.FilterChip(selected = group == id,
                                    onClick = { group = id; action = LocalRuleAction.REJECT }, label = { Text(label, translate = false) })
                            }
                        }
                    }
                }
                item {
                    OutlinedTextField(
                        value = draft.value,
                        onValueChange = { draft = LocalRuleValueDraft(it) },
                        label = {
                            Text(
                                when (type) {
                                    LocalRuleType.EXPRESSION -> "(*.example.test | api.test) & tcp & port:443"
                                    LocalRuleType.DOMAIN_SERVICE -> "+.example.test:443/tcp+udp"
                                    LocalRuleType.DOMAIN -> "例如 example.com"
                                    LocalRuleType.DOMAIN_SUFFIX -> "例如 google.com"
                                    LocalRuleType.DOMAIN_KEYWORD -> "例如 ads"
                                    LocalRuleType.IP_CIDR -> "例如 203.0.113.0/24"
                                    LocalRuleType.IP_CIDR6 -> "例如 2001:db8::/32"
                                },
                            )
                        },
                        singleLine = true,
                        isError = state.error != null || draft.exceedsLimit,
                        supportingText = if (draft.exceedsLimit) ({ Text("规则值长度无效") }) else null,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    Button(
                        onClick = {
                            val submitted = draft
                            val submittedType = type
                            val submittedAction = action
                            if (submitted.canAdd) {
                                val selected = group
                                val complete: (Boolean) -> Unit = { added ->
                                    if (added && draft === submitted && type == submittedType && action == submittedAction && group == selected) {
                                        draft = LocalRuleValueDraft()
                                    }
                                }
                                if (selected == null) onAdd(submittedType, submitted.value, submittedAction, complete)
                                else if (selected in groups) onGroupAdd(submittedType, submitted.value, selected, complete)
                            }
                        },
                        enabled = draft.canAdd && (group == null || group in groups),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(Icons.Rounded.Add, contentDescription = null)
                        Spacer(Modifier.width(7.dp))
                        Text("添加规则")
                    }
                }
                state.error?.let { message ->
                    item {
                        WeaveNotice(icon = Icons.Rounded.Warning, message = message, tone = WeaveStatusTone.CRITICAL)
                    }
                }
                if (state.rules.isEmpty()) {
                    item {
                        WeaveStateBlock(
                            title = stringResource(R.string.rules_empty_help),
                            icon = WeaveIcons.Policy,
                        )
                    }
                }
                itemsIndexed(
                    items = state.rules,
                    key = { _, rule -> rule.id },
                    contentType = { _, _ -> "local-route-rule" },
                ) { position, rule ->
                    LiquidGlassPanel(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(15.dp),
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("#${position + 1}", style = MaterialTheme.typography.bodySmall, translate = false, modifier = Modifier.padding(end = 8.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    rule.value,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    translate = false,
                                )
                                precedence[rule.id]?.let { hint ->
                                    val label = copy(if (hint.fullyCovered) "完全覆盖" else "部分重叠")
                                    Text("$label · #${hint.earlierIndex + 1}", translate = false, style = MaterialTheme.typography.labelSmall)
                                }
                                val owner = rule.groupId
                                val output = if (owner == null) copy(rule.action.label) else groups[owner] ?: copy("阻止")
                                Text(
                                    "${copy(rule.type.label)} · $output", translate = false,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            var confirmDelete by remember(rule.id) { mutableStateOf(false) }
                            if (confirmDelete) {
                                WeaveDialog(
                                    onDismissRequest = { confirmDelete = false },
                                    title = { Text(androidx.compose.ui.res.stringResource(io.weave.client.R.string.settings_delete_confirm_title), translate = false) },
                                    text = { Text(androidx.compose.ui.res.stringResource(io.weave.client.R.string.settings_delete_confirm_body, rule.value), translate = false) },
                                    confirmButton = {
                                        TextButton(onClick = { confirmDelete = false; onDelete(rule.id) }) {
                                            Text("删除", color = MaterialTheme.colorScheme.error)
                                        }
                                    },
                                    dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
                                )
                            }
                            WeaveSwitch(
                                checked = rule.enabled,
                                onCheckedChange = { onToggle(rule.id, it) },
                            )
                            IconButton(onClick = { confirmDelete = true }) {
                                Icon(Icons.Rounded.DeleteOutline, contentDescription = localizedContentDescription("删除规则"))
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

private enum class RouteLensTransport { TCP, UDP }

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun RouteLensDialog(
    routes: List<AppRoute>,
    mode: RoutingMode,
    defaultTarget: RouteTarget?,
    preferences: NetworkPreferences,
    localRules: List<LocalRouteRule>,
    onDismiss: () -> Unit,
    usableGroups: Map<String, String> = emptyMap(),
    services: ServiceRoutes? = null,
) {
    var packageName by remember { mutableStateOf(routes.firstOrNull()?.packageName.orEmpty()) }
    var appName by remember { mutableStateOf(routes.firstOrNull()?.appName.orEmpty()) }
    var domain by remember { mutableStateOf("example.com") }
    var ip by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("443") }
    var protocol by remember { mutableStateOf(RouteLensTransport.TCP) }
    // An explanation belongs to one query and one version of the rules being explained.
    var submission by remember(packageName, appName, domain, ip, port, protocol, routes, mode, defaultTarget, preferences, localRules, usableGroups, services) {
        mutableStateOf<RouteLensSubmission?>(null)
    }
    val error = (submission as? RouteLensSubmission.Invalid)?.message
    val result = (submission as? RouteLensSubmission.Explained)?.result

    val listState = rememberLazyListState()
    var showLive by remember { mutableStateOf(false) }
    // Run after composition, not while the previous list is still being measured. A repeat
    // submission of identical data also needs to reveal the answer.
    var reveal by remember { mutableIntStateOf(0) }
    LaunchedEffect(reveal) {
        if (reveal != 0) listState.scrollToItem(0)
    }
    // Opening the offline form never mounts the live recorder. Back returns to the same draft.
    if (showLive) {
        WeaveDialog(
            onDismissRequest = { showLive = false },
            title = { Text(stringResource(R.string.route_live_history), translate = false) },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()).testTag("route-lens-live")) {
                    ConnectionTracePanel(routes, mode, defaultTarget) { selection ->
                        // No destination is recorded. Keep the user's offline domain and IP draft.
                        packageName = selection.app.packageName
                        appName = selection.app.label
                        port = selection.entry.port.toString()
                        protocol = if (selection.entry.protocol == 17) RouteLensTransport.UDP else RouteLensTransport.TCP
                        submission = null
                        showLive = false
                        reveal++
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showLive = false }, modifier = Modifier.testTag("route-lens-back")) {
                    Text("返回")
                }
            },
        )
        return
    }
    WeaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("路由解释", fontWeight = FontWeight.Bold) },
        text = {
            val focus = LocalFocusManager.current
            LazyColumn(
                state = listState,
                modifier = Modifier.heightIn(max = 560.dp).testTag("route-lens-content"),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                // A stable first key prevents LazyColumn from moving the viewport back to the
                // previous first item when an answer arrives or a draft edit invalidates it.
                item(key = "lens-feedback") {
                    if (error != null) {
                        WeaveNotice(
                            icon = Icons.Rounded.Warning, message = error, tone = WeaveStatusTone.CRITICAL,
                            modifier = Modifier.testTag("route-lens-error")
                                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        )
                    } else if (result != null) {
                        WeaveToolSection(
                            icon = Icons.Rounded.Route,
                            title = stringResource(R.string.route_simulated_result),
                            translateTitle = false,
                            modifier = Modifier.semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                        ) {
                            Text(
                                "${result.query.domain}:${result.query.port} · ${result.query.protocol}",
                                modifier = Modifier.testTag("route-lens-result"),
                                fontWeight = FontWeight.Bold,
                                translate = false,
                            )
                            val copy = rememberAppOwnedCopy()
                            val target = when (result.targetKind) {
                                RouteKind.FIXED, RouteKind.GROUP -> result.target
                                else -> copy(result.target)
                            }
                            Text(
                                "${copy(result.matchedRule)}${result.service?.let { " · " + stringResource(it.title) }.orEmpty()} → $target",
                                translate = false,
                                color = MaterialTheme.colorScheme.secondary,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    } else {
                        Text(
                            "只模拟本机规则，不执行网络请求",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                        )
                    }
                }
                item(key = "lens-domain") {
                    OutlinedTextField(
                        value = domain,
                        onValueChange = { domain = it.take(253) },
                        label = { Text("域名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("route-lens-domain"),
                    )
                }
                item(key = "lens-transport") {
                    AdaptiveHeadingAction(
                        heading = { modifier ->
                            OutlinedTextField(
                                value = port,
                                onValueChange = { port = capRouteLensPortDraft(it) },
                                label = { Text("端口") },
                                singleLine = true,
                                modifier = modifier.testTag("route-lens-port"),
                            )
                        },
                        action = {
                            Column(Modifier.padding(start = 8.dp)) {
                                Text("协议", style = MaterialTheme.typography.labelMedium)
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                    RouteLensTransport.entries.forEach { option ->
                                        androidx.compose.material3.FilterChip(
                                            selected = protocol == option,
                                            onClick = { protocol = option },
                                            label = { Text(option.name, translate = false) },
                                        )
                                    }
                                }
                            }
                        },
                    )
                }
                item(key = "lens-run") {
                    Button(
                        onClick = {
                            focus.clearFocus()
                            submission = submitRouteLens(domain, port) { parsedPort ->
                                RouteLens.evaluate(
                                    query = RouteLensQuery(
                                        packageName = packageName.trim(),
                                        appName = appName.trim().ifBlank { "未指定应用" },
                                        domain = domain.trim(),
                                        ip = ip.trim().ifBlank { null },
                                        port = parsedPort,
                                        protocol = protocol.name,
                                    ),
                                    routes = routes,
                                    mode = mode,
                                    defaultTarget = defaultTarget,
                                    preferences = preferences,
                                    localRules = localRules,
                                    usableGroups = usableGroups,
                                    serviceExits = services?.exits.orEmpty(),
                                    serviceCatalog = services?.catalog,
                                )
                            }
                            reveal++
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget)
                            .testTag("route-lens-run"),
                    ) {
                        Icon(WeaveIcons.Eye, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(7.dp))
                        Text("解释这条连接", textAlign = TextAlign.Center)
                    }
                }
                item(key = "lens-ip") {
                    OutlinedTextField(
                        value = ip,
                        onValueChange = { ip = it.take(45) },
                        label = { Text("IP（可选，用于 CIDR 规则）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("route-lens-ip"),
                    )
                }
                item(key = "lens-appName") {
                    OutlinedTextField(
                        value = appName,
                        onValueChange = { appName = it.take(80) },
                        label = { Text("应用名称（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("route-lens-app"),
                    )
                }
                item(key = "lens-packageName") {
                    OutlinedTextField(
                        value = packageName,
                        onValueChange = { packageName = it.take(160) },
                        label = { Text("应用包名（用于匹配规则）") },
                        placeholder = { Text("com.example.app") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("route-lens-package"),
                    )
                }
                result?.let { explanation ->
                    items(
                        items = explanation.checks,
                        contentType = { "route-lens-check" },
                    ) { check ->
                        LensCheckRow(check)
                    }
                }
                item(key = "lens-live-entry") {
                    WeaveActionRow(
                        icon = Icons.Rounded.Route,
                        title = stringResource(R.string.route_live_history),
                        onClick = { focus.clearFocus(); showLive = true },
                        modifier = Modifier.testTag("route-lens-open-live"),
                    )
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

@Composable
private fun LensCheckRow(check: io.weave.client.core.diagnostics.RouteLensCheck) {
    val (icon, color, label) = when (check.state) {
        LensState.VERIFIED -> Triple(Icons.Rounded.CheckCircle, MaterialTheme.colorScheme.secondary, "已确认")
        LensState.ATTENTION -> Triple(Icons.Rounded.Warning, MaterialTheme.colorScheme.error, "注意")
        LensState.UNKNOWN -> Triple(WeaveIcons.Info, MaterialTheme.colorScheme.tertiary, "未知")
        LensState.NOT_TESTED -> Triple(Icons.Rounded.MoreHoriz, MaterialTheme.colorScheme.onSurfaceVariant, "未测试")
    }
    WeaveEvidenceRow(
        icon = icon,
        color = color,
        stateLabel = label,
        title = check.title,
        detail = check.detail,
    )
}
