package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.R
import io.weave.client.core.diagnostics.LensState
import io.weave.client.core.diagnostics.RouteLens
import io.weave.client.core.diagnostics.RouteLensQuery
import io.weave.client.domain.AppRoute
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.routing.LocalRouteRule

private enum class RouteLensTransport { TCP, UDP }

/** Where one connection would go, drawn as its way through the rules. Nothing is sent. */
@OptIn(ExperimentalLayoutApi::class)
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
    // No app is assumed: the icons below choose one.
    var packageName by rememberSaveable { mutableStateOf("") }
    var appName by rememberSaveable { mutableStateOf("") }
    var options by rememberSaveable { mutableStateOf(false) }
    var details by rememberSaveable { mutableStateOf(false) }
    var domain by rememberSaveable { mutableStateOf("example.com") }
    var ip by rememberSaveable { mutableStateOf("") }
    var port by rememberSaveable { mutableStateOf("443") }
    var protocol by rememberSaveable { mutableStateOf(RouteLensTransport.TCP) }
    // An explanation belongs to one query and one version of the rules being explained.
    var submission by remember(packageName, appName, domain, ip, port, protocol, routes, mode, defaultTarget, preferences, localRules, usableGroups, services) {
        mutableStateOf<RouteLensSubmission?>(null)
    }
    val error = (submission as? RouteLensSubmission.Invalid)?.message
    val result = (submission as? RouteLensSubmission.Explained)?.result

    val listState = rememberLazyListState()
    var showLive by rememberSaveable { mutableStateOf(false) }
    // Run after composition, not while the previous list is still being measured. A repeat
    // submission of identical data also needs to reveal the answer.
    var reveal by remember { mutableIntStateOf(0) }
    LaunchedEffect(reveal) {
        if (reveal == 0) return@LaunchedEffect
        val answer = if (options) (if (routes.isEmpty()) 4 else 5) else 0
        listState.scrollToItem(answer)
        // The answer takes its height a frame later; until then the end of the list stops the scroll short.
        androidx.compose.runtime.withFrameNanos {}
        // The keyboard comes and goes on its own time and would leave the answer below the fold.
        kotlinx.coroutines.withTimeoutOrNull(1_000) {
            androidx.compose.runtime.snapshotFlow { listState.layoutInfo.viewportSize to listState.layoutInfo.totalItemsCount }
                .collect { listState.scrollToItem(answer) }
        }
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
                        options = true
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
    val focus = LocalFocusManager.current
    fun run() {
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
                    serviceCatalog = services?.catalog, customServices = services?.custom.orEmpty(),
                )
            }
            reveal++
    }
    WeaveToolScreen(
        title = "路由解释",
        onDismiss = onDismiss,
        actions = {
            HeaderActionButton(
                Icons.Rounded.Route, stringResource(R.string.route_live_history), { focus.clearFocus(); showLive = true },
                Modifier.testTag("route-lens-open-live"),
            )
            HeaderActionButton(
                Icons.Rounded.Tune, stringResource(R.string.more_actions), { options = !options },
                Modifier.testTag("route-lens-more"), emphasized = options,
            )
        },
    ) {
        LazyColumn(
            state = listState,
            modifier = Modifier.weight(1f).fillMaxWidth().testTag("route-lens-content"),
            contentPadding = PaddingValues(
                start = WeaveUiTokens.screenHorizontal, end = WeaveUiTokens.screenHorizontal, top = 8.dp, bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "lens-domain") {
                OutlinedTextField(
                    value = domain,
                    onValueChange = { domain = it.take(253) },
                    label = { Text("域名") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                    keyboardActions = KeyboardActions(onGo = { run() }),
                    trailingIcon = {
                        IconButton(onClick = ::run, modifier = Modifier.testTag("route-lens-run")) {
                            Icon(
                                Icons.AutoMirrored.Rounded.ArrowForward, localizedContentDescription("解释这条连接"),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    },
                    modifier = Modifier.fillMaxWidth().testTag("route-lens-domain"),
                )
            }
            if (routes.isNotEmpty()) item(key = "lens-apps") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(routes, key = { it.packageName }) { route ->
                        val chosen = route.packageName == packageName
                        Box(
                            Modifier
                                .clip(RoundedCornerShape(WeaveUiTokens.radiusMedium))
                                .background(if (chosen) weaveSelectedColor() else Color.Transparent)
                                .selectable(chosen, role = Role.RadioButton) {
                                    packageName = if (chosen) "" else route.packageName
                                    appName = if (chosen) "" else route.appName
                                }
                                .semantics { contentDescription = route.appName }
                                .padding(5.dp),
                        ) {
                            RouteAppBadge(
                                artwork = rememberRouteIconArtwork(route.packageName, 38.dp),
                                monogram = route.monogram, tint = route.tint, size = 40.dp, imageSize = 36.dp, radius = 12.dp,
                            )
                        }
                    }
                }
            }
            if (options) {
                item(key = "lens-transport") {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                        OutlinedTextField(
                            value = port, onValueChange = { port = capRouteLensPortDraft(it) }, label = { Text("端口") }, singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.weight(1f).testTag("route-lens-port"),
                        )
                        RouteLensTransport.entries.forEach { option ->
                            FilterChip(selected = protocol == option, onClick = { protocol = option }, label = { Text(option.name, translate = false) })
                        }
                    }
                }
                item(key = "lens-ip") {
                    OutlinedTextField(
                        value = ip, onValueChange = { ip = it.take(45) }, label = { Text("IP（可选，用于 CIDR 规则）") }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("route-lens-ip"),
                    )
                }
                item(key = "lens-packageName") {
                    OutlinedTextField(
                        value = packageName,
                        onValueChange = { typed ->
                            packageName = typed.take(160)
                            appName = routes.firstOrNull { it.packageName == packageName }?.appName.orEmpty()
                        },
                        label = { Text("应用包名（用于匹配规则）") }, placeholder = { Text("com.example.app", translate = false) }, singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("route-lens-package"),
                    )
                }
            }
            // A stable key keeps the viewport where it is when an answer arrives or is withdrawn.
            item(key = "lens-feedback") {
                if (error != null) WeaveNotice(
                    icon = Icons.Rounded.Warning, message = error, tone = WeaveStatusTone.CRITICAL,
                    modifier = Modifier.testTag("route-lens-error")
                        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
                )
                if (result != null) LensPath(result) else if (error == null) LensPending()
            }
            if (result != null) {
                val notes = result.checks.filter {
                    // The drawing already names the rule and the exit.
                    details || it.state == LensState.ATTENTION && it.detail != result.matchedRule && it.detail != result.target
                }
                items(notes, key = { "check." + it.title }, contentType = { "route-lens-check" }) { LensCheckRow(it) }
                item(key = "lens-details") {
                    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        IconButton(onClick = { details = !details }, modifier = Modifier.testTag("route-lens-details")) {
                            Icon(
                                Icons.Rounded.ExpandMore, stringResource(R.string.more_actions),
                                Modifier.rotate(if (details) 180f else 0f), tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** The empty track a request will take, before one is asked about. */
@Composable
private fun LensPending() {
    val grey = MaterialTheme.colorScheme.outline.copy(alpha = 0.35f)
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp).clearAndSetSemantics {}) {
        LensStation(grey, first = true, line = grey) {}
        repeat(4) { LensStation(grey, hollow = true, line = grey) {} }
        LensStation(grey, line = grey) {}
        Box(
            Modifier.fillMaxWidth().height(50.dp).drawBehind {
                drawRoundRect(
                    grey, cornerRadius = androidx.compose.ui.geometry.CornerRadius(WeaveUiTokens.radiusMedium.toPx()),
                    style = androidx.compose.ui.graphics.drawscope.Stroke(
                        1.4.dp.toPx(), pathEffect = androidx.compose.ui.graphics.PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx())),
                    ),
                )
            },
        )
    }
}

/** Request, the gates it passed unmatched, the rule that caught it, and the exit it leads to. */
@Composable
private fun LensPath(result: io.weave.client.core.diagnostics.RouteLensResult) {
    val scheme = MaterialTheme.colorScheme
    val copy = rememberAppOwnedCopy()
    val dot = when (result.targetKind) {
        RouteKind.DIRECT -> RouteDot.DIRECT
        RouteKind.BLOCK, null -> RouteDot.BLOCK
        else -> RouteDot.PROXY
    }
    val tint = routeDotColor(dot)
    val target = when (result.targetKind) {
        RouteKind.FIXED, RouteKind.GROUP -> result.target
        else -> copy(result.target)
    }
    val passed = when {
        result.matchedRule.startsWith("安全拦截") || result.matchedRule == "全局直连模式" -> 0
        result.matchedRule.startsWith("应用规则") -> 1
        result.localRule != null -> 2
        result.service != null || result.customService != null -> 3
        else -> 4
    }
    Column(
        Modifier.fillMaxWidth().padding(vertical = 8.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        LensStation(scheme.outline, first = true, line = scheme.outline.copy(alpha = 0.4f)) {
            Text(
                "${result.query.domain}:${result.query.port} · ${result.query.protocol}", translate = false,
                style = MaterialTheme.typography.titleMedium, modifier = Modifier.testTag("route-lens-result"),
            )
        }
        repeat(passed) { LensStation(scheme.outline, hollow = true, line = scheme.outline.copy(alpha = 0.4f)) {} }
        LensStation(tint, line = tint, above = scheme.outline.copy(alpha = 0.4f)) {
            Text(
                copy(result.matchedRule) + result.service?.let { " · " + stringResource(it.title) }.orEmpty() +
                    result.customService?.let { " · $it" }.orEmpty(),
                translate = false, fontSize = 15.sp, lineHeight = 21.sp, modifier = Modifier.testTag("route-lens-rule"),
            )
        }
        Row(
            Modifier.fillMaxWidth().background(tint.copy(alpha = 0.12f), RoundedCornerShape(WeaveUiTokens.radiusMedium)).padding(horizontal = 9.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(RouteIcons.getValue(dot), null, Modifier.size(22.dp), tint = tint)
            Spacer(Modifier.width(15.dp))
            Text(target, translate = false, fontWeight = FontWeight.SemiBold, modifier = Modifier.testTag("route-lens-exit"))
        }
    }
}

@Composable
internal fun LensStation(
    color: Color, first: Boolean = false, last: Boolean = false, hollow: Boolean = false, line: Color, above: Color = line, content: @Composable () -> Unit,
) {
    val paper = MaterialTheme.colorScheme.background
    Row(
        Modifier.fillMaxWidth().heightIn(min = if (hollow) 26.dp else 58.dp).drawBehind {
            val x = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - 20.dp.toPx() else 20.dp.toPx()
            val middle = Offset(x, size.height / 2f)
            val pen = 1.6.dp.toPx()
            if (!first) drawLine(above, Offset(x, 0f), middle, pen)
            if (!last) drawLine(line, middle, Offset(x, size.height), pen)
            val radius = if (hollow) 3.5.dp.toPx() else 6.dp.toPx()
            drawCircle(if (hollow) paper else color, radius, middle)
            if (hollow) drawCircle(color, radius, middle, style = androidx.compose.ui.graphics.drawscope.Stroke(pen))
        }.padding(start = 46.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) { content() }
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
