package io.weave.client.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.collapse
import androidx.compose.ui.semantics.expand
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.staticCompositionLocalOf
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
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.domain.AppRoute
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.WeavePalette
import io.weave.client.ui.LocalWeaveLanguage
import io.weave.client.ui.theme.LocalWeavePalette

@Composable
internal fun RoutesScreen(
    onPreset: (Boolean) -> Unit,
    routes: List<AppRoute>,
    onRouteClick: (String) -> Unit,
    onAdd: () -> Unit,
    onRouteLens: () -> Unit,
    contentPadding: PaddingValues,
    routingMode: RoutingMode = RoutingMode.RULE,
    domesticDirect: Boolean = true,
    onModeSelected: (RoutingMode) -> Unit = {},
    defaultTarget: RouteTarget? = null,
    defaultExitNodes: List<ProxyNode> = emptyList(),
    onDefaultTarget: (() -> Unit)? = null,
    onAddToCategory: (RouteTarget?) -> Unit = { onAdd() },
    reselectRevision: Int = 0,
) {
    val focusManager = LocalFocusManager.current
    fun openRoute(packageName: String) {
        focusManager.clearFocus()
        onRouteClick(packageName)
    }
    var routeQuery by rememberSaveable { mutableStateOf("") }
    val searching = routeQuery.isNotBlank()
    val term = routeQuery.trim()
    val scope = remember(routes, term) { Any() }
    val project = remember(scope) { { check: () -> Unit -> groupRoutes(routes, term, check) } }
    // Non-search changes must publish the keyed rows atomically so an app edit or insertion
    // does not briefly collapse the list and lose the scroll anchor (even above the threshold).
    val visible = if (searching) {
        rememberNodeProjection(routes.size, scope, project, debounceMillis = 90)
    } else remember(project) { project {} }
    var directOpen by rememberSaveable { mutableStateOf(false) }
    var blockedOpen by rememberSaveable { mutableStateOf(false) }
    var selectedGroup by rememberSaveable { mutableStateOf<RouteDot?>(null) }
    // A search may temporarily hide every app in a selected group. Removing its last saved rule clears it.
    val focused = selectedGroup?.takeIf { routes.isNotEmpty() && (searching || visible?.count(it) != 0) }
    val showDirect = directOpen || searching || focused == RouteDot.DIRECT
    val showBlocked = blockedOpen || searching || focused == RouteDot.BLOCK
    val listState = rememberSmoothLazyListState()
    val stackCounts = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 250
    var handledReselect by remember { mutableIntStateOf(reselectRevision) }
    fun clearSelection() {
        focusManager.clearFocus()
        routeQuery = ""
        selectedGroup = null
    }
    BackHandler(enabled = searching || focused != null) {
        focusManager.clearFocus()
        if (searching) routeQuery = "" else selectedGroup = null
    }
    LaunchedEffect(reselectRevision) {
        if (reselectRevision != handledReselect) {
            handledReselect = reselectRevision
            clearSelection()
            listState.animateScrollToItem(0)
        }
    }
    if (focused == null && selectedGroup != null) {
        androidx.compose.runtime.SideEffect { selectedGroup = null }
    }
    fun selectGroup(dot: RouteDot, count: Int) {
        focusManager.clearFocus()
        if (count == 0 && !searching) {
            onAddToCategory(dot.target)
        } else {
            selectedGroup = dot.takeUnless { it == selectedGroup }
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier
            .weaveScrollRefreshRate(listState)
            .weaveCompactTitle("分流", listState)
            .fillMaxSize()
            .padding(bottom = contentPadding.calculateBottomPadding())
            .testTag("routes-list"),
        contentPadding = PaddingValues(
            // Key and accessibility jumps place a row at the leading content inset. Keep that
            // edge below the compact title, not inside its protected touch area.
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + WeaveUiTokens.compactTitleHeight,
            bottom = 24.dp,
        ),
    ) {
        entranceItem("routes", "header", 0) {
            RoutesHeader(
                routingMode = routingMode,
                domesticDirect = domesticDirect,
                onPreset = onPreset,
                onRouteLens = onRouteLens,
                onAdd = onAdd,
            )
        }
        if (routingMode != RoutingMode.RULE) {
            entranceItem("routes", "mode-notice", 1) {
                ModeNotice(routingMode = routingMode, onBackToRules = { onModeSelected(RoutingMode.RULE) })
            }
        }
        if (!searching && onDefaultTarget != null) {
            entranceItem("routes", "default-exit", 2) {
                RouteGroupPanel {
                    val copy = rememberAppOwnedCopy()
                    val label = defaultTarget?.label.orEmpty()
                    val supporting = when {
                        routingMode == RoutingMode.DIRECT -> copy("直连模式下不使用出口")
                        label.isBlank() -> copy("尚未选择出口")
                        defaultTarget?.kind == RouteKind.AUTO || defaultTarget?.kind == RouteKind.DIRECT ||
                            label == INVALID_EXIT_LABEL -> copy(label)
                        // Routes describes the saved default, never a transient live exit.
                        else -> rememberFixedExitDisplayName(defaultTarget, defaultExitNodes) ?: label
                    }
                    WeaveActionRow(
                        title = "默认出口",
                        supporting = supporting,
                        translateSupporting = false,
                        icon = if (stackCounts) null else Icons.Rounded.Route,
                        onClick = onDefaultTarget,
                        modifier = Modifier.testTag("routes-default-exit"),
                    )
                }
            }
        }
        entranceItem("routes", "counts", 3) {
            Column(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal)) {
                if (searching && visible != null) {
                    Text(
                        stringResource(R.string.route_filter_counts, focused?.let(visible::count) ?: visible.size, routes.size),
                        modifier = Modifier.padding(bottom = 6.dp).testTag("routes-filter-counts"),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        translate = false,
                    )
                }
                if (!searching && !stackCounts) RouteThreads(visible, focused)
                if (routes.isNotEmpty() || searching) {
                    RouteCounts(visible, focused, searching, stackCounts, ::selectGroup, onAddToCategory)
                }
            }
        }
        if (routes.isNotEmpty() || searching) {
            entranceItem("routes", "route-search", 4) {
                LibrarySearchField(
                    label = "搜索应用或包名",
                    tag = "routes-search",
                    query = routeQuery,
                    onQueryChange = { routeQuery = boundedSearchInput(it, 100) },
                    onSearch = { focusManager.clearFocus() },
                )
            }
        }
        if (visible == null) {
            item(key = "routes:loading") {
                androidx.compose.material3.LinearProgressIndicator(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal),
                )
            }
            return@LazyColumn
        }
        val (proxied, direct, blocked) = visible
        if (searching && (visible.isEmpty || focused != null && visible.count(focused) == 0)) {
            entranceItem("routes", "routes-no-match", 5) {
                WeaveStateBlock(title = "没有匹配的规则", actionLabel = "清除搜索", onAction = { routeQuery = "" })
            }
        } else if (routes.isEmpty()) {
            // With no rules the three endpoints are themselves the category add buttons.
            item(key = "routes:direct") {
                Box(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal)) {
                    RouteCounts(visible, null, false, stackCounts, ::selectGroup, onAddToCategory)
                }
            }
            entranceItem("routes", "empty", 6) {
                RouteGroupPanel(modifier = Modifier.padding(top = 24.dp)) {
                    RouteActionRow(icon = Icons.Rounded.Add, label = "添加规则", onClick = onAdd)
                }
            }
            return@LazyColumn
        }
        fun show(dot: RouteDot) = (focused == null || focused == dot) && (!searching || visible.count(dot) > 0)
        if (show(RouteDot.PROXY)) {
            entranceItem("routes", "proxy-label", 7) {
                CollapsedGroup("代理", RouteDot.PROXY, proxied, true, expandable = focused == RouteDot.PROXY,
                    onAdd = { onAddToCategory(null) }, onToggle = { selectedGroup = null })
            }
            itemsIndexed(
                items = proxied,
                key = { _, route -> routeItemKey(route.packageName) },
                contentType = { _, _ -> "app-route" },
            ) { index, route ->
                // The rows of one panel rise together so the panel never splits mid-motion.
                RoutePanelPiece(
                    first = index == 0,
                    last = index == proxied.lastIndex,
                    modifier = EntranceRowSlots.ROUTES.key(index)?.let { Modifier.weaveEntrance(it, 7) } ?: Modifier,
                ) {
                    AppRouteRow(route, onAdd = { onAddToCategory(route.target) }, onClick = { openRoute(route.packageName) })
                }
            }
        }
        if (show(RouteDot.DIRECT)) {
            item(key = "routes:direct") {
                RoutePanelPiece(
                    first = true,
                    last = !show(RouteDot.BLOCK) && !showDirect,
                    topSpacing = 12.dp,
                ) {
                    CollapsedGroup("直连", RouteDot.DIRECT, direct, showDirect, expandable = (focused != null || !searching) && direct.isNotEmpty(),
                        onAdd = { onAddToCategory(RouteDot.DIRECT.target) }) {
                        if (focused != null) selectedGroup = null else directOpen = !directOpen
                    }
                }
            }
            if (showDirect) {
                itemsIndexed(
                    items = direct,
                    key = { _, route -> routeItemKey(route.packageName) },
                    contentType = { _, _ -> "app-route" },
                ) { index, route ->
                    RoutePanelPiece(first = false, last = index == direct.lastIndex && !show(RouteDot.BLOCK)) {
                        AppRouteRow(route, onAdd = { onAddToCategory(route.target) }, onClick = { openRoute(route.packageName) })
                    }
                }
            }
        }
        if (show(RouteDot.BLOCK)) {
            item(key = "routes:block") {
                RoutePanelPiece(
                    first = !show(RouteDot.DIRECT),
                    last = !showBlocked || blocked.isEmpty(),
                    topSpacing = if (!show(RouteDot.DIRECT)) 12.dp else 0.dp,
                ) {
                    CollapsedGroup("阻止", RouteDot.BLOCK, blocked, showBlocked, expandable = (focused != null || !searching) && blocked.isNotEmpty(),
                        onAdd = { onAddToCategory(RouteDot.BLOCK.target) }) {
                        if (focused != null) selectedGroup = null else blockedOpen = !blockedOpen
                    }
                }
            }
            if (showBlocked) {
                itemsIndexed(
                    items = blocked,
                    key = { _, route -> routeItemKey(route.packageName) },
                    contentType = { _, _ -> "app-route" },
                ) { index, route ->
                    RoutePanelPiece(first = false, last = index == blocked.lastIndex) {
                        AppRouteRow(route, onAdd = { onAddToCategory(route.target) }, onClick = { openRoute(route.packageName) })
                    }
                }
            }
        }
    }
}

private enum class RouteDot(val label: String, val target: RouteTarget?) {
    PROXY("代理", null),
    DIRECT("直连", RouteTarget(RouteKind.DIRECT, "直连")),
    BLOCK("阻止", RouteTarget(RouteKind.BLOCK, "阻止联网")),
}

private fun RouteScreenGroups.count(dot: RouteDot) = when (dot) {
    RouteDot.PROXY -> proxied.size
    RouteDot.DIRECT -> direct.size
    RouteDot.BLOCK -> blocked.size
}

/** Proxy is the primary color, direct a pale green and block the ochre, as on the token board. */
@Composable
private fun routeDotColor(dot: RouteDot): Color = when (dot) {
    RouteDot.PROXY -> MaterialTheme.colorScheme.primary
    RouteDot.DIRECT -> androidx.compose.ui.graphics.lerp(MaterialTheme.colorScheme.secondary, MaterialTheme.colorScheme.surface, 0.42f)
    RouteDot.BLOCK -> MaterialTheme.colorScheme.tertiary
}

private val RouteIcons: Map<RouteDot, ImageVector> by lazy {
    mapOf(
        RouteDot.PROXY to strokeIcon(
            "route-proxy",
            "M15.2 12a3.2 3.2 0 1 1-6.4 0a3.2 3.2 0 1 1 6.4 0",
            "M3.5 12h5.3M15.2 12h5.3M17.5 9l3 3-3 3",
        ),
        RouteDot.DIRECT to strokeIcon("route-direct", "M4 12h15M14 7l5 5-5 5"),
        RouteDot.BLOCK to strokeIcon("route-block", "M20.5 12a8.5 8.5 0 1 1-17 0a8.5 8.5 0 1 1 17 0", "M6 6l12 12"),
    )
}

@Composable
private fun RoutesHeader(
    routingMode: RoutingMode,
    domesticDirect: Boolean,
    onPreset: (Boolean) -> Unit,
    onRouteLens: () -> Unit,
    onAdd: () -> Unit,
) {
    LibraryHeader(
        title = "分流",
        modifier = Modifier.padding(bottom = 12.dp),
        pill = { PresetPill(routingMode, domesticDirect, onPreset) },
    ) {
        HeaderActionButton(
            icon = Icons.Rounded.Visibility,
            contentDescription = localizedContentDescription("路由解释"),
            onClick = onRouteLens,
        )
        HeaderActionButton(
            icon = Icons.Rounded.Add,
            contentDescription = localizedContentDescription("添加规则"),
            onClick = onAdd,
        )
    }
}

/**
 * The routing preset as one pill with a menu. Mainland-direct is rule mode with domestic direct on;
 * proxy-all is global mode. Any other combination (set from Settings or the Home dial) shows the
 * mode's own name, so the pill never claims a preset that is not in effect.
 */
@Composable
private fun PresetPill(routingMode: RoutingMode, domesticDirect: Boolean, onPreset: (Boolean) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    var open by remember { mutableStateOf(false) }
    val mainland = routingMode == RoutingMode.RULE && domesticDirect
    val label = when {
        mainland -> "大陆直连 · 海外代理"
        routingMode == RoutingMode.GLOBAL -> "全部代理"
        else -> routingMode.label
    }
    // Horizontal drags belong to the pager. Only an explicit menu selection writes a preset.
    Box {
        Row(
            modifier = Modifier
                .heightIn(min = WeaveUiTokens.minTouchTarget)
                .clip(RoundedCornerShape(17.dp))
                .clickable(role = Role.Button) { open = true }
                .testTag("routes-preset"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 34.dp)
                    .clip(RoundedCornerShape(17.dp))
                    .background(scheme.primaryContainer)
                    .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.animation.AnimatedContent(
                    targetState = label,
                    modifier = Modifier.weight(1f, fill = false),
                    transitionSpec = { WeaveMotion.statusEnter togetherWith WeaveMotion.statusExit },
                    label = "routes-preset-label",
                ) { shown ->
                    Text(shown, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold,
                        color = scheme.onPrimaryContainer, modifier = Modifier.testTag("routes-preset-label"))
                }
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Rounded.KeyboardArrowDown, null, tint = scheme.onPrimaryContainer,
                    modifier = Modifier.size(16.dp).testTag("routes-preset-indicator"))
            }
        }
        androidx.compose.material3.DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(16.dp),
            containerColor = if (isGraphite()) Graphite.floating else scheme.surface,
            border = if (isGraphite()) androidx.compose.foundation.BorderStroke(0.5.dp, graphiteRim(top = 0.16f, bottom = 0.045f)) else null,
        ) {
            listOf(true to "大陆直连 · 海外代理", false to "全部代理").forEach { (value, text) ->
                val selected = if (value) mainland else routingMode == RoutingMode.GLOBAL
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text(text, fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal) },
                    trailingIcon = if (selected) {
                        { Icon(Icons.Rounded.CheckCircle, null, tint = scheme.primary, modifier = Modifier.size(18.dp)) }
                    } else {
                        null
                    },
                    onClick = {
                        open = false
                        if (!selected) onPreset(value)
                    },
                )
            }
        }
    }
}

/** Each fan shares the same origin. Its spread follows the share of saved rules, never traffic. */
@Composable
private fun RouteThreads(groups: RouteScreenGroups?, focused: RouteDot?) {
    val scheme = MaterialTheme.colorScheme
    val colors = listOf(scheme.primary, scheme.secondary, scheme.tertiary)
    val surface = MaterialTheme.colorScheme.surface
    val total = groups?.size ?: 0
    Box(
        Modifier.fillMaxWidth().height(if (total == 0) 108.dp else 76.dp).drawWithCache {
            val centerX = size.width / 2
            val endY = size.height - 5.dp.toPx()
            val direction = if (layoutDirection == LayoutDirection.Rtl) -1 else 1
            val filaments = RouteDot.entries.map { dot ->
                val count = groups?.count(dot) ?: 0
                val share = count.toFloat() / total.coerceAtLeast(1)
                val spread = (5 + 17 * share).dp.toPx()
                val endX = centerX + direction * (dot.ordinal - 1) * (size.width + 8.dp.toPx()) / 3
                val tint = colors[dot.ordinal]
                val active = focused == null || focused == dot
                val brush = Brush.verticalGradient(
                    0f to tint.copy(alpha = 0.04f),
                    0.55f to tint.copy(alpha = if (!active) 0.09f else if (count == 0) 0.32f else 0.75f),
                    1f to tint.copy(alpha = if (active) 0.72f else 0.18f),
                )
                val path = Path()
                val steps = 3 + (share * 7).toInt()
                for (i in -steps..steps) {
                    val x = i.toFloat() / steps
                    path.moveTo(centerX - x * spread, 0f)
                    if (dot == RouteDot.DIRECT) {
                        path.cubicTo(centerX + x * spread * 3f, endY * 0.37f,
                            centerX - x * spread * 2.25f, endY * 0.73f, endX, endY)
                    } else {
                        path.cubicTo(
                            centerX + x * spread * 2, endY * (0.54f + 0.22f * x),
                            endX - x * spread * 2, endY * (0.43f + 0.27f * x),
                            endX, endY,
                        )
                    }
                }
                Triple(path, brush, Offset(endX, endY))
            }
            val pen = Stroke(0.72.dp.toPx(), cap = StrokeCap.Round)
            onDrawBehind {
                filaments.forEachIndexed { index, (path, brush, end) ->
                    val tint = colors[index]
                    drawPath(path, brush, style = pen)
                    drawCircle(tint.copy(alpha = 0.11f), 7.dp.toPx(), end)
                    drawCircle(surface, 4.dp.toPx(), end)
                    drawCircle(tint, 2.7.dp.toPx(), end)
                }
            }
        },
    )
}

@Composable
private fun RouteCounts(
    groups: RouteScreenGroups?,
    focused: RouteDot?,
    searching: Boolean,
    stacked: Boolean,
    onSelect: (RouteDot, Int) -> Unit,
    onAdd: (RouteTarget?) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val add = localizedContentDescription("添加规则")
    val tile: @Composable (RouteDot, Modifier) -> Unit = { dot, modifier ->
        val count = groups?.count(dot)
        val active = focused == dot
        val enabled = count != null && (!searching || count > 0 || active)
        val canAdd = !searching && count == 0
        val tint = if (dot == RouteDot.DIRECT) scheme.secondary else routeDotColor(dot)
        val shape = RoundedCornerShape(19.dp)
        val interaction = remember { MutableInteractionSource() }
        val wash by androidx.compose.animation.animateColorAsState(
            tint.copy(alpha = if (active) 0.19f else 0.055f), WeaveMotion.quick(), label = "group-wash",
        )
        val tag = if (groups?.isEmpty == true && !searching) "group" else "count"
        val endpoint = modifier.heightIn(min = WeaveUiTokens.minTouchTarget)
            .pressScale(interaction, 0.96f)
            .clip(shape).background(wash)
            .border(if (active) 1.dp else 0.5.dp, tint.copy(alpha = if (active) 0.68f else 0.13f), shape)
            .testTag("routes-$tag-${dot.name.lowercase()}")
            .combinedClickable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current,
                enabled = enabled,
                role = Role.Button,
                onClickLabel = if (canAdd) add else null,
                onLongClickLabel = add,
                onLongClick = if (searching) null else ({ onAdd(dot.target) }),
                onClick = { if (count != null) onSelect(dot, count) },
            )
            .semantics { if (!canAdd) selected = active }
            .padding(horizontal = if (stacked) 16.dp else 6.dp, vertical = 9.dp)
        val number: @Composable () -> Unit = {
            if (canAdd && groups.isEmpty) {
                Icon(RouteIcons.getValue(dot), null, tint = scheme.onSurface, modifier = Modifier.size(24.dp))
            } else {
                Text(count?.toString() ?: "—", style = MaterialTheme.typography.titleLarge.merge(TabularNumbers),
                    color = scheme.onSurface, translate = false)
            }
        }
        val label: @Composable () -> Unit = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (canAdd || active) {
                    Icon(if (canAdd) Icons.Rounded.Add else Icons.Rounded.CheckCircle, null,
                        tint = scheme.onSurfaceVariant, modifier = Modifier.size(15.dp))
                    Spacer(Modifier.width(3.dp))
                }
                Text(dot.label, fontSize = 13.sp, color = scheme.onSurfaceVariant,
                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium)
            }
        }
        if (stacked) {
            Row(endpoint, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Box(Modifier.weight(1f)) { label() }
                number()
            }
        } else {
            Column(endpoint, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                number()
                label()
            }
        }
    }
    val band = Modifier.fillMaxWidth().padding(top = 6.dp, bottom = 12.dp)
    if (stacked) {
        Column(band, verticalArrangement = Arrangement.spacedBy(6.dp)) {
            RouteDot.entries.forEach { tile(it, Modifier.fillMaxWidth()) }
        }
    } else {
        Row(band.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            RouteDot.entries.forEach { tile(it, Modifier.weight(1f).fillMaxHeight()) }
        }
    }
}

/** Rule mode is off: say so once and offer the way back. */
@Composable
private fun ModeNotice(routingMode: RoutingMode, onBackToRules: () -> Unit) {
    RouteGroupPanel(modifier = Modifier.padding(top = 20.dp)) {
        Column(Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(ModeIcons.getValue(routingMode), null, tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Text(
                    if (routingMode == RoutingMode.GLOBAL) "全局模式下分流不生效" else "直连模式下分流不生效",
                    style = MaterialTheme.typography.titleMedium,
                )
            }
            Text(
                stringResource(R.string.route_edit_for_later),
                modifier = Modifier.padding(top = 4.dp).testTag("routes-edit-for-later"),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                translate = false,
            )
            TextButton(onClick = onBackToRules,
                modifier = Modifier.align(Alignment.End).testTag("routes-back-to-rules")) {
                Text("切回规则", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@Composable
private fun RouteGroupPanel(modifier: Modifier = Modifier, content: @Composable () -> Unit) {
    LiquidGlassPanel(
        modifier = modifier
            .padding(horizontal = WeaveUiTokens.screenHorizontal)
            .fillMaxWidth(),
        shape = RoundedCornerShape(WeaveUiTokens.panelRadius),
    ) {
        Column(modifier = Modifier.padding(vertical = 2.dp)) { content() }
    }
}

/** Each lazy item paints its part of the same panel; no full border between rows. */
@Composable
private fun RoutePanelPiece(
    first: Boolean,
    last: Boolean,
    topSpacing: Dp = 0.dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val top = if (first) WeaveUiTokens.panelRadius else 0.dp
    val bottom = if (last) WeaveUiTokens.panelRadius else 0.dp
    val shape = RoundedCornerShape(top, top, bottom, bottom)
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .padding(start = WeaveUiTokens.screenHorizontal, end = WeaveUiTokens.screenHorizontal, top = topSpacing)
            .fillMaxWidth()
            .clip(shape)
            .background(scheme.surface)
            .drawWithCache {
                val stroke = WeaveUiTokens.panelBorderWidth.toPx()
                val half = stroke / 2
                val left = half
                val right = size.width - half
                val low = size.height - half
                val radius = (WeaveUiTokens.panelRadius.toPx() - half)
                    .coerceAtMost(minOf(right - left, low - half) / 2)
                    .coerceAtLeast(0f)
                fun cap(y: Float, topEdge: Boolean): Path = Path().apply {
                    val capTop = if (topEdge) y else y - radius * 2
                    val capBottom = capTop + radius * 2
                    val sweep = if (topEdge) 90f else -90f
                    arcTo(Rect(left, capTop, left + radius * 2, capBottom), 180f, sweep, false)
                    lineTo(right - radius, y)
                    arcTo(Rect(right - radius * 2, capTop, right, capBottom), if (topEdge) 270f else 90f, sweep, false)
                }
                val topCap = if (first) cap(half, true) else null
                val bottomCap = if (last) cap(low, false) else null
                onDrawWithContent {
                    drawContent()
                    val start = if (first) half + radius else 0f
                    val end = if (last) low - radius else size.height
                    drawLine(scheme.outlineVariant, Offset(left, start), Offset(left, end), stroke)
                    drawLine(scheme.outlineVariant, Offset(right, start), Offset(right, end), stroke)
                    topCap?.let { drawPath(it, scheme.outlineVariant, style = Stroke(stroke)) }
                    bottomCap?.let { drawPath(it, scheme.outlineVariant, style = Stroke(stroke)) }
                }
            }
            .padding(top = if (first) 2.dp else 0.dp, bottom = if (last) 2.dp else 0.dp),
    ) {
        if (!first) WeaveInsetDivider()
        content()
    }
}

@Composable
private fun RouteActionRow(icon: ImageVector, label: String, onClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
    }
}

/**
 * Direct and blocked apps fold into one row each with their badges stacked; a tap opens the list
 * in place. Proxied apps stay listed, since their exits are what people change most.
 */
@Composable
private fun CollapsedGroup(
    label: String,
    dot: RouteDot,
    routes: List<AppRoute>,
    open: Boolean,
    expandable: Boolean,
    onAdd: () -> Unit,
    onToggle: () -> Unit,
) {
    val chevron = disclosureRotation(open)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(role = Role.Button, onLongClickLabel = localizedContentDescription("添加规则"),
                onLongClick = onAdd, onClick = if (expandable) onToggle else onAdd)
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .padding(horizontal = 14.dp)
            .testTag("routes-group-${dot.name.lowercase()}")
            .semantics {
                if (expandable) {
                    if (open) collapse { onToggle(); true } else expand { onToggle(); true }
                }
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(routeDotColor(dot)))
        Spacer(Modifier.width(12.dp))
        Text(label, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium), modifier = Modifier.weight(1f))
        if (!open) {
            Row(
                modifier = Modifier.clearAndSetSemantics {},
                horizontalArrangement = Arrangement.spacedBy((-9).dp),
            ) {
                for (index in 0 until minOf(4, routes.size)) {
                    val route = routes[index]
                    androidx.compose.runtime.key(route.packageName) {
                        val badge = appBadgeColors(route.tint)
                        val icon = rememberAppIcon(route.packageName, 22.dp)
                        Box(
                            modifier = Modifier
                                .size(26.dp)
                                .border(2.dp, MaterialTheme.colorScheme.surface, RoundedCornerShape(8.dp))
                                .clip(RoundedCornerShape(8.dp))
                                .background(if (icon != null) MaterialTheme.colorScheme.surface else badge.background),
                            contentAlignment = Alignment.Center,
                        ) {
                            if (icon != null) {
                                Image(icon, contentDescription = null, modifier = Modifier.size(22.dp))
                            } else {
                                Text(RouteBadgeMonogram.first(route.monogram), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = badge.content, maxLines = 1, translate = false)
                            }
                        }
                    }
                }
            }
            Text(
                "${routes.size}",
                style = MaterialTheme.typography.labelLarge.merge(TabularNumbers),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                translate = false,
                modifier = Modifier.padding(start = 2.dp, end = 4.dp),
            )
        }
        IconButton(onClick = onAdd) {
            Icon(Icons.Rounded.Add, localizedContentDescription(label) + " · " + localizedContentDescription("添加规则"))
        }
        if (expandable) {
            Icon(
                Icons.Rounded.KeyboardArrowDown,
                null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = chevron },
            )
        }
    }
}

internal fun routeItemKey(packageName: String): String = "route:$packageName"

/** Test-only observer; absent from ordinary row composition. */
internal val LocalRouteRowCompositionObserver = staticCompositionLocalOf<((String, Boolean) -> Unit)?> { null }

@Composable
private fun AppRouteRow(
    route: AppRoute,
    onAdd: () -> Unit,
    onClick: () -> Unit,
) {
    val observer = LocalRouteRowCompositionObserver.current
    if (observer != null) {
        DisposableEffect(observer, route.packageName) {
            observer(route.packageName, true)
            onDispose { observer(route.packageName, false) }
        }
    }
    val badge = appBadgeColors(route.tint)
    val scheme = MaterialTheme.colorScheme
    val dot = when (route.target.kind) {
        RouteKind.DIRECT -> RouteDot.DIRECT
        RouteKind.BLOCK -> RouteDot.BLOCK
        else -> RouteDot.PROXY
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .combinedClickable(role = Role.Button, onClick = onClick, onLongClick = onAdd,
                onLongClickLabel = localizedContentDescription("添加规则"))
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val icon = rememberAppIcon(route.packageName, WeaveUiTokens.iconTile)
        if (icon != null) {
            Image(icon, contentDescription = null, modifier = Modifier.size(WeaveUiTokens.iconTile))
        } else {
            Box(
                modifier = Modifier
                    .size(WeaveUiTokens.iconTile)
                    .clip(RoundedCornerShape(WeaveUiTokens.iconTileRadius))
                    .background(badge.background),
                contentAlignment = Alignment.Center,
            ) {
                Text(route.monogram, color = badge.content, fontWeight = FontWeight.Bold, fontSize = 13.sp, translate = false)
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(
            route.appName,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            translate = false,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(10.dp))
        // The target as a quiet chip: the way the app goes, then where.
        Row(
            modifier = Modifier
                .widthIn(max = 160.dp)
                .height(26.dp)
                .clip(RoundedCornerShape(50))
                .background(scheme.surfaceVariant.copy(alpha = 0.7f))
                .padding(start = 7.dp, end = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                RouteIcons.getValue(dot),
                null,
                tint = if (dot == RouteDot.BLOCK) scheme.tertiary else scheme.onSurfaceVariant,
                modifier = Modifier.size(13.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = route.target.label,
                color = scheme.onSurfaceVariant,
                fontSize = 12.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                // Node and group names are user data.
                translate = route.target.kind != RouteKind.FIXED && route.target.kind != RouteKind.GROUP,
            )
        }
    }
}

internal data class AppBadgeColors(
    val background: Color,
    val content: Color,
)

@Composable
internal fun appBadgeColors(tint: Long): AppBadgeColors {
    val base = Color(tint)
    return when (LocalWeavePalette.current) {
        WeavePalette.MINIMAL_DARK -> AppBadgeColors(
            // The stored app tints are intentionally light for light themes. Blend them into
            // the dark surface so the hue remains recognizable without
            // leaving a pale square that competes with the row text.
            background = androidx.compose.ui.graphics.lerp(
                MaterialTheme.colorScheme.surfaceVariant,
                base,
                0.30f,
            ),
            content = MaterialTheme.colorScheme.onSurface,
        )
        WeavePalette.MINIMAL_LIGHT,
        WeavePalette.MINIMAL_WHITE_GREEN -> AppBadgeColors(
            background = base,
            content = Color(0xFF1D252D),
        )
        else -> AppBadgeColors(
            background = base,
            content = MaterialTheme.colorScheme.onPrimaryContainer,
        )
    }
}
