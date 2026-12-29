package io.weave.client.ui

import io.weave.client.core.vpn.isCurrentTun
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text as MaterialText
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.rememberTextMeasurer
import io.weave.client.R
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.TextUnit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import io.weave.client.apps.InstalledApp
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NavigationItem
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.SkippedNodeNotice
import io.weave.client.domain.StartupCheck
import io.weave.client.ui.LocalWeaveLanguage
import io.weave.client.routing.LocalRuleAction
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

internal enum class Destination(
    val item: NavigationItem,
    val icon: ImageVector,
) {
    HOME(NavigationItem.HOME, strokeIcon("home",
        "M3.5 10.5Q3.5 9.3 4.4 8.6L10.6 3.5Q12 2.4 13.4 3.5L19.6 8.6Q20.5 9.3 20.5 10.5V18Q20.5 21 17.5 21H6.5Q3.5 21 3.5 18Z",
        "M9 17.2H15",
    )),
    ROUTES(NavigationItem.ROUTES, strokeIcon("routes",
        "M5.5 6.8v7.7Q5.5 18 9 18h6.8M5.5 11.8c6.5 0 5.7-6.3 10.3-6.3",
        "M3 5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M15.8 5.5a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M15.8 18a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0",
    )),
    SUBSCRIPTIONS(NavigationItem.SUBSCRIPTIONS, strokeIcon("subscriptions",
        "M12 2.8 22 8 12 13.2 2 8Z", "M2 12.3l10 5.2 10-5.2M2 16.6l10 5.2 10-5.2",
    )),
    SETTINGS(NavigationItem.SETTINGS, strokeIcon("settings",
        "M2.5 7h3.6m5 0h10.4M2.5 17h10.4m5 0h3.6",
        "M6.1 7a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0M12.9 17a2.5 2.5 0 1 0 5 0a2.5 2.5 0 1 0-5 0",
    )),
    ;

    val label: String get() = item.label

    companion object {
        fun from(item: NavigationItem): Destination = entries.first { it.item == item }
    }
}

/** Track the finger across equal-width tabs. Leave taps and vertical drags to the children. */
@Composable
internal fun Modifier.scrubTabs(
    count: Int,
    selected: Int,
    padding: androidx.compose.ui.unit.Dp,
    spacing: androidx.compose.ui.unit.Dp,
    onScrub: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
    /** Width of the selected tab when it is wider than the rest. */
    openWidth: androidx.compose.ui.unit.Dp? = null,
): Modifier {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val currentIndex by rememberUpdatedState(selected)
    val scrubTo by rememberUpdatedState(onScrub)
    val scrubEnd by rememberUpdatedState(onScrubEnd)
    // The width follows the open tab's name, which changes during a drag; as a key it would end the drag.
    val openTab by rememberUpdatedState(openWidth)
    return pointerInput(count, rtl, padding, spacing) {
        if (count == 0) return@pointerInput
        val pad = padding.toPx()
        val gap = spacing.toPx()
        val slop = viewConfiguration.touchSlop
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            val origin = currentIndex.toFloat()
            val openAtDown = openTab
            val item = (size.width - pad * 2 - gap * (count - 1)) / count
            fun slot(physicalX: Float): Float {
                val x = if (rtl) size.width - physicalX else physicalX
                if (openAtDown != null && count > 1) {
                    // Tab centres as they were when the finger came down. Wherever the finger goes,
                    // the tab that opens there is under it.
                    val open = openAtDown.toPx()
                    val closed = (size.width - open) / (count - 1)
                    fun center(index: Int) = when {
                        index < origin -> (index + 0.5f) * closed
                        index > origin -> open + (index - 0.5f) * closed
                        else -> index * closed + open / 2f
                    }
                    val after = (0 until count).firstOrNull { center(it) >= x } ?: return count - 1f
                    if (after == 0) return 0f
                    return after - (center(after) - x) / (center(after) - center(after - 1))
                }
                return ((x - pad - item / 2f) / (item + gap)).coerceIn(0f, (count - 1).toFloat())
            }
            var locked = false
            var committed: Float? = null
            var last = origin
            try {
                while (true) {
                    val change = awaitPointerEvent().changes.singleOrNull() ?: break
                    if (change.id != down.id || change.isConsumed) break
                    if (change.changedToUp()) {
                        if (locked) {
                            committed = slot(change.position.x)
                            change.consume()
                        }
                        break
                    }
                    val delta = change.position - down.position
                    if (!locked) {
                        if (kotlin.math.abs(delta.x) > slop && kotlin.math.abs(delta.x) >= kotlin.math.abs(delta.y)) {
                            locked = true
                        } else if (kotlin.math.abs(delta.y) > slop) {
                            break
                        } else {
                            continue
                        }
                    }
                    change.consume()
                    val position = slot(change.position.x)
                    if (kotlin.math.round(position) != kotlin.math.round(last)) {
                        haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
                    }
                    last = position
                    scrubTo(position)
                }
            } finally {
                if (locked) scrubEnd(committed ?: origin)
            }
        }
    }
}

@Composable
internal fun WeaveNavigationDock(
    destinations: List<Destination>,
    selected: Destination,
    highlighted: Int,
    indicatorPosition: () -> Float,
    onSelect: (Destination) -> Unit,
    onScrub: (Float) -> Unit,
    onScrubEnd: (Float) -> Unit,
) = Box(
    Modifier
        .fillMaxWidth()
        .then(if (LocalMonetPainting.current == null) Modifier.dockFade(MaterialTheme.colorScheme.background) else Modifier)
        .wrapContentWidth(Alignment.CenterHorizontally)
        .widthIn(max = WeaveUiTokens.dockMaxWidth)
        .fillMaxWidth(),
) {
    if (destinations.isEmpty()) return@Box
    val labels = destinations.map { localizedContentDescription(it.label) }
    val labelStyle = MaterialTheme.typography.labelMedium
    val measurer = rememberTextMeasurer()
    val margin = if (LocalDensity.current.fontScale >= 1.3f) 8.dp else DockHorizontalMargin
    val scheme = MaterialTheme.colorScheme
    val dark = scheme.background.luminance() < 0.35f
    // Dark: the pill is one flat tone, like the cards.
    val graphite = isGraphite()
    val artwork = LocalMonetPainting.current
    val painting = artwork != null
    val indicatorFill = when {
        graphite -> Graphite.raised
        painting -> scheme.primaryContainer
        else -> scheme.primaryContainer.copy(alpha = 0.92f)
    }
    val indicatorTop = if (graphite || painting) {
        indicatorFill
    } else {
        androidx.compose.ui.graphics.lerp(scheme.primaryContainer, if (dark) scheme.primary else scheme.surface, if (dark) 0.14f else 0.5f)
    }
    val indicatorRimTop = if (graphite || painting) Color.Transparent else Color.White.copy(alpha = if (dark) 0.12f else 0.8f)
    val indicatorRimBottom = if (graphite || painting) Color.Transparent else scheme.primary.copy(alpha = if (dark) 0.2f else 0.14f)
    val indicatorShadow = if (graphite || painting) Color.Transparent else scheme.primary.copy(alpha = 0.08f)
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    var scrub by remember { mutableStateOf<Float?>(null) }
    LiquidGlassPanel(
        modifier = Modifier
            .padding(horizontal = margin)
            .padding(
                bottom = WindowInsets.navigationBars.asPaddingValues()
                    .calculateBottomPadding() + 8.dp,
            )
            .fillMaxWidth(),
        shape = RoundedCornerShape(WeaveUiTokens.navigationRadius),
        elevation = WeaveUiTokens.navigationElevation,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = WeaveUiTokens.navigationHeight)
                .testTag("navigation-dock")
                .selectableGroup()
                .scrubTabs(
                    destinations.size, destinations.indexOf(selected).coerceAtLeast(0), DockPadding, DockGap,
                    onScrub = { scrub = it; onScrub(it) },
                    onScrubEnd = { scrub = null; onScrubEnd(it) },
                )
                // One pill slides under the tabs and follows the page while it is being dragged,
                // stretching slightly between stops. It is read in the draw phase only.
                .drawWithCache {
                    val count = destinations.size
                    val pad = DockPadding.toPx()
                    val gap = DockGap.toPx()
                    val itemWidth = if (count == 0) 0f else (size.width - pad * 2 - gap * (count - 1)) / count
                    val radius = androidx.compose.ui.geometry.CornerRadius((27.dp - DockPadding).toPx())
                    val pillHeight = size.height - pad * 2
                    // The pill's light is the same at every position, so its brushes are built per size only.
                    val fill = Brush.verticalGradient(0f to indicatorTop, 1f to indicatorFill, startY = pad, endY = pad + pillHeight)
                    val rim = Brush.verticalGradient(0f to indicatorRimTop, 0.5f to indicatorRimBottom.copy(alpha = 0f), 1f to indicatorRimBottom, startY = pad, endY = pad + pillHeight)
                    val rimStroke = androidx.compose.ui.graphics.drawscope.Stroke(0.75.dp.toPx())
                    val shadowDrop = 1.5.dp.toPx()
                    onDrawBehind {
                        if (count == 0) return@onDrawBehind
                        val position = (scrub ?: indicatorPosition()).coerceIn(0f, (count - 1).toFloat())
                        val between = position - kotlin.math.floor(position)
                        val stretch = kotlin.math.sin(between * kotlin.math.PI.toFloat()) * gap * 4f
                        val width = itemWidth + stretch
                        var left = pad + position * (itemWidth + gap) - stretch / 2f
                        if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) {
                            left = size.width - left - width
                        }
                        val topLeft = androidx.compose.ui.geometry.Offset(left, pad)
                        val pill = androidx.compose.ui.geometry.Size(width, pillHeight)
                        drawRoundRect(indicatorShadow, topLeft.copy(y = pad + shadowDrop), pill, radius)
                        drawRoundRect(fill, topLeft, pill, radius)
                        drawRoundRect(rim, topLeft, pill, radius, style = rimStroke)
                    }
                }
                .padding(DockPadding),
            horizontalArrangement = Arrangement.spacedBy(DockGap),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            destinations.forEachIndexed { index, item ->
                val active = selected == item
                val lit = highlighted == index
                val interactionSource = remember(item) { MutableInteractionSource() }
                val content by androidx.compose.animation.animateColorAsState(
                    when {
                        painting && !lit -> scheme.onSurface
                        artwork != null && !artwork.dark -> artwork.art.accentInk
                        lit -> scheme.onPrimaryContainer
                        else -> scheme.onSurfaceVariant
                    },
                    animationSpec = androidx.compose.animation.core.tween(WeaveMotion.STANDARD_MS),
                    label = "dock-content",
                )
                val iconScale by androidx.compose.animation.core.animateFloatAsState(
                    if (lit) 1.06f else 1f,
                    animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.5f, stiffness = 520f),
                    label = "dock-icon",
                )
                val iconLift by androidx.compose.animation.core.animateFloatAsState(
                    if (lit) -1f else 0f,
                    animationSpec = androidx.compose.animation.core.spring(dampingRatio = 0.6f, stiffness = 520f),
                    label = "dock-lift",
                )
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .testTag("navigation-tab-${item.name}")
                        .heightIn(min = WeaveUiTokens.navigationItemHeight)
                        .pressScale(interactionSource, pressedScale = 0.92f)
                        .selectable(
                            selected = active,
                            role = Role.Tab,
                            interactionSource = interactionSource,
                            indication = null,
                            onClick = {
                                if (!active) {
                                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                                }
                                onSelect(item)
                            },
                        ),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        item.icon,
                        contentDescription = null,
                        tint = content,
                        modifier = Modifier
                            .size(21.dp)
                            .graphicsLayer {
                                scaleX = iconScale
                                scaleY = iconScale
                                translationY = iconLift * density
                            },
                    )
                    Spacer(Modifier.height(2.dp))
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        val full = labels[index]
                        // Measure the heavier selected state so choosing a tab never changes its name.
                        val width = remember(measurer, full, labelStyle) {
                            measurer.measure(full, labelStyle.copy(fontWeight = FontWeight.SemiBold),
                                softWrap = false).size.width
                        }
                        val label = if (width + with(LocalDensity.current) { 8.dp.roundToPx() } <= constraints.maxWidth) full else stringResource(
                            when (item) {
                                Destination.HOME -> R.string.compact_tab_home
                                Destination.ROUTES -> R.string.compact_tab_routes
                                Destination.SUBSCRIPTIONS -> R.string.compact_tab_subscriptions
                                Destination.SETTINGS -> R.string.compact_tab_settings
                            },
                        )
                        MaterialText(
                            label,
                            // Keep the full destination name for accessibility and automation.
                            modifier = Modifier.semantics { text = AnnotatedString(full) },
                            color = content,
                            style = labelStyle,
                            fontWeight = if (lit) FontWeight.SemiBold else FontWeight.Medium,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

/** Lists dissolve just above the dock instead of being cut along its top edge. */
private fun Modifier.dockFade(ground: Color): Modifier = drawWithCache {
    val reach = 14.dp.toPx()
    val fade = Brush.verticalGradient(listOf(ground.copy(alpha = 0f), ground), startY = -reach, endY = 0f)
    onDrawBehind {
        drawRect(
            fade, androidx.compose.ui.geometry.Offset(0f, -reach),
            androidx.compose.ui.geometry.Size(size.width, reach),
        )
    }
}

private val DockPadding = 5.dp
private val DockGap = 3.dp
private val DockHorizontalMargin = 20.dp

/**
 * Localized text shim for the existing Compose surface. Stable UI labels are translated here;
 * user-provided names and node metadata pass through unchanged via localizeWeaveText().
 */
@Composable
internal fun Text(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Color.Unspecified,
    fontSize: TextUnit = TextUnit.Unspecified,
    fontWeight: FontWeight? = null,
    letterSpacing: TextUnit = TextUnit.Unspecified,
    textAlign: TextAlign? = null,
    lineHeight: TextUnit = TextUnit.Unspecified,
    overflow: TextOverflow = TextOverflow.Clip,
    maxLines: Int = Int.MAX_VALUE,
    style: TextStyle = androidx.compose.material3.LocalTextStyle.current,
    translate: Boolean = true,
    fontFamily: androidx.compose.ui.text.font.FontFamily? = null,
) {
    val language = LocalWeaveLanguage.current
    val staged = if (translate) LocalStagedWeaveLocale.current else null
    val released = if (translate) LocalReleasedAppCopy.current else null
    val localizedText = remember(text, language, staged, released, translate) {
        resolveAppOwnedCopy(text, language, staged, released, translate)
    }
    MaterialText(
        text = localizedText,
        modifier = modifier,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        letterSpacing = letterSpacing,
        textAlign = textAlign,
        lineHeight = lineHeight,
        overflow = overflow,
        maxLines = maxLines,
        style = style,
        fontFamily = fontFamily,
    )
}

@Composable
internal fun localizedContentDescription(text: String): String {
    val language = LocalWeaveLanguage.current
    val staged = LocalStagedWeaveLocale.current
    val released = LocalReleasedAppCopy.current
    return remember(text, language, staged, released) {
        resolveAppOwnedCopy(text, language, staged, released)
    }
}

/**
 * Keeps a small, pixel-identical composition window just outside the viewport. The historical
 * card drawing chain is untouched; precomposing the next one or two cards prevents a fast fling
 * from doing shadow, clipping and text measurement work on the frame in which a card becomes
 * visible. The window is deliberately modest so it does not turn scrolling into a memory cache.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberSmoothLazyListState(): LazyListState {
    val cacheWindow = remember {
        // Keep only the next card warm. A wider window made fast flings compete with the current
        // frame for shadow/clip/text work, especially on mid-range devices and long diagnostics
        // lists. The viewport itself is still rendered normally by LazyColumn.
        LazyLayoutCacheWindow(ahead = 96.dp, behind = 24.dp)
    }
    return rememberLazyListState(cacheWindow = cacheWindow)
}

@Composable
fun WeaveApp(
    viewModel: AppViewModel,
    onRequestConnection: () -> Unit,
    onRequestDisconnection: () -> Unit,
    onOpenVpnSettings: () -> Unit,
    vpnDisclosureAccepted: Boolean,
    onAcceptVpnDisclosure: () -> Unit,
    onSensitiveSurfaceChanged: (Boolean) -> Unit,
    notificationsEnabled: Boolean = true,
    onRequestNotifications: () -> Unit = {},
    animateOnLaunch: Boolean = false,
    reminderApp: InstalledApp? = null,
    onReminderHandled: () -> Unit = {},
) {
    val networkPreferences by viewModel.networkPreferences.collectAsStateWithLifecycle()
    val rulesViewModel: RoutingRulesViewModel = androidx.lifecycle.viewmodel.compose.viewModel()
    val snackbar = remember { SnackbarHostState() }
    var destination by rememberSaveable { mutableStateOf(Destination.HOME) }
    val destinationState = rememberSaveableStateHolder()
    val appUpdates = viewModel.appUpdates
    var showAppUpdates by rememberSaveable { mutableStateOf(false) }
    val importDraft = viewModel.importDraft
    RememberImportForm(importDraft) { viewModel.externalRequest.value == null }
    var launcherRequest by rememberToolDraft { mutableStateOf<String?>(null) }
    var shortcutVpnRequest by rememberToolDraft { mutableStateOf<ExternalRequest?>(null) }
    var showProxyMigration by rememberSaveable { mutableStateOf(false) }
    var showConnectionActions by rememberSaveable { mutableStateOf(false) }
    var showLanTransferDialog by rememberSaveable { mutableStateOf(false) }
    // Picker events must carry the profile revision when the picker was opened, even if a
    // restored profile has the same route IDs or the chosen target is the generic DIRECT option.
    var routePickerSaving by rememberToolDraft { mutableStateOf(false) }
    val pickerEpochSaver = androidx.compose.runtime.saveable.Saver<androidx.compose.runtime.MutableState<String?>, String>(
        save = { if (routePickerSaving) null else it.value },
        restore = { mutableStateOf<String?>(it) },
    )
    var appPickerEpoch by rememberSaveable(saver = pickerEpochSaver) { mutableStateOf<String?>(null) }
    var category by rememberSaveable { mutableStateOf<RouteDot?>(null) }
    val categoryPicker = category != null
    val categoryTarget = category?.target
    val appPickerState = rememberSaveableStateHolder()
    fun openAppPicker(column: RouteDot? = null) {
        appPickerState.removeState("route-app-picker")
        category = column
        appPickerEpoch = viewModel.groupProfileEpoch.value
    }
    var editingRoute by rememberToolDraft { mutableStateOf<AppRouteSelection?>(null) }
    // Keep only identifiers. Rebuild labels and installed apps from the current profile
    // after process death, without saving a node label or replaying an in-flight write.
    var pendingRoute by rememberSaveable(stateSaver = listSaver<List<String>, String>(
        save = { pending ->
            val route = editingRoute
            when {
                routePickerSaving -> emptyList()
                route == null -> pending
                route.newApps.isEmpty() -> listOf(route.epoch, route.packageName)
                else -> listOf(route.epoch, "") + route.newApps.map { it.packageName }
            }
        },
        restore = { it },
    )) { mutableStateOf(emptyList<String>()) }
    if (pendingRoute.isNotEmpty()) {
        val epoch by viewModel.groupProfileEpoch.collectAsStateWithLifecycle()
        val status by viewModel.installedAppsStatus.collectAsStateWithLifecycle()
        val resources = androidx.compose.ui.platform.LocalResources.current
        LaunchedEffect(epoch, status) {
            val current = epoch ?: return@LaunchedEffect
            val existing = pendingRoute[1]
            if (current == pendingRoute.first() && editingRoute == null) {
                if (existing.isNotEmpty()) {
                    editingRoute = viewModel.routes.value.firstOrNull { it.packageName == existing }?.let {
                        AppRouteSelection(current, it.packageName, it.appName, it.target)
                    }
                } else {
                    if (status == InstalledAppsStatus.IDLE || status == InstalledAppsStatus.LOADING) return@LaunchedEffect
                    val installed = viewModel.installedApps.value.associateBy { it.packageName }
                    val apps = pendingRoute.drop(2).mapNotNull(installed::get)
                    if (status != InstalledAppsStatus.READY || apps.size != pendingRoute.size - 2) {
                        appPickerEpoch = current
                    } else {
                        editingRoute = appSelection(current, apps, resources)
                    }
                }
            }
            pendingRoute = emptyList()
        }
    }
    if (reminderApp != null) {
        val epoch by viewModel.groupProfileEpoch.collectAsStateWithLifecycle()
        val resources = androidx.compose.ui.platform.LocalResources.current
        LaunchedEffect(reminderApp, epoch, routePickerSaving) {
            val current = epoch ?: return@LaunchedEffect
            if (routePickerSaving) return@LaunchedEffect
            category = null
            appPickerEpoch = null
            destination = Destination.ROUTES
            editingRoute = viewModel.routes.value.firstOrNull { it.packageName == reminderApp.packageName }?.let {
                AppRouteSelection(current, it.packageName, it.appName, it.target)
            } ?: appSelection(current, listOf(reminderApp), resources)
            onReminderHandled()
        }
    }
    var defaultRoutePickerEpoch by rememberSaveable(saver = pickerEpochSaver) { mutableStateOf<String?>(null) }
    val showAppPicker = appPickerEpoch != null
    val showDefaultRoutePicker = defaultRoutePickerEpoch != null
    var routePickerError by remember { mutableStateOf<String?>(null) }
    fun openDefaultRoutePicker() {
        if (!routePickerSaving) defaultRoutePickerEpoch = viewModel.groupProfileEpoch.value
    }
    fun finishRouteChoice(result: Result<Unit>, success: () -> Unit) {
        routePickerSaving = false
        result.onSuccess { success() }.onFailure {
            routePickerError = it.message ?: "本机配置已变化，请关闭后重新编辑"
        }
    }
    var managedSubscriptionId by rememberSaveable { mutableStateOf<String?>(null) }
    var showManualBatch by rememberSaveable { mutableStateOf(false) }
    var copyNodeId by rememberSaveable { mutableStateOf<String?>(null) }
    var manualNodeAction by rememberSaveable { mutableStateOf<String?>(null) }
    var disclosureMode by rememberSaveable { mutableStateOf<VpnDisclosureMode?>(null) }
    var showRouteLens by rememberSaveable { mutableStateOf(false) }
    var showNetworkPrivacyCenter by rememberSaveable { mutableStateOf(false) }
    val browserProbe = remember { BrowserProbeSession() }
    var showRecoveryCenter by rememberSaveable { mutableStateOf(false) }
    var showPolicyPacks by rememberSaveable { mutableStateOf(false) }
    var showRoutingPresets by rememberSaveable { mutableStateOf(false) }
    var showLocalRouteRules by rememberSaveable { mutableStateOf(false) }
    var showConnections by rememberSaveable { mutableStateOf(false) }
    var showLogs by rememberSaveable { mutableStateOf(false) }
    var showRecords by rememberSaveable { mutableStateOf(false) }
    var showMeasure by rememberSaveable { mutableStateOf(false) }
    var controlTool by rememberSaveable { mutableStateOf<ControlTool?>(null) }
    var routingTool by rememberSaveable { mutableStateOf<RoutingTool?>(null) }
    var recordsStartWithDiagnosis by rememberSaveable { mutableStateOf(false) }
    val openRecords = { diagnose: Boolean -> recordsStartWithDiagnosis = diagnose; showRecords = true }
    var showRuleSets by rememberSaveable { mutableStateOf(false) }
    var showCustomGroups by rememberSaveable { mutableStateOf(false) }
    var showBackup by rememberSaveable { mutableStateOf(false) }
    var externalImport by rememberToolDraft { mutableStateOf<OwnedExternalImport?>(null) }
    var resumeRevision by remember { mutableStateOf(0) }
    val quickStartStore = remember(LocalContext.current.applicationContext) {
        io.weave.client.data.QuickStartStore(viewModel.getApplication())
    }
    val quickStartSaver = remember {
        androidx.compose.runtime.saveable.Saver<QuickStartState, List<String>>(
            save = { listOf(it.visible.toString(), it.step.name) },
            restore = { saved -> QuickStartState(
                visible = saved.getOrNull(0) == "true",
                step = QuickStartStep.entries.firstOrNull { it.name == saved.getOrNull(1) }
                    ?: QuickStartStep.IMPORT,
            ) },
        )
    }
    var quickStart by rememberSaveable(stateSaver = quickStartSaver) { mutableStateOf(QuickStartState()) }
    var quickStartAutoChecked by rememberSaveable { mutableStateOf(false) }
    var quickStartExternalLaunch by rememberSaveable { mutableStateOf(false) }
    var quickStartReducedMotion by remember { mutableStateOf(quickStartStore.reducedMotion()) }
    var quickStartConnectRevision by remember { mutableStateOf(0L) }
    var quickStartConnectResume by remember { mutableStateOf(0) }

    fun usableGuideNodes() = QuickStartPolicy.usableNodes(viewModel.subscriptions.value, viewModel.nodes.value)
    fun closeQuickStart() {
        quickStart = quickStart.dismiss()
        quickStartStore.markSeen()
    }
    fun changeQuickStartMotion(enabled: Boolean) {
        quickStartReducedMotion = enabled
        quickStartStore.setReducedMotion(enabled)
    }
    LaunchedEffect(Unit) {
        if (!quickStartAutoChecked) {
            viewModel.awaitReady()
            val loaded = viewModel.hasLoadedLocalSubscriptions()
            val startup = QuickStartPolicy.startupDecision(
                seen = quickStartStore.wasSeen(), dataLoaded = loaded,
                upgradedInstall = quickStartStore::isUpgradedInstall,
                hasSubscriptions = viewModel.subscriptions.value.isNotEmpty(),
                hasRoutes = viewModel.routes.value.isNotEmpty(),
                hasSavedTarget = viewModel.dashboard.value.defaultRouteTarget != null,
                disclosureAccepted = vpnDisclosureAccepted,
                externalLaunch = quickStartExternalLaunch || viewModel.externalRequest.value != null,
            )
            quickStartAutoChecked = true
            when (startup) {
                QuickStartStartup.OFFER -> quickStart = quickStart.open()
                QuickStartStartup.REMEMBER_SEEN -> quickStartStore.markSeen()
                QuickStartStartup.LEAVE_UNCHANGED -> Unit
            }
        }
    }

    /** Same consent path as the connect button: the VPN disclosure precedes the system prompt. */
    fun openImport() {
        importDraft.open()
    }

    fun requestConnect(allowDisconnect: Boolean = true) {
        val dashboard = viewModel.dashboard.value
        when (dashboard.connectionState) {
            ConnectionState.CONNECTED, ConnectionState.CONNECTING -> {
                if (io.weave.client.core.vpn.VpnRuntimeState.snapshot.value.trustedPause) {
                    if (vpnDisclosureAccepted) onRequestConnection() else disclosureMode = VpnDisclosureMode.CONNECT
                } else if (allowDisconnect && heroModel(dashboard).action == HeroAction.DISCONNECT) {
                    onRequestDisconnection()
                }
            }
            ConnectionState.DISCONNECTED, ConnectionState.ERROR -> {
                val action = heroModel(dashboard).action
                if (action == HeroAction.IMPORT) {
                    openImport()
                } else if (action == HeroAction.CHOOSE_EXIT) {
                    openDefaultRoutePicker()
                } else if (dashboard.coreAvailable && vpnDisclosureAccepted) {
                    onRequestConnection()
                } else if (dashboard.coreAvailable) {
                    disclosureMode = VpnDisclosureMode.CONNECT
                } else {
                    viewModel.connect()
                }
            }
        }
    }

    val externalRequest by viewModel.externalRequest.collectAsStateWithLifecycle()
    LaunchedEffect(externalRequest, routePickerSaving) {
        val request = externalRequest ?: return@LaunchedEffect
        // Do not claim a shortcut while an existing picker is writing. The request stays pending
        // and will open a fresh picker once the earlier completion can no longer close it.
        if (request == ExternalRequest.ChooseExit && routePickerSaving) return@LaunchedEffect
        if (!viewModel.claimExternalRequest(request) { request != ExternalRequest.ChooseExit || !routePickerSaving }) return@LaunchedEffect
        quickStartExternalLaunch = true
        // A newly arrived external flow can temporarily hide the guide, not opt out of it.
        if (quickStart.visible) quickStart = quickStart.dismiss()
        when (request) {
            ExternalRequest.Connect, ExternalRequest.Disconnect -> {
                destination = Destination.HOME
                shortcutVpnRequest = request
            }
            ExternalRequest.OpenImport -> {
                destination = Destination.SUBSCRIPTIONS
                openImport()
            }
            ExternalRequest.ChooseExit -> {
                destination = Destination.HOME
                openDefaultRoutePicker()
            }
            is ExternalRequest.Launcher -> {
                destination = Destination.HOME
                launcherRequest = request.id
            }
            is ExternalRequest.Import -> {
                destination = Destination.SUBSCRIPTIONS
                viewModel.resetImportState()
                externalImport = OwnedExternalImport(ExternalImportPreviewOwner.newId(), request.value)
            }
        }
    }

    val visibleDestinations = Destination.entries.toList()
    // The four pages sit side by side and follow the finger. The dock and the saved destination
    // stay the single source of truth: a settled swipe updates the destination, and a tap or a dock
    // swipe moves the pager. A tap on the next tab slides one page; a tap on a farther tab never
    // passes through the pages in between: the pager jumps straight to the target while the dock
    // pill glides over and the new page fades in.
    val pagerState = androidx.compose.foundation.pager.rememberPagerState(
        initialPage = visibleDestinations.indexOf(destination).coerceAtLeast(0),
    ) { visibleDestinations.size }
    val pagerGate = remember { PagerNavigationGate() }
    val scrubScope = rememberCoroutineScope()
    val tabMotion = remember { TabJumpMotion() }
    val tabNavigation = remember { TabNavigationJob() }
    val dashboardScroll = remember(viewModel) { DashboardScrollGate(viewModel::setDashboardScrolling) }
    DisposableEffect(dashboardScroll) { onDispose { dashboardScroll.reset() } }
    val pageHaptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    LaunchedEffect(pagerState) {
        androidx.compose.runtime.snapshotFlow { pagerState.settledPage }.collect { page ->
            if (pagerGate.busy) return@collect
            val settled = visibleDestinations.getOrNull(page) ?: return@collect
            if (settled != destination) {
                destination = settled
                pageHaptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.SegmentTick)
            }
        }
    }
    LaunchedEffect(pagerState, dashboardScroll) {
        // Native dashboard polling also pauses while a page is in motion.
        androidx.compose.runtime.snapshotFlow { pagerState.isScrollInProgress || tabMotion.active }.collect { moving ->
            dashboardScroll.set(DashboardMotion.PAGER, moving)
        }
    }
    // Taps move the pages first and publish the new destination once they land, so the work that
    // follows a destination change (dashboard polling, app list loading, recomposing the shell)
    // never competes with the transition's frames.
    fun navigateTo(target: Destination) {
        val index = visibleDestinations.indexOf(target)
        if (index < 0) return
        tabNavigation.replace(
            scrubScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                var arrived = false
                pagerGate.beginTabAnimation()
                try {
                    pagerState.navigateToPage(index, tabMotion)
                    arrived = true
                } finally {
                    pagerGate.endTabAnimation()
                    if (arrived) destination = target
                }
            },
        )
    }
    LaunchedEffect(destination) {
        // Destinations set from elsewhere (back, guides, external requests) move the pager too.
        val target = visibleDestinations.indexOf(destination)
        if (target < 0) return@LaunchedEffect
        if (pagerState.currentPage == target && pagerState.currentPageOffsetFraction == 0f) return@LaunchedEffect
        tabNavigation.cancel()
        pagerGate.beginTabAnimation()
        try {
            pagerState.navigateToPage(target, tabMotion)
        } finally {
            pagerGate.endTabAnimation()
        }
    }

    val sensitiveSurfaceVisible = showManualBatch || manualNodeAction != null || importDraft.visible ||
        externalImport != null ||
        showProxyMigration ||
        showLanTransferDialog ||
        managedSubscriptionId != null ||
        showNetworkPrivacyCenter ||
        showPolicyPacks ||
        showLocalRouteRules ||
        showRecoveryCenter || showRuleSets || showBackup ||
        browserProbe.request != null
    LaunchedEffect(sensitiveSurfaceVisible) {
        // Sensitive URLs, credentials and one-time transfer keys should not enter screenshots or
        // the recent-apps preview. Normal navigation remains screenshot-friendly.
        onSensitiveSurfaceChanged(sensitiveSurfaceVisible)
    }

    val appPickerSessionOpen = showAppPicker || !editingRoute?.newApps.isNullOrEmpty() || pendingRoute.size > 2
    LaunchedEffect(destination, appPickerSessionOpen, showProxyMigration, showRecords, controlTool) {
        if (appPickerSessionOpen || showProxyMigration || showRecords || controlTool != null || destination == Destination.SUBSCRIPTIONS) {
            viewModel.ensureInstalledAppsLoaded()
        } else {
            viewModel.releaseInstalledAppsWhenIdle()
        }
    }

    // No native dashboard queries underneath dialogs, during scrolling or outside RESUMED.
    val dashboardObscured = importDraft.visible || showProxyMigration || showConnectionActions || showLanTransferDialog ||
        showAppPicker || editingRoute != null || showDefaultRoutePicker || managedSubscriptionId != null ||
        disclosureMode != null || showRouteLens || showNetworkPrivacyCenter || showRecoveryCenter ||
        showPolicyPacks || showRoutingPresets || showLocalRouteRules || showConnections || showLogs || showRecords || showMeasure || controlTool != null || routingTool != null ||
        showRuleSets ||
        showCustomGroups || showBackup || externalImport != null || quickStart.visible || showAppUpdates
    // Back from another tab returns to Home before it leaves the app. Overlays register their own
    // handlers later and keep priority while they are open.
    androidx.activity.compose.BackHandler(enabled = destination != Destination.HOME && !dashboardObscured) {
        destination = Destination.HOME
    }
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner, appUpdates) {
        val lifecycle = lifecycleOwner.lifecycle
        val observer = lifecycle.addForegroundResumeObserver {
            resumeRevision++
            appUpdates.foreground()
        }
        onDispose { lifecycle.removeObserver(observer) }
    }
    DisposableEffect(lifecycleOwner, destination, dashboardObscured) {
        fun updateVisibility() {
            viewModel.setDashboardVisible(
                destination == Destination.HOME &&
                    !dashboardObscured &&
                    lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED),
            )
        }
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                viewModel.cancelForegroundDiagnostics()
                showNetworkPrivacyCenter = false
                // Do not compare candidates from a closed dialog against a later exit.
                browserProbe.clear()
            }
            updateVisibility()
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        updateVisibility()
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            viewModel.setDashboardVisible(false)
        }
    }

    DashboardEffects(
        viewModel = viewModel,
        snackbar = snackbar,
        onImportCompleted = { owner ->
            if (owner == null) {
                // QuickStart restores only the step, not in-flight actions, on recreation.
                if (importDraft.fromGuide) quickStart = quickStart.beginAction(QuickStartAction.IMPORT)
                importDraft.close()
            }
            if (ExternalImportPreviewOwner.owns(externalImport?.id, owner)) externalImport = null
            quickStart = quickStart.imported { QuickStartPolicy.hasUsableNode(viewModel.subscriptions.value, viewModel.nodes.value) }
        },
    )

    val background = MaterialTheme.colorScheme.background
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(background)
            .recordWeaveTouches(),
    ) {
        val homeTitleHeight = remember { mutableIntStateOf(0) }
        val active = if (LocalMonetPainting.current == null) null else visibleDestinations[pagerState.currentPage]
        val header = remember(active) {
            if (active == null || active == Destination.HOME) null
            else MonetListHeader(includesStatusBar = active != Destination.SETTINGS)
        }
        MonetAtmosphere(
            Modifier.fillMaxSize(), home = active == Destination.HOME,
            homeTitleHeight = { homeTitleHeight.intValue }, listHeader = header,
        )
        var routesReselectRevision by remember { mutableIntStateOf(0) }
        var subscriptionsReselectRevision by remember { mutableIntStateOf(0) }
        var settingsReselectRevision by remember { mutableIntStateOf(0) }
        val televisionContent = if (isTelevision()) remember { androidx.compose.ui.focus.FocusRequester() } else null
        val paneWidth by androidx.compose.animation.core.animateDpAsState(
            sidePaneWidth()?.takeIf { SidePane.open } ?: 0.dp, WeaveMotion.standard(), label = "side-pane",
        )
        Scaffold(
            modifier = Modifier.fillMaxSize().padding(end = paneWidth)
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
            containerColor = Color.Transparent,
            contentColor = MaterialTheme.colorScheme.onBackground,
            snackbarHost = { if (destination != Destination.HOME) WeaveSnackbarHost(snackbar) },
            bottomBar = {
                val highlightedTab = pagerState.targetPage
                if (isTelevision()) {
                    TelevisionNavigation(visibleDestinations, visibleDestinations.getOrElse(highlightedTab) { destination },
                        content = televisionContent, onSelect = ::navigateTo)
                } else WeaveNavigationDock(
                    destinations = visibleDestinations,
                    selected = visibleDestinations.getOrElse(highlightedTab) { destination },
                    highlighted = highlightedTab,
                    indicatorPosition = {
                        tabMotion.pill ?: (pagerState.currentPage + pagerState.currentPageOffsetFraction)
                    },
                    onSelect = { target ->
                        if (target == destination && !tabNavigation.running) {
                            when (target) {
                                Destination.ROUTES -> routesReselectRevision++
                                Destination.SUBSCRIPTIONS -> subscriptionsReselectRevision++
                                Destination.SETTINGS -> settingsReselectRevision++
                                else -> Unit
                            }
                        }
                        navigateTo(target)
                    },
                    onScrub = { position ->
                        // The pages follow the finger directly; no animation is started per tab.
                        if (!pagerGate.scrubbing) {
                            tabNavigation.cancel()
                            pagerGate.beginScrub()
                            dashboardScroll.set(DashboardMotion.DOCK, true)
                            scrubScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                                pagerState.stopScroll(androidx.compose.foundation.MutatePriority.PreventUserInput)
                            }
                        }
                        val layout = pagerState.layoutInfo
                        val span = (layout.pageSize + layout.pageSpacing).toFloat()
                        val current = pagerState.currentPage + pagerState.currentPageOffsetFraction
                        if (span > 0f) pagerState.dispatchRawDelta((position - current) * span)
                    },
                    onScrubEnd = { position ->
                        val index = kotlin.math.round(position).toInt().coerceIn(0, visibleDestinations.lastIndex)
                        val revision = pagerGate.beginScrubSettle()
                        scrubScope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) {
                            var settled = false
                            try {
                                pagerState.settleTo(index)
                                settled = true
                            } finally {
                                if (pagerGate.endScrubSettle(revision)) {
                                    dashboardScroll.set(DashboardMotion.DOCK, false)
                                    if (settled) destination = visibleDestinations[index]
                                }
                            }
                        }
                    },
                )
            },
            contentWindowInsets = WindowInsets(0),
        ) { innerPadding ->
            androidx.compose.foundation.pager.HorizontalPager(
                state = pagerState,
                modifier = Modifier
                    .fillMaxSize()
                    .launchEntrance(
                        animateOnLaunch && !quickStartReducedMotion &&
                            televisionContent == null && destination == Destination.HOME,
                    )
                    .weaveScrollRefreshRate(pagerState)
                    .graphicsLayer {
                        // The page a farther tab jumped to arrives with a short fade and a small slide
                        // from the side it came from. Read in the draw phase only.
                        val arriving = tabMotion.arrival
                        alpha = arriving
                        translationX = tabMotion.direction * (1f - arriving) * TabJumpShift.toPx()
                    }
                    .televisionContent(televisionContent)
                    .testTag("navigation-content"),
                // Only the visible page is composed: composing neighbours puts a second copy of their
                // text in the semantics tree, which screen readers and single-match lookups would find.
                beyondViewportPageCount = 0,
                userScrollEnabled = televisionContent == null,
                key = { page -> visibleDestinations[page].name },
            ) { page ->
            val shown = visibleDestinations[page]
            val entranceEnabled by remember(page) { derivedStateOf { page == pagerState.targetPage } }
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        // Pages recede a little as they slide away, like the reference clients.
                        val distance = kotlin.math.abs(
                            (pagerState.currentPage - page) + pagerState.currentPageOffsetFraction,
                        ).coerceIn(0f, 1f)
                        alpha = 1f - 0.45f * distance
                        val scale = 1f - 0.06f * distance
                        scaleX = scale
                        scaleY = scale
                    },
                contentAlignment = Alignment.TopCenter,
            ) {
            Box(
                Modifier
                    .fillMaxHeight()
                    .widthIn(max = WeaveUiTokens.contentMaxWidth)
                    .fillMaxWidth(),
            ) {
            // Phone Home enters as one surface, never as a second sequence of five staggered cards.
            val cascade = entranceEnabled && (shown != Destination.HOME || televisionContent != null)
            androidx.compose.runtime.CompositionLocalProvider(
                LocalWeaveEntranceEnabled provides cascade,
                LocalMonetListHeader provides header.takeIf { shown == active },
            ) {
            destinationState.SaveableStateProvider(shown.name) {
            when (shown) {
            Destination.HOME -> {
                val dashboard by viewModel.dashboard.collectAsStateWithLifecycle()
                val trafficHistory by viewModel.trafficHistory.collectAsStateWithLifecycle()
                HomeScreen(
                    onScrolling = { scrolling -> dashboardScroll.set(DashboardMotion.HOME_LIST, scrolling) },
                    onTitleHeight = { homeTitleHeight.intValue = it },
                    state = dashboard,
                    nodes = if (dashboard.defaultRouteTarget?.kind == RouteKind.FIXED) {
                        viewModel.nodes.collectAsStateWithLifecycle().value
                    } else emptyList(),
                    trafficHistory = trafficHistory,
                    onConnect = { requestConnect() },
                    onModeSelected = viewModel::selectMode,
                    onDefaultRouteClick = { openDefaultRoutePicker() },
                    onMoreClick = { showConnectionActions = true },
                    onIpQuality = { showNetworkPrivacyCenter = true },
                    linkCheck = viewModel.linkCheck.collectAsStateWithLifecycle().value,
                    onCheckLink = viewModel::checkLink,
                    contentPadding = innerPadding,
                    snackbar = snackbar.takeIf { destination == Destination.HOME },
                    onImport = ::openImport,
                )
            }
            Destination.ROUTES -> {
                val routes by viewModel.routes.collectAsStateWithLifecycle()
                // Routes only needs the routing mode; live traffic updates must not recompose it.
                val routesDashboard = viewModel.dashboard.collectAsStateWithLifecycle()
                val routingMode by remember(routesDashboard) { derivedStateOf { routesDashboard.value.routingMode } }
                val defaultTarget by remember(routesDashboard) { derivedStateOf { routesDashboard.value.defaultRouteTarget } }
                val hasExit by remember(routesDashboard) { derivedStateOf { routesDashboard.value.hasUsableSubscription } }
                var plans by rememberSaveable { mutableStateOf(false) }
                if (plans) AppPlans(viewModel) { plans = false }
                RoutesScreen(
                    onOpenPlans = { plans = true },
                    reselectRevision = routesReselectRevision,
                    onPreset = viewModel::applyRoutingPreset,
                    routes = routes,
                    onRouteClick = { packageName ->
                        editingRoute = viewModel.groupProfileEpoch.value?.let { epoch ->
                            routes.firstOrNull { it.packageName == packageName }?.let {
                                AppRouteSelection(epoch, it.packageName, it.appName, it.target)
                            }
                        }
                    },
                    onAdd = { openAppPicker() },
                    onAddToCategory = { target -> openAppPicker(RouteDot.entries.single { it.target == target }) },
                    onRouteLens = { showRouteLens = true },
                    contentPadding = innerPadding,
                    routingMode = routingMode,
                    domesticDirect = networkPreferences.domesticDirect,
                    onModeSelected = viewModel::selectMode,
                    defaultTarget = defaultTarget,
                    defaultExitNodes = if (defaultTarget?.kind == RouteKind.FIXED && routingMode != RoutingMode.DIRECT) {
                        viewModel.nodes.collectAsStateWithLifecycle().value
                    } else emptyList(),
                    onDefaultTarget = { openDefaultRoutePicker() },
                    hasExit = hasExit != false,
                    onMove = { packageName, kind ->
                        val target = when (kind) {
                            RouteKind.DIRECT -> RouteTarget(RouteKind.DIRECT, "直连")
                            RouteKind.BLOCK -> RouteTarget(RouteKind.BLOCK, "阻止联网")
                            else -> defaultTarget?.takeIf {
                                it.kind == RouteKind.FIXED || it.kind == RouteKind.AUTO || it.kind == RouteKind.GROUP
                            }
                        }
                        val epoch = viewModel.groupProfileEpoch.value
                        val route = routes.firstOrNull { it.packageName == packageName }
                        if (epoch != null && route != null) {
                            if (target != null) viewModel.setRouteTarget(epoch, packageName, target) { result ->
                                result.onFailure { routePickerError = it.message ?: "本机配置已变化，请关闭后重新编辑" }
                            } else editingRoute = AppRouteSelection(epoch, packageName, route.appName, route.target)
                        }
                    },
                )
            }
            Destination.SUBSCRIPTIONS -> {
                val subscriptions = viewModel.displaySubscriptions()
                val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
                val subscriptionRefreshState by viewModel.subscriptionRefreshState.collectAsStateWithLifecycle()
                val migrationClients = remember(installedApps) { installedApps.filter(InstalledApp::migrationCandidate) }
                var tools by rememberSaveable { mutableStateOf(false) }
                if (tools) SubscriptionTools(viewModel, { showManualBatch = true }) { tools = false }
                SubscriptionsScreen(
                    onTools = { tools = true },
                    reselectRevision = subscriptionsReselectRevision,
                    subscriptions = subscriptions,
                    migrationClients = migrationClients,
                    onAdd = ::openImport,
                    onCreateManual = { manualNodeAction = "" },
                    onAddFrom = { kind -> importDraft.open(kind) },
                    onMigrate = { showProxyMigration = true },
                    onTransfer = { showLanTransferDialog = true },
                    refreshState = subscriptionRefreshState,
                    onRefresh = viewModel::refreshAllRemoteSubscriptions,
                    onCancelRefresh = viewModel::cancelSubscriptionBatch,
                    onRefreshSubscription = viewModel::refreshRemoteSubscription,
                    onRetryFailed = viewModel::retryFailedRemoteSubscriptions,
                    onProxyRetry = if (viewModel.exitPickerStatus().vpnConnected) viewModel::retryViaProxy else null,
                    onRefreshMatching = viewModel::refreshMatchingSubscriptions,
                    onSubscriptionClick = { subscriptionId ->
                        if (viewModel.openSubscriptionEditor(subscriptionId)) {
                            managedSubscriptionId = subscriptionId
                        }
                    },
                    contentPadding = innerPadding,
                )
            }
            Destination.SETTINGS -> {
                val language by viewModel.language.collectAsStateWithLifecycle()
                val languageFollowsSystem by viewModel.languageFollowsSystem.collectAsStateWithLifecycle()
                SettingsScreen(
                    preferences = networkPreferences,
                    notificationsEnabled = notificationsEnabled,
                    onRequestNotifications = onRequestNotifications,
                    onCancelDnsProbe = viewModel::cancelDnsProbe,
                    language = language,
                    dnsProbeState = DnsProbeState(),
                    contentPadding = innerPadding,
                    onOpenVpnSettings = onOpenVpnSettings,
                    onAutomaticStrategySelected = viewModel::setAutomaticStrategy,
                    onStrategyScopeSelected = viewModel::setStrategyScope,
                    onDnsTransportSelected = viewModel::setDnsTransport,
                    onDnsProfileSelected = viewModel::setDnsProfile,
                    onDnsRoutingModeSelected = viewModel::setDnsRoutingMode,
                    onCustomDnsEndpointSaved = viewModel::setCustomDnsEndpoint,
                    onFakeIpChanged = viewModel::setFakeIp,
                    onProbeDnsProviders = viewModel::probeDnsProviders,
                    onIpv6ModeSelected = viewModel::setIpv6Mode,
                    onBlockUdpStunChanged = viewModel::setBlockUdpStun,
                    onDomesticDirectChanged = viewModel::setDomesticDirect,
                    onPaletteSelected = viewModel::setWeavePalette,
                    onLanguageSelected = viewModel::setLanguage,
                    onShowVpnDisclosure = { disclosureMode = VpnDisclosureMode.INFORMATION },
                    onOpenPrivacyObservatory = { showNetworkPrivacyCenter = true },
                    onOpenRecoveryCenter = {
                        viewModel.refreshRecoveryState()
                        showRecoveryCenter = true
                    },
                    onOpenPolicyPacks = { showPolicyPacks = true },
                    onOpenRoutingPresets = { showRoutingPresets = true },
                    onOpenLocalRouteRules = {
                        rulesViewModel.clearLocalRouteRuleError()
                        showLocalRouteRules = true
                    },
                    languageFollowsSystem = languageFollowsSystem,
                    onSubscriptionAutoUpdateChanged = viewModel::setSubscriptionAutoUpdate,
                    onBypassDirectAppsChanged = viewModel::setBypassDirectApps,
                    onBootstrapDnsSelected = viewModel::setBootstrapDns,
                    onSystemHttpProxyChanged = viewModel::setSystemHttpProxy,
                    onLanSharingChanged = viewModel::setLanSharing,
                    onRevealLanCredentials = viewModel::revealLanCredentials,
                    onHideLanCredentials = viewModel::hideLanCredentials,
                    onReconnectAfterBootChanged = viewModel::setReconnectAfterBoot,
                    onOpenConnections = { showConnections = true },
                    onOpenLogs = { showLogs = true },
                    onOpenRecords = openRecords,
                    onOpenMeasure = { showMeasure = true },
                    onOpenControl = { controlTool = it },
                    onOpenRoutingTool = { routingTool = it },
                    onOpenRuleSets = {
                        rulesViewModel.loadRuleSets()
                        showRuleSets = true
                    },
                    onOpenCustomGroups = {
                        showCustomGroups = true
                    },
                    onOpenBackup = { showBackup = true },
                    quotaSources = { viewModel.displaySubscriptions() },
                    refreshQuota = viewModel::refreshQuota,
                    onOpenLanTransfer = { showLanTransferDialog = true },
                    onGuideConnect = { destination = Destination.HOME },
                    onGuideRoutes = { destination = Destination.ROUTES },
                    onOpenQuickStart = { quickStart = quickStart.open() },
                    quickStartReducedMotion = quickStartReducedMotion,
                    onQuickStartMotionChanged = ::changeQuickStartMotion,
                    onOpenAppUpdates = { showAppUpdates = true },
                    reselectRevision = settingsReselectRevision,
                    dnsProbeStateProvider = { viewModel.dnsProbeState.collectAsStateWithLifecycle().value },
                    lanCredentialsProvider = { viewModel.lanCredentials.collectAsStateWithLifecycle().value },
                    lanNodesProvider = { viewModel.nodes.collectAsStateWithLifecycle().value },
                    lanGroupsProvider = { viewModel.customGroups.collectAsStateWithLifecycle().value },
                    diagnosticsGlance = { inView -> rememberDiagnosticsGlance(viewModel, inView) },
                    onConnect = { requestConnect(allowDisconnect = false) },
                    onCheckPath = { io.weave.client.core.diagnostics.CoreApi(viewModel.getApplication<android.app.Application>()).diagnose(PATH_TARGET, 0, "") },
                    ruleCounts = {
                        val rules by rulesViewModel.localRouteRuleState.collectAsStateWithLifecycle()
                        val sets by rulesViewModel.ruleSetState.collectAsStateWithLifecycle()
                        val groups by viewModel.customGroups.collectAsStateWithLifecycle()
                        val packs by rulesViewModel.policyPackState.collectAsStateWithLifecycle()
                        RuleCounts(rules.rules.size, sets.sets.size, groups.size, packs.packs.size)
                    },
                )
            }
            }
            }
            }
            }
            }
        }
    }

    }

    NextUpdateUi(
        controller = appUpdates,
        visible = showAppUpdates,
        canShowNotice = !dashboardObscured,
        snackbar = snackbar,
        onOpen = { showAppUpdates = true },
        onDismiss = { showAppUpdates = false },
    )

    if (quickStart.visible) {
        val guideDashboard by viewModel.dashboard.collectAsStateWithLifecycle()
        val guideRuntime by io.weave.client.core.vpn.VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
        val guideNodes by viewModel.nodes.collectAsStateWithLifecycle()
        val guideSubscriptions by viewModel.subscriptions.collectAsStateWithLifecycle()
        val usableNodes = remember(guideNodes, guideSubscriptions) {
            QuickStartPolicy.usableNodes(guideSubscriptions, guideNodes)
        }
        val guideGroups by viewModel.customGroups.collectAsStateWithLifecycle()
        val renderedGuideStep = quickStart.step
        val guideTarget = guideDashboard.defaultRouteTarget
        val hasProxyTarget = remember(guideTarget, usableNodes, guideGroups) {
            QuickStartPolicy.hasProxyTarget(guideTarget, usableNodes, guideGroups)
        }
        LaunchedEffect(guideRuntime, resumeRevision) {
            quickStart = quickStart.afterConnectionProgress(
                runtimeChanged = guideRuntime.revision != quickStartConnectRevision,
                resumed = resumeRevision > quickStartConnectResume,
            )
        }
        val childVisible = importDraft.visible || showDefaultRoutePicker || disclosureMode != null
        if (!childVisible) {
            fun startGuideImport(source: ImportEntry? = null) {
                if (!quickStart.visible || quickStart.step != QuickStartStep.IMPORT ||
                    quickStart.action != QuickStartAction.NONE) return
                quickStart = quickStart.beginAction(QuickStartAction.IMPORT)
                viewModel.resetImportState()
                destination = Destination.SUBSCRIPTIONS
                importDraft.open(source, guide = true)
            }
            QuickStartDialog(
                onImportSource = { startGuideImport(it) },
                step = quickStart.step, hasNodes = usableNodes.isNotEmpty(), hasProxyTarget = hasProxyTarget,
                connected = guideDashboard.connectionState == ConnectionState.CONNECTED,
                connecting = guideDashboard.connectionState == ConnectionState.CONNECTING ||
                    quickStart.action == QuickStartAction.CONNECT,
                connectionError = guideDashboard.connectionState == ConnectionState.ERROR ||
                    (guideDashboard.startupCheck != StartupCheck.PENDING && !guideDashboard.coreAvailable),
                directMode = guideDashboard.routingMode == RoutingMode.DIRECT,
                reducedMotion = quickStartReducedMotion,
                onReducedMotionChange = ::changeQuickStartMotion,
                onDismiss = ::closeQuickStart,
                onBack = {
                    quickStart = quickStart.back()
                    if (!quickStart.visible) quickStartStore.markSeen()
                },
                onNext = {
                    if (quickStart.step == renderedGuideStep) {
                        quickStart = quickStart.next(usableNodes.isNotEmpty(), hasProxyTarget)
                    }
                },
                onPrimaryAction = {
                    if (quickStart.visible && quickStart.step == renderedGuideStep && quickStart.action == QuickStartAction.NONE) {
                        when (quickStart.step) {
                            QuickStartStep.IMPORT -> startGuideImport()
                            QuickStartStep.NODE -> if (usableNodes.isNotEmpty()) {
                                quickStart = quickStart.beginAction(QuickStartAction.NODE)
                                openDefaultRoutePicker()
                            } else {
                                quickStart = quickStart.copy(step = QuickStartStep.IMPORT)
                            }
                            QuickStartStep.CONNECT -> {
                                val current = viewModel.dashboard.value
                                if (current.routingMode == RoutingMode.DIRECT) return@QuickStartDialog
                                if (current.connectionState == ConnectionState.CONNECTED) closeQuickStart()
                                else if (current.connectionState != ConnectionState.CONNECTING && hasProxyTarget) {
                                    quickStartConnectRevision = io.weave.client.core.vpn.VpnRuntimeState.snapshot.value.revision
                                    quickStartConnectResume = resumeRevision
                                    quickStart = quickStart.beginAction(QuickStartAction.CONNECT)
                                    destination = Destination.HOME
                                    if (current.coreAvailable) requestConnect(allowDisconnect = false)
                                    else {
                                        quickStart = quickStart.cancelAction()
                                        viewModel.connect()
                                    }
                                } else if (!hasProxyTarget) {
                                    quickStart = quickStart.copy(step = QuickStartStep.NODE)
                                }
                            }
                        }
                    }
                },
            )
        }
    }

    launcherRequest?.let { id ->
        LauncherDestination(id, viewModel, networkPreferences) { launcherRequest = null }
    }
    shortcutVpnRequest?.let { request ->
        val connect = request == ExternalRequest.Connect
        VpnShortcutConfirmation(
            connect = connect,
            onDismiss = { shortcutVpnRequest = null },
            onConfirm = {
                shortcutVpnRequest = null
                if (connect) requestConnect(allowDisconnect = false) else onRequestDisconnection()
            },
        )
    }

    disclosureMode?.let { mode ->
        VpnDisclosureDialog(
            accepted = vpnDisclosureAccepted,
            mode = mode,
            onDismiss = {
                disclosureMode = null
                if (mode == VpnDisclosureMode.CONNECT) quickStart = quickStart.cancelAction()
            },
            onAcceptAndContinue = {
                if (disclosureMode == VpnDisclosureMode.CONNECT) {
                    onAcceptVpnDisclosure()
                    disclosureMode = null
                    val state = viewModel.dashboard.value.connectionState
                    if (state == ConnectionState.DISCONNECTED || state == ConnectionState.ERROR ||
                        io.weave.client.core.vpn.VpnRuntimeState.snapshot.value.trustedPause
                    ) {
                        onRequestConnection()
                    }
                }
            },
        )
    }

    val localGroupNames = if (showRouteLens || showLocalRouteRules || showConnections || showRecords) {
        val groups by viewModel.customGroups.collectAsStateWithLifecycle()
        val nodes by viewModel.nodes.collectAsStateWithLifecycle()
        val sources by viewModel.subscriptions.collectAsStateWithLifecycle()
        remember(groups, nodes, sources) {
            val graph = io.weave.client.routing.groupGraph(groups, nodes,
                sources.filter { it.hasRuntimePayload }.mapTo(hashSetOf()) { it.id })
            groups.filter { graph.resolve(it.id) != null }.associate { it.id to it.name }
        }
    } else emptyMap()
    if (showRouteLens) {
        val routes by viewModel.routes.collectAsStateWithLifecycle()
        val dashboard by viewModel.dashboard.collectAsStateWithLifecycle()
        val localRouteRuleState by rulesViewModel.localRouteRuleState.collectAsStateWithLifecycle()
        val services by androidx.compose.runtime.produceState<ServiceRoutes?>(null) {
            value = runCatching { viewModel.serviceRoutes.load() }.getOrNull()
        }
        RouteLensDialog(
            routes = routes,
            mode = dashboard.routingMode,
            // Without a chosen exit the core picks one itself, as the Routes page says.
            defaultTarget = dashboard.defaultRouteTarget
                ?: RouteTarget(RouteKind.AUTO, "自动选择").takeIf { dashboard.hasUsableSubscription == true },
            preferences = networkPreferences,
            localRules = localRouteRuleState.rules,
            usableGroups = localGroupNames,
            services = services,
            onDismiss = { showRouteLens = false },
        )
    }

    if (showNetworkPrivacyCenter) {
        val context = LocalContext.current
        val probeRuntime by io.weave.client.core.vpn.VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
        val expectedRevision = probeRuntime.revision
        var browserRevision by remember { mutableStateOf(expectedRevision) }
        val browserOnCurrentPath = browserRevision == expectedRevision && probeRuntime.isCurrentTun(expectedRevision)
        val expectedBrowserRequest = browserProbe.request.takeIf { browserOnCurrentPath }
        fun currentBrowserPath() =
            io.weave.client.core.vpn.VpnRuntimeState.acceptsEvidence(expectedRevision) &&
                io.weave.client.core.diagnostics.DiagnosticNetwork.capture(context) != null
        val noBrowserPath = "网络尚未就绪，请连接并等待恢复后重试"
        fun startBrowserCheck() {
            browserRevision = expectedRevision
            browserProbe.start(currentBrowserPath(), noBrowserPath)
        }
        LaunchedEffect(expectedRevision, browserOnCurrentPath) {
            if (!browserOnCurrentPath) {
                browserProbe.clear()
                browserRevision = expectedRevision
            }
        }
        val ipQualityState by viewModel.ipQualityState.collectAsStateWithLifecycle()
        val commonEndpointState by viewModel.commonEndpointState.collectAsStateWithLifecycle()
        val downloadState by viewModel.downloadState.collectAsStateWithLifecycle()
        val lockdown by io.weave.client.core.ipc.CoreClient.lockdown.collectAsStateWithLifecycle()
        val privacyReport = if (probeRuntime.state == ConnectionState.CONNECTED ||
            probeRuntime.state == ConnectionState.CONNECTING
        ) {
            // No saved route list or live traffic counters participate in installed configuration.
            remember(probeRuntime, lockdown, resumeRevision) { viewModel.privacyReport(probeRuntime, lockdown) }
        } else {
            val saved by viewModel.dashboard.collectAsStateWithLifecycle()
            val routes by viewModel.routes.collectAsStateWithLifecycle()
            remember(probeRuntime, lockdown, saved.routingMode, saved.defaultRouteTarget, routes,
                networkPreferences, resumeRevision) { viewModel.privacyReport(probeRuntime, lockdown) }
        }
        NetworkPrivacyCenterDialog(
            systemAlwaysOn = probeRuntime.systemAlwaysOn,
            dns = viewModel.privacyDns.collectAsStateWithLifecycle().value,
            onCancel = { viewModel.cancelActiveDiagnosticProbe(); browserProbe.cancelPending() },
            downloadState = downloadState,
            onDownloadProbe = viewModel::runDownloadProbe,
            onOpenVpnSettings = onOpenVpnSettings,
            report = privacyReport,
            ipQualityState = ipQualityState,
            endpointState = commonEndpointState,
            browserResult = browserProbe.result.takeIf { browserOnCurrentPath },
            browserProbeRequest = expectedBrowserRequest,
            browserError = browserProbe.error,
            onRunFullCheck = {
                startBrowserCheck()
                viewModel.runIpQualityProbe()
            },
            onRunBrowserCheck = ::startBrowserCheck,
            onRunDnsCheck = viewModel::runDnsPathProbe,
            leaks = viewModel.leaks.collectAsStateWithLifecycle().value,
            onRunLeakCheck = viewModel::runLeakProbe,
            onRunExitCheck = viewModel::runExitOnlyProbe,
            onRunSitesCheck = viewModel::runSitesOnlyProbe,
            blockUdpStunEnabled = networkPreferences.blockUdpStun,
            onEnableBlockUdpStun = { viewModel.setBlockUdpStun(true) },
            ipv4OnlyEnabled = networkPreferences.ipv6Mode == Ipv6Mode.IPV4_ONLY,
            onSwitchIpv4Only = { viewModel.setIpv6Mode(Ipv6Mode.IPV4_ONLY) },
            canCreateBrowserProbe = ::currentBrowserPath,
            browserCheckEnabled = browserOnCurrentPath,
            onBrowserResult = {
                browserProbe.finish(expectedBrowserRequest, expectedRevision,
                    io.weave.client.core.vpn.VpnRuntimeState.snapshot.value.revision,
                    ::currentBrowserPath, noBrowserPath, result = it)
            },
            onBrowserError = {
                browserProbe.finish(expectedBrowserRequest, expectedRevision,
                    io.weave.client.core.vpn.VpnRuntimeState.snapshot.value.revision,
                    ::currentBrowserPath, noBrowserPath, error = it)
            },
            onDismiss = {
                showNetworkPrivacyCenter = false
                // Do not compare candidates from a closed dialog against a later exit.
                browserProbe.clear()
                viewModel.clearIpQualityState()
            },
        )
    }

    val updatePreview by viewModel.updatePreview.collectAsStateWithLifecycle()
    updatePreview?.let { preview ->
        val currentRoutes by viewModel.routes.collectAsStateWithLifecycle()
        val defaultTarget = viewModel.exitPickerStatus().defaultTarget
        var accepted by remember(preview.token) { mutableStateOf(false) }
        val affected = remember(currentRoutes, preview.subscriptionId, preview.removedNodeIds) {
            affectedPreviewApps(currentRoutes, preview.subscriptionId, preview.removedNodeIds)
        }
        val addedNames = remember(preview.addedNames) { preview.addedNames.take(100) }
        val removedNames = remember(preview.removedNames) { preview.removedNames.take(100) }
        val defaultAffected = defaultTarget?.let {
            it.subscriptionId == preview.subscriptionId && it.nodeId in preview.removedNodeIds } == true
        WeaveDialog(onDismissRequest = viewModel::discardUpdatePreview,
            title = { Text("订阅更新预览") },
            text = {
                LazyColumn(Modifier.heightIn(max = 450.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text("${preview.before} → ${preview.after}", translate = false) }
                    item { Text("确认前不会覆盖现有订阅；改名无法可靠确认时按新增和移除展示。") }
                    item(key = "added-heading") { Text("新增节点") }
                    itemsIndexed(addedNames, key = { index, name -> "add:$index:$name" }, contentType = { _, _ -> "diff-name" }) { _, name ->
                        Text(name, translate = false)
                    }
                    item(key = "removed-heading") { Text("移除节点") }
                    itemsIndexed(removedNames, key = { index, name -> "rem:$index:$name" }, contentType = { _, _ -> "diff-name" }) { _, name ->
                        Text(name, translate = false)
                    }
                    item(key = "affected-heading") { Text("受影响的应用规则") }
                    itemsIndexed(affected, key = { index, name -> "aff:$index:$name" }, contentType = { _, _ -> "diff-name" }) { _, name ->
                        Text(name, translate = false)
                    }
                    if (defaultAffected) item { Text("默认出口将失效，需要重新选择。", color = MaterialTheme.colorScheme.error) }
                    if (preview.audit.blocked) item {
                        Text(preview.audit.summary, color = MaterialTheme.colorScheme.error)
                        if (preview.audit.requiresNodeCountConfirmation) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = accepted, onCheckedChange = { accepted = it })
                                Text("我已核对异常数量变化，允许本次更新")
                            }
                        }
                    }
                }
            },
            confirmButton = { TextButton(enabled = preview.audit.canApply(accepted),
                onClick = { viewModel.confirmUpdatePreview(accepted) }) { Text("确认更新") } },
            dismissButton = { TextButton(onClick = viewModel::discardUpdatePreview) { Text("取消") } })
    }

    if (showRecoveryCenter) {
        val recoveryState by viewModel.recoveryState.collectAsStateWithLifecycle()
        RecoveryCenterDialog(
            recovery = recoveryState,
            onClearSafeMode = viewModel::clearRecoverySafeMode,
            onRefresh = viewModel::refreshRecoveryState,
            onDismiss = { showRecoveryCenter = false },
        )
    }

    if (showRoutingPresets) {
        RoutingPresetsDialog(
            overlayOwner = viewModel,
            load = viewModel::routingPresetSnapshot,
            save = viewModel::saveRoutingPresetSlot,
            apply = viewModel::applyRoutingPresetSnapshot,
            close = { showRoutingPresets = false },
        )
    }

    if (showPolicyPacks) {
        val policyPackState by rulesViewModel.policyPackState.collectAsStateWithLifecycle()
        val moduleReview by rulesViewModel.policyImportReview.collectAsStateWithLifecycle()
        val review = moduleReview
        if (review == null) {
            PolicyPackDialog(
                state = policyPackState,
                onImport = rulesViewModel::importPolicyPack,
                onToggle = rulesViewModel::setPolicyPackActive,
                onDelete = rulesViewModel::deletePolicyPack,
                onDismiss = {
                    rulesViewModel.discardPolicyImport()
                    showPolicyPacks = false
                },
            )
        } else {
            PolicyModulePreviewDialog(review, rulesViewModel::discardPolicyImport, rulesViewModel::confirmPolicyImport)
        }
    }

    if (showLocalRouteRules) {
        val localRouteRuleState by rulesViewModel.localRouteRuleState.collectAsStateWithLifecycle()
        LocalRouteRulesDialog(
            state = localRouteRuleState,
            onAdd = rulesViewModel::addLocalRouteRule,
            onBatch = rulesViewModel::commitRuleBatch,
            groups = localGroupNames,
            onGroupAdd = { type, value, group, done ->
                rulesViewModel.addLocalRuleTarget(type, value, io.weave.client.routing.LocalRuleAction.REJECT, group, done)
            },
            onToggle = rulesViewModel::setLocalRouteRuleEnabled,
            onDelete = rulesViewModel::deleteLocalRouteRule,
            onDismiss = { showLocalRouteRules = false },
        )
    }

    if (importDraft.visible) {
        val importState by viewModel.importState.collectAsStateWithLifecycle()
        ImportSubscriptionDialog(
            state = importState,
            onDismiss = {
                if (!importState.running) {
                    importDraft.close()
                    quickStart = quickStart.cancelAction()
                    viewModel.resetImportState()
                }
            },
            onImport = viewModel::importSubscription,
            onImportFile = viewModel::importSubscriptionFile,
            onImportQrImage = viewModel::importSubscriptionQrImage,
            onScanQr = viewModel::importSubscriptionQr,
            draft = importDraft,
            onClearError = { if (importState.error != null || importState.needsAccount) viewModel.resetImportState(importState) },
            onAccount = viewModel::retryImportWithAccount,
        )
    }

    if (showConnectionActions) {
        val dashboard by viewModel.dashboard.collectAsStateWithLifecycle()
        ConnectionActionsDialog(
            state = dashboard.connectionState, onDismiss = { showConnectionActions = false },
            onConnections = { showConnectionActions = false; showConnections = true },
            onRecords = { diagnose -> showConnectionActions = false; openRecords(diagnose) },
            onRecovery = { showConnectionActions = false; viewModel.refreshRecoveryState(); showRecoveryCenter = true },
        )
    }

    if (showProxyMigration) {
        val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
        val clientScanStatus by viewModel.installedAppsStatus.collectAsStateWithLifecycle()
        val importState by viewModel.clientImportState.collectAsStateWithLifecycle()
        ClientExportImportDialog(
            onRescan = { viewModel.ensureInstalledAppsLoaded(forceRefresh = true) },
            clients = installedApps.filter(InstalledApp::migrationCandidate),
            clientScanStatus = clientScanStatus,
            state = importState,
            onDismiss = {
                if (!importState.running) {
                    showProxyMigration = false
                    viewModel.resetClientImport()
                }
            },
            onPreviewFile = viewModel::previewClientImportFile,
            onPreviewText = viewModel::previewClientImportText,
            onConfirm = viewModel::applyClientImport,
            onReset = viewModel::resetClientImport,
            onPreviewQrImage = viewModel::previewClientImportQrImage,
            onListKaringSubscriptions = viewModel::listKaringSubscriptions,
            onQuickImportText = viewModel::quickImportClientText,
            karingBackupSupported = true,
            onPreviewSourceSelection = viewModel::previewClientSourceSelection,
            onConfirmSourceSelection = viewModel::applyClientSourceSelection,
            onOpenSubscription = { id ->
                showProxyMigration = false
                viewModel.resetClientImport()
                destination = Destination.SUBSCRIPTIONS
                managedSubscriptionId = id
                viewModel.openSubscriptionEditor(id)
            },
        )
    }

    if (showLanTransferDialog) {
        DisposableEffect(viewModel) {
            onDispose(viewModel::closeLanExportIfOpen)
        }
        val lanTransferState by viewModel.lanTransferState.collectAsStateWithLifecycle()
        val subscriptions = viewModel.displaySubscriptions()
        val transferEpoch by viewModel.groupProfileEpoch.collectAsStateWithLifecycle()
        // Drop stale selections and drafts across a full-profile restore.
        key(transferEpoch) {
            LanTransferDialog(
                state = lanTransferState,
                subscriptions = subscriptions,
                onDismiss = {
                    if (!lanTransferState.running) {
                        showLanTransferDialog = false
                        viewModel.stopLanExport()
                    }
                },
                onStartExport = viewModel::startLanExport,
                onStopExport = viewModel::stopLanExport,
                onImport = viewModel::importLanTransfer,
                onScanQr = viewModel::importLanTransferQr,
                fileDialog = { selected, close ->
                    SubscriptionFileDialog(selected, transferEpoch, viewModel.subscriptionFiles, viewModel::addSubscriptionFile, close)
                },
            )
        }
    }

    appPickerEpoch?.let { epoch ->
        val pickerResources = androidx.compose.ui.platform.LocalResources.current
        val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
        val installedAppsStatus by viewModel.installedAppsStatus.collectAsStateWithLifecycle()
        val routes by viewModel.routes.collectAsStateWithLifecycle()
        val unroutedApps = remember(installedApps, routes) {
            AppPickerFilter.unrouted(installedApps, routes, { it.packageName }, { it.packageName })
        }
        appPickerState.SaveableStateProvider("route-app-picker") {
            AppPickerDialog(
                apps = unroutedApps,
                categoryLabel = if (categoryPicker) categoryTarget?.let {
                    if (it.kind == RouteKind.FIXED || it.kind == RouteKind.GROUP) it.label
                    else localizedContentDescription(it.label)
                } ?: localizedContentDescription("代理") else null,
                status = installedAppsStatus,
                onRetry = { viewModel.ensureInstalledAppsLoaded(forceRefresh = true) },
                onDismiss = {
                    if (!routePickerSaving) {
                        appPickerState.removeState("route-app-picker")
                        appPickerEpoch = null
                    }
                },
                onBatch = { apps ->
                    if (!routePickerSaving) {
                        appPickerEpoch = null
                        editingRoute = appSelection(epoch, apps, pickerResources)
                    }
                },
                onSelect = onSelectApp@{ packageName ->
                    if (!routePickerSaving) {
                        val app = unroutedApps.firstOrNull { it.packageName == packageName } ?: return@onSelectApp
                        val target = categoryTarget
                        if (categoryPicker && target != null) {
                            routePickerSaving = true
                            viewModel.addAppRoute(epoch, app, target) { result ->
                                finishRouteChoice(result) {
                                    appPickerState.removeState("route-app-picker")
                                    appPickerEpoch = null
                                }
                            }
                        } else {
                            appPickerEpoch = null
                            editingRoute = appSelection(epoch, listOf(app), pickerResources)
                        }
                    }
                },
            )
        }
    }

    editingRoute?.let { route ->
        val healthOwner = remember { Any() }
        val favorites by viewModel.favoriteNodes.collectAsStateWithLifecycle()
        val subscriptions = viewModel.displaySubscriptions()
        val nodes by viewModel.nodes.collectAsStateWithLifecycle()
        val subscriptionHealth by viewModel.subscriptionHealth.collectAsStateWithLifecycle()
        val pickerStatus = viewModel.exitPickerStatus()
        val customGroups by viewModel.customGroups.collectAsStateWithLifecycle()
        RouteTargetDialog(
            favorites = favorites,
            onFavorite = viewModel::toggleFavoriteNode,
            onSubscriptionSelected = { viewModel.selectRouteHealthSubscription(healthOwner, it) },
            appName = route.appName,
            packageName = route.packageName,
            selectedTarget = route.target,
            proxyOnly = route.newApps.isNotEmpty() && categoryPicker && categoryTarget == null,
            subscriptions = subscriptions,
            nodes = nodes,
            health = subscriptionHealth,
            vpnConnected = pickerStatus.vpnConnected,
            onCheckHealth = { viewModel.checkRouteSubscriptionHealth(healthOwner, it) },
            onDismiss = {
                if (!routePickerSaving) {
                    editingRoute = null
                    if (route.newApps.isNotEmpty()) appPickerEpoch = route.epoch
                }
            },
            customGroups = customGroups,
            onSelect = { target ->
                if (!routePickerSaving) {
                    routePickerSaving = true
                    val completed: (Result<Unit>) -> Unit = { result ->
                        finishRouteChoice(result) {
                            if (route.newApps.isNotEmpty()) appPickerState.removeState("route-app-picker")
                            editingRoute = null
                        }
                    }
                    if (route.newApps.isEmpty()) viewModel.setRouteTarget(route.epoch, route.packageName, target, completed)
                    else viewModel.addAppRoutes(route.epoch, route.newApps, target, completed)
                }
            },
            onDelete = if (route.newApps.isNotEmpty()) null else {
                {
                    if (!routePickerSaving) {
                        routePickerSaving = true
                        viewModel.removeAppRoute(route.epoch, route.packageName) { result ->
                            finishRouteChoice(result) { editingRoute = null }
                        }
                    }
                }
            },
        )
    }

    // Nest a picker requested by a disconnected tool in that window, including after recreation.
    var toolPicker by rememberSaveable { mutableStateOf(false) }
    val routePicker: @Composable () -> Unit = {
        defaultRoutePickerEpoch?.let { epoch ->
            val healthOwner = remember { Any() }
            val favorites by viewModel.favoriteNodes.collectAsStateWithLifecycle()
            val pickerStatus = viewModel.exitPickerStatus()
            val subscriptions = viewModel.displaySubscriptions()
            val nodes by viewModel.nodes.collectAsStateWithLifecycle()
            val subscriptionHealth by viewModel.subscriptionHealth.collectAsStateWithLifecycle()
            val customGroups by viewModel.customGroups.collectAsStateWithLifecycle()
            DefaultRouteTargetDialog(
                favorites = favorites,
                onFavorite = viewModel::toggleFavoriteNode,
                onSubscriptionSelected = { viewModel.selectRouteHealthSubscription(healthOwner, it) },
                selectedTarget = pickerStatus.defaultTarget,
                subscriptions = subscriptions,
                nodes = nodes,
                health = subscriptionHealth,
                vpnConnected = pickerStatus.vpnConnected,
                onCheckHealth = { viewModel.checkRouteSubscriptionHealth(healthOwner, it) },
                onDismiss = {
                    if (!routePickerSaving) {
                        defaultRoutePickerEpoch = null
                        quickStart = quickStart.cancelAction()
                    }
                },
                onSelect = { target ->
                    if (!routePickerSaving) {
                        routePickerSaving = true
                        viewModel.setDefaultRouteTarget(epoch, target) { result ->
                            finishRouteChoice(result) {
                                defaultRoutePickerEpoch = null
                                quickStart = quickStart.selected {
                                    QuickStartPolicy.hasProxyTarget(target, usableGuideNodes(), viewModel.customGroups.value)
                                }
                            }
                        }
                    }
                },
                customGroups = customGroups,
            )
        }

        if (routePickerSaving) {
            WeaveDialog(
                onDismissRequest = {},
                text = {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
                        WeaveBusy(Modifier.size(20.dp))
                        Text("正在保存")
                    }
                },
                confirmButton = {},
            )
        }
        routePickerError?.let { error ->
            WeaveDialog(
                onDismissRequest = { routePickerError = null },
                title = { Text("未保存所选出口") },
                text = { Text(error) },
                confirmButton = { TextButton(onClick = { routePickerError = null }) { Text("返回") } },
            )
        }
    }
    if (!toolPicker) routePicker()
    LaunchedEffect(toolPicker, showDefaultRoutePicker, routePickerSaving) {
        if (toolPicker && !showDefaultRoutePicker && !routePickerSaving) toolPicker = false
    }

    externalImport?.let { preview ->
        val importState by viewModel.importState.collectAsStateWithLifecycle()
        androidx.compose.runtime.key(preview.id) {
            ExternalImportDialog(
                value = preview.value,
                running = ExternalImportPreviewOwner.isRunning(preview.id, importState.externalPreviewId, importState.running),
                blockedByOtherImport = ExternalImportPreviewOwner.isBlockedByOtherImport(
                    preview.id, importState.externalPreviewId, importState.running,
                ),
                error = importState.error.takeIf { ExternalImportPreviewOwner.owns(preview.id, importState.externalPreviewId) },
                onDismiss = {
                    if (ExternalImportPreviewOwner.owns(externalImport?.id, preview.id)) {
                        externalImport = null
                        viewModel.resetImportState()
                    }
                },
                onConfirm = { name ->
                    val currentImport = viewModel.importState.value
                    val completedOwner = currentImport.externalPreviewId.takeIf { currentImport.completedId != null }
                    if (ExternalImportPreviewOwner.canConfirm(externalImport?.id, preview.id, currentImport.running, completedOwner)) {
                        viewModel.importExternal(preview.value, name, preview.id)
                    }
                },
            )
        }
    }

    androidx.compose.runtime.CompositionLocalProvider(
        LocalConnectAction provides { requestConnect(allowDisconnect = false) },
        LocalOfflineBar provides { connect ->
            val dashboard by viewModel.dashboard.collectAsStateWithLifecycle()
            OfflineBar(dashboard, connect, {
                openDefaultRoutePicker()
                toolPicker = defaultRoutePickerEpoch != null
            }, viewModel::selectMode)
            if (toolPicker) {
                val activity = androidx.activity.compose.LocalActivity.current
                DisposableEffect(activity) {
                    onDispose {
                        if (activity?.isChangingConfigurations != true && toolPicker) {
                            defaultRoutePickerEpoch = null
                            toolPicker = false
                        }
                    }
                }
                routePicker()
            }
        },
    ) {
        if (showConnections) {
            ConnectionRuleHost(viewModel, rulesViewModel, localGroupNames) {
                val catalog by viewModel.nodes.collectAsStateWithLifecycle()
                ExitNamesHost(viewModel) { ConnectionsScreen(catalog) { showConnections = false } }
            }
        }

        if (showRecords) {
            val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
            val installedAppsStatus by viewModel.installedAppsStatus.collectAsStateWithLifecycle()
            ConnectionRuleHost(viewModel, rulesViewModel, localGroupNames) {
                ExitNamesHost(viewModel) {
                    NetworkRecordsScreen(installedApps, installedAppsStatus, recordsStartWithDiagnosis) { showRecords = false }
                }
            }
        }

        if (showMeasure) {
            val subscriptions = viewModel.displaySubscriptions()
            val nodes by viewModel.nodes.collectAsStateWithLifecycle()
            ExitNamesHost(viewModel) { MeasureScreen(subscriptions, nodes) { showMeasure = false } }
        }

        controlTool?.let { tool ->
            val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
            val installedAppsStatus by viewModel.installedAppsStatus.collectAsStateWithLifecycle()
            val nodes by viewModel.nodes.collectAsStateWithLifecycle()
            val close = { controlTool = null }
            when (tool) {
                ControlTool.APPS -> AppControlScreen(installedApps, installedAppsStatus, close)
                ControlTool.REPORT -> NodeReportScreen(nodes, close)
                ControlTool.CAPTURE -> CaptureScreen(installedApps, installedAppsStatus, close)
            }
        }

        when (routingTool) {
            RoutingTool.SERVICES -> {
                val dashboard by viewModel.dashboard.collectAsStateWithLifecycle()
                ServiceRoutesScreen(viewModel.serviceRoutes, dashboard.routingMode == RoutingMode.RULE, { routingTool = null }) { name, key, selected, done ->
                    val healthOwner = remember { Any() }
                    val favorites by viewModel.favoriteNodes.collectAsStateWithLifecycle()
                    val subscriptions = viewModel.displaySubscriptions()
                    val nodes by viewModel.nodes.collectAsStateWithLifecycle()
                    val subscriptionHealth by viewModel.subscriptionHealth.collectAsStateWithLifecycle()
                    val customGroups by viewModel.customGroups.collectAsStateWithLifecycle()
                    RouteTargetDialog(
                        favorites = favorites,
                        onFavorite = viewModel::toggleFavoriteNode,
                        onSubscriptionSelected = { viewModel.selectRouteHealthSubscription(healthOwner, it) },
                        appName = name,
                        packageName = key,
                        selectedTarget = selected,
                        subscriptions = subscriptions,
                        nodes = nodes,
                        health = subscriptionHealth,
                        vpnConnected = viewModel.exitPickerStatus().vpnConnected,
                        onCheckHealth = { viewModel.checkRouteSubscriptionHealth(healthOwner, it) },
                        onDismiss = { done(false, null) },
                        onSelect = { done(true, it) },
                        onDelete = if (selected == null) null else { { done(true, null) } },
                        customGroups = customGroups,
                    )
                }
            }
            RoutingTool.DUPLICATES -> {
                val preferences by viewModel.networkPreferences.collectAsStateWithLifecycle()
                DuplicateNodesScreen(preferences.strategyScope, preferences.mergeDuplicates, viewModel::setMergeDuplicates,
                    viewModel::duplicateNodes) { routingTool = null }
            }
            RoutingTool.OVERRIDE -> ConfigOverrideScreen(viewModel.configOverride) { routingTool = null }
            null -> Unit
        }

        if (showLogs) {
            LogsScreen(onDismiss = { showLogs = false })
        }
    }

    if (showRuleSets) {
        val ruleSetState by rulesViewModel.ruleSetState.collectAsStateWithLifecycle()
        RuleSetsScreen(
            state = ruleSetState,
            onSave = rulesViewModel::saveRuleSet,
            onRefreshAll = rulesViewModel::refreshAllRuleSets,
            onAutoRefresh = rulesViewModel::setRuleSetAutoRefresh,
            onRestore = rulesViewModel::restoreRuleSetHistory,
            onRotate = rulesViewModel::rotateRuleSetSigner,
            onToggle = rulesViewModel::setRuleSetEnabled,
            onDelete = rulesViewModel::deleteRuleSet,
            onDismiss = { showRuleSets = false },
        )
    }

    if (showCustomGroups) {
        val customGroups by viewModel.customGroups.collectAsStateWithLifecycle()
        val groupProfileEpoch by viewModel.groupProfileEpoch.collectAsStateWithLifecycle()
        val subscriptions = viewModel.displaySubscriptions()
        val nodes by viewModel.nodes.collectAsStateWithLifecycle()
        CustomGroupsScreen(
            groups = customGroups,
            subscriptions = subscriptions,
            nodes = nodes,
            profileEpoch = groupProfileEpoch,
            onSave = viewModel::saveCustomGroup,
            onDelete = viewModel::deleteCustomGroup,
            onDismiss = { showCustomGroups = false },
        )
    }

    if (showBackup) {
        val backupState by viewModel.backupState.collectAsStateWithLifecycle()
        BackupScreen(
            state = backupState,
            onExport = viewModel::exportBackup,
            onRead = viewModel::readBackup,
            onConfirmRestore = { viewModel.confirmRestore() },
            onRestoreScope = viewModel::confirmRestore,
            onWebDav = viewModel::exchangeBackup,
            onDismiss = {
                if (viewModel.discardBackupState()) showBackup = false
            },
        )
    }

    if (showManualBatch) ManualBatchDialog(viewModel::readManualBatch, viewModel::saveManualBatch) {
        showManualBatch = false
    }
    manualNodeAction?.let { rawId ->
        val id = rawId.takeIf(String::isNotEmpty)
        val copy = copyNodeId
        ManualNodeDialog(
            id = id, copying = copy != null,
            load = { viewModel.readManualNode(checkNotNull(id), copy) },
            save = { expected, draft -> viewModel.saveManualNode(id, copy != null, expected, draft) },
            close = { manualNodeAction = null; copyNodeId = null },
        )
    }

    managedSubscriptionId?.takeIf { manualNodeAction == null }?.let { subscriptionId ->
        // File replacement and URL edits must use the stored name even while the editor loads.
        val subscriptions by viewModel.subscriptions.collectAsStateWithLifecycle()
        val nodes by viewModel.nodes.collectAsStateWithLifecycle()
        val editorState by viewModel.editorState.collectAsStateWithLifecycle()
        // Beside its list on a tablet the page can be left for another tab, and an open subscription goes with it.
        LaunchedEffect(destination, editorState.running) {
            if (destination != Destination.SUBSCRIPTIONS && !editorState.running) {
                viewModel.closeSubscriptionEditor()
                managedSubscriptionId = null
            }
        }
        val subscriptionHealth by viewModel.subscriptionHealth.collectAsStateWithLifecycle()
        val exitStatus = viewModel.exitPickerStatus()
        val routes by viewModel.routes.collectAsStateWithLifecycle()
        val subscription = remember(subscriptions, subscriptionId) { subscriptions.firstOrNull { it.id == subscriptionId } }
        // Don't scan an entire multi-provider catalog on the UI thread just to open one editor.
        val selectNodes = remember(nodes, subscriptionId) { PickerProviderRows(nodes, subscriptionId, includeHidden = true)::get }
        val subscriptionNodes = rememberNodeProjection(nodes.size, selectNodes, selectNodes)
        val affectedRoutes = remember(routes, subscriptionId) { routes.count { it.target.subscriptionId == subscriptionId } }
        if (editorState.subscriptionId != subscriptionId) {
            val epoch by viewModel.groupProfileEpoch.collectAsStateWithLifecycle()
            LaunchedEffect(subscriptionId, epoch, subscription) {
                if (epoch != null && (subscription == null || !viewModel.openSubscriptionEditor(subscriptionId))) {
                    managedSubscriptionId = null
                }
            }
        } else if (subscription != null) {
            SubscriptionManagerDialog(
                subscription = subscription,
                nodes = subscriptionNodes.orEmpty(),
                nodesPending = subscriptionNodes == null,
                state = editorState,
                health = subscriptionHealth.takeIf {
                    it.subscriptionId == subscriptionId
                } ?: SubscriptionHealthState(subscriptionId = subscriptionId),
                vpnConnected = exitStatus.vpnConnected,
                onCheckHealth = { viewModel.checkSubscriptionHealth(subscriptionId) },
                nowMillis = remember(subscription) { System.currentTimeMillis() },
                // The update belongs to the list, which shows its progress and its result.
                onRefresh = if (!subscription.remote) null else ({
                    viewModel.closeSubscriptionEditor()
                    managedSubscriptionId = null
                    viewModel.refreshRemoteSubscription(subscriptionId)
                }),
                onDismiss = {
                    if (!editorState.running) {
                        viewModel.closeSubscriptionEditor()
                        managedSubscriptionId = null
                    }
                },
                optionsOwner = viewModel,
                onPreviewCheckpoint = { generation -> viewModel.previewSubscriptionCheckpoint(subscriptionId, generation) },
                onEditManualNode = { manualNodeAction = subscriptionId },
                onCopyNode = { node -> copyNodeId = node.id; manualNodeAction = subscriptionId },
                onRename = { name ->
                    viewModel.renameSubscription(subscriptionId, name)
                },
                onReplaceRemote = { name, url ->
                    viewModel.replaceSubscriptionRemote(subscriptionId, name, url)
                },
                onReplaceFile = { name, uri ->
                    viewModel.replaceSubscriptionFile(subscriptionId, name, uri)
                },
                affectedRouteCount = affectedRoutes,
                isDefaultRoute = exitStatus.defaultTarget?.subscriptionId == subscriptionId,
                onDelete = {
                    viewModel.deleteSubscription(subscriptionId) { deleted ->
                        if (deleted && managedSubscriptionId == subscriptionId) {
                            managedSubscriptionId = null
                        }
                    }
                },
            )
        }
    }
}

private data class OwnedExternalImport(
    val id: String,
    val value: io.weave.client.subscription.ExternalImport,
)

private fun appSelection(epoch: String, apps: List<InstalledApp>, resources: android.content.res.Resources): AppRouteSelection {
    val app = apps.singleOrNull()
    return AppRouteSelection(
        epoch,
        app?.packageName ?: apps.take(3).joinToString(" · ") { it.label },
        app?.label ?: resources.getString(R.string.batch_selected, apps.size),
        newApps = apps,
    )
}

private data class AppRouteSelection(
    val epoch: String,
    val packageName: String,
    val appName: String,
    val target: RouteTarget? = null,
    val newApps: List<InstalledApp> = emptyList(),
)

/**
 * Effects that are independent from the currently visible destination. Keeping their flow
 * collection in a child prevents dashboard/status emissions from invalidating the whole shell.
 */
@Composable
private fun DashboardEffects(
    viewModel: AppViewModel,
    snackbar: SnackbarHostState,
    onImportCompleted: (String?) -> Unit,
) {
    // Only the status message matters here; traffic ticks must not recompose this effect host.
    val dashboardState = viewModel.dashboard.collectAsStateWithLifecycle()
    val statusMessage by remember(dashboardState) { derivedStateOf { dashboardState.value.statusMessage } }
    val language by viewModel.language.collectAsStateWithLifecycle()
    val importState by viewModel.importState.collectAsStateWithLifecycle()

    val latestPackaged by rememberUpdatedState(LocalReleasedAppCopy.current)
    val latestResources by rememberUpdatedState(androidx.compose.ui.platform.LocalResources.current)
    val undo by viewModel.undoOffer.collectAsStateWithLifecycle()
    val undoLabel = androidx.compose.ui.res.stringResource(io.weave.client.R.string.power_undo)
    val deleted = rememberAppOwnedCopy()("订阅已删除")
    LaunchedEffect(undo, undoLabel) {
        val offer = undo ?: return@LaunchedEffect
        snackbar.currentSnackbarData?.dismiss()
        if (snackbar.showSnackbar(deleted, actionLabel = undoLabel,
                duration = androidx.compose.material3.SnackbarDuration.Indefinite) ==
            androidx.compose.material3.SnackbarResult.ActionPerformed) {
            viewModel.undoSubscriptionDeletion(offer)
        }
    }
    LaunchedEffect(statusMessage, language, undo) {
        statusMessage?.let { displayed ->
            if (undo != null && (displayed == undo?.message || displayed == "订阅已删除，正在安全更新运行配置")) {
                viewModel.dismissDisplayedMessage(displayed)
                return@LaunchedEffect
            }
            snackbar.showSnackbar(SkippedNodeNotice.decode(displayed)?.text(latestResources)
                ?: resolveAppOwnedCopy(displayed, language, staged = null, released = latestPackaged))
            viewModel.dismissDisplayedMessage(displayed)
        }
    }

    LaunchedEffect(Unit) {
        StatusBus.messages.collect { message ->
            snackbar.showSnackbar(resolveAppOwnedCopy(message, viewModel.language.value, staged = null, released = latestPackaged))
        }
    }

    val completion = importState.takeIf { it.completedId != null }
    LaunchedEffect(completion) {
        if (completion != null) {
            onImportCompleted(completion.externalPreviewId)
            viewModel.resetImportState(completion)
        }
    }
}

/**
 * Animates to [page] without letting a stray tap stop it halfway: a touch on the content during the
 * settle would otherwise leave the pager on whatever page was passing underneath.
 */
private suspend fun androidx.compose.foundation.pager.PagerState.settleTo(
    page: Int,
    animationSpec: androidx.compose.animation.core.AnimationSpec<Float> = WeaveMotion.settle(),
) {
    val layout = layoutInfo
    val span = (layout.pageSize + layout.pageSpacing).toFloat()
    val distance = (page - currentPage - currentPageOffsetFraction) * span
    if (span > 0f && kotlin.math.abs(distance) >= 1f) {
        scroll(androidx.compose.foundation.MutatePriority.PreventUserInput) {
            var moved = 0f
            androidx.compose.animation.core.animate(0f, distance, animationSpec = animationSpec) { value, _ ->
                moved += scrollBy(value - moved)
            }
        }
    }
    if (currentPage != page || currentPageOffsetFraction != 0f) scrollToPage(page)
}

/**
 * Moves to [page] the way a tab tap should: the next page slides in, a farther page is reached
 * directly. The pages in between are never composed or shown, which is what made long jumps stall.
 */
internal suspend fun androidx.compose.foundation.pager.PagerState.navigateToPage(page: Int, motion: TabJumpMotion) {
    val from = currentPage + currentPageOffsetFraction
    if (TabJumpPolicy.slides(from, page)) {
        settleTo(page, WeaveMotion.pageSlide())
        return
    }
    val token = motion.begin(from = from, to = page)
    try {
        kotlinx.coroutines.coroutineScope {
            val pill = launch {
                androidx.compose.animation.core.animate(from, page.toFloat(), animationSpec = WeaveMotion.pageJump()) { value, _ ->
                    motion.pill = value
                }
            }
            scrollToPage(page)
            // Let the arriving page compose and lay out while it is still transparent, so the fade
            // never starts on the frame that builds it.
            androidx.compose.runtime.withFrameNanos { }
            androidx.compose.animation.core.animate(0f, 1f, animationSpec = WeaveMotion.pageJump()) { value, _ ->
                motion.arrival = value
            }
            pill.join()
        }
    } finally {
        motion.end(token)
    }
}

internal object TabJumpPolicy {
    /** Neighbours (or a page already partly in view) slide; anything farther jumps. */
    fun slides(from: Float, to: Int): Boolean = kotlin.math.abs(to - from) <= 1.001f
}

/** Draw-phase state of a tab jump: where the dock pill is and how far the new page has arrived. */
internal class TabJumpMotion {
    var pill: Float? by mutableStateOf<Float?>(null)
    var arrival: Float by mutableStateOf(1f)
    var direction: Float by mutableStateOf(0f)
        private set
    var active: Boolean by mutableStateOf(false)
        private set
    private var owner: Long = 0L

    /** Starts a jump and returns its token; a cancelled jump that finishes late cannot reset a newer one. */
    fun begin(from: Float, to: Int): Long {
        owner++
        pill = from
        direction = kotlin.math.sign(to - from)
        arrival = 0f
        active = true
        return owner
    }

    fun end(token: Long) {
        if (token != owner) return
        pill = null
        arrival = 1f
        direction = 0f
        active = false
    }
}

/** Only the latest tap drives the pager; a newer tap or a dock swipe cancels the one in flight. */
internal class TabNavigationJob {
    private var job: kotlinx.coroutines.Job? = null

    val running: Boolean get() = job?.isActive == true

    fun replace(next: kotlinx.coroutines.Job) {
        val previous = job
        job = next
        if (previous !== next) previous?.cancel()
    }

    fun cancel() {
        job?.cancel()
        job = null
    }
}

private val TabJumpShift = 28.dp

internal class PagerNavigationGate {
    private var tabAnimations: Int = 0
    var scrubbing: Boolean = false
        private set
    private var scrubSettling: Boolean = false
    var scrubRevision: Long = 0L
        private set

    val busy: Boolean
        get() = scrubbing || scrubSettling || tabAnimations > 0

    fun beginTabAnimation() {
        tabAnimations++
    }

    fun endTabAnimation() {
        if (tabAnimations > 0) tabAnimations--
    }

    fun beginScrub(): Long {
        scrubRevision++
        scrubbing = true
        scrubSettling = false
        return scrubRevision
    }

    fun beginScrubSettle(): Long {
        scrubbing = false
        scrubSettling = true
        return scrubRevision
    }

    fun endScrubSettle(revision: Long): Boolean {
        if (revision != scrubRevision) return false
        scrubSettling = false
        return true
    }
}

@Composable
private fun AppViewModel.exitPickerStatus(): ExitPickerStatus {
    val source = dashboard
    val state = remember(source) { source.exitPickerStatuses() }
    val initial = remember(source) { source.value.exitPickerStatus() }
    return state.collectAsStateWithLifecycle(initialValue = initial).value
}

/** Contacted only by a tap on the diagnostics path, like the tests that already use this host. */
private val PATH_TARGET = io.weave.client.core.diagnostics.DiagnosisTarget(io.weave.client.core.diagnostics.MeasureEndpoints.LATENCY_HOST, 443)

@Composable
private fun rememberDiagnosticsGlance(viewModel: AppViewModel, inView: Boolean): DiagnosticsGlance {
    val app = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val runtime by io.weave.client.core.vpn.VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    val leaks by viewModel.leaks.collectAsStateWithLifecycle()
    val link by viewModel.linkCheck.collectAsStateWithLifecycle()
    val connected = runtime.state == ConnectionState.CONNECTED
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    val core by androidx.compose.runtime.produceState<Pair<Int?, Boolean?>>(null to null, connected, inView, owner) {
        if (!connected) value = null to null
        if (!connected || !inView) return@produceState
        val api = io.weave.client.core.diagnostics.CoreApi(app)
        owner.lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.RESUMED) {
            // The core is on this phone; nothing leaves it. Recording changes only on its own page.
            while (true) {
                val count = runCatching { api.connections().connections.size }
                val recording = runCatching { api.networkRecord().enabled }
                currentCoroutineContext().ensureActive()
                value = count.getOrNull() to recording.getOrNull()
                delay(GLANCE_MS)
            }
        }
    }
    val report = leaks.report?.takeUnless { leaks.stale }
    return DiagnosticsGlance(
        connected, core.first, core.second, link?.latencyMs,
        report?.let { "${it.confirmed}/${it.results.size}" },
        connectionRevision = runtime.revision,
    )
}

private const val GLANCE_MS = 5_000L
