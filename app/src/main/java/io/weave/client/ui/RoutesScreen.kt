package io.weave.client.ui

import androidx.activity.compose.BackHandler
import kotlin.math.roundToInt
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.key
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.material.icons.rounded.Tune
import io.weave.client.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material3.Icon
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.domain.AppRoute
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.WeavePalette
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
    onOpenPlans: (() -> Unit)? = null,
    /** False until a subscription can carry traffic; only then is there an exit to pick by itself. */
    hasExit: Boolean = true,
    /** An app was dragged to another column. The proxy column has no target of its own. */
    onMove: (String, RouteKind?) -> Unit = { _, _ -> },
) {
    val focusManager = LocalFocusManager.current
    fun openRoute(packageName: String) {
        focusManager.clearFocus()
        onRouteClick(packageName)
    }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var routeQuery by rememberSaveable { mutableStateOf("") }
    fun closeSearch() {
        focusManager.clearFocus()
        routeQuery = ""
        searchOpen = false
    }
    val searching = searchOpen && routeQuery.isNotBlank()
    val term = if (searching) routeQuery.trim() else ""
    val scope = remember(routes, term) { Any() }
    val project = remember(scope) { { check: () -> Unit -> groupRoutes(routes, term, check) } }
    // Changes other than typing publish at once, so an edit never collapses the picture for a frame.
    val visible = if (searching) {
        rememberNodeProjection(routes.size, scope, project, debounceMillis = 90)
    } else remember(project) { project {} }
    val listState = rememberSmoothLazyListState()
    BindMonetHeader(listState)
    var handledReselect by remember { mutableIntStateOf(reselectRevision) }
    BackHandler(enabled = searchOpen) { closeSearch() }
    LaunchedEffect(reselectRevision) {
        if (reselectRevision != handledReselect) {
            handledReselect = reselectRevision
            closeSearch()
            listState.animateScrollToItem(0)
        }
    }
    val drag = remember { RouteDrag() }
    val haptics = LocalHapticFeedback.current
    val columnWidth = (LocalConfiguration.current.screenWidthDp.dp - WeaveUiTokens.screenHorizontal * 2 - COLUMN_GAP * 2) / 3
    val move by rememberUpdatedState(onMove)
    Box(Modifier.fillMaxSize().onGloballyPositioned { drag.root = it }) {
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
                    routingMode = routingMode, domesticDirect = domesticDirect, onPreset = onPreset,
                    onOpenPlans = onOpenPlans, onRouteLens = onRouteLens,
                    searchOpen = searchOpen,
                    onSearch = if (routes.size < SEARCH_FROM && !searchOpen) null else ({ if (searchOpen) closeSearch() else searchOpen = true }),
                )
            }
            if (searchOpen) item(key = "route-search") {
                LibrarySearchField(
                    label = "搜索应用或包名",
                    tag = "routes-search",
                    query = routeQuery,
                    onQueryChange = { routeQuery = boundedSearchInput(it, 100) },
                    onSearch = { focusManager.clearFocus() },
                    autoFocus = true,
                )
            }
            if (visible == null) {
                item(key = "routes:loading") {
                    LinearProgressIndicator(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal),
                    )
                }
                return@LazyColumn
            }
            if (searching) {
                if (visible.isEmpty) item(key = "routes-no-match") {
                    WeaveStateBlock(title = "没有匹配的规则", actionLabel = "清除搜索", onAction = { routeQuery = "" })
                }
                items(
                    visible.proxied + visible.direct + visible.blocked,
                    key = { routeItemKey(it.packageName) }, contentType = { "app-route" },
                ) { route ->
                    AppRouteRow(route, onClick = { openRoute(route.packageName) })
                }
                return@LazyColumn
            }
            if (routingMode != RoutingMode.RULE) {
                entranceItem("routes", "mode-notice", 1) {
                    ModeNotice(routingMode = routingMode, onBackToRules = { onModeSelected(RoutingMode.RULE) })
                }
            }
            entranceItem("routes", "default-exit", 2) {
                ExitSource(defaultTarget, defaultExitNodes, hasExit, active = routingMode != RoutingMode.DIRECT, onClick = onDefaultTarget)
            }
            entranceItem("routes", "strands", 3) { RouteStrands(visible, drag.over) }
            val lists = listOf(visible.proxied, visible.direct, visible.blocked)
            // A slot is kept after the last app of every column for its add button.
            val longest = lists.maxOf { it.size } + 1
            val perRow = if (longest <= ONE_ABREAST) 1 else (columnWidth / ICON_CELL).toInt().coerceIn(1, 6)
            val rows = (longest + perRow - 1) / perRow
            items(rows, key = { "routes:row:$it" }, contentType = { "routes-row" }) { row ->
                Row(
                    Modifier
                        .then(EntranceRowSlots.ROUTES.key(row)?.let { Modifier.weaveEntrance(it, 4 + row, enabled = true) } ?: Modifier)
                        .fillMaxWidth()
                        .padding(horizontal = WeaveUiTokens.screenHorizontal)
                        .height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(COLUMN_GAP),
                ) {
                    RouteDot.entries.forEach { dot ->
                        RouteColumnPiece(
                            dot, first = row == 0, last = row == rows - 1, lit = drag.over == dot,
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                        ) {
                            val apps = lists[dot.ordinal]
                            for (slot in row * perRow until (row + 1) * perRow) when {
                                slot < apps.size -> key(apps[slot].packageName) {
                                    HangingApp(
                                        apps[slot], dot, defaultTarget, drag,
                                        onClick = { openRoute(apps[slot].packageName) },
                                        onMove = { pkg, to ->
                                            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                                            move(pkg, to.target?.kind)
                                        },
                                    )
                                }
                                slot == apps.size -> AddToColumn(dot) { onAddToCategory(dot.target) }
                            }
                        }
                    }
                }
            }
        }
        DraggedApp(drag)
    }
}

private val COLUMN_GAP = 10.dp
private val ICON_CELL = 52.dp
private const val ONE_ABREAST = 5
private const val SEARCH_FROM = 12

/** The app being carried between columns. Only the finger's position changes while it moves. */
private class RouteDrag {
    var root: LayoutCoordinates? = null
    var app by mutableStateOf<AppRoute?>(null)
    var over by mutableStateOf<RouteDot?>(null)
    var at by mutableStateOf(Offset.Zero)

    fun moveTo(position: Offset, rtl: Boolean) {
        at = position
        val width = root?.size?.width ?: return
        val index = (position.x / width * RouteDot.entries.size).toInt().coerceIn(0, RouteDot.entries.lastIndex)
        over = RouteDot.entries[if (rtl) RouteDot.entries.lastIndex - index else index]
    }

    fun end() {
        app = null
        over = null
    }
}

@Composable
private fun DraggedApp(drag: RouteDrag) {
    val app = drag.app ?: return
    val half = with(LocalDensity.current) { 28.dp.toPx() }
    Box(
        Modifier
            .absoluteOffset { IntOffset((drag.at.x - half).roundToInt(), (drag.at.y - half).roundToInt()) }
            .shadow(14.dp, RoundedCornerShape(WeaveUiTokens.radiusMedium), clip = false),
    ) {
        RouteAppBadge(rememberRouteIconArtwork(app.packageName, 44.dp), app.monogram, app.tint, 56.dp, 50.dp, 18.dp)
    }
}

/** The one exit every proxied strand comes from. */
@Composable
private fun ExitSource(
    target: RouteTarget?, nodes: List<ProxyNode>, hasExit: Boolean, active: Boolean, onClick: (() -> Unit)?,
) {
    val copy = rememberAppOwnedCopy()
    val label = target?.label.orEmpty()
    val name = when {
        label.isBlank() -> copy(if (hasExit) "自动选择" else "选择出口")
        target?.kind == RouteKind.AUTO || target?.kind == RouteKind.DIRECT || label == INVALID_EXIT_LABEL -> copy(label)
        // Routes describes the saved default, never a transient live exit.
        else -> rememberFixedExitDisplayName(target, nodes) ?: label
    }
    val description = localizedContentDescription("默认出口")
    Row(
        Modifier
            .padding(horizontal = WeaveUiTokens.screenHorizontal)
            .fillMaxWidth()
            .weaveCard(false)
            .then(if (onClick == null) Modifier else Modifier.clickable(role = Role.Button, onClickLabel = description, onClick = onClick))
            .testTag("routes-default-exit")
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp)
            .graphicsLayer { alpha = if (active) 1f else 0.45f },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RegionDisc(remember(target) { target?.takeIf { it.kind == RouteKind.FIXED }?.let(::routeMark) }, selected = false)
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                name, style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
                color = if (label == INVALID_EXIT_LABEL) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
                maxLines = 2, overflow = TextOverflow.Ellipsis, translate = false,
            )
            Text(description, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp, translate = false)
        }
        if (onClick != null) Icon(
            Icons.AutoMirrored.Rounded.KeyboardArrowRight, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/** Bundles leave the exit together and open over their columns; more apps make a denser bundle. */
@Composable
private fun RouteStrands(groups: RouteScreenGroups, over: RouteDot?) {
    val tints = RouteDot.entries.map { routeDotColor(it) }
    val total = groups.size.coerceAtLeast(1)
    Box(
        Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal).height(68.dp).drawWithCache {
            val center = size.width / 2f
            val gap = COLUMN_GAP.toPx()
            val column = (size.width - gap * 2f) / 3f
            val direction = if (layoutDirection == LayoutDirection.Rtl) -1 else 1
            val pen = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
            val bundles = RouteDot.entries.map { dot ->
                val count = groups.count(dot)
                val strands = if (count == 0) 1 else 3 + (count.toFloat() / total * 5f).roundToInt()
                val end = center + direction * (dot.ordinal - 1) * (column + gap)
                val spread = column * 0.24f
                Path().apply {
                    for (index in 0 until strands) {
                        val lane = if (strands == 1) 0f else index * 2f / (strands - 1) - 1f
                        val start = center + (direction * (dot.ordinal - 1) + lane * 0.5f) * 5.dp.toPx()
                        val finish = end + lane * spread
                        moveTo(start, 0f)
                        cubicTo(start, size.height * (0.52f - 0.06f * lane), finish, size.height * (0.30f + 0.06f * lane), finish, size.height)
                    }
                }
            }
            onDrawBehind {
                bundles.forEachIndexed { index, path ->
                    val dot = RouteDot.entries[index]
                    val empty = groups.count(dot) == 0
                    val alpha = when { over == dot -> 1f; over != null -> 0.25f; empty -> 0.3f; else -> 0.72f }
                    drawPath(path, tints[index].copy(alpha = alpha), style = pen)
                }
            }
        },
    )
}

@Composable
private fun RouteColumnPiece(
    dot: RouteDot, first: Boolean, last: Boolean, lit: Boolean, modifier: Modifier, content: @Composable () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val tone = when (dot) {
        RouteDot.PROXY -> WeaveStatusTone.PROGRESS
        RouteDot.DIRECT -> WeaveStatusTone.POSITIVE
        RouteDot.BLOCK -> WeaveStatusTone.CRITICAL
    }
    val container = weaveToneContainer(tone)
    val ground by androidx.compose.animation.animateColorAsState(
        if (lit) container else scheme.surface, WeaveMotion.quick(), label = "column",
    )
    // The canvas of the default light theme sets a white card off by itself, and so does graphite.
    val edge = if (isGraphite() || LocalWeavePalette.current == WeavePalette.MINIMAL_LIGHT) null else scheme.outline.copy(alpha = 0.18f)
    Column(
        modifier.drawBehind {
            // Rows of one card: only the outer ones show their rounded end.
            val round = WeaveUiTokens.radiusLarge.toPx()
            val line = WeaveUiTokens.panelBorderWidth.toPx()
            val top = if (first) 0f else -round * 2
            val bottom = if (last) size.height else size.height + round * 2
            clipRect {
                drawRoundRect(ground, Offset(0f, top), Size(size.width, bottom - top), CornerRadius(round))
                if (edge != null) drawRoundRect(
                    edge, Offset(line / 2, top + line / 2), Size(size.width - line, bottom - top - line), CornerRadius(round), Stroke(line),
                )
            }
        }.padding(bottom = if (last) 12.dp else 0.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (first) {
            Row(
                Modifier.fillMaxWidth()
                    .background(container, RoundedCornerShape(topStart = WeaveUiTokens.radiusLarge, topEnd = WeaveUiTokens.radiusLarge))
                    .heightIn(min = 44.dp).padding(horizontal = 6.dp)
                    .testTag("routes-column-${dot.name.lowercase()}").semantics { heading() },
                horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically,
            ) {
                val ink = routeDotColor(dot)
                Icon(RouteIcons.getValue(dot), null, Modifier.size(16.dp), tint = ink)
                Spacer(Modifier.width(5.dp))
                Text(dot.label, style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis, color = ink)
            }
            Spacer(Modifier.height(8.dp))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) { content() }
    }
}

@Composable
private fun HangingApp(
    route: AppRoute, dot: RouteDot, defaultTarget: RouteTarget?, drag: RouteDrag,
    onClick: () -> Unit, onMove: (String, RouteDot) -> Unit,
) {
    val observer = LocalRouteRowCompositionObserver.current
    if (observer != null) DisposableEffect(observer, route.packageName) {
        observer(route.packageName, true)
        onDispose { observer(route.packageName, false) }
    }
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val copy = rememberAppOwnedCopy()
    val target = route.target.exitLabel(copy)
    var place by remember { mutableStateOf<LayoutCoordinates?>(null) }
    val current by rememberUpdatedState(route)
    val moved by rememberUpdatedState(onMove)
    val interaction = remember { MutableInteractionSource() }
    val carried = drag.app?.packageName == route.packageName
    // An app with an exit of its own says where it goes; the rest follow the card above.
    val own = if (dot == RouteDot.PROXY && !route.target.sameExit(defaultTarget)) {
        remember(route.target) { routeMark(route.target) }
    } else null
    Box(
        Modifier
            .size(ICON_CELL)
            .pressScale(interaction, 0.92f)
            .graphicsLayer { alpha = if (carried) 0.25f else 1f }
            .clickable(interaction, indication = null, role = Role.Button, onClick = onClick)
            // Inside the press scale, like the gesture: measured outside it, the icon would drift from the finger.
            .onGloballyPositioned { place = it }
            .pointerInput(route.packageName, dot, rtl) {
                detectDragGesturesAfterLongPress(
                    onDragStart = { start ->
                        val root = drag.root
                        val here = place
                        if (root != null && here != null && here.isAttached) {
                            haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                            drag.app = current
                            drag.moveTo(root.localPositionOf(here, start), rtl)
                        }
                    },
                    onDrag = { change, _ ->
                        change.consume()
                        val root = drag.root
                        val here = place
                        if (drag.app != null && root != null && here != null && here.isAttached) {
                            val before = drag.over
                            drag.moveTo(root.localPositionOf(here, change.position), rtl)
                            if (drag.over != before) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        }
                    },
                    onDragEnd = {
                        val to = drag.over
                        drag.end()
                        if (to != null && to != dot) moved(current.packageName, to)
                    },
                    onDragCancel = { drag.end() },
                )
            }
            .testTag("routes-app-${route.packageName}")
            .semantics {
                contentDescription = "${route.appName}, $target"
                customActions = RouteDot.entries.filter { it != dot }.map { to ->
                    CustomAccessibilityAction(copy(to.label)) { onMove(route.packageName, to); true }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        RouteAppBadge(
            artwork = rememberRouteIconArtwork(route.packageName, 40.dp),
            monogram = route.monogram, tint = route.tint, size = 42.dp, imageSize = 38.dp, radius = 13.dp,
        )
        if (own != null) Box(
            Modifier.align(Alignment.BottomEnd).clip(RoundedCornerShape(6.dp)).background(MaterialTheme.colorScheme.surface)
                .padding(horizontal = 3.dp, vertical = 1.dp).clearAndSetSemantics {},
        ) {
            androidx.compose.material3.Text(own, fontSize = 9.sp, lineHeight = 11.sp, fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary, maxLines = 1)
        }
    }
}

private fun RouteTarget.sameExit(other: RouteTarget?): Boolean =
    if (other == null) kind == RouteKind.AUTO
    else kind == other.kind && subscriptionId == other.subscriptionId && nodeId == other.nodeId && groupId == other.groupId

/** Two letters for a place, or the first letters of a group; nothing for automatic. */
internal fun routeMark(target: RouteTarget): String? = when (target.kind) {
    RouteKind.FIXED -> io.weave.client.domain.ExitMonogram.of(target.label) ?: target.label.firstLetters()
    RouteKind.GROUP -> target.label.firstLetters()
    else -> null
}

private fun String.firstLetters(): String? {
    val clean = trim()
    if (clean.isEmpty()) return null
    val count = if (clean[0].code < 0x2E80) 2 else 1
    return clean.substring(0, clean.offsetByCodePoints(0, minOf(count, clean.codePointCount(0, clean.length)))).uppercase()
}

@Composable
private fun AddToColumn(dot: RouteDot, onClick: () -> Unit) {
    val tint = MaterialTheme.colorScheme.outline
    val label = localizedContentDescription(dot.label) + " · " + localizedContentDescription("添加规则")
    Box(
        Modifier
            .size(ICON_CELL)
            .clickable(role = Role.Button, onClick = onClick)
            .testTag("routes-group-${dot.name.lowercase()}")
            .semantics { contentDescription = label }
            .drawBehind {
                val side = 42.dp.toPx()
                val from = Offset((size.width - side) / 2f, (size.height - side) / 2f)
                drawRoundRect(
                    tint.copy(alpha = 0.6f), from, Size(side, side), CornerRadius(13.dp.toPx()),
                    style = Stroke(1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()))),
                )
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.Rounded.Add, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal enum class RouteDot(val label: String, val target: RouteTarget?) {
    PROXY("代理", null),
    DIRECT("直连", RouteTarget(RouteKind.DIRECT, "直连")),
    BLOCK("阻止", RouteTarget(RouteKind.BLOCK, "阻止联网")),
}

private fun RouteScreenGroups.count(dot: RouteDot) = when (dot) {
    RouteDot.PROXY -> proxied.size
    RouteDot.DIRECT -> direct.size
    RouteDot.BLOCK -> blocked.size
}

/** Proxy takes the theme's own colour, direct the green of a good reading and block the red of an error. */
@Composable
internal fun routeDotColor(dot: RouteDot): Color = when (dot) {
    RouteDot.PROXY -> MaterialTheme.colorScheme.primary
    RouteDot.DIRECT -> weaveToneColor(WeaveStatusTone.POSITIVE)
    RouteDot.BLOCK -> MaterialTheme.colorScheme.error
}

internal val RouteIcons: Map<RouteDot, ImageVector> by lazy {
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
    onOpenPlans: (() -> Unit)?,
    onRouteLens: () -> Unit,
    searchOpen: Boolean,
    onSearch: (() -> Unit)?,
) {
    LibraryHeader(
        title = "分流",
        modifier = Modifier.tuck(top = WeaveUiTokens.largeTitleRise).padding(bottom = 12.dp),
        pill = { PresetPill(routingMode, domesticDirect, onPreset) },
    ) {
        if (onOpenPlans != null) HeaderActionButton(
            icon = Icons.Rounded.Tune, contentDescription = stringResource(R.string.power_plans), onClick = onOpenPlans,
        )
        HeaderActionButton(
            icon = WeaveIcons.Eye,
            contentDescription = localizedContentDescription("路由解释"),
            onClick = onRouteLens,
        )
        if (onSearch != null) HeaderActionButton(
            icon = if (searchOpen) Icons.Rounded.SearchOff else Icons.Rounded.Search,
            contentDescription = localizedContentDescription(if (searchOpen) "清除搜索" else "搜索应用或包名"),
            onClick = onSearch,
            modifier = Modifier.testTag("routes-search-toggle"),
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
    val painting = LocalMonetPainting.current
    val pillInk = if (painting != null && !painting.dark) painting.art.accentInk else scheme.onPrimaryContainer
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
                .clip(CircleShape)
                .clickable(role = Role.Button) { open = true }
                .testTag("routes-preset"),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .heightIn(min = 34.dp)
                    .clip(CircleShape)
                    .background(if (painting?.dark == true) Graphite.raised else scheme.primaryContainer)
                    .padding(start = 14.dp, end = 10.dp, top = 6.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                androidx.compose.animation.AnimatedContent(
                    targetState = label,
                    modifier = Modifier.weight(1f, fill = false),
                    transitionSpec = { WeaveMotion.statusEnter togetherWith WeaveMotion.statusExit },
                    label = "routes-preset-label",
                ) { shown ->
                    Text(shown, fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium,
                        color = pillInk, modifier = Modifier.testTag("routes-preset-label"))
                }
                Spacer(Modifier.width(4.dp))
                Icon(Icons.Rounded.KeyboardArrowDown, null, tint = pillInk,
                    modifier = Modifier.size(16.dp).testTag("routes-preset-indicator"))
            }
        }
        androidx.compose.material3.DropdownMenu(
            expanded = open,
            onDismissRequest = { open = false },
            shape = RoundedCornerShape(WeaveUiTokens.radiusMedium),
            containerColor = if (isGraphite()) Graphite.floating else scheme.surface,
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

/** Rule mode is off: say so once and offer the way back. */
@Composable
private fun ModeNotice(routingMode: RoutingMode, onBackToRules: () -> Unit) {
    RouteGroupPanel(modifier = Modifier.padding(top = 20.dp, bottom = 8.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(ModeIcons.getValue(routingMode), null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(10.dp))
            Text(
                if (routingMode == RoutingMode.GLOBAL) "全局模式下分流不生效" else "直连模式下分流不生效",
                modifier = Modifier.weight(1f).testTag("routes-mode-notice"),
                style = MaterialTheme.typography.titleSmall,
            )
            TextButton(onClick = onBackToRules, modifier = Modifier.testTag("routes-back-to-rules")) {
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

internal fun routeItemKey(packageName: String): String = "route:$packageName"

/** Test-only observer; absent from ordinary row composition. */
internal val LocalRouteRowCompositionObserver = staticCompositionLocalOf<((String, Boolean) -> Unit)?> { null }

@Composable
private fun AppRouteRow(
    route: AppRoute,
    onClick: () -> Unit,
) {
    val observer = LocalRouteRowCompositionObserver.current
    if (observer != null) {
        DisposableEffect(observer, route.packageName) {
            observer(route.packageName, true)
            onDispose { observer(route.packageName, false) }
        }
    }
    val scheme = MaterialTheme.colorScheme
    val dot = when (route.target.kind) {
        RouteKind.DIRECT -> RouteDot.DIRECT
        RouteKind.BLOCK -> RouteDot.BLOCK
        else -> RouteDot.PROXY
    }
    Row(
        modifier = Modifier
            .padding(start = WeaveUiTokens.screenHorizontal, end = WeaveUiTokens.screenHorizontal, top = 8.dp)
            .fillMaxWidth()
            .weaveCard(false)
            .clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RouteAppBadge(
            artwork = rememberRouteIconArtwork(route.packageName, 32.dp),
            monogram = route.monogram, tint = route.tint, size = WeaveUiTokens.iconTile,
            imageSize = 32.dp, radius = WeaveUiTokens.iconTileRadius,
        )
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
                .heightIn(min = 26.dp)
                .clip(RoundedCornerShape(50))
                .background(scheme.surfaceVariant.copy(alpha = 0.7f))
                .padding(start = 7.dp, end = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                RouteIcons.getValue(dot),
                null,
                tint = routeDotColor(dot),
                modifier = Modifier.size(13.dp),
            )
            Spacer(Modifier.width(5.dp))
            Text(
                text = if (route.target.kind == RouteKind.AUTO && route.target.subscriptionId != null) {
                    subscriptionDisplayName(route.target.label)
                } else route.target.label,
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
    val background = when (LocalWeavePalette.current) {
        // Keep the app's original hue on the minimal dark canvas.
        WeavePalette.MINIMAL_DARK -> androidx.compose.ui.graphics.lerp(MaterialTheme.colorScheme.surfaceVariant, base, 0.30f)
        else -> base
    }.copy(alpha = 1f)
    val luma = background.luminance().toDouble()
    val content = if (RouteIconLegibility.contrast(luma, 1.0) >= RouteIconLegibility.contrast(luma, 0.0)) {
        Color.White
    } else {
        Color.Black
    }
    return AppBadgeColors(background, content)
}
