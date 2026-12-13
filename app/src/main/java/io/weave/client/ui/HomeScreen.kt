package io.weave.client.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.togetherWith
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text as MaterialText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.text.withStyle
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.isSpecified
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DashboardState
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RoutingMode
import io.weave.client.ui.LocalWeaveLanguage

@Composable
internal fun HomeScreen(
    onScrolling: (Boolean) -> Unit,
    state: DashboardState,
    trafficHistory: List<Long> = emptyList(),
    onConnect: () -> Unit,
    onModeSelected: (RoutingMode) -> Unit,
    onDefaultRouteClick: () -> Unit,
    onMoreClick: () -> Unit,
    onIpQuality: () -> Unit,
    contentPadding: PaddingValues,
    snackbar: androidx.compose.material3.SnackbarHostState? = null,
    onImport: () -> Unit = onDefaultRouteClick,
    nodes: List<ProxyNode> = emptyList(),
    providerName: String? = null,
) {
    val scrollState = rememberScrollState()
    val fixedName = rememberFixedExitDisplayName(
        state.defaultRouteTarget, nodes,
        liveName = state.activeNode?.name?.takeIf { state.connectionState == ConnectionState.CONNECTED },
    )
    // Traffic counters should not invalidate the status block, the weave or the capsule.
    val overviewState = remember(
        state.connectionState, state.coreAvailable, state.networkPathStatus,
        state.defaultRouteTarget, state.routingMode, state.connectionFailure, state.hasUsableSubscription,
    ) {
        DashboardState(
            connectionState = state.connectionState,
            coreAvailable = state.coreAvailable,
            networkPathStatus = state.networkPathStatus,
            defaultRouteTarget = state.defaultRouteTarget,
            routingMode = state.routingMode,
            connectionFailure = state.connectionFailure,
            hasUsableSubscription = state.hasUsableSubscription,
        )
    }
    val exitState = remember(
        state.connectionState, state.activeNode, state.defaultRouteTarget, state.routingMode, state.hasUsableSubscription,
    ) {
        DashboardState(
            connectionState = state.connectionState,
            activeNode = state.activeNode,
            defaultRouteTarget = state.defaultRouteTarget,
            routingMode = state.routingMode,
            hasUsableSubscription = state.hasUsableSubscription,
        )
    }
    // The callback can change between compositions; the long-lived effects must call the latest.
    val reportScrolling by androidx.compose.runtime.rememberUpdatedState(onScrolling)
    LaunchedEffect(scrollState) {
        androidx.compose.runtime.snapshotFlow { scrollState.isScrollInProgress }
            .collect { reportScrolling(it) }
    }
    DisposableEffect(Unit) { onDispose { reportScrolling(false) } }
    ConnectionHaptics(state.connectionState)
    val connected = state.connectionState == ConnectionState.CONNECTED
    val fontScale = LocalDensity.current.fontScale
    var capsuleHeightPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val capsuleSpace = if (capsuleHeightPx > 0) with(LocalDensity.current) { capsuleHeightPx.toDp() } + 16.dp
        else WeaveUiTokens.capsuleHeight * maxOf(1f, fontScale) + 28.dp
    val light = rememberHomeLight()
    val lightScope = rememberCoroutineScope()
    val liveTone = weaveLiveTone()
    val currentTraffic by androidx.compose.runtime.rememberUpdatedState(state.downloadBytesPerSecond + state.uploadBytesPerSecond)
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = contentPadding.calculateBottomPadding()),
    ) {
        val statusHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val viewport = if (constraints.hasBoundedHeight) maxHeight - statusHeight - WeaveUiTokens.screenTop - capsuleSpace else 0.dp
        ConnectionAura(state = state.connectionState, modifier = Modifier.matchParentSize())
        LightWaves(light = light, state = state.connectionState, modifier = Modifier.matchParentSize())
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = statusHeight)
                .clipToBounds()
                .weaveScrollRefreshRate(scrollState)
                .verticalScroll(scrollState)
                .padding(top = WeaveUiTokens.screenTop, bottom = capsuleSpace),
        ) {
            // The weave takes whatever height the page has left, so the screen never ends in a gap.
            HomeStage(
                viewport = viewport,
                top = {
                    Column {
                        Box(Modifier.weaveEntrance("home/header", 0)) { HomeHeader(onMoreClick, onIpQuality) }
                        Spacer(Modifier.height(16.dp))
                        Box(Modifier.weaveEntrance("home/status", 1)) {
                            StatusBlock(overviewState, onIpQuality)
                        }
                    }
                },
                weave = {
                    WeaveStrands(
                        stage = weaveStage(state.connectionState),
                        mode = state.routingMode,
                        traffic = { currentTraffic },
                        onKnotTied = { lightScope.launch { light.emit(light.knot, liveTone, 1.15f, 1400) } },
                        modifier = Modifier
                            .fillMaxSize()
                            .onGloballyPositioned {
                                light.knot = it.positionInRoot() + Offset(it.size.width / 2f, it.size.height / 2f)
                            }
                            .weaveEntrance("home/weave", 2),
                    )
                },
                bottom = {
                    Column {
                        if (connected) Box(Modifier.weaveEntrance("home/metrics", 3)) {
                            LiveMetrics(
                                connected = connected,
                                download = state.downloadBytesPerSecond,
                                upload = state.uploadBytesPerSecond,
                                latencyMs = state.activeNode?.latencyMs?.takeIf { it in 1..10_000 },
                                history = trafficHistory,
                            )
                        }
                        heroIssue(overviewState)?.let { issue ->
                            Spacer(Modifier.height(20.dp))
                            ConnectionIssueNotice(issue = issue, onChooseExit = onDefaultRouteClick)
                        }
                        Spacer(Modifier.height(20.dp))
                    }
                },
            )
        }
        // Content scrolls under a short fade so the capsule never sits on a hard edge.
        val fadeGround = MaterialTheme.colorScheme.background
        val capsuleFade = remember(fadeGround) {
            Brush.verticalGradient(0f to fadeGround.copy(alpha = 0f), 0.45f to fadeGround)
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .height(capsuleSpace + 24.dp)
                .background(capsuleFade),
        )
        Column(Modifier.align(Alignment.BottomCenter)) {
            // Give feedback only the space above the actual capsule, including at large font sizes.
            if (snackbar != null) Box(Modifier.weight(1f, fill = false)) { WeaveSnackbarHost(snackbar) }
            ConnectionCapsule(
                state = overviewState,
                exit = exitState,
                fixedName = fixedName,
                providerName = providerName,
                onConnect = onConnect,
                onChooseExit = onDefaultRouteClick,
                onImport = onImport,
                onModeSelected = onModeSelected,
                modifier = Modifier
                    .onSizeChanged { capsuleHeightPx = it.height }
                    .padding(horizontal = WeaveUiTokens.capsuleHorizontal)
                    .padding(bottom = 12.dp),
                onActionPositioned = { light.action = it },
            )
        }
    }
}

/**
 * The home page's vertical rhythm: the status above, the readings below and the weave between
 * them, stretched to fill the screen's remaining height within sensible limits.
 */
@Composable
private fun HomeStage(
    viewport: androidx.compose.ui.unit.Dp,
    top: @Composable () -> Unit,
    weave: @Composable () -> Unit,
    bottom: @Composable () -> Unit,
) {
    androidx.compose.ui.layout.Layout(contents = listOf(top, weave, bottom)) { (topParts, weaveParts, bottomParts), constraints ->
        val loose = constraints.copy(minHeight = 0, maxHeight = androidx.compose.ui.unit.Constraints.Infinity)
        val tops = topParts.map { it.measure(loose) }
        val bottoms = bottomParts.map { it.measure(loose) }
        val used = tops.sumOf { it.height } + bottoms.sumOf { it.height }
        val weaveHeight = (viewport.roundToPx() - used)
            .coerceIn(WeaveUiTokens.weaveMinHeight.roundToPx(), WeaveUiTokens.weaveMaxHeight.roundToPx())
        val weaves = weaveParts.map { it.measure(androidx.compose.ui.unit.Constraints.fixed(constraints.maxWidth, weaveHeight)) }
        layout(constraints.maxWidth, used + weaveHeight) {
            var y = 0
            for (part in tops) { part.placeRelative(0, y); y += part.height }
            for (part in weaves) { part.placeRelative(0, y); y += part.height }
            for (part in bottoms) { part.placeRelative(0, y); y += part.height }
        }
    }
}

private fun formatRate(bytesPerSecond: Long): String =
    io.weave.client.domain.TrafficFormat.rate(bytesPerSecond)

/** A confirm tick when a connection comes up and a reject buzz when an attempt fails. */
@Composable
private fun ConnectionHaptics(connection: ConnectionState) {
    val haptics = LocalHapticFeedback.current
    var previous by remember { mutableStateOf(connection) }
    LaunchedEffect(connection) {
        if (previous == ConnectionState.CONNECTING) {
            when (connection) {
                ConnectionState.CONNECTED -> haptics.performHapticFeedback(HapticFeedbackType.Confirm)
                ConnectionState.ERROR -> haptics.performHapticFeedback(HapticFeedbackType.Reject)
                else -> Unit
            }
        }
        previous = connection
    }
}

@Composable
private fun HomeHeader(onMoreClick: () -> Unit, onIpQuality: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = WeaveUiTokens.screenHorizontal),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (LocalDensity.current.fontScale <= 1.5f) {
            Icon(
                painter = androidx.compose.ui.res.painterResource(io.weave.client.R.drawable.ic_stat_weave),
                contentDescription = null,
                modifier = Modifier.size(30.dp),
                tint = MaterialTheme.colorScheme.primary,
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            "Weave",
            fontSize = 22.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.2).sp,
            translate = false,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        androidx.compose.material3.IconButton(onClick = onIpQuality) {
            Icon(Icons.Rounded.Language, localizedContentDescription("网络与隐私检测"))
        }
        androidx.compose.material3.IconButton(onClick = onMoreClick) {
            Icon(Icons.Rounded.MoreHoriz, localizedContentDescription("连接操作"))
        }
    }
}

@Composable
internal fun StatusBlock(state: DashboardState, onIpQuality: () -> Unit) {
    val hero = heroModel(state)
    val onSurface = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val critical = MaterialTheme.colorScheme.error
    val detailVariants = remember(critical, muted) {
        HeroDetail.entries.map { Triple(it, it.source, if (it.tone == WeaveStatusTone.CRITICAL) critical else muted) }
    }
    val headlineVariants = remember(onSurface) {
        HeroHeadline.entries.map { Triple(it, it.source, onSurface) }
    }
    val fontScale = LocalDensity.current.fontScale
    val scale = if (fontScale <= 1.3f) 1f else 0.45f + 0.55f * 1.3f / fontScale
    val headline = MaterialTheme.typography.headlineLarge.copy(
        fontSize = 40.sp * scale, lineHeight = 52.sp * scale, fontWeight = FontWeight.SemiBold,
    )
    val connected = state.connectionState == ConnectionState.CONNECTED
    val rtl = LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val checkLabel = localizedContentDescription("网络与隐私检测")
    Column(
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .heightIn(min = 132.dp + 40.dp * (fontScale - 1f).coerceAtLeast(0f))
            .testTag("home-hero")
            .semantics { liveRegion = LiveRegionMode.Polite },
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        StableTextSlot(
            active = hero.headline, variants = headlineVariants, style = headline, maxLines = 2,
        )
        Row(
            modifier = Modifier
                .clip(RoundedCornerShape(18.dp))
                .then(if (connected) Modifier.clickable(
                    role = Role.Button, onClickLabel = checkLabel, onClick = onIpQuality,
                ) else Modifier)
                .heightIn(min = WeaveUiTokens.minTouchTarget)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            StatusMark(glyph = hero.glyph, tone = hero.tone)
            Spacer(Modifier.width(8.dp))
            StableTextSlot(
                active = hero.detail, variants = detailVariants,
                style = MaterialTheme.typography.bodyMedium, maxLines = 2,
                modifier = Modifier.weight(1f, fill = false),
            )
            Spacer(Modifier.width(4.dp))
            if (connected) {
                Icon(Icons.Rounded.ChevronRight, null, tint = muted,
                    modifier = Modifier.size(18.dp).graphicsLayer {
                        scaleX = if (rtl) -1f else 1f
                    })
            } else Spacer(Modifier.width(18.dp))
        }
    }
}

/**
 * The small mark before the eyebrow: a dot in the state's tone, a check for a verified exit and a
 * warning for a failure. It swaps inside a fixed 14dp box, so it never resizes the block.
 */
@Composable
private fun StatusMark(glyph: HeroGlyph, tone: WeaveStatusTone) {
    val color by animateColorAsState(weaveToneColor(tone), WeaveMotion.standard(), label = "status-mark")
    Box(modifier = Modifier.size(14.dp), contentAlignment = Alignment.Center) {
        AnimatedContent(
            targetState = glyph,
            transitionSpec = { WeaveMotion.statusEnter togetherWith WeaveMotion.statusExit },
            label = "status-mark-glyph",
        ) { current ->
            Box(
                modifier = Modifier
                    .size(14.dp)
                    .testTag("home-hero-glyph-${current.name.lowercase()}"),
                contentAlignment = Alignment.Center,
            ) {
                when (current) {
                    HeroGlyph.CHECK -> Box(
                        modifier = Modifier.size(14.dp).clip(CircleShape).background(color),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(Icons.Rounded.Check, null, tint = MaterialTheme.colorScheme.onSecondary, modifier = Modifier.size(10.dp))
                    }
                    HeroGlyph.WARNING -> Icon(Icons.Rounded.Warning, null, tint = color, modifier = Modifier.size(14.dp))
                    else -> Box(Modifier.size(8.dp).clip(CircleShape).background(color))
                }
            }
        }
    }
}

/** Keep the full number and unit. The layout decision uses fixed worst-case samples, not
 * the current rate, so a busy link doesn't make the metrics jump between layouts. */
@Composable
internal fun LiveMetrics(
    connected: Boolean,
    download: Long,
    upload: Long,
    latencyMs: Int?,
    history: List<Long>,
) {
    val language = LocalWeaveLanguage.current
    val packaged = LocalReleasedAppCopy.current
    val rtl = LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val symbols = remember(packaged) {
        packaged?.let { java.text.DecimalFormatSymbols.getInstance(java.util.Locale.forLanguageTag(it.renderer.languageTag)) }
    }
    val labels = remember(language, packaged) {
        listOf("下载", "上传", "延迟").map { resolveAppOwnedCopy(it, language, staged = null, released = packaged) }
    }
    fun localReading(value: String): String =
        if (symbols == null) value else ReleaseMeasurementText.reading(value, symbols, rtl)
    val down = remember(connected, download, symbols, rtl) { localReading(if (connected) formatRate(download) else "—") }
    val up = remember(connected, upload, symbols, rtl) { localReading(if (connected) formatRate(upload) else "—") }
    val latency = remember(connected, latencyMs, symbols, rtl) {
        localReading(latencyMs?.takeIf { connected && it in 1..10_000 }?.let { "$it ms" } ?: "—")
    }
    val values = remember(down, up, latency) { listOf(down, up, latency) }
    val labelStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Normal)
    val large = MaterialTheme.typography.headlineLarge.merge(TabularNumbers)
    val compact = large.copy(fontSize = 20.sp, lineHeight = 24.sp)
    // Before giving up the three columns, try a smaller reading; a phone-width screen keeps the row.
    val narrow = large.copy(fontSize = 16.sp, lineHeight = 20.sp)
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    // TrafficFormat can round up to four digits and can return every unit through PB/s.
    val samples = remember(symbols, rtl) {
        listOf("1023 B/s", "100.0 KB/s", "1024 KB/s", "1024 MB/s", "1024 GB/s", "1024 TB/s", "8192 PB/s", "10000 ms")
            .map { ReleaseMeasurementText.reading(it, symbols, rtl) }
    }
    val density = LocalDensity.current
    fun widest(texts: List<String>, style: androidx.compose.ui.text.TextStyle) =
        texts.maxOf { measurer.measure(it, style, softWrap = false).size.width }
    val labelWidth = remember(measurer, labelStyle, labels, density) { widest(labels, labelStyle) }
    val largeWidth = remember(measurer, large, samples, density) { widest(samples, large) }
    // Compact width is only consulted by the middle, horizontal layout. Skip shaping eight
    // samples up front on a wide tablet and in the full-width accessibility stack.
    val compactWidth = remember(measurer, compact, samples, density) {
        lazy(LazyThreadSafetyMode.NONE) { widest(samples, compact) }
    }
    val narrowWidth = remember(measurer, narrow, samples, density) { widest(samples, narrow) }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 20.dp)) {
        val gap = 8.dp
        val dividerWidth = 1.dp
        // Weighted cells can differ by a pixel; keep a small inset for actual font shaping.
        val cellWidth = with(density) { ((maxWidth - gap * 2) / 3 - 2.dp).toPx().toInt() }
        val horizontal = cellWidth >= maxOf(labelWidth, narrowWidth)
        val useLarge = if (horizontal) cellWidth >= largeWidth else
            packaged == null || with(density) { maxWidth.toPx() } >= largeWidth
        val valueStyle = when {
            useLarge -> large
            !horizontal || cellWidth >= compactWidth.value -> compact
            else -> narrow
        }
        val divider = MaterialTheme.colorScheme.outlineVariant
        if (horizontal) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                labels.forEachIndexed { index, label ->
                    Column(
                        Modifier.weight(1f).semantics(mergeDescendants = true) {},
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text(label, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                        Spacer(Modifier.height(6.dp))
                        // The entire reading fits this cell. Otherwise all metrics use the
                        // full-width stack, without a live wrap changing the dock geometry.
                        RollingText(values[index], style = valueStyle, centered = true)
                        Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(14.dp)) {
                            if (index == 0 && history.size >= 2) Sparkline(history, Modifier.fillMaxSize(), MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                labels.forEachIndexed { index, label ->
                    if (index > 0) Box(Modifier.fillMaxWidth().height(dividerWidth).background(divider))
                    Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                        Text(label, style = labelStyle, color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                        Box(Modifier.fillMaxWidth()) { RollingText(values[index], style = valueStyle, softWrap = true) }
                        if (index == 0) Box(Modifier.fillMaxWidth().height(14.dp)) {
                            if (history.size >= 2) Sparkline(history, Modifier.fillMaxSize(), MaterialTheme.colorScheme.secondary)
                        }
                    }
                }
            }
        }
    }
}

/**
 * Keep the primary action anchored above navigation. Stack its two selectors at large sizes.
 */
@Composable
internal fun ConnectionCapsule(
    state: DashboardState,
    exit: DashboardState,
    onConnect: () -> Unit,
    onChooseExit: () -> Unit,
    onImport: () -> Unit,
    onModeSelected: (RoutingMode) -> Unit,
    modifier: Modifier = Modifier,
    fixedName: String? = null,
    providerName: String? = null,
    onActionPositioned: (Offset) -> Unit = {},
) {
    val scheme = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier.fillMaxWidth().testTag("home-capsule"),
    ) {
        val stackOptions = maxWidth < 148.dp + 140.dp * fontScale
        val compact = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 480
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(if (compact) 2.dp else 10.dp)) {
            if (stackOptions && !compact) {
                ExitSummary(exit, fixedName, providerName, onClick = onChooseExit, modifier = Modifier.fillMaxWidth())
                ModeChip(state.routingMode, onModeSelected, expanded = true)
            } else {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    ExitSummary(exit, fixedName, providerName, onClick = onChooseExit, modifier = Modifier.weight(1f))
                    Box(Modifier.padding(horizontal = 10.dp).width(1.dp).height(24.dp).background(scheme.outlineVariant))
                    ModeChip(state.routingMode, onModeSelected)
                }
            }
            PrimaryAction(
                heroModel(state), onConnect, onChooseExit, onImport,
                connected = state.connectionState == ConnectionState.CONNECTED,
                onActionPositioned = onActionPositioned,
            )
        }
    }
}

@Composable
private fun ExitSummary(
    state: DashboardState,
    fixedName: String?,
    providerName: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val copy = rememberAppOwnedCopy()
    val scheme = MaterialTheme.colorScheme
    val readiness = exitReadiness(state)
    val connected = state.connectionState == ConnectionState.CONNECTED
    val target = state.defaultRouteTarget
    val node = state.activeNode?.takeIf { connected }
    val automatic = readiness == ExitReadiness.MISSING && state.hasUsableSubscription == true
    val needsChoice = readiness == ExitReadiness.INVALID
    val title = when {
        automatic -> node?.let { NodeDisplayName.core(it.name) } ?: copy("自动选择")
        readiness == ExitReadiness.MISSING -> copy("选择出口")
        readiness == ExitReadiness.NOT_USED -> copy(RoutingMode.DIRECT.label)
        fixedName != null -> fixedName
        node != null -> NodeDisplayName.core(node.name)
        else -> target?.exitLabel(copy) ?: copy("自动选择")
    }
    val latency = node?.latencyMs?.takeIf { it in 1..10_000 }
    // Facts only: how the exit was chosen, the protocol and measured latency.
    val meta = when (readiness) {
        ExitReadiness.MISSING -> if (automatic) providerName ?: copy("未选择时自动使用第一个可用订阅") else ""
        ExitReadiness.INVALID -> copy(HeroDetail.EXIT_INVALID.source)
        ExitReadiness.NOT_USED -> copy("直连模式下不使用出口")
        ExitReadiness.READY -> providerName ?: listOfNotNull(
            target?.let { selected ->
                routeKindLabel(selected.kind).takeUnless { it == selected.label && node == null }
            }?.let(copy),
            node?.protocol?.takeIf { it.isNotBlank() },
            latency?.let { "$it ms" },
        ).joinToString(" · ")
    }
    val monogram = remember(title) { io.weave.client.domain.ExitMonogram.of(title) }
    val chooseLabel = localizedContentDescription("选择节点")
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(50))
            .testTag("home-exit-choice")
            .clickable(role = Role.Button, onClickLabel = chooseLabel, onClick = onClick)
            .heightIn(min = WeaveUiTokens.capsuleButton),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(WeaveUiTokens.capsuleButton)
                .clip(CircleShape)
                .background(if (needsChoice) weaveToneContainer(WeaveStatusTone.CAUTION) else scheme.primaryContainer),
            contentAlignment = Alignment.Center,
        ) {
            when {
                needsChoice -> Icon(Icons.Rounded.Warning, null, tint = weaveToneColor(WeaveStatusTone.CAUTION), modifier = Modifier.size(20.dp))
                monogram != null -> Text(
                    monogram,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                    color = scheme.onPrimaryContainer,
                    translate = false,
                    modifier = Modifier.clearAndSetSemantics {},
                )
                else -> Icon(Icons.Rounded.Route, null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            if (readiness == ExitReadiness.MISSING && node == null) {
                // This is an action, not a provider name. Lay it out against the full weighted
                // slot, wrapping at word boundaries without an ellipsis or a two-line ceiling.
                MaterialText(
                    text = title,
                    modifier = Modifier.fillMaxWidth(),
                    style = MaterialTheme.typography.titleMedium,
                )
            } else {
                Text(
                    title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = if (needsChoice) 2 else 1,
                    overflow = TextOverflow.Ellipsis,
                    translate = false,
                )
            }
            if (automatic) {
                MaterialText(
                    meta, modifier = Modifier.testTag("home-automatic-exit"),
                    maxLines = if (providerName == null) Int.MAX_VALUE else 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                )
            } else if (meta.isNotBlank()) {
                // Only the measured latency takes the accent; the protocol and exit kind stay quiet.
                val latencyText = if (providerName == null) latency?.let { "$it ms" } else null
                val accent = scheme.secondary
                val annotated = remember(meta, latencyText, accent) {
                    androidx.compose.ui.text.buildAnnotatedString {
                        if (latencyText != null && meta.endsWith(latencyText)) {
                            append(meta.removeSuffix(latencyText))
                            withStyle(androidx.compose.ui.text.SpanStyle(color = accent)) { append(latencyText) }
                        } else {
                            append(meta)
                        }
                    }
                }
                androidx.compose.material3.Text(
                    annotated,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = scheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Icon(Icons.Rounded.ChevronRight, null, tint = scheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp).graphicsLayer { rotationZ = 90f })
    }
}

private const val PRIMARY_ACTION_DEBOUNCE_MS = 600L

@Composable
private fun PrimaryAction(
    hero: HeroModel,
    onConnect: () -> Unit,
    onChooseExit: () -> Unit,
    onImport: () -> Unit,
    connected: Boolean,
    onActionPositioned: (Offset) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val actionDescription = localizedContentDescription(hero.actionLabel)
    val interaction = remember { MutableInteractionSource() }
    // A quick double tap must not connect and immediately disconnect again.
    // The lock runs on the composition's clock, so it is also deterministic under test clocks.
    var toggleLocked by remember { mutableStateOf(false) }
    val toggleScope = rememberCoroutineScope()
    val container = if (connected || !hero.actionEmphasized) scheme.surfaceVariant else scheme.primary
    val content = if (connected || !hero.actionEmphasized) scheme.onSurfaceVariant else scheme.onPrimary
    Row(
        modifier = Modifier
            .testTag("home-primary-action")
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .pressScale(interaction)
            .clip(RoundedCornerShape(50))
            .background(if (hero.actionEnabled) container else container.copy(alpha = 0.55f))
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current,
                enabled = hero.actionEnabled,
                role = Role.Button,
                onClick = {
                    when (hero.action) {
                        HeroAction.CHOOSE_EXIT -> onChooseExit()
                        HeroAction.IMPORT -> onImport()
                        HeroAction.IN_PROGRESS -> Unit
                        HeroAction.CONNECT, HeroAction.DISCONNECT, HeroAction.RETRY -> {
                            if (!toggleLocked) {
                                toggleLocked = true
                                toggleScope.launch {
                                    kotlinx.coroutines.delay(PRIMARY_ACTION_DEBOUNCE_MS)
                                    toggleLocked = false
                                }
                                haptics.performHapticFeedback(
                                    if (hero.action == HeroAction.DISCONNECT) HapticFeedbackType.ToggleOff else HapticFeedbackType.ToggleOn,
                                )
                                onConnect()
                            }
                        }
                    }
                },
            )
            .semantics { contentDescription = actionDescription },
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            Modifier.size(WeaveUiTokens.capsuleButton)
                .onGloballyPositioned {
                    onActionPositioned(it.positionInRoot() + Offset(it.size.width / 2f, it.size.height / 2f))
                }
                .primaryActionLight(connecting = hero.action == HeroAction.IN_PROGRESS, connected = connected),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = when (hero.action) {
                    HeroAction.CHOOSE_EXIT -> Icons.Rounded.Route
                    HeroAction.IMPORT -> Icons.Rounded.Add
                    HeroAction.RETRY -> Icons.Rounded.RestartAlt
                    else -> Icons.Rounded.PowerSettingsNew
                },
                contentDescription = null,
                tint = content,
                modifier = Modifier.size(22.dp),
            )
        }
        MaterialText(
            text = actionDescription, color = content, style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(end = 24.dp, top = 6.dp, bottom = 6.dp).clearAndSetSemantics {},
        )
    }
}

/**
 * Reserve the tallest translation for the current width and font scale. Only the active
 * variant takes horizontal space, is placed on screen and is exposed to
 * accessibility. State changes are immediately legible, including during a fast connection.
 */
@Composable
private fun <T> StableTextSlot(
    active: T,
    variants: List<Triple<T, String, Color>>,
    style: TextStyle,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    maxLines: Int = 2,
) {
    val labels = remember(variants) { variants.map { it.second } }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val fitted = fitLongestWord(labels, style, fontWeight, constraints.maxWidth)
        variants.forEach { (key, text, color) ->
            val isActive = key == active
            Text(
                text = text, color = color, style = fitted, fontWeight = fontWeight,
                textAlign = TextAlign.Center, maxLines = maxLines, overflow = TextOverflow.Ellipsis,
                // Inactive variants reserve height only. Keep the status glyph next to the visible text.
                modifier = if (isActive) Modifier else Modifier.clearAndSetSemantics {}.layout { measurable, limits ->
                    val height = measurable.measure(limits).height
                    layout(0, height) {}
                },
            )
        }
    }
}

@Composable
internal fun fitLongestWord(texts: List<String>, style: TextStyle, fontWeight: FontWeight?, maxWidth: Int): TextStyle {
    val language = LocalWeaveLanguage.current
    val staged = LocalStagedWeaveLocale.current
    val released = LocalReleasedAppCopy.current
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val widest = remember(texts, style, fontWeight, language, staged, released, measurer) {
        val measured = if (fontWeight == null) style else style.copy(fontWeight = fontWeight)
        texts.maxOfOrNull { text ->
            widestUnbreakableWord(resolveAppOwnedCopy(text, language, staged, released)) { word ->
                measurer.measure(word, measured, softWrap = false).size.width
            }
        } ?: 0
    }
    return remember(style, widest, maxWidth) {
        if (maxWidth <= 0 || widest <= maxWidth) {
            style
        } else {
            val scale = maxWidth.toFloat() / widest * 0.98f
            style.copy(
                fontSize = style.fontSize * scale,
                lineHeight = if (style.lineHeight.isSpecified) style.lineHeight * scale else style.lineHeight,
            )
        }
    }
}

/** The bounded surface for an essential failure and, when useful, the way out of it. */
@Composable
private fun ConnectionIssueNotice(
    issue: HeroIssue,
    onChooseExit: () -> Unit,
) {
    WeaveNotice(
        icon = Icons.Rounded.Warning,
        message = issue.message,
        tone = WeaveStatusTone.CRITICAL,
        modifier = Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal),
        actionLabel = if (issue.offersExitChange) "更换出口" else null,
        onAction = if (issue.offersExitChange) onChooseExit else null,
    )
}

private fun routeKindLabel(kind: RouteKind): String = when (kind) {
    RouteKind.AUTO -> "自动选择"
    RouteKind.FIXED -> "固定节点"
    RouteKind.DIRECT -> "直连"
    RouteKind.BLOCK -> "阻止"
    RouteKind.GROUP -> "自定义策略组"
}
