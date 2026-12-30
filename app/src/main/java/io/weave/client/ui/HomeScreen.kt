package io.weave.client.ui

import androidx.compose.ui.res.painterResource
import io.weave.client.R

import android.os.Build
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text as MaterialText
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.core.vpn.VpnRuntimeState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.isSpecified
import io.weave.client.core.control.ExitSignal
import io.weave.client.core.engine.EngineRuntimeSnapshot
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DashboardState
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.SessionTraffic
import io.weave.client.ui.LocalWeaveLanguage
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight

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
    linkCheck: LinkCheck? = null,
    onCheckLink: () -> Unit = {},
    onNetworkSettings: (() -> Unit)? = null,
    onTitleHeight: (Int) -> Unit = {},
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val painted = LocalMonetPainting.current != null
    val titleSize = if (painted) Modifier.onSizeChanged { onTitleHeight(it.height) } else Modifier
    val scrollState = rememberScrollState()
    val fixedName = rememberFixedExitDisplayName(
        state.defaultRouteTarget, nodes,
        liveName = state.activeNode?.name?.takeIf {
            state.connectionState == ConnectionState.CONNECTED && state.retainedConfiguration == null
        },
    )
    // Traffic counters should not invalidate the status block, the weave or the capsule.
    val overviewState = remember(
        state.connectionState, state.coreAvailable, state.startupCheck, state.networkPathStatus,
        state.defaultRouteTarget, state.routingMode, state.connectionFailure,
        state.hasUsableSubscription, state.retainedConfiguration,
    ) {
        DashboardState(
            connectionState = state.connectionState,
            coreAvailable = state.coreAvailable,
            startupCheck = state.startupCheck,
            networkPathStatus = state.networkPathStatus,
            defaultRouteTarget = state.defaultRouteTarget,
            routingMode = state.routingMode,
            retainedConfiguration = state.retainedConfiguration,
            connectionFailure = state.connectionFailure,
            hasUsableSubscription = state.hasUsableSubscription,
        )
    }
    val exitState = remember(
        state.connectionState, state.activeNode, state.defaultRouteTarget, state.routingMode,
        state.hasUsableSubscription, state.retainedConfiguration, state.connectedSince,
    ) {
        DashboardState(
            connectionState = state.connectionState,
            connectedSince = state.connectedSince,
            // The saved choice must not inherit the previous exit's protocol or latency.
            activeNode = state.activeNode.takeIf { state.retainedConfiguration == null },
            defaultRouteTarget = state.defaultRouteTarget,
            routingMode = state.routingMode,
            retainedConfiguration = state.retainedConfiguration,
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
    ConnectionHaptics(state.connectionState, state.retainedConfiguration != null)
    val connected = state.connectionState == ConnectionState.CONNECTED
    val fontScale = LocalDensity.current.fontScale
    var capsuleHeightPx by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val capsuleSpace = if (capsuleHeightPx > 0) with(LocalDensity.current) { capsuleHeightPx.toDp() } + 16.dp
        else WeaveUiTokens.capsuleHeight * maxOf(1f, fontScale) + 28.dp
    val currentTraffic by androidx.compose.runtime.rememberUpdatedState(state.downloadBytesPerSecond + state.uploadBytesPerSecond)
    androidx.compose.foundation.layout.BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .padding(bottom = contentPadding.calculateBottomPadding()),
    ) {
        // Nothing has moved yet: no empty ring and no row of dashes.
        val traffic = state.sessionTraffic?.takeIf { connected && it.totalBytes > 0 }
        val latency = (linkCheck?.latencyMs ?: state.activeNode?.latencyMs)?.takeIf { connected && it in 1..10_000 }
        val rate = state.downloadBytesPerSecond + state.uploadBytesPerSecond
        val readings = connected && (traffic != null || rate > 0 || latency != null)
        val statusHeight = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val shortWide = constraints.hasBoundedHeight && maxHeight < 420.dp && maxWidth >= 560.dp
        val diameter = if (traffic != null && !shortWide) trafficRingDiameter(maxWidth) else 0.dp
        val offline = networkUnavailable(state)
        val unreachable = exitUnreachable(state, linkCheck)
        val header: @Composable () -> Unit = {
            Box(Modifier.weaveEntrance("home/header", 0)) {
                HomeHeader(onMoreClick, compactTraffic = traffic?.takeIf { diameter == 0.dp })
            }
        }
        val status: @Composable () -> Unit = {
            Box(Modifier.weaveEntrance("home/status", 1)) {
                StatusBlock(overviewState, exitState, fixedName, diameter, linkFailed = linkCheck?.failed == true,
                    unreachable = unreachable, offline = offline)
                androidx.compose.animation.AnimatedVisibility(
                    visible = traffic != null && diameter > 0.dp,
                    modifier = Modifier.align(Alignment.CenterEnd).padding(end = 24.dp),
                    enter = androidx.compose.animation.fadeIn(tween(500)),
                    exit = androidx.compose.animation.fadeOut(tween(200)),
                ) {
                    if (traffic != null && diameter > 0.dp) TrafficButton(traffic, diameter)
                }
            }
        }
        val weave: @Composable () -> Unit = {
            LinkLine(
                stage = weaveStage(state.connectionState),
                path = state.networkPathStatus,
                check = linkCheck,
                unreachable = unreachable,
                traffic = { currentTraffic },
                offline = offline,
                onCheck = when {
                    offline -> onNetworkSettings ?: { openNetworkSettings(context) }
                    unreachable && state.fallbackToken != null && state.exitSignal == ExitSignal.SILENT ->
                        { { io.weave.client.core.vpn.WeaveVpnService.useFallback(context, state.fallbackToken) } }
                    unreachable -> onDefaultRouteClick
                    else -> onCheckLink
                },
                fallback = state.fallbackToken != null && state.exitSignal == ExitSignal.SILENT,
                modifier = Modifier.fillMaxSize().weaveEntrance("home/weave", 2),
            )
        }
        val details: @Composable () -> Unit = {
            Column {
                androidx.compose.animation.AnimatedVisibility(
                    visible = readings,
                    enter = androidx.compose.animation.fadeIn(tween(450, delayMillis = 120)) +
                        androidx.compose.animation.expandVertically(tween(380, easing = FastOutSlowInEasing)),
                    exit = androidx.compose.animation.fadeOut(tween(200)) +
                        androidx.compose.animation.shrinkVertically(tween(380, easing = FastOutSlowInEasing)),
                ) {
                    LiveMetrics(
                        connected = connected,
                        download = state.downloadBytesPerSecond,
                        upload = state.uploadBytesPerSecond,
                        latencyMs = latency,
                        history = if (connected) trafficHistory else emptyList(),
                    )
                }
                SessionAutomationStatus()
                PortalSignIn()
                heroIssue(overviewState)?.let { issue ->
                    Spacer(Modifier.height(20.dp))
                    ConnectionIssueNotice(issue = issue, onChooseExit = onDefaultRouteClick)
                }
                Spacer(Modifier.height(20.dp))
                Box(Modifier.weaveEntrance("home/checks", 4)) { PrivacyCheckEntry(onClick = onIpQuality) }
            }
        }
        val capsule: @Composable (Modifier) -> Unit = { modifier ->
            ConnectionCapsule(
                state = overviewState,
                exit = exitState,
                fixedName = fixedName,
                onConnect = onConnect,
                onChooseExit = onDefaultRouteClick,
                onImport = onImport,
                onModeSelected = onModeSelected,
                modifier = modifier
                    .padding(horizontal = WeaveUiTokens.capsuleHorizontal)
                    .padding(bottom = 12.dp),
            )
        }
        if (shortWide) {
            // A phone on its side: the state and its controls on one side, the line on the other.
            Row(Modifier.fillMaxSize().padding(top = statusHeight + 8.dp)) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).then(titleSize)) {
                        header()
                        status()
                    }
                    if (snackbar != null) WeaveSnackbarHost(snackbar)
                    capsule(Modifier)
                }
                androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                    val height = maxHeight
                    Column(
                        Modifier.fillMaxSize().weaveScrollRefreshRate(scrollState).verticalScroll(scrollState).padding(bottom = 12.dp),
                    ) { HomeStage(viewport = height - 12.dp, minimum = 96.dp, top = {}, weave = weave, bottom = details) }
                }
            }
            return@BoxWithConstraints
        }
        val viewport = if (constraints.hasBoundedHeight) maxHeight - statusHeight - WeaveUiTokens.screenTop - capsuleSpace else 0.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = statusHeight, bottom = if (painted) capsuleSpace else 0.dp)
                .then(if (painted && scrollState.canScrollForward) Modifier.fadeBelow { true } else Modifier)
                .clipToBounds()
                .weaveScrollRefreshRate(scrollState)
                .verticalScroll(scrollState)
                .padding(top = WeaveUiTokens.screenTop, bottom = if (painted) 0.dp else capsuleSpace),
        ) {
            // The weave takes whatever height the page has left, so the screen never ends in a gap.
            HomeStage(
                viewport = viewport,
                // Larger text needs the height more than the line does.
                minimum = if (fontScale > 1.3f) 84.dp else WeaveUiTokens.weaveMinHeight,
                top = {
                    Column(titleSize) {
                        header()
                        Spacer(Modifier.height(12.dp))
                        status()
                    }
                },
                weave = weave,
                bottom = details,
            )
        }
        // Content scrolls under a short fade so the capsule never sits on a hard edge. It ends where
        // the page's last row rests, so that row is never dimmed.
        if (!painted) {
            val fadeGround = MaterialTheme.colorScheme.background
            val capsuleFade = remember(fadeGround) {
                Brush.verticalGradient(0f to fadeGround.copy(alpha = 0f), 0.2f to fadeGround)
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .fillMaxWidth()
                    .height(capsuleSpace)
                    .background(capsuleFade),
            )
        }
        Column(Modifier.align(Alignment.BottomCenter)) {
            // Give feedback only the space above the actual capsule, including at large font sizes.
            if (snackbar != null) Box(Modifier.weight(1f, fill = false)) { WeaveSnackbarHost(snackbar) }
            capsule(Modifier.onSizeChanged { capsuleHeightPx = it.height })
        }
    }
}

/** The answer to a tap on the line: how long one small request through the tunnel took. */
internal data class LinkCheck(val running: Boolean, val latencyMs: Int? = null) {
    val failed get() = !running && latencyMs == null

    /** Newer evidence from the apps' own traffic retires an answer that no longer holds. */
    fun after(previous: ExitSignal, runtime: EngineRuntimeSnapshot): LinkCheck? = when {
        runtime.exitSignal == ExitSignal.NETWORK_DOWN -> null
        running -> this
        failed -> takeUnless { runtime.exitSignal == ExitSignal.FINE && runtime.downloadBytesPerSecond > 0 }
        else -> takeUnless { runtime.exitSignal == ExitSignal.SILENT && previous != ExitSignal.SILENT }
    }
}

private fun openNetworkSettings(context: android.content.Context) {
    for (action in listOf(android.provider.Settings.ACTION_WIRELESS_SETTINGS, android.provider.Settings.ACTION_SETTINGS)) {
        try {
            context.startActivity(android.content.Intent(action).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        } catch (_: android.content.ActivityNotFoundException) {
            // Some TV builds only expose the top-level settings screen.
        } catch (_: SecurityException) {
            // Managed devices may restrict the network panel.
        }
    }
    android.widget.Toast.makeText(context, io.weave.client.R.string.network_settings_unavailable,
        android.widget.Toast.LENGTH_SHORT).show()
}

internal fun networkUnavailable(state: DashboardState): Boolean =
    (state.connectionState == ConnectionState.CONNECTED || state.connectionState == ConnectionState.CONNECTING) &&
        (state.networkPathStatus == NetworkPathStatus.WAITING_NETWORK ||
            state.connectionState == ConnectionState.CONNECTED && state.exitSignal == ExitSignal.NETWORK_DOWN)

/** The tunnel is up, but its node does not answer. Direct mode uses no node. */
internal fun exitUnreachable(state: DashboardState, check: LinkCheck?): Boolean =
    state.connectionState == ConnectionState.CONNECTED && state.routingMode != RoutingMode.DIRECT &&
        !networkUnavailable(state) && state.networkPathStatus != NetworkPathStatus.RECOVERING &&
        (check?.failed == true || state.exitSignal == ExitSignal.SILENT)

/** The page's stroke. A tap measures the path; the reading below shows the answer. */
@Composable
private fun LinkLine(
    stage: WeaveStage,
    path: io.weave.client.domain.NetworkPathStatus,
    check: LinkCheck?,
    unreachable: Boolean,
    offline: Boolean,
    fallback: Boolean,
    traffic: () -> Long,
    onCheck: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val verified = path == io.weave.client.domain.NetworkPathStatus.VERIFIED
    val failed = check?.failed == true
    val connected = stage == WeaveStage.WOVEN
    val haptics = LocalHapticFeedback.current
    val wasChecking = remember { booleanArrayOf(false) }
    LaunchedEffect(check) {
        if (wasChecking[0] && check != null && !check.running) {
            haptics.performHapticFeedback(if (failed) HapticFeedbackType.Reject else HapticFeedbackType.Confirm)
        }
        wasChecking[0] = check?.running == true
    }
    val spoken = localizedContentDescription(
        when {
            offline -> HeroHeadline.OFFLINE.source
            unreachable -> HeroHeadline.UNREACHABLE.source
            failed -> HeroDetail.CHECK_EXIT.source
            verified -> HeroDetail.EXIT_VERIFIED.source
            else -> HeroDetail.REACHABILITY_UNCHECKED.source
        },
    )
    val repair = offline || unreachable
    val action = if (fallback && unreachable) androidx.compose.ui.res.stringResource(io.weave.client.R.string.node_switch)
    else localizedContentDescription(when {
        offline -> "打开网络设置"
        unreachable -> "换节点"
        else -> "重新检测"
    })
    val interactive = if (!connected && !offline) Modifier else Modifier
        .clickable(
            interactionSource = remember { MutableInteractionSource() }, indication = null,
            enabled = repair || check?.running != true, role = Role.Button, onClickLabel = action,
            onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.ContextClick)
                onCheck()
            },
        )
        .semantics {
            contentDescription = spoken
            liveRegion = LiveRegionMode.Polite
        }
    Box(modifier.testTag("home-link").then(interactive)) {
        WeaveStrands(stage, Modifier.fillMaxSize(), traffic = traffic, severed = unreachable, offline = offline)
        if (repair) {
            val scheme = MaterialTheme.colorScheme
            val painted = LocalMonetPainting.current != null
            val backing = if (painted) Modifier.background(scheme.surface, RoundedCornerShape(50))
                .padding(horizontal = 12.dp, vertical = 4.dp) else Modifier
            Text(
                action, modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 14.dp)
                    .then(backing).clearAndSetSemantics {},
                color = if (painted) scheme.onSurface else scheme.primary,
                style = MaterialTheme.typography.labelLarge, translate = false,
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
    minimum: androidx.compose.ui.unit.Dp,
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
            .coerceIn(minimum.roundToPx(), WeaveUiTokens.weaveMaxHeight.roundToPx())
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
private fun ConnectionHaptics(connection: ConnectionState, retained: Boolean) {
    val haptics = LocalHapticFeedback.current
    var previous by remember { mutableStateOf(connection) }
    LaunchedEffect(connection) {
        if (previous == ConnectionState.CONNECTING) {
            when (connection) {
                ConnectionState.CONNECTED -> haptics.performHapticFeedback(
                    if (retained) HapticFeedbackType.Reject else HapticFeedbackType.Confirm,
                )
                ConnectionState.ERROR -> haptics.performHapticFeedback(HapticFeedbackType.Reject)
                else -> Unit
            }
        }
        previous = connection
    }
}

@Composable
private fun HomeHeader(onMoreClick: () -> Unit, compactTraffic: SessionTraffic?) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 24.dp, end = WeaveUiTokens.screenHorizontal - WeaveUiTokens.headerActionSlack),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (LocalDensity.current.fontScale <= 1.5f) {
            Icon(painterResource(R.drawable.ic_weave_mark), contentDescription = null,
                tint = LocalMonetPainting.current?.ink ?: androidx.compose.material3.LocalContentColor.current)
            Spacer(Modifier.width(7.dp))
        }
        Text(
            "Weave",
            color = LocalMonetPainting.current?.ink ?: Color.Unspecified,
            fontSize = 21.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.6).sp,
            translate = false,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        if (compactTraffic != null) {
            TrafficButton(compactTraffic, WeaveUiTokens.minTouchTarget, Modifier.padding(end = 8.dp))
        }
        HeaderActionButton(
            icon = Icons.Rounded.MoreHoriz,
            contentDescription = localizedContentDescription("连接操作"),
            onClick = onMoreClick,
        )
    }
}

private val QuietDetails = setOf(HeroDetail.READY, HeroDetail.REACHABILITY_UNCHECKED, HeroDetail.EXIT_VERIFIED)

/**
 * The status block: one eyebrow with the state's mark, the headline and the exit in use.
 *
 * Its size must not depend on the connection state. The eyebrow and headline measure every
 * possible string and take the largest (see [StableTextSlot]); the exit summary reserves a
 * second line at larger font scales. Its height depends only on language, width and font scale.
 * Failure guidance and recovery live in [ConnectionIssueNotice], below the metrics.
 *
 * The mark beside the eyebrow is the only element that can read as proof, so it becomes a check
 * solely for an exit the app has verified; see [HeroGlyph].
 */
@Composable
internal fun StatusBlock(
    state: DashboardState,
    exit: DashboardState,
    fixedName: String? = null,
    trafficDiameter: androidx.compose.ui.unit.Dp = 0.dp,
    linkFailed: Boolean = false,
    unreachable: Boolean = false,
    offline: Boolean = false,
) {
    if (state.connectionState == ConnectionState.CONNECTING) {
        val session by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
        if (session.trustedPause) {
            Column(Modifier.padding(horizontal = 24.dp).fillMaxWidth().testTag("home-hero")
                .semantics { liveRegion = LiveRegionMode.Polite }) {
                MaterialText(androidx.compose.ui.res.stringResource(io.weave.client.R.string.auto_paused),
                    color = LocalMonetPainting.current?.ink ?: Color.Unspecified, style = MaterialTheme.typography.headlineMedium)
            }
            return
        }
    }
    val model = heroModel(state)
    val hero = if (offline) model.copy(
        headline = HeroHeadline.OFFLINE, detail = HeroDetail.WAITING_NETWORK,
        tone = WeaveStatusTone.CAUTION, glyph = HeroGlyph.WARNING,
    ) else if ((linkFailed || unreachable) && state.connectionState == ConnectionState.CONNECTED) model.copy(
        headline = if (unreachable) HeroHeadline.UNREACHABLE else model.headline,
        detail = HeroDetail.CHECK_EXIT, tone = WeaveStatusTone.CRITICAL, glyph = HeroGlyph.WARNING,
    ) else model
    // The headline and the line below already say these; the eyebrow speaks up only for the rest.
    val quiet = offline || hero.detail in QuietDetails
    val eyebrow by animateFloatAsState(if (quiet) 0f else 1f, tween(300), label = "eyebrow")
    val artInk = LocalMonetPainting.current?.ink
    val onSurface = artInk ?: MaterialTheme.colorScheme.onSurface
    val muted = artInk ?: MaterialTheme.colorScheme.onSurfaceVariant
    val critical = artInk ?: MaterialTheme.colorScheme.error
    val detailVariants = remember(critical, muted) {
        HeroDetail.entries.map { Triple(it, if (it in QuietDetails) "" else it.source, if (it.tone == WeaveStatusTone.CRITICAL) critical else muted) }
    }
    val headlineVariants = remember(onSurface) {
        HeroHeadline.entries.map { Triple(it, it.source, onSurface) }
    }
    val density = LocalDensity.current
    val fontScale = density.fontScale
    // Display type is already large; past 1.3x it grows more slowly so long translations still fit.
    // In a very short window (split screen, small phones) the usual size would push the line below it under the dock.
    val shortWindow = androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp < 520
    val headline = (if (shortWindow) MaterialTheme.typography.displaySmall else MaterialTheme.typography.displayMedium)
        .copy(fontWeight = FontWeight.Medium).let { style ->
        if (fontScale <= 1.3f) style else style.copy(
            fontSize = style.fontSize * (1.3f / fontScale + (1f - 1.3f / fontScale) * 0.45f),
            lineHeight = style.lineHeight * (1.3f / fontScale + (1f - 1.3f / fontScale) * 0.45f),
        )
    }
    Column(
        modifier = Modifier
            .padding(horizontal = 24.dp)
            .fillMaxWidth()
            .testTag("home-hero"),
    ) {
        // Only the state itself is announced; the clock below would speak every second.
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
        Row(
            Modifier.graphicsLayer { alpha = eyebrow }.then(if (quiet) Modifier.clearAndSetSemantics {} else Modifier),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            StatusMark(glyph = hero.glyph, tone = hero.tone)
            Spacer(Modifier.width(8.dp))
            StableTextSlot(
                active = hero.detail,
                variants = detailVariants,
                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium),
                maxLines = 1,
            )
        }
        Spacer(Modifier.height(10.dp))
        StableTextSlot(
            active = hero.headline,
            variants = headlineVariants,
            style = headline,
            maxLines = 2,
            oneLineAbove = 30.sp,
        )
        }
        Spacer(Modifier.height(10.dp))
        val exitLines = if (fontScale >= 1.6f) 2 else 1
        val exitStyle = MaterialTheme.typography.bodyLarge.merge(TabularNumbers)
        // Leave room for the first and last baseline padding of fallback fonts in a wrapped name.
        val exitModifier = if (exitLines == 2) {
            Modifier.height(with(density) {
                exitStyle.lineHeight.toDp() * exitLines + exitStyle.fontSize.toDp() / 2
            })
        } else {
            Modifier
        }
        val summaryModifier = if (trafficDiameter > 0.dp) exitModifier.padding(end = trafficDiameter + 8.dp) else exitModifier
        // While connected the capsule already names the exit and mode, so this line tells the time.
        if (exit.connectionState == ConnectionState.CONNECTED && exit.connectedSince > 0 && exit.retainedConfiguration == null) {
            SessionClock(exit.connectedSince, exitStyle, muted, summaryModifier)
        } else MaterialText(
            // The capsule names the exit and the mode; only a configuration that differs from it is said here.
            text = if (exit.connectionState == ConnectionState.CONNECTED && exit.retainedConfiguration != null) {
                exitSummary(exit, fixedName, rememberAppOwnedCopy())
            } else "",
            modifier = summaryModifier,
            color = muted,
            style = exitStyle,
            maxLines = exitLines,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun SessionClock(since: Long, style: TextStyle, color: Color, modifier: Modifier) {
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val seconds by androidx.compose.runtime.produceState((System.currentTimeMillis() - since) / 1000, since, owner) {
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            while (true) {
                val elapsed = System.currentTimeMillis() - since
                value = elapsed / 1000
                kotlinx.coroutines.delay(1000 - Math.floorMod(elapsed, 1000L))
            }
        }
    }
    RollingText(
        android.text.format.DateUtils.formatElapsedTime(seconds.coerceAtLeast(0)), style = style, color = color,
        modifier = modifier.testTag("home-session-clock"), measuredValue = seconds.coerceAtLeast(0),
    )
}

/** The exit and the routing mode in one summary. */
internal fun exitSummary(state: DashboardState, fixedName: String?, copy: (String) -> String): String {
    // Saved exit names can refer to a different subscription from the one still installed.
    if (state.connectionState == ConnectionState.CONNECTED) {
        state.retainedConfiguration?.let { return "${copy(it.mode.label)} · ${copy("原配置")}" }
    }
    val mode = copy(state.routingMode.label)
    val node = state.activeNode?.takeIf { state.connectionState == ConnectionState.CONNECTED }
    val name = when (exitReadiness(state)) {
        ExitReadiness.MISSING -> node?.let { NodeDisplayName.core(it.name) }
            ?: if (state.hasUsableSubscription == false) return mode else copy("自动选择")
        ExitReadiness.NOT_USED -> return mode
        else -> fixedName ?: node?.let { NodeDisplayName.core(it.name) }
            ?: state.defaultRouteTarget?.exitLabel(copy)
            ?: copy("自动选择")
    }
    return "$name · $mode"
}

/**
 * The small mark before the eyebrow: a dot in the state's tone, a check for a verified exit and a
 * warning for a failure. It swaps inside a fixed 14dp box, so it never resizes the block.
 */
@Composable
private fun StatusMark(glyph: HeroGlyph, tone: WeaveStatusTone) {
    val painting = LocalMonetPainting.current
    val artInk = painting?.ink
    val color by animateColorAsState(artInk ?: weaveToneColor(tone), WeaveMotion.standard(), label = "status-mark")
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
                        val tick = when {
                            painting == null -> MaterialTheme.colorScheme.onSecondary
                            painting.dark || painting.darkIcons -> MaterialTheme.colorScheme.surface
                            else -> painting.art.accentInk
                        }
                        Icon(Icons.Rounded.Check, null, tint = tick, modifier = Modifier.size(10.dp))
                    }
                    HeroGlyph.WARNING -> Icon(Icons.Rounded.Warning, null, tint = color, modifier = Modifier.size(14.dp))
                    else -> Box(
                        Modifier.size(14.dp).drawBehind {
                            drawCircle(color.copy(alpha = 0.12f))
                            drawCircle(color, radius = 3.5.dp.toPx())
                        },
                    )
                }
            }
        }
    }
}

/** A reading that does not exist yet keeps its place and fades in when it arrives. */
@Composable
private fun Modifier.metricPresence(value: String): Modifier {
    val known = value != "—"
    val shown by animateFloatAsState(if (known) 1f else 0f, tween(400), label = "metric")
    return graphicsLayer { alpha = shown }.then(if (known) Modifier else Modifier.clearAndSetSemantics {})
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
    fun measured(index: Int): Long? = when (index) {
        0 -> download.takeIf { connected }
        1 -> upload.takeIf { connected }
        else -> latencyMs?.takeIf { connected && it in 1..10_000 }?.toLong()
    }
    val labelStyle = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Normal)
    val large = MaterialTheme.typography.headlineLarge.merge(TabularNumbers)
    val compact = large.copy(fontSize = 21.sp, lineHeight = 24.sp)
    // Before giving up the three columns, try a smaller reading; a phone-width screen keeps the row.
    val narrow = large.copy(fontSize = 15.sp, lineHeight = 20.sp)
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
    val compactWidth = remember(measurer, compact, samples, density) {
        lazy(LazyThreadSafetyMode.NONE) { widest(samples, compact) }
    }
    val narrowWidth = remember(measurer, narrow, samples, density) {
        lazy(LazyThreadSafetyMode.NONE) { widest(samples, narrow) }
    }
    val painted = LocalMonetPainting.current != null
    val labelColor = if (painted) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant
    val metrics = if (!painted) {
        Modifier.padding(horizontal = WeaveUiTokens.sectionLabelHorizontal)
    } else {
        Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal)
            .background(MaterialTheme.colorScheme.surface, RoundedCornerShape(WeaveUiTokens.panelRadius))
            .padding(horizontal = 12.dp, vertical = 10.dp)
    }
    androidx.compose.foundation.layout.BoxWithConstraints(Modifier.fillMaxWidth().then(metrics)) {
        val gap = 8.dp
        val dividerWidth = 0.5.dp
        // The delay is known only after a tap on the line; until then the two rates share the row.
        val cells = if (values[2] == "—") 2 else 3
        // Weighted cells can differ by a pixel; keep a small inset for actual font shaping.
        val cellWidth = with(density) { ((maxWidth - gap * 4 - dividerWidth * 2) / 3 - 2.dp).toPx().toInt() }
        // Shaping the samples is slow, so a smaller size is measured only when the next larger one is too wide.
        val horizontal = cellWidth >= labelWidth &&
            (cellWidth >= largeWidth || cellWidth >= compactWidth.value || cellWidth >= narrowWidth.value)
        val useLarge = if (horizontal) cellWidth >= largeWidth else
            packaged == null || with(density) { maxWidth.toPx() } >= largeWidth
        val valueStyle = when {
            useLarge -> large
            !horizontal || cellWidth >= compactWidth.value -> compact
            else -> narrow
        }
        val divider = MaterialTheme.colorScheme.hairline
        if (horizontal) Column(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                labels.take(cells).forEachIndexed { index, label ->
                    if (index > 0) Box(Modifier.padding(horizontal = gap).width(dividerWidth).fillMaxHeight().padding(vertical = 6.dp).background(divider))
                    Column(Modifier.weight(1f).metricPresence(values[index]).semantics(mergeDescendants = true) {}) {
                        Text(label, style = labelStyle, color = labelColor, translate = false)
                        Spacer(Modifier.height(6.dp))
                        // The entire reading fits this cell. Otherwise all metrics use the
                        // full-width stack, without a live wrap changing the dock geometry.
                        Box(Modifier.fillMaxWidth()) { RollingText(values[index], style = valueStyle, measuredValue = measured(index)) }
                    }
                }
            }
            Box(Modifier.fillMaxWidth().padding(top = 6.dp).height(14.dp)) {
                if (history.size >= 2) Sparkline(history, Modifier.fillMaxSize(), MaterialTheme.colorScheme.secondary)
            }
        } else {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                labels.forEachIndexed { index, label ->
                    if (index > 0) Box(Modifier.fillMaxWidth().height(dividerWidth).background(divider))
                    Column(Modifier.fillMaxWidth().metricPresence(values[index]).semantics(mergeDescendants = true) {}) {
                        Text(label, style = labelStyle, color = labelColor, translate = false)
                        Box(Modifier.fillMaxWidth()) { RollingText(values[index], style = valueStyle, softWrap = true, measuredValue = measured(index)) }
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
 * The connection capsule pinned above the navigation dock: the exit (tap to change it), the routing
 * mode dial and the single primary action. The action keeps one circular footprint for every
 * state; only its glyph and colour change.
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
) {
    val scheme = MaterialTheme.colorScheme
    val fontScale = LocalDensity.current.fontScale
    val modeAction: @Composable () -> Unit = { ModeChip(selected = state.routingMode, onModeSelected = onModeSelected) }
    val primaryAction: @Composable () -> Unit = {
        val model = heroModel(state)
        val paused = state.connectionState == ConnectionState.CONNECTING &&
            VpnRuntimeState.snapshot.collectAsStateWithLifecycle().value.trustedPause
        PrimaryAction(
            if (paused) model.copy(action = HeroAction.CONNECT, actionLabel = "连接", actionEnabled = true,
                actionEmphasized = true) else model,
            onConnect, onChooseExit, onImport,
            connected = state.connectionState == ConnectionState.CONNECTED,
        )
    }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier.fillMaxWidth()) {
        // Reserve the two discs, mode icon and padding; scale only the text budget.
        val stacked = maxWidth < 184.dp + 134.dp * fontScale
        val shape = if (stacked) RoundedCornerShape(WeaveUiTokens.panelRadius) else RoundedCornerShape(50)
        val painted = LocalMonetPainting.current != null
        val shadow = if (scheme.background.luminance() < 0.35f) Color.Black else scheme.primary
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    if (painted) 0.dp else 5.dp, shape, clip = false,
                    ambientColor = shadow.copy(alpha = 0.22f), spotColor = shadow.copy(alpha = 0.36f),
                )
                .heightIn(min = WeaveUiTokens.capsuleHeight)
                .testTag("home-capsule"),
            shape = shape,
            color = scheme.surface,
            border = if (painted) null else androidx.compose.foundation.BorderStroke(
                WeaveUiTokens.panelBorderWidth, weaveRimBrush(),
            ),
        ) {
            val padding = Modifier.padding(8.dp)
            if (stacked) {
                Column(padding, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    ExitSummary(exit, fixedName, onClick = onChooseExit, modifier = Modifier.fillMaxWidth())
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        modeAction()
                        primaryAction()
                    }
                }
            } else {
                Row(padding, verticalAlignment = Alignment.CenterVertically) {
                    ExitSummary(exit, fixedName, onClick = onChooseExit, modifier = Modifier.weight(1f))
                    modeAction()
                    Spacer(Modifier.width(6.dp))
                    primaryAction()
                }
            }
        }
    }
}

@Composable
private fun ExitSummary(state: DashboardState, fixedName: String?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val copy = rememberAppOwnedCopy()
    val scheme = MaterialTheme.colorScheme
    val readiness = exitReadiness(state)
    val connected = state.connectionState == ConnectionState.CONNECTED
    val target = state.defaultRouteTarget
    val node = state.activeNode?.takeIf { connected }
    // Without a choice the runtime uses the first subscription, which works: that is automatic, not a fault.
    val empty = readiness == ExitReadiness.MISSING && state.hasUsableSubscription == false
    val needsChoice = readiness == ExitReadiness.INVALID
    val title = when {
        empty -> copy("选择出口")
        readiness == ExitReadiness.NOT_USED -> copy(RoutingMode.DIRECT.label)
        fixedName != null -> fixedName
        node != null -> NodeDisplayName.core(node.name)
        else -> target?.exitLabel(copy) ?: copy("自动选择")
    }
    // Facts only: how the exit was chosen and its protocol. The readings above show the latency.
    val meta = when (readiness) {
        ExitReadiness.MISSING -> if (node == null) "" else
            listOfNotNull(copy("自动选择"), node.protocol.takeIf { it.isNotBlank() }).joinToString(" · ")
        ExitReadiness.INVALID -> copy(HeroDetail.EXIT_INVALID.source)
        ExitReadiness.NOT_USED -> copy("直连模式下不使用出口")
        ExitReadiness.READY -> listOfNotNull(
            target?.let { selected ->
                routeKindLabel(selected.kind).takeUnless { it == selected.label && node == null }
            }?.let(copy),
            node?.protocol?.takeIf { it.isNotBlank() },
        ).joinToString(" · ")
    }
    val painting = LocalMonetPainting.current
    val disc = when {
        needsChoice -> weaveToneContainer(WeaveStatusTone.CAUTION)
        painting?.dark == true -> Graphite.raised
        else -> scheme.primaryContainer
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
                .background(disc),
            contentAlignment = Alignment.Center,
        ) {
            when {
                needsChoice -> Icon(Icons.Rounded.Warning, null, tint = weaveToneColor(WeaveStatusTone.CAUTION), modifier = Modifier.size(20.dp))
                monogram != null -> Text(
                    monogram,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.6.sp,
                    color = if (painting != null && !painting.dark) painting.art.accentInk else scheme.onPrimaryContainer,
                    translate = false,
                    modifier = Modifier.clearAndSetSemantics {},
                )
                else -> Icon(Icons.Rounded.Route, null, tint = scheme.onPrimaryContainer, modifier = Modifier.size(20.dp))
            }
        }
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            if (empty) {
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
            if (meta.isNotBlank()) {
                androidx.compose.material3.Text(
                    meta,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = if (painting != null) scheme.onSurface else scheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(2.dp))
    }
}

private const val PRIMARY_ACTION_DEBOUNCE_MS = 600L

@Composable
private fun PrimaryAction(
    hero: HeroModel,
    onConnect: () -> Unit,
    onChooseExit: () -> Unit,
    onImport: () -> Unit,
    connected: Boolean = false,
) {
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val actionDescription = localizedContentDescription(hero.actionLabel)
    val painted = LocalMonetPainting.current != null
    val interaction = remember { MutableInteractionSource() }
    // A quick double tap must not connect and immediately disconnect again.
    // The lock runs on the composition's clock, so it is also deterministic under test clocks.
    var toggleLocked by remember { mutableStateOf(false) }
    val toggleScope = rememberCoroutineScope()
    // Connected, the disc is the palette's ink like the stroke above it; the live colour stays
    // reserved for the glint and the status dot.
    val container by animateColorAsState(
        when {
            painted && (connected || hero.actionEmphasized) -> scheme.onSurface
            connected -> scheme.primary
            hero.actionEmphasized -> scheme.primary
            else -> scheme.primaryContainer
        },
        WeaveMotion.standard(), label = "primary-action-container",
    )
    val content by animateColorAsState(
        when {
            painted && (connected || hero.actionEmphasized) -> scheme.surface
            connected -> scheme.onPrimary
            hero.actionEmphasized -> scheme.onPrimary
            else -> scheme.onPrimaryContainer
        },
        WeaveMotion.standard(), label = "primary-action-content",
    )
    Box(
        modifier = Modifier
            .testTag("home-primary-action")
            .size(WeaveUiTokens.capsuleButton)
            .primaryActionLight(connecting = hero.action == HeroAction.IN_PROGRESS, connected = connected)
            .pressScale(interaction, pressedScale = 0.92f)
            .clip(CircleShape)
            .background(if (hero.actionEnabled) container else container.copy(alpha = 0.55f))
            // A cached top highlight makes the button read as a lit, tactile disc.
            .drawWithCache {
                if (painted) return@drawWithCache onDrawBehind {}
                val sheen = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.18f),
                    0.55f to Color.White.copy(alpha = 0f),
                )
                val ring = Stroke(0.75.dp.toPx())
                onDrawBehind {
                    drawRect(sheen)
                    drawCircle(Color.White.copy(alpha = 0.16f), (size.minDimension - ring.width) / 2f, style = ring)
                }
            }
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current,
                enabled = hero.actionEnabled,
                onClickLabel = actionDescription,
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
            // Keep one accessible action node while the decorative glyph animates.
            .clearAndSetSemantics { contentDescription = actionDescription },
        contentAlignment = Alignment.Center,
    ) {
        AnimatedContent(
            targetState = hero.action,
            transitionSpec = { WeaveMotion.statusEnter togetherWith WeaveMotion.statusExit },
            label = "primary-action-glyph",
        ) { action ->
            if (action == HeroAction.IN_PROGRESS) {
                // The orbiting arc around the disc carries the progress; the glyph rests dimmed.
                Icon(
                    Icons.Rounded.PowerSettingsNew,
                    contentDescription = null,
                    tint = content.copy(alpha = 0.55f),
                    modifier = Modifier.size(WeaveUiTokens.iconSize),
                )
            } else {
                Icon(
                    imageVector = when (action) {
                        HeroAction.CHOOSE_EXIT -> Icons.Rounded.Route
                        HeroAction.IMPORT -> Icons.Rounded.Add
                        HeroAction.RETRY -> Icons.Rounded.RestartAlt
                        else -> Icons.Rounded.PowerSettingsNew
                    },
                    contentDescription = null,
                    tint = content,
                    modifier = Modifier.size(WeaveUiTokens.iconSize),
                )
            }
        }
    }
}

/**
 * A text slot whose footprint does not depend on which candidate is active.
 *
 * Every variant is laid out in the same box, so the slot is as large as its largest variant at
 * the current width, language and font scale; only the active one is visible and exposed to
 * accessibility. Switching states crossfades in place instead of resizing the container.
 */
@Composable
private fun <T> StableTextSlot(
    active: T,
    variants: List<Triple<T, String, Color>>,
    style: TextStyle,
    modifier: Modifier = Modifier,
    fontWeight: FontWeight? = null,
    maxLines: Int = 2,
    /** Shrink the text down to this size when that keeps every variant on one line. */
    oneLineAbove: androidx.compose.ui.unit.TextUnit = androidx.compose.ui.unit.TextUnit.Unspecified,
) {
    val labels = remember(variants) { variants.map { it.second } }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val whole = if (oneLineAbove.isSpecified) fitOneLine(labels, style, oneLineAbove, constraints.maxWidth) else null
        val fitted = if (whole == null) fitLongestWord(labels, style, fontWeight, constraints.maxWidth) else null
        variants.forEachIndexed { index, (key, text, color) ->
            val isActive = key == active
            val alpha by animateFloatAsState(
                targetValue = if (isActive) 1f else 0f,
                animationSpec = if (isActive) tween(420, delayMillis = 60, easing = FastOutSlowInEasing) else tween(240),
                label = "stable-slot-alpha",
            )
            Text(
                text = text,
                color = color,
                style = whole?.get(index) ?: fitted ?: style,
                fontWeight = fontWeight,
                maxLines = if (whole != null) 1 else maxLines,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .graphicsLayer {
                        this.alpha = alpha
                        // The new state rises in from a soft blur; the old one drifts up and dissolves.
                        val away = 1f - alpha
                        translationY = away * (if (isActive) 10.dp else (-8).dp).toPx()
                        renderEffect = if (android.os.Build.VERSION.SDK_INT >= 31 && away > 0.01f && away < 0.99f) {
                            androidx.compose.ui.graphics.BlurEffect(away * 18f, away * 18f, androidx.compose.ui.graphics.TileMode.Decal)
                        } else {
                            null
                        }
                    }
                    // Hidden variants only reserve space; they must not be read or matched.
                    .then(if (isActive) Modifier else Modifier.clearAndSetSemantics { }),
            )
        }
    }
}

/**
 * [style] for each of [texts] so that every one stays on one line. They share one size; only the
 * longest, usually a failure spelled out, may be smaller than the rest. Null when that would take
 * the shared size below [smallest].
 */
@Composable
private fun fitOneLine(
    texts: List<String>, style: TextStyle, smallest: androidx.compose.ui.unit.TextUnit, maxWidth: Int,
): List<TextStyle>? {
    val language = LocalWeaveLanguage.current
    val staged = LocalStagedWeaveLocale.current
    val released = LocalReleasedAppCopy.current
    val measurer = androidx.compose.ui.text.rememberTextMeasurer()
    val widths = remember(texts, style, language, staged, released, measurer) {
        texts.map { measurer.measure(resolveAppOwnedCopy(it, language, staged, released), style, softWrap = false).size.width }
    }
    return remember(style, widths, maxWidth, smallest) {
        fun scale(width: Int) = if (width <= maxWidth) 1f else maxWidth.toFloat() / width * 0.98f
        val longest = widths.indices.maxBy { widths[it] }
        val shared = scale(widths.filterIndexed { index, _ -> index != longest }.max())
        val least = scale(widths[longest])
        if (style.fontSize.value * shared < smallest.value || style.fontSize.value * least < smallest.value * 0.6f) null
        else widths.indices.map { index ->
            val factor = if (index == longest && least < shared) least else shared
            // The slot is as tall as its largest line; a smaller one stands on the same bottom edge.
            if (factor == 1f) style else style.copy(fontSize = style.fontSize * factor, lineHeight = style.lineHeight * factor)
        }
    }
}

/**
 * Shrinks [style] just enough that the longest word of any variant fits on one line, so a long
 * word such as "Disconnected" never breaks mid-word. Scripts that wrap between any two characters
 * are left alone.
 */
@Composable
private fun fitLongestWord(texts: List<String>, style: TextStyle, fontWeight: FontWeight?, maxWidth: Int): TextStyle {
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
    val retained = issue.kind == HeroIssueKind.CONFIGURATION_RETAINED
    WeaveNotice(
        icon = Icons.Rounded.Warning,
        title = if (retained) "新配置未生效" else null,
        message = issue.message,
        tone = if (retained) WeaveStatusTone.CAUTION else WeaveStatusTone.CRITICAL,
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

@Composable
private fun PrivacyCheckEntry(onClick: () -> Unit) {
    val rtl = LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    LiquidGlassPanel(
        modifier = Modifier
            .padding(horizontal = WeaveUiTokens.screenHorizontal)
            .fillMaxWidth(),
        shape = RoundedCornerShape(WeaveUiTokens.panelRadius),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier
                .heightIn(min = WeaveUiTokens.rowMinHeight)
                .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = WeaveUiTokens.rowVertical),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeaveRowIcon(WeaveIcons.Shield)
            Spacer(Modifier.width(WeaveUiTokens.rowIconGap))
            Column(modifier = Modifier.weight(1f)) {
                Text("网络与隐私检测", style = MaterialTheme.typography.titleSmall)
            }
            Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(WeaveUiTokens.iconSize).graphicsLayer { scaleX = if (rtl) -1f else 1f },
            )
        }
    }
}

