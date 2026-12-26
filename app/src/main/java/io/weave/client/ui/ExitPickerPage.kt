package io.weave.client.ui

import android.icu.text.DisplayContext
import android.icu.text.LocaleDisplayNames
import android.icu.util.ULocale
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.SearchOff
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.R
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.Subscription

private const val GROUPS_SOURCE = "groups"

/** Nodes of one place, in the order the provider listed them. [mixed] joins several small places. */
internal class NodeRegion(val code: String?, val favorite: Boolean, val nodes: List<ProxyNode>, val mixed: Boolean = false)

/** A place with this many nodes or fewer gets no heading of its own. */
private const val SMALL_REGION = 2

/** Neighbouring small places share one list; each row carries its own region code instead. */
internal fun joinSmallRegions(regions: List<NodeRegion>): List<NodeRegion> = buildList {
    val run = ArrayList<NodeRegion>()
    fun flush() {
        if (run.size == 1) add(run[0]) else if (run.isNotEmpty()) add(NodeRegion(null, false, run.flatMap { it.nodes }, mixed = true))
        run.clear()
    }
    regions.forEach { region ->
        if (!region.favorite && region.nodes.size <= SMALL_REGION) run.add(region) else {
            flush()
            add(region)
        }
    }
    flush()
}

/** Favourites first, then regions by first appearance; nothing is sorted, so a list never jumps. */
internal fun nodeRegions(rows: List<ProxyNode>, favorites: Set<String>, checkActive: () -> Unit = {}): List<NodeRegion> {
    val starred = ArrayList<ProxyNode>()
    val byRegion = LinkedHashMap<String?, ArrayList<ProxyNode>>()
    rows.forEachIndexed { index, node ->
        if (index % 128 == 0) checkActive()
        if (favorites.isNotEmpty() && "${node.subscriptionId}/${node.id}" in favorites) starred.add(node)
        else byRegion.getOrPut(node.regionHint) { ArrayList() }.add(node)
    }
    val other = byRegion.remove(null)
    return buildList {
        if (starred.isNotEmpty()) add(NodeRegion(null, true, starred))
        byRegion.forEach { (code, nodes) -> add(NodeRegion(code, false, nodes)) }
        if (other != null) add(NodeRegion(null, false, other))
    }
}

/** Everything a flow can go through, on one page: the kinds as tiles, then the nodes by place. */
@Composable
internal fun ExitPickerPage(
    pickerKey: String,
    favorites: Set<String>,
    onFavorite: (ProxyNode) -> Unit,
    onSubscriptionSelected: (String?) -> Unit,
    title: String,
    selectedTarget: RouteTarget?,
    subscriptions: List<Subscription>,
    nodes: List<ProxyNode>,
    health: SubscriptionHealthState,
    vpnConnected: Boolean,
    onCheckHealth: (String) -> Unit,
    allowBlock: Boolean,
    onDismiss: () -> Unit,
    onSelect: (RouteTarget) -> Unit,
    proxyOnly: Boolean = false,
    onDelete: (() -> Unit)? = null,
    customGroups: List<io.weave.client.routing.CustomProxyGroup> = emptyList(),
    translateTitle: Boolean = true,
) {
    val usable = remember(subscriptions) { subscriptions.filter { it.hasRuntimePayload } }
    // Opens where the current choice lives.
    var source by rememberSaveable(pickerKey) {
        mutableStateOf(if (selectedTarget?.kind == RouteKind.GROUP) GROUPS_SOURCE else selectedTarget?.subscriptionId)
    }
    val showGroups = customGroups.isNotEmpty() && (source == GROUPS_SOURCE || usable.isEmpty())
    val subscription = if (showGroups) null else usable.firstOrNull { it.id == source } ?: usable.firstOrNull()
    val subscriptionId = subscription?.id
    var query by rememberSaveable(subscriptionId) { mutableStateOf("") }
    var searching by rememberSaveable(pickerKey) { mutableStateOf(false) }
    DisposableEffect(subscriptionId) {
        if (subscriptionId != null) onSubscriptionSelected(subscriptionId)
        onDispose { if (subscriptionId != null) onSubscriptionSelected(null) }
    }
    val measured = health.takeIf { subscriptionId != null && it.subscriptionId == subscriptionId }
    val healthByName = remember(measured?.nodes) { NodeHealthIndex(measured?.nodes.orEmpty()) }
    val nameHints = subscriptionId?.let { rememberPickerNameHints(nodes, it) }
    var filter by rememberSaveable(subscriptionId) { mutableStateOf(NodeFilter()) }
    val filtering = searching && (query.isNotBlank() || filter != NodeFilter())
    val searched = if (subscriptionId == null) emptyList() else rememberFilteredPickerNodes(
        rememberRankedPickerNodes(nodes, healthByName, subscriptionId = subscriptionId, nameHints = nameHints, keepOrder = true),
        if (searching) query else "",
    )
    val rows = exploredNodes(searched, filter, healthByName, measured?.checkedAtMillis != null)
    val regions = if (rows == null || nameHints == null && subscriptionId != null) null else {
        val scope = remember(subscriptionId, nodes) { Any() }
        val project = remember(rows, favorites) { { check: () -> Unit -> joinSmallRegions(nodeRegions(rows, favorites, check)) } }
        rememberNodeProjection(rows.size, scope, project)
    }
    val running = measured?.running == true

    WeaveToolScreen(
        title = title,
        translateTitle = translateTitle,
        onDismiss = onDismiss,
        actions = {
            if (subscription != null) {
                HeaderActionButton(
                    Icons.Rounded.Speed,
                    if (vpnConnected) stringResource(R.string.net_probes) else localizedContentDescription("连接后测速"),
                    onClick = { onCheckHealth(subscription.id) },
                    enabled = vpnConnected && !running, busy = running,
                    modifier = Modifier.testTag("exit-picker-probe"),
                )
                HeaderActionButton(
                    if (searching) Icons.Rounded.SearchOff else Icons.Rounded.Search,
                    localizedContentDescription(if (searching) "清除搜索" else "搜索节点或协议"),
                    onClick = {
                        filter = NodeFilter()
                        searching = !searching
                        query = ""
                    },
                    modifier = Modifier.testTag("exit-picker-search-toggle"),
                )
            }
            if (onDelete != null) {
                HeaderActionButton(Icons.Rounded.DeleteOutline, localizedContentDescription("删除规则"), onClick = onDelete)
            }
        },
    ) {
        if (usable.size + (if (customGroups.isEmpty()) 0 else 1) > 1) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = WeaveUiTokens.screenHorizontal),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                usable.forEach { item ->
                    FilterChip(item.id == subscriptionId, { source = item.id }, { Text(item.name, maxLines = 1, translate = false) })
                }
                if (customGroups.isNotEmpty()) FilterChip(showGroups, { source = GROUPS_SOURCE }, { Text("策略组") })
            }
        }
        if (searching && subscription != null) {
            val focus = LocalFocusManager.current
            Row(Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) {
                    LibrarySearchField(
                        "搜索节点或协议", "exit-picker-search", query,
                        onQueryChange = { query = boundedSearchInput(it, 100) },
                        onSearch = { focus.clearFocus() }, autoFocus = true, horizontalPadding = 0.dp,
                    )
                }
                NodeTools(searched.orEmpty(), filter) { filter = it }
            }
            Spacer(Modifier.height(4.dp))
        }
        key(subscriptionId, showGroups) {
            val list = rememberLazyListState()
            var placed by rememberSaveable { mutableStateOf(false) }
            val lead = if (filtering) 0 else 1
            LaunchedEffect(regions) {
                if (placed || regions == null || subscription == null) return@LaunchedEffect
                placed = true
                var index = lead
                for (region in regions) {
                    index++
                    val at = region.nodes.indexOfFirst { selectedTarget.isNode(it) }
                    if (at >= 0) {
                        // Leave its neighbours in view above it.
                        if (index + at > 6) list.scrollToItem((index + at - 3).coerceAtLeast(0))
                        break
                    }
                    index += region.nodes.size
                }
            }
            LazyColumn(
                state = list,
                modifier = Modifier.weight(1f).fillMaxWidth().testTag("exit-picker-list"),
                contentPadding = PaddingValues(
                    start = WeaveUiTokens.screenHorizontal, end = WeaveUiTokens.screenHorizontal, top = 8.dp, bottom = 24.dp,
                ),
            ) {
                if (!filtering) item(key = "kinds") {
                    ExitKinds(
                        automatic = subscription?.takeUnless { it.manualNode }, local = !proxyOnly, allowBlock = allowBlock,
                        // With no exit saved the core picks one itself, so automatic is what is in use.
                        selected = selectedTarget ?: subscription?.takeIf { !allowBlock && !showGroups }
                            ?.let { RouteTarget(RouteKind.AUTO, "自动选择", subscriptionId = it.id) },
                        onSelect = onSelect,
                    )
                }
                if (showGroups) items(customGroups, key = { "group.${it.id}" }, contentType = { "group" }) { group ->
                    ExitCard(
                        modifier = Modifier.padding(top = WeaveUiTokens.listGap),
                        selected = selectedTarget?.kind == RouteKind.GROUP && selectedTarget.groupId == group.id,
                        onClick = { onSelect(RouteTarget(RouteKind.GROUP, group.name, groupId = group.id)) },
                    ) {
                        Icon(Icons.Rounded.Route, null, Modifier.size(WeaveUiTokens.iconSize), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(12.dp))
                        Text(group.name, Modifier.weight(1f), fontWeight = FontWeight.Medium, fontSize = 15.sp, translate = false)
                        Text(group.strategy.label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                    }
                }
                if (usable.isEmpty() && customGroups.isEmpty()) item(key = "empty") {
                    WeaveStateBlock(title = "还没有订阅")
                }
                measured?.error?.let { error ->
                    item(key = "error") {
                        Text(error, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (subscription == null) return@LazyColumn
                if (regions == null) {
                    item(key = "loading") { WeaveBusy(Modifier.padding(12.dp).size(24.dp)) }
                } else if (regions.isEmpty() && filtering) {
                    item(key = "none") { WeaveStateBlock(title = "没有匹配的节点", icon = WeaveIcons.Servers) }
                }
                regions?.forEachIndexed { part, region ->
                    item(key = "region.$part", contentType = "region") {
                        // One unnamed group needs no heading; after a named one it does, or it reads as its tail.
                        // Joined small places and nodes of no known place are both "other"; one heading serves both.
                        val before = regions.getOrNull(part - 1)
                        val repeated = region.code == null && !region.favorite && before != null && before.code == null && !before.favorite
                        if (!repeated && (regions.size > 1 || region.code != null || region.favorite)) RegionHeading(region)
                        else Spacer(Modifier.height(16.dp))
                    }
                    itemsIndexed(region.nodes, key = { _, it -> "node.${it.id}" }, contentType = { _, _ -> "target-node" }) { index, node ->
                        SelectableNodeOptionRow(
                            first = index == 0, last = index == region.nodes.lastIndex,
                            showRegion = region.mixed || region.favorite,
                            favorite = region.favorite,
                            onFavorite = { onFavorite(node) },
                            node = node,
                            displayName = pickerDisplayName(node, nameHints.orEmpty()),
                            health = healthByName[node.name],
                            checked = measured?.checkedAtMillis != null,
                            selected = selectedTarget.isNode(node),
                            showProtocol = filtering,
                            onClick = {
                                onSelect(
                                    RouteTarget(
                                        kind = RouteKind.FIXED, label = NodeDisplayName.core(node.name),
                                        subscriptionId = subscription.id, nodeId = node.id,
                                    ),
                                )
                            },
                        )
                    }
                }
            }
        }
    }
}

private fun RouteTarget?.isNode(node: ProxyNode): Boolean =
    this != null && kind == RouteKind.FIXED && subscriptionId == node.subscriptionId && nodeId == node.id

@Composable
private fun RegionHeading(region: NodeRegion) {
    val favorites = localizedContentDescription("收藏节点")
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    val other = stringResource(R.string.batch_other)
    val name = remember(region.code, locale, other) {
        val code = region.code
        when {
            code == null -> other
            code.length != 2 || code.any { it !in 'A'..'Z' } -> code
            // The short form: "Hong Kong", not the full administrative name.
            else -> LocaleDisplayNames.getInstance(ULocale.forLocale(locale), DisplayContext.LENGTH_SHORT).regionDisplayName(code) ?: code
        }
    }
    Text(
        if (region.favorite) favorites else name, style = io.weave.client.ui.theme.WeaveSectionTitle, translate = false,
        modifier = Modifier.padding(start = 4.dp, top = 18.dp, bottom = 10.dp).semantics { heading() },
    )
}

/** Automatic, direct and block: a glyph each, so they never hide among the nodes. */
@Composable
private fun ExitKinds(
    automatic: Subscription?, local: Boolean, allowBlock: Boolean, selected: RouteTarget?, onSelect: (RouteTarget) -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (automatic != null) ExitKind(
            WeaveIcons.Sparkle, "自动选择",
            selected?.kind == RouteKind.AUTO && selected.subscriptionId == automatic.id, Modifier.weight(1f),
        ) { onSelect(RouteTarget(RouteKind.AUTO, "自动选择", subscriptionId = automatic.id)) }
        if (local) ExitKind(
            Icons.AutoMirrored.Rounded.ArrowForward, "直连", selected?.kind == RouteKind.DIRECT, Modifier.weight(1f),
        ) { onSelect(RouteTarget(RouteKind.DIRECT, "直连")) }
        if (local && allowBlock) ExitKind(
            Icons.Rounded.Block, "阻止联网", selected?.kind == RouteKind.BLOCK, Modifier.weight(1f),
        ) { onSelect(RouteTarget(RouteKind.BLOCK, "阻止联网")) }
    }
}

@Composable
private fun ExitKind(icon: ImageVector, label: String, selected: Boolean, modifier: Modifier, onClick: () -> Unit) {
    Column(
        modifier
            .weaveCard(selected)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = 72.dp)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (selected) weaveOnSelectedColor() else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, fontSize = 14.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    }
}

/** The one card of every list: a row stands on its own, and chosen, the whole of it takes the selected colour. */
@Composable
internal fun Modifier.weaveCard(selected: Boolean): Modifier {
    val scheme = MaterialTheme.colorScheme
    // White on the grey canvas needs no outline; the other light canvases are too close to their cards.
    val plain = isGraphite() || io.weave.client.ui.theme.LocalWeavePalette.current == io.weave.client.domain.WeavePalette.MINIMAL_LIGHT
    val rest = if (plain) scheme.outline.copy(alpha = 0f) else scheme.outline.copy(alpha = 0.18f)
    val edge by androidx.compose.animation.animateColorAsState(
        if (selected) scheme.primary.copy(alpha = 0.55f) else rest, WeaveMotion.quick(), label = "card-edge",
    )
    return background(scheme.surface, WeaveCardShape)
        .border(if (selected) 1.dp else WeaveUiTokens.panelBorderWidth, edge, WeaveCardShape)
        .weaveSelectionSurface(selected, WeaveCardShape)
}

/** Rows of a list on the page. Rows inside a card or a sheet keep [WeaveRowShape]. */
internal val WeaveCardShape = RoundedCornerShape(WeaveUiTokens.radiusLarge)

@Composable
private fun ExitCard(
    selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
    content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit,
) {
    Row(
        modifier
            .fillMaxWidth()
            .weaveCard(selected)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, content = content,
    )
}

/** One piece of a long list drawn as a single card: only its outer rows are round. A hairline parts the rows. */
@Composable
internal fun Modifier.listPiece(first: Boolean, last: Boolean, selected: Boolean = false): Modifier {
    if (first && last) return weaveCard(selected)
    val scheme = MaterialTheme.colorScheme
    val plain = isGraphite() || io.weave.client.ui.theme.LocalWeavePalette.current == io.weave.client.domain.WeavePalette.MINIMAL_LIGHT
    val round = WeaveUiTokens.radiusLarge
    val shape = RoundedCornerShape(
        topStart = if (first) round else 0.dp, topEnd = if (first) round else 0.dp,
        bottomStart = if (last) round else 0.dp, bottomEnd = if (last) round else 0.dp,
    )
    val edge = scheme.outline.copy(alpha = 0.18f)
    return background(scheme.surface, shape)
        .weaveSelectionSurface(selected, shape)
        .drawWithContent {
            drawContent()
            val width = WeaveUiTokens.panelBorderWidth.toPx()
            val half = width / 2f
            if (!plain) {
                // Open at the inner joints, so neighbours read as one outline.
                val r = round.toPx()
                val top = if (first) half else -r * 2
                val bottom = if (last) size.height - half else size.height + r * 2
                clipRect {
                    drawRoundRect(edge, Offset(half, top), Size(size.width - width, bottom - top), CornerRadius(r), Stroke(width))
                }
            }
            if (!last) {
                val inset = 16.dp.toPx()
                drawLine(scheme.outlineVariant, Offset(inset, size.height - half), Offset(size.width - inset, size.height - half), width)
            }
        }
}

/** The two letters of a node's region, or a route glyph where the name gives none. */
@Composable
internal fun RegionDisc(code: String?, selected: Boolean) {
    val scheme = MaterialTheme.colorScheme
    val ink = if (selected) weaveOnSelectedColor() else scheme.onPrimaryContainer
    Box(
        Modifier.size(32.dp).background(if (isGraphite()) Graphite.raised else scheme.primaryContainer, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (code != null && code.length <= 3) Text(
            code, fontSize = 12.sp / LocalDensity.current.fontScale.coerceAtLeast(1f), fontWeight = FontWeight.SemiBold,
            color = ink, translate = false, maxLines = 1,
        ) else Icon(Icons.Rounded.Route, null, Modifier.size(16.dp), tint = ink)
    }
}

/**
 * One node: its name and a line as long as its delay. Holding the row stars it; the star is drawn
 * only where it says something, on starred rows and on the current choice.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun SelectableNodeOptionRow(
    favorite: Boolean,
    onFavorite: () -> Unit,
    node: ProxyNode,
    health: io.weave.client.core.engine.NodeHealthSnapshot?,
    checked: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    displayName: String = node.displayName,
    showProtocol: Boolean = false,
    first: Boolean = true,
    last: Boolean = true,
    showRegion: Boolean = false,
) {
    val haptics = LocalHapticFeedback.current
    val scheme = MaterialTheme.colorScheme
    val starLabel = localizedContentDescription(if (favorite) "取消收藏" else "收藏节点")
    val language = LocalWeaveLanguage.current
    val staged = LocalStagedWeaveLocale.current
    val released = LocalReleasedAppCopy.current
    val evidence = remember(health, checked, language, staged, released) {
        nodeProbeResultText(health, checked, language, staged, released).replace('\n', ' ')
    }
    Row(
        Modifier
            .fillMaxWidth()
            .listPiece(first, last, selected)
            .combinedClickable(
                role = Role.RadioButton,
                onClick = onClick,
                onLongClickLabel = starLabel,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onFavorite()
                },
            )
            .semantics {
                this.selected = selected
                stateDescription = "${node.protocol} $evidence"
                customActions = listOf(CustomAccessibilityAction(starLabel) { onFavorite(); true })
            }
            .heightIn(min = 54.dp)
            .padding(start = if (showRegion) 12.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showRegion) {
            RegionDisc(node.regionHint, selected)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f).padding(vertical = 8.dp)) {
            Text(
                displayName, fontWeight = FontWeight.Medium, fontSize = 15.sp, lineHeight = 20.sp,
                color = if (selected) weaveOnSelectedColor() else scheme.onSurface,
                maxLines = 3, overflow = TextOverflow.Ellipsis, translate = false,
                modifier = Modifier.testTag("picker-name-${node.id}"),
            )
            if (showProtocol) Text(
                node.protocol, color = scheme.onSurfaceVariant, fontSize = 12.sp, lineHeight = 16.sp, maxLines = 1, translate = false,
                modifier = Modifier.testTag("picker-protocol-${node.id}"),
            )
        }
        Spacer(Modifier.width(10.dp))
        DelayLine(health, checked)
        // Every row keeps the star's place at its end, so the delay lines stay in one column.
        Box(Modifier.size(WeaveUiTokens.minTouchTarget), contentAlignment = Alignment.Center) {
            // Screen readers find it among the row's actions; only a set or current star is a stop of its own.
            IconButton(onClick = onFavorite, modifier = if (favorite || selected) Modifier else Modifier.clearAndSetSemantics {}) {
                Icon(
                    if (favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder, starLabel, Modifier.size(18.dp),
                    tint = if (favorite || selected) scheme.primary.copy(alpha = if (favorite) 1f else 0.55f)
                        else scheme.onSurfaceVariant.copy(alpha = 0.45f),
                )
            }
        }
    }
}

/** 0–1 of the line for a delay: short is quick. The scale bends, so 40 and 120 ms still differ. */
internal fun delayReach(latencyMs: Int): Float =
    kotlin.math.sqrt((latencyMs.coerceIn(0, 800)) / 800f).coerceIn(0.12f, 1f)

private val DelayWidth = 72.dp

@Composable
internal fun DelayLine(health: io.weave.client.core.engine.NodeHealthSnapshot?, checked: Boolean) {
    val latency = health?.latencyMs
    val dead = health != null && latency == null && checked
    val reach by animateFloatAsState(
        if (dead) 1f else if (latency == null) 0f else delayReach(latency), tween(420), label = "delay",
    )
    val scheme = MaterialTheme.colorScheme
    val color = when {
        dead -> scheme.error
        latency == null -> scheme.outline
        else -> weaveToneColor(latencyTone(latency.toLong()))
    }
    val broken = dead || (health?.packetLossPercent ?: 0) > 0
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val style = MaterialTheme.typography.bodySmall.merge(TabularNumbers).copy(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium)
    val reading = when {
        dead -> {
            // In some languages the word is longer than the node's own name; the name keeps the room.
            val word = localizedContentDescription("超时")
            val measurer = rememberTextMeasurer(cacheSize = 1)
            val density = LocalDensity.current
            remember(word, style, density) { if (measurer.measure(word, style, density = density).size.width <= with(density) { DelayWidth.toPx() }) word else "—" }
        }
        latency == null -> null
        else -> "$latency ms"
    }
    // The figure to read and the line to compare. The row's own state already speaks both.
    Column(Modifier.clearAndSetSemantics {}, horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
    if (reading != null) Text(
        reading, color = color, maxLines = 1, translate = false, style = style.copy(textDirection = readingDirection(reading)),
    )
    Canvas(Modifier.size(width = DelayWidth, height = 4.dp)) {
        val y = size.height / 2f
        val stroke = 2.5.dp.toPx()
        if (reach <= 0f) {
            // Not measured yet: a few dots where the line will start.
            repeat(4) { step ->
                val x = stroke + step * 6.dp.toPx()
                drawCircle(scheme.outline.copy(alpha = 0.55f), 1.dp.toPx(), Offset(if (rtl) x else size.width - x, y))
            }
            return@Canvas
        }
        // Every line ends at the card's edge, so their lengths compare at a glance.
        val end = if (rtl) stroke / 2f else size.width - stroke / 2f
        val start = if (rtl) end + (size.width - stroke) * reach else end - (size.width - stroke) * reach
        drawLine(
            color.copy(alpha = if (dead) 0.55f else 1f), Offset(start, y), Offset(end, y), stroke, StrokeCap.Round,
            pathEffect = if (broken) PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 6.dp.toPx())) else null,
        )
    }
    }
}
