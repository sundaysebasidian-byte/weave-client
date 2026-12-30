package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import androidx.compose.foundation.background
import androidx.compose.foundation.Canvas
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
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
    var submission by rememberToolDraft(packageName, appName, domain, ip, port, protocol, routes, mode, defaultTarget, preferences, localRules, usableGroups, services) {
        mutableStateOf<RouteLensSubmission?>(null)
    }
    val error = (submission as? RouteLensSubmission.Invalid)?.message
    val result = (submission as? RouteLensSubmission.Explained)?.result

    var showLive by rememberSaveable { mutableStateOf(false) }
    fun run() {
        options = false
        details = false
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
    }
    WeaveToolScreen(
        title = "路由解释", onDismiss = onDismiss, secure = true,
        actions = {
            HeaderActionButton(Icons.Rounded.Route, stringResource(R.string.route_live_history),
                { showLive = true }, Modifier.testTag("route-lens-open-live"))
            HeaderActionButton(Icons.Rounded.Tune, stringResource(R.string.more_actions),
                { options = true }, Modifier.testTag("route-lens-more"))
        },
    ) {
        val action = localizedContentDescription("解释这条连接")
        ToolStage(bar = {
            ToolCapsule(domain.ifBlank { localizedContentDescription("域名") }, protocol.name, action,
                WeaveIcons.Start, "route-lens", { options = true }) {
                if (domain.isBlank()) options = true else run()
            }
        }) {
            when {
                result != null -> {
                    LensPath(result)
                    IconButton(onClick = { details = true }, modifier = Modifier.testTag("route-lens-details")) {
                        Icon(Icons.Rounded.ExpandMore, stringResource(R.string.more_actions))
                    }
                }
                error != null -> {
                    LooseStrands(rememberAppOwnedCopy()(error))
                    WeaveNotice(icon = Icons.Rounded.Warning, message = error, tone = WeaveStatusTone.CRITICAL,
                        modifier = Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal).testTag("route-lens-error")
                            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite })
                }
                else -> ToolActivity(localizedContentDescription("路由解释"), running = false)
            }
        }
        if (options) WeaveFormSheet(
            onDismissRequest = { options = false },
            properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
            text = {
                LazyColumn(
                    modifier = Modifier.fillMaxWidth().testTag("route-lens-content"),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    item(key = "lens-domain") {
                        PrivateInput { OutlinedTextField(
                            value = domain,
                            onValueChange = { domain = it.take(253) },
                            label = { Text("域名") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false, imeAction = ImeAction.Go),
                            keyboardActions = KeyboardActions(onGo = { run() }),
                            modifier = Modifier.fillMaxWidth().testTag("route-lens-domain"),
                        ) }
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
                    item(key = "lens-transport") {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PrivateInput { OutlinedTextField(
                                value = port, onValueChange = { port = capRouteLensPortDraft(it) }, label = { Text("端口") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                modifier = Modifier.fillMaxWidth().testTag("route-lens-port"),
                            ) }
                            ChoiceChips(RouteLensTransport.entries, protocol, { it.name }) { protocol = it }
                        }
                    }
                    item(key = "lens-ip") {
                        PrivateInput { OutlinedTextField(
                            value = ip, onValueChange = { ip = it.take(45) }, label = { Text("IP（可选，用于 CIDR 规则）") }, singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("route-lens-ip"),
                        ) }
                    }
                    item(key = "lens-packageName") {
                        PrivateInput { OutlinedTextField(
                            value = packageName,
                            onValueChange = { typed ->
                                packageName = typed.take(160)
                                appName = routes.firstOrNull { it.packageName == packageName }?.appName.orEmpty()
                            },
                            label = { Text("应用包名（用于匹配规则）") }, placeholder = { Text("com.example.app", translate = false) }, singleLine = true,
                            modifier = Modifier.fillMaxWidth().testTag("route-lens-package"),
                        ) }
                    }
                }
            },
            confirmButton = {
                Button(::run, Modifier.testTag("route-lens-confirm")) { Text(action, translate = false) }
            },
        )
        if (result != null && details) DiagnosticSheet(result.query.domain, { details = false }) {
            result.checks.forEach { LensCheckRow(it) }
            DiagnosticExportButton(R.string.route_safe_export, "weave-route-explanation.txt", "text/plain") {
                io.weave.client.core.diagnostics.safeRouteExplanation(
                    result.decisionSource, result.targetKind, result.checks.map { it.state },
                )
            }
        }
        // Opening the offline form never mounts the live recorder. Back returns to the same draft.
        if (showLive) {
            WeaveDialog(
                onDismissRequest = { showLive = false },
                properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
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
        }
    }
}

@Composable
private fun LensPath(result: io.weave.client.core.diagnostics.RouteLensResult) {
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
    val query = result.query
    val app = if (query.appName == "未指定应用") copy(query.appName) else query.appName
    val rule = copy(result.matchedRule) + result.service?.let { " · " + stringResource(it.title) }.orEmpty() +
        result.customService?.let { " · $it" }.orEmpty()
    val description = stringResource(R.string.tool_route, app, rule, target)
    val line = remember { toolMotif(ToolMotif.PASS, true) }
    Column(Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal)
        .semantics { liveRegion = LiveRegionMode.Polite }, horizontalAlignment = Alignment.CenterHorizontally) {
        Text("${query.domain}:${query.port} · ${query.protocol}", translate = false, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("route-lens-result"))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OwnerIcon(query.packageName.ifBlank { null })
            Canvas(Modifier.weight(1f).aspectRatio(3f).semantics { contentDescription = description }) {
                inkLine(line, tint)
                drawCircle(tint, 8.dp.toPx(), center)
            }
            Icon(RouteIcons.getValue(dot), null, Modifier.size(36.dp), tint = tint)
        }
        Text(rule, translate = false, textAlign = TextAlign.Center, modifier = Modifier.testTag("route-lens-rule"))
        Text(target, translate = false, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.testTag("route-lens-exit"))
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
