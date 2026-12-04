package io.weave.client.ui

import io.weave.client.R

import androidx.compose.ui.res.stringResource

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.Manifest
import android.graphics.Bitmap
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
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
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForwardIos
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PhotoLibrary
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.QrCodeScanner
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.VisibilityOff
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text as MaterialText
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.TextUnit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.core.content.ContextCompat
import io.weave.client.BuildConfig
import io.weave.client.apps.InstalledApp
import io.weave.client.core.diagnostics.LensState
import io.weave.client.core.diagnostics.PrivacyObservation
import io.weave.client.core.diagnostics.PrivacyObservationReport
import io.weave.client.core.diagnostics.RouteLens
import io.weave.client.core.diagnostics.RouteLensQuery
import io.weave.client.data.RecoveryState
import io.weave.client.core.engine.QualityMatrixBuilder
import io.weave.client.core.engine.QualityMatrixRow
import io.weave.client.core.ipquality.IpQualityCheck
import io.weave.client.core.ipquality.IpQualityReport
import io.weave.client.core.ipquality.IpQualityState
import io.weave.client.policy.PolicyPack
import io.weave.client.policy.PolicyPackIntegrity
import io.weave.client.domain.AppRoute
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DashboardState
import io.weave.client.domain.DistributionProfile
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsRoutingMode
import io.weave.client.domain.DnsTransport
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.NavigationItem
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.StrategyScope
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.transfer.QrCodeGenerator
import io.weave.client.domain.WeaveAppearanceGroup
import io.weave.client.domain.WeavePalette
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.LocalWeaveLanguage
import io.weave.client.ui.theme.LocalWeavePalette
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType
import io.weave.client.subscription.SubscriptionAuditSeverity
import java.text.DateFormat
import java.util.Date

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun LocalRouteRulesDialog(
    state: LocalRouteRuleState,
    onAdd: (LocalRuleType, String, LocalRuleAction, (Boolean) -> Unit) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
    groups: Map<String, String> = emptyMap(),
    onGroupAdd: (LocalRuleType, String, String, (Boolean) -> Unit) -> Unit = { _, _, _, done -> done(false) },
) {
    val copy = rememberAppOwnedCopy()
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
                            icon = Icons.Rounded.Policy,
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
                            Text("#${position + 1}", fontSize = 11.sp, translate = false, modifier = Modifier.padding(end = 8.dp))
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
                                    fontSize = 11.sp,
                                )
                            }
                            WeaveSwitch(
                                checked = rule.enabled,
                                onCheckedChange = { onToggle(rule.id, it) },
                            )
                            IconButton(onClick = { onDelete(rule.id) }) {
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

@Composable
internal fun RouteLensDialog(
    routes: List<AppRoute>,
    mode: RoutingMode,
    defaultTarget: RouteTarget?,
    preferences: NetworkPreferences,
    localRules: List<LocalRouteRule>,
    onDismiss: () -> Unit,
    usableGroups: Map<String, String> = emptyMap(),
) {
    var packageName by remember { mutableStateOf(routes.firstOrNull()?.packageName.orEmpty()) }
    var appName by remember { mutableStateOf(routes.firstOrNull()?.appName.orEmpty()) }
    var domain by remember { mutableStateOf("example.com") }
    var ip by remember { mutableStateOf("") }
    var port by remember { mutableStateOf("443") }
    var protocol by remember { mutableStateOf(RouteLensTransport.TCP) }
    // An explanation belongs to one query and one version of the rules being explained.
    var submission by remember(packageName, appName, domain, ip, port, protocol, routes, mode, defaultTarget, preferences, localRules) {
        mutableStateOf<RouteLensSubmission?>(null)
    }
    val error = (submission as? RouteLensSubmission.Invalid)?.message
    val result = (submission as? RouteLensSubmission.Explained)?.result

    WeaveDialog(
        onDismissRequest = onDismiss,
        title = {
            Column {
                Text("路由解释", fontWeight = FontWeight.Bold)
                Text(
                    "只模拟本机规则，不执行网络请求",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 560.dp).testTag("route-lens-content"),
                verticalArrangement = Arrangement.spacedBy(9.dp),
            ) {
                item { ConnectionTracePanel(routes, mode, defaultTarget) { route ->
                    packageName = route.packageName
                    appName = route.appName
                } }
                item {
                    OutlinedTextField(
                        value = ip,
                        onValueChange = { ip = it.take(45) },
                        label = { Text("IP（可选，用于 CIDR 规则）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("route-lens-ip"),
                    )
                }
                item {
                    OutlinedTextField(
                        value = appName,
                        onValueChange = { appName = it.take(80) },
                        label = { Text("应用名称（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    OutlinedTextField(
                        value = packageName,
                        onValueChange = { packageName = it.take(160) },
                        label = { Text("应用包名（用于匹配规则）") },
                        placeholder = { Text("com.example.app") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    OutlinedTextField(
                        value = domain,
                        onValueChange = { domain = it.take(253) },
                        label = { Text("域名") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                item {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = port,
                            onValueChange = { port = capRouteLensPortDraft(it) },
                            label = { Text("端口") },
                            singleLine = true,
                            modifier = Modifier.weight(1f),
                        )
                        Column {
                            Text("协议", style = MaterialTheme.typography.labelMedium)
                            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                RouteLensTransport.entries.forEach { option ->
                                    androidx.compose.material3.FilterChip(
                                        selected = protocol == option,
                                        onClick = { protocol = option },
                                        label = { Text(option.name, translate = false) },
                                    )
                                }
                            }
                        }
                    }
                }
                item {
                    Button(
                        onClick = {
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
                                )
                            }
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget),
                    ) {
                        Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(7.dp))
                        Text("解释这条连接", textAlign = TextAlign.Center)
                    }
                }
                error?.let { message ->
                    item(key = "lens-error", contentType = "lens-error") {
                        WeaveNotice(icon = Icons.Rounded.Warning, message = message, tone = WeaveStatusTone.CRITICAL)
                    }
                }
                result?.let { explanation ->
                    // Local simulation result only (RouteLens.evaluate); the checks below are its
                    // own evidence list, rendered by LensCheckRow / WeaveEvidenceRow.
                    item(key = "lens-result", contentType = "lens-result") {
                        WeaveToolSection(icon = Icons.Rounded.Route, title = "路由解释") {
                            Text(
                                "${explanation.query.domain}:${explanation.query.port} · ${explanation.query.protocol}",
                                modifier = Modifier.testTag("route-lens-result"),
                                fontWeight = FontWeight.Bold,
                                translate = false,
                            )
                            Text(
                                "${explanation.matchedRule} → ${explanation.target}",
                                color = MaterialTheme.colorScheme.secondary,
                                fontSize = 13.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                    items(
                        items = explanation.checks,
                        contentType = { "route-lens-check" },
                    ) { check ->
                        LensCheckRow(check)
                    }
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
        LensState.UNKNOWN -> Triple(Icons.Rounded.Info, MaterialTheme.colorScheme.tertiary, "未知")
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
