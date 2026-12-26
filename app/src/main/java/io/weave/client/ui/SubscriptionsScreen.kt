package io.weave.client.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.selected
import io.weave.client.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.LongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.JoinInner
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import io.weave.client.apps.InstalledApp
import io.weave.client.domain.Subscription
import io.weave.client.ui.LocalWeaveLanguage
import androidx.compose.material.icons.rounded.Wifi

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
internal fun SubscriptionsScreen(
    subscriptions: List<Subscription>,
    migrationClients: List<InstalledApp>,
    onAdd: () -> Unit,
    onMigrate: () -> Unit,
    onTransfer: () -> Unit,
    refreshState: SubscriptionRefreshState,
    onRefresh: () -> Unit,
    onSubscriptionClick: (String) -> Unit,
    contentPadding: PaddingValues,
    onRefreshSubscription: ((String) -> Unit)? = null,
    onRetryFailed: ((Set<String>) -> Unit)? = null,
    nowMillis: Long? = null,
    onAddFrom: (ImportEntry) -> Unit = { onAdd() },
    onCancelRefresh: (() -> Unit)? = null,
    onCreateManual: (() -> Unit)? = null,
    reselectRevision: Int = 0,
    onTools: (() -> Unit)? = null,
    onRefreshMatching: ((Set<String>) -> Unit)? = null,
    onProxyRetry: ((String) -> Unit)? = null,
) {
    val focusManager = LocalFocusManager.current
    val copy = rememberAppOwnedCopy()
    val empty = subscriptions.isEmpty()
    // Search and source filter survive recreation; the chip is stored by name so the saved state
    // stays a plain string.
    var query by rememberSaveable { mutableStateOf("") }
    var sourceName by rememberSaveable { mutableStateOf(SubscriptionSourceFilter.ALL.name) }
    val source = SubscriptionSourceFilter.entries.firstOrNull { it.name == sourceName }
        ?: SubscriptionSourceFilter.ALL
    val term = query.trim()
    var options by remember { mutableStateOf(PlanOptions()) }
    val timeFilter = options.state == PlanState.SOON || options.state == PlanState.EXPIRED
    val stamp = if (timeFilter) rememberListClock(nowMillis, true).longValue else 0L
    val scope = remember(subscriptions, term, source, options, stamp) { Any() }
    val project = remember(scope) { { check: () -> Unit -> projectSubscriptions(subscriptions, term, source, options, stamp, check) } }
    val filtering = options != PlanOptions() || term.isNotEmpty() || source != SubscriptionSourceFilter.ALL
    // A refresh or insertion in the unfiltered library must keep the existing LazyColumn keys
    // all the way through the update so the current card remains under the user's finger.
    val projection = if (filtering) {
        rememberNodeProjection(subscriptions.size, scope, project, debounceMillis = if (term.isEmpty()) 0 else 90)
    } else remember(project) { project {} }
    val visible = projection?.rows.orEmpty()
    val hasRemote = remember(subscriptions) { subscriptions.any { it.remote } }
    val now = rememberListClock(nowMillis, projection?.hasTimeLabels == true)
    // Search only hides cards. Reconcile notices against the entire live library.
    val status = remember(refreshState, subscriptions) { refreshState.forLibrary(subscriptions) }
    val outcomeFor = remember(status.results) { subscriptionRefreshLookup(status.results) }
    val hasOutcomes = remember(status.running, status.results) {
        !status.running && status.results.any { !it.succeeded }
    }
    // The migration hint names a count only; detected package names stay on the device. Without
    // a detection the row title is self-explanatory, so there is no subtitle.
    val migrationSubtitle = if (migrationClients.isNotEmpty()) {
        "检测到 ${migrationClients.size} 个兼容客户端"
    } else {
        null
    }
    val totals = remember(subscriptions, now.longValue) { subscriptionTotals(subscriptions, now.longValue) }
    val listState = rememberSmoothLazyListState()
    var adding by rememberSaveable { mutableStateOf(false) }
    if (adding) AddSheet(migrationSubtitle, { adding = false }, onAddFrom, onCreateManual, onMigrate, onTransfer)
    fun resetFilters() {
        focusManager.clearFocus()
        options = PlanOptions()
        query = ""
        sourceName = SubscriptionSourceFilter.ALL.name
    }
    BackHandler(enabled = filtering) { resetFilters() }
    var handledReselect by remember { mutableIntStateOf(reselectRevision) }
    LaunchedEffect(reselectRevision) {
        if (reselectRevision != handledReselect) {
            handledReselect = reselectRevision
            resetFilters()
            listState.animateScrollToItem(0)
        }
    }
    SubscriptionPullRefresh(hasRemote, refreshState, onRefresh) {
        LazyColumn(
        state = listState,
        modifier = Modifier
            .weaveScrollRefreshRate(listState)
            .weaveCompactTitle("订阅", listState)
            .fillMaxSize()
            .padding(bottom = contentPadding.calculateBottomPadding())
            .testTag("subscription-list"),
        contentPadding = PaddingValues(
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + WeaveUiTokens.compactTitleHeight,
            bottom = 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        entranceItem("subscriptions", "header", 0) {
            SubscriptionsHeader(
                onTools = onTools,
                empty = empty,
                hasRemote = hasRemote,
                refreshing = refreshState.running,
                onRefresh = onRefresh,
                onAdd = { adding = true },
            )
        }

        if (status.running || status.message != null || hasOutcomes) {
            entranceItem("subscriptions", "refresh-status", 1) {
                RefreshStatus(status, onRefresh, onRetryFailed, onCancelRefresh)
            }
        }

        if (totals != null) item(key = "subscription:totals") {
            SubscriptionTotalsPanel(totals, now.longValue)
        }

        if (empty) {
            entranceItem("subscriptions", "empty", 2) {
                WeaveStateBlock(
                    title = "还没有订阅", icon = WeaveIcons.Servers, actionLabel = "添加订阅", onAction = { adding = true },
                    modifier = Modifier.padding(top = 72.dp),
                )
            }
        } else {
            if (filtering || subscriptions.size >= FIND_FROM) entranceItem("subscriptions", "find", 4, contentType = "subscription-find") {
                SubscriptionFindControls(
                    actions = {
                        if (filtering && !status.running && onRefreshMatching != null) {
                            RefreshMatching(visible, onRefreshMatching)
                        }
                    },
                    options = options,
                    onOptions = { options = it },
                    query = query,
                    onQueryChange = { query = boundedSearchInput(it, MAX_QUERY_LENGTH) },
                    source = source,
                    onSourceChange = {
                        focusManager.clearFocus()
                        sourceName = it.name
                    },
                    onSearchDone = { focusManager.clearFocus() },
                    found = if (filtering && projection != null) copy("显示 ${visible.size} / ${subscriptions.size} 个订阅") else null,
                )
            }
            if (projection == null) {
                item(key = "subscription:loading") {
                    LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal))
                }
            } else if (visible.isEmpty()) {
                entranceItem("subscriptions", "no-match", 5, contentType = "subscription-no-match") {
                    NoMatchingSubscriptions(onClear = ::resetFilters)
                }
            }
            itemsIndexed(
                items = visible,
                key = { _, it -> it.id },
                contentType = { _, _ -> "subscription-card" },
            ) { index, subscription ->
                SubscriptionCard(
                    modifier = EntranceRowSlots.SUBSCRIPTIONS.key(index)?.let { Modifier.weaveEntrance(it, 5 + index, enabled = true) } ?: Modifier,
                    subscription = subscription,
                    // Only time-dependent, composed rows subscribe to the minute tick.
                    nowMillis = if (subscription.hasTimeLabel()) now.longValue else 0L,
                    refreshResult = outcomeFor(subscription.id),
                    refreshing = refreshState.running && refreshState.currentId == subscription.id,
                    refreshEnabled = !refreshState.running,
                    onClick = { focusManager.clearFocus(); onSubscriptionClick(subscription.id) },
                    // Only a declared remote source can be fetched again; local files have no URL.
                    onProxyRetry = onProxyRetry?.takeIf { subscription.remote }?.let { retry -> { retry(subscription.id) } },
                    onRefresh = onRefreshSubscription?.takeIf { subscription.remote }
                        ?.let { refresh -> { refresh(subscription.id) } },
                )
            }
        }
    }
    }
}

/** Do not attach nested scroll, animate, or show an indicator when no source can refresh. */
@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@Composable
private fun SubscriptionPullRefresh(
    hasRemote: Boolean,
    refreshState: SubscriptionRefreshState,
    onRefresh: () -> Unit,
    content: @Composable () -> Unit,
) {
    if (!hasRemote) {
        content()
        return
    }
    val pullState = androidx.compose.material3.pulltorefresh.rememberPullToRefreshState()
    val statusBarTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    // Pulling down refreshes every remote subscription, the same action as the header button.
    androidx.compose.material3.pulltorefresh.PullToRefreshBox(
        isRefreshing = refreshState.running,
        onRefresh = { if (!refreshState.running) onRefresh() },
        state = pullState,
        modifier = Modifier.fillMaxSize().testTag("subscription-pull-refresh"),
        indicator = {
            androidx.compose.material3.pulltorefresh.PullToRefreshDefaults.Indicator(
                state = pullState,
                isRefreshing = refreshState.running,
                containerColor = MaterialTheme.colorScheme.surface,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = statusBarTop),
            )
        },
    ) {
        content()
    }
}

/** The empty state already has the primary import action. */
@Composable
private fun SubscriptionsHeader(
    onTools: (() -> Unit)?,
    empty: Boolean,
    hasRemote: Boolean,
    refreshing: Boolean,
    onRefresh: () -> Unit,
    onAdd: () -> Unit,
) {
    LibraryHeader(
        title = "订阅",
        modifier = Modifier.tuck(top = WeaveUiTokens.largeTitleRise, bottom = 4.dp),
    ) {
        if (onTools != null) HeaderActionButton(
            icon = Icons.Rounded.Tune,
            contentDescription = androidx.compose.ui.res.stringResource(io.weave.client.R.string.power_tools),
            onClick = onTools,
        )
        if (hasRemote || refreshing) HeaderActionButton(
            icon = Icons.Rounded.Sync,
            contentDescription = localizedContentDescription("刷新远程订阅"),
            onClick = onRefresh,
            enabled = !refreshing,
            busy = refreshing,
            modifier = Modifier.testTag("subscription-refresh-all"),
        )
        if (!empty) HeaderActionButton(
            icon = Icons.Rounded.Add,
            contentDescription = localizedContentDescription("添加订阅"),
            onClick = onAdd,
            emphasized = true,
        )
    }
}

/** Every way to add nodes, in one place. */
@Composable
private fun AddSheet(
    migrationSubtitle: String?,
    onDismiss: () -> Unit,
    onAddFrom: (ImportEntry) -> Unit,
    onCreateManual: (() -> Unit)?,
    onMigrate: () -> Unit,
    onTransfer: () -> Unit,
) {
    fun leave(action: () -> Unit) { onDismiss(); action() }
    WeaveSheet(onDismiss, Modifier.testTag("subscription-add-sheet"), title = "添加订阅") {
        AddMethodTiles({ kind -> leave { onAddFrom(kind) } }, Modifier.padding(horizontal = 6.dp, vertical = 8.dp))
        if (onCreateManual != null) WeaveActionRow(
            Icons.Rounded.Tune, androidx.compose.ui.res.stringResource(io.weave.client.R.string.net_manual_add), { leave(onCreateManual) },
        )
        WeaveActionRow(Icons.Rounded.SyncAlt, "从其他客户端迁移", { leave(onMigrate) }, supporting = migrationSubtitle)
        WeaveActionRow(Icons.Rounded.Wifi, "订阅互传", { leave(onTransfer) })
    }
}

/** The guide, the library and the import form share these entries. */
@Composable
internal fun AddMethodTiles(
    onAddFrom: (ImportEntry) -> Unit,
    modifier: Modifier = Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal),
    entries: List<ImportEntry> = ImportEntry.entries,
    enabled: Boolean = true,
    onPage: Boolean = false,
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        // Side by side while the labels fit, otherwise two by two.
        val perRow = if (maxWidth / LocalDensity.current.fontScale / entries.size < 64.dp) 2 else entries.size
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            entries.chunked(perRow).forEach { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    line.forEach { AddMethodTile(Modifier.weight(1f), it, enabled, onPage, onAddFrom) }
                    repeat(perRow - line.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun AddMethodTile(modifier: Modifier, kind: ImportEntry, enabled: Boolean, onPage: Boolean, onAddFrom: (ImportEntry) -> Unit) {
    val (label, icon) = when (kind) {
        ImportEntry.LINK -> rememberAppOwnedCopy()("链接") to AddMethodIcons.link
        ImportEntry.SCAN -> androidx.compose.ui.res.stringResource(io.weave.client.R.string.import_scan) to AddMethodIcons.qr
        ImportEntry.IMAGE -> androidx.compose.ui.res.stringResource(io.weave.client.R.string.import_image) to AddMethodIcons.image
        ImportEntry.FILE -> rememberAppOwnedCopy()("文件") to AddMethodIcons.file
    }
    WeaveTile(label, icon, modifier.testTag("subscription-add-${kind.name}"), enabled, onPage = onPage) { onAddFrom(kind) }
}

/** An icon over its name: one of a few ways to go on, shown side by side. The label is already translated. */
@Composable
internal fun WeaveTile(
    label: String, icon: ImageVector, modifier: Modifier = Modifier, enabled: Boolean = true,
    /** Null for a plain action; otherwise one of a set, of which one is chosen. */
    selected: Boolean? = null,
    /** On the canvas a tile is a white card; on a white sheet it needs a tint to show at all. */
    onPage: Boolean = selected != null,
    onClick: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(WeaveUiTokens.radiusMedium)
    Column(
        modifier
            .pressScale(interaction, pressedScale = 0.96f)
            .clip(shape)
            .then(
                if (selected == true) Modifier.background(weaveSelectedColor())
                // Among a set on a page, the ones not chosen lie flat so the chosen one stands out.
                else if (isGraphite()) Modifier.background(if (selected == null) Graphite.raised else scheme.surface)
                else Modifier.background(if (onPage) scheme.surface else lerp(scheme.surface, scheme.primaryContainer, 0.5f)),
            )
            .then(when {
                selected == true -> Modifier.border(1.dp, scheme.primary.copy(alpha = 0.6f), shape)
                onPage -> Modifier.border(0.5.dp, weaveRimBrush(), shape)
                else -> Modifier
            })
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current,
                enabled = enabled,
                role = if (selected == null) Role.Button else Role.Tab,
                onClick = onClick,
            )
            .then(if (selected == null) Modifier else Modifier.semantics { this.selected = selected })
            .heightIn(min = 88.dp)
            .padding(horizontal = 4.dp, vertical = 14.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically),
    ) {
        Icon(icon, contentDescription = null, tint = if (enabled) scheme.primary else scheme.outline, modifier = Modifier.size(24.dp))
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, translate = false,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center)
    }
}

internal object AddMethodIcons {
    val link by lazy {
        strokeIcon(
            "add-link",
            "M10 14a4 4 0 0 0 5.6 0l3-3a4 4 0 0 0-5.6-5.6l-1 1",
            "M14 10a4 4 0 0 0-5.6 0l-3 3a4 4 0 0 0 5.6 5.6l1-1",
        )
    }
    val qr by lazy {
        strokeIcon(
            "add-qr",
            "M5.5 4h3a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-3a1.5 1.5 0 0 1-1.5-1.5v-3a1.5 1.5 0 0 1 1.5-1.5z",
            "M15.5 4h3a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-3a1.5 1.5 0 0 1-1.5-1.5v-3a1.5 1.5 0 0 1 1.5-1.5z",
            "M5.5 14h3a1.5 1.5 0 0 1 1.5 1.5v3a1.5 1.5 0 0 1-1.5 1.5h-3a1.5 1.5 0 0 1-1.5-1.5v-3a1.5 1.5 0 0 1 1.5-1.5z",
            "M14 14h2v2M20 14v.01M14 20h.01M17 17v3h3",
        )
    }
    val file by lazy { strokeIcon("add-file", "M7 3h7l5 5v13H7z", "M14 3v5h5") }
    val image by lazy {
        strokeIcon(
            "add-image",
            "M6.5 4h11A2.5 2.5 0 0 1 20 6.5v11a2.5 2.5 0 0 1-2.5 2.5h-11A2.5 2.5 0 0 1 4 17.5v-11A2.5 2.5 0 0 1 6.5 4z",
            "M8.2 9.2h.01M4.5 17l4.6-4.4 3.4 3.2 2.7-2.6 4.6 4.2",
        )
    }
    val alert by lazy { strokeIcon("subscription-alert", "M12 7v6M12 17h.01") }
}

/**
 * One status line for the bulk refresh: progress while running, a retry action after failures
 * and a quiet confirmation otherwise. The view model owns the messages; this only presents them.
 */
@Composable
private fun RefreshStatus(
    refreshState: SubscriptionRefreshState,
    onRetry: () -> Unit,
    onRetryFailed: ((Set<String>) -> Unit)?,
    onCancelRefresh: (() -> Unit)?,
) {
    val copy = rememberAppOwnedCopy()
    val modifier = Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal)
    val names = remember(refreshState.running, refreshState.results) {
        SubscriptionRefreshNoticeNames.collect(
            refreshState.running,
            refreshState.results,
            { it.succeeded },
            { it.reviewRequired },
            { it.name },
        )
    }
    val failedNames = names.failed()
    val reviewNames = names.review()
    when {
        refreshState.running -> {
            val processed = if (refreshState.total > 0) {
                refreshState.completed + refreshState.failed + refreshState.reviewCount
            } else {
                0
            }
            val progress = if (refreshState.total > 0) {
                processed.toFloat() / refreshState.total
            } else {
                null
            }
            Surface(
                modifier = modifier.fillMaxWidth(),
                shape = RoundedCornerShape(WeaveUiTokens.actionRadius),
                color = weaveToneContainer(WeaveStatusTone.PROGRESS),
            ) {
                Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)) {
                    Text(
                        text = if (refreshState.total > 0) {
                            listOf(
                                copy("正在刷新"),
                                refreshState.currentName?.let { subscriptionDisplayName(it) } ?: copy("远程订阅"),
                            ).joinToString(" ") + " · ${processed}/${refreshState.total}"
                        } else {
                            copy(refreshState.message ?: "正在刷新")
                        },
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        translate = false,
                    )
                    Spacer(Modifier.height(10.dp))
                    if (progress != null) {
                        LinearProgressIndicator(
                            progress = { progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().clip(CircleShape),
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().clip(CircleShape))
                    }
                    if (refreshState.canCancel && onCancelRefresh != null) {
                        TextButton(onClick = onCancelRefresh, modifier = Modifier.align(Alignment.End)) {
                            Text("取消")
                        }
                    }
                }
            }
        }
        // Per-source failures: name the providers (never URLs) and retry only those.
        failedNames.isNotEmpty() -> FailedRefreshNotice(
            message = listOfNotNull(
                refreshState.message?.let { copy(it) },
                copy("以下订阅更新失败") + ": " + failedNameList(failedNames, copy),
                reviewNames.takeIf { it.isNotEmpty() }?.let {
                    copy("以下订阅需确认更新") + ": " + failedNameList(it, copy)
                },
            ).joinToString("\n"),
            onRetryFailed = onRetryFailed?.let { retry -> { retry(refreshState.failedIds) } },
            modifier = modifier,
        )
        reviewNames.isNotEmpty() -> WeaveNotice(
            icon = WeaveIcons.Info,
            title = refreshState.persistentNotice,
            message = copy("以下订阅需确认更新") + ": " + failedNameList(reviewNames, copy),
            translateMessage = false,
            tone = WeaveStatusTone.NEUTRAL,
            modifier = modifier,
        )
        // Legacy state without per-source results keeps the original whole-list retry.
        refreshState.failed > 0 && refreshState.results.isEmpty() -> WeaveNotice(
            icon = Icons.Rounded.Warning,
            message = refreshState.message.orEmpty(),
            tone = WeaveStatusTone.CRITICAL,
            modifier = modifier,
            actionLabel = "重试",
            onAction = onRetry,
        )
        else -> WeaveNotice(
            icon = WeaveIcons.Info,
            message = refreshState.message.orEmpty(),
            tone = WeaveStatusTone.NEUTRAL,
            modifier = modifier,
        )
    }
}

@Composable
private fun ImportOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .pressScale(interaction, pressedScale = 0.985f)
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = WeaveUiTokens.rowVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeaveIconTile(
            icon = icon,
            container = MaterialTheme.colorScheme.secondaryContainer,
            tint = MaterialTheme.colorScheme.onSecondaryContainer,
        )
        Spacer(Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            if (subtitle != null) {
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Icon(
            Icons.Rounded.ChevronRight,
            contentDescription = null,
            modifier = Modifier.size(WeaveUiTokens.iconSize).mirrorInRtl(),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun SubscriptionCard(
    subscription: Subscription,
    nowMillis: Long,
    refreshResult: SubscriptionRefreshResult?,
    refreshing: Boolean,
    refreshEnabled: Boolean,
    onClick: () -> Unit,
    onRefresh: (() -> Unit)?,
    onProxyRetry: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val copy = rememberAppOwnedCopy()
    val quota = subscription.quota
    val expiry = subscriptionExpiryStatus(quota?.expireAtMillis, nowMillis)
    val outcome = refreshResult?.succeeded
    val failed = outcome == false && !refreshResult.reviewRequired

    LiquidGlassPanel(
        modifier = modifier
            .padding(horizontal = WeaveUiTokens.screenHorizontal)
            .fillMaxWidth()
            .testTag("subscription-card-${subscription.id}"),
        shape = RoundedCornerShape(WeaveUiTokens.panelRadius),
        onClick = onClick,
    ) {
        Row(
            Modifier.padding(start = 16.dp, end = 12.dp, top = 12.dp, bottom = 12.dp)
                // An expired plan steps back; one about to expire keeps its full weight.
                .graphicsLayer { alpha = if (expiry == SubscriptionExpiryStatus.EXPIRED) 0.55f else 1f },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    // The user's own subscription name leads and is never translated.
                    Text(
                        subscription.name,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium,
                        color = if (subscription.enabled) scheme.onSurface else scheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        translate = false,
                    )
                    SubscriptionExpiryTag(subscription, expiry, nowMillis)
                }
                SubscriptionUsage(subscription)
                val tag = "subscription-outcome-${subscription.id}"
                when {
                    refreshing -> Text("正在刷新", color = scheme.primary, fontSize = 12.sp, modifier = Modifier.testTag(tag))
                    refreshResult?.reviewRequired == true -> AttentionChip("需确认更新", Modifier.padding(top = 4.dp), textTag = tag)
                    failed -> AttentionChip("更新失败", Modifier.padding(top = 4.dp), textTag = tag)
                    outcome == true -> Text("已更新", color = scheme.onSurfaceVariant, fontSize = 12.sp, modifier = Modifier.testTag(tag))
                    !subscription.enabled -> WeaveStatusPill(
                        text = "已停用", tone = WeaveStatusTone.NEUTRAL, modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (failed) FlowRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (onRefresh != null) Button(
                        onClick = onRefresh,
                        enabled = refreshEnabled,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("subscription-retry-${subscription.id}"),
                    ) {
                        Text("重试", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                    }
                    if (onProxyRetry != null) TextButton(onClick = onProxyRetry, enabled = refreshEnabled,
                        modifier = Modifier.heightIn(min = 48.dp).testTag("subscription-proxy-retry-${subscription.id}")) {
                        Text("走代理重试", fontSize = 13.sp)
                    }
                }
                if (failed && onProxyRetry != null) Text("节点服务商可见订阅域名", color = scheme.onSurfaceVariant, fontSize = 12.sp)
            }
            Spacer(Modifier.width(12.dp))
            // Nothing to measure and nothing to fetch again: the row only opens its page.
            if (onRefresh == null && (quota == null || quota.totalBytes <= 0)) {
                Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = scheme.onSurfaceVariant.copy(alpha = 0.7f),
                    modifier = Modifier.padding(end = 4.dp).size(WeaveUiTokens.iconSize).mirrorInRtl())
            } else SubscriptionRing(
                quota = quota, nowMillis = nowMillis, enabled = subscription.enabled, busy = refreshing,
                modifier = Modifier.size(48.dp).then(
                    if (quota == null || quota.totalBytes <= 0) Modifier
                    else Modifier.testTag("subscription-quota-${subscription.id}").progressSemantics(quota.usedFraction),
                ),
            ) {
                if (onRefresh != null) {
                        val updateLabel = copy("更新订阅") + " " + subscription.name
                        val busyLabel = copy("正在刷新")
                        IconButton(
                            onClick = onRefresh,
                            enabled = refreshEnabled,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("subscription-refresh-${subscription.id}")
                                .semantics {
                                    contentDescription = updateLabel
                                    if (refreshing) stateDescription = busyLabel
                                },
                        ) {
                            Icon(
                                Icons.Rounded.Sync, contentDescription = null, modifier = Modifier.size(18.dp),
                                tint = scheme.onSurfaceVariant.copy(alpha = if (refreshing) 0.3f else 0.75f),
                            )
                        }
                }
            }
        }
    }
}

@Composable
private fun SubscriptionTotalsPanel(totals: SubscriptionTotals, now: Long) {
    val copy = rememberAppOwnedCopy()
    val scheme = MaterialTheme.colorScheme
    val amount = totals.remaining?.let(io.weave.client.domain.TrafficFormat::bytes)
    LiquidGlassPanel(
        Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal).fillMaxWidth().testTag("subscription-totals"),
    ) {
    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            itemVerticalAlignment = Alignment.Bottom) {
            if (amount != null) TotalsFigure(copy("总余量"), Alignment.Start) {
                Text(amount, translate = false, style = MaterialTheme.typography.headlineLarge.merge(TabularNumbers).copy(fontSize = 30.sp, lineHeight = 38.sp, fontWeight = FontWeight.Medium))
            }
            totals.expiry?.let { expiry ->
                val tag = LocalStagedWeaveLocale.current?.languageTag ?: LocalReleasedAppCopy.current?.renderer?.languageTag
                    ?: LocalWeaveLanguage.current.localeTag
                val zone = java.util.TimeZone.getDefault()
                val date = remember(tag, expiry, zone) {
                    java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM, java.util.Locale.forLanguageTag(tag))
                        .apply { timeZone = zone }.format(java.util.Date(expiry))
                }
                val due = expiry > now
                TotalsFigure(copy(if (due) "最近到期" else "已到期"), if (amount == null) Alignment.Start else Alignment.End) {
                    Text(date, style = MaterialTheme.typography.titleMedium.merge(TabularNumbers),
                        color = if (due) scheme.onSurface else scheme.error, translate = false)
                }
            }
        }
        if (amount != null) LinearProgressIndicator(progress = { totals.fraction },
            modifier = Modifier.fillMaxWidth().clearAndSetSemantics {})
    }
    }
}

/** A figure under its name, read out as one. */
@Composable
private fun TotalsFigure(label: String, align: Alignment.Horizontal, value: @Composable () -> Unit) {
    Column(Modifier.semantics(mergeDescendants = true) {}, horizontalAlignment = align, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp, translate = false)
        value()
    }
}

/** One quiet line: what is left when the provider reports it, otherwise the nodes. */
@Composable
private fun SubscriptionUsage(subscription: Subscription) {
    val scheme = MaterialTheme.colorScheme
    val copy = rememberAppOwnedCopy()
    val quota = subscription.quota
    val small = MaterialTheme.typography.bodySmall.merge(TabularNumbers)
    val total = quota?.totalBytes?.takeIf { it > 0 }?.let { io.weave.client.domain.TrafficFormat.bytes(it) }
    // A missing total is never presented as unlimited or as "0 B" left.
    if (quota != null && (total != null || quota.usedBytes > 0)) {
        val used = io.weave.client.domain.TrafficFormat.bytes(quota.usedBytes)
        val left = subscription.remainingBytes?.let { io.weave.client.domain.TrafficFormat.bytes(it) }
        val line = when {
            total == null -> copy("已用") + " " + used
            left == null -> "$used / $total"
            else -> androidx.compose.ui.res.stringResource(R.string.sp_left, left) + " / " + total
        }
        val spoken = copy("已用") + " " + if (total != null) "$used / $total" else used
        Text(
            line, color = scheme.onSurfaceVariant, style = small, fontSize = 13.sp, lineHeight = 18.sp, translate = false,
            modifier = Modifier.testTag("subscription-usage-${subscription.id}").semantics { contentDescription = spoken },
        )
    } else {
        Text("${subscription.nodeCount} 个节点", color = scheme.onSurfaceVariant, style = small, fontSize = 13.sp, lineHeight = 18.sp)
    }
}

/** Days left beside the name once they are few. The date itself is read out here and drawn on the plan's own page. */
@Composable
private fun SubscriptionExpiryTag(subscription: Subscription, expiry: SubscriptionExpiryStatus, nowMillis: Long) {
    val copy = rememberAppOwnedCopy()
    val expireAt = subscription.quota?.expireAtMillis
    if (expiry == SubscriptionExpiryStatus.UNKNOWN || expireAt == null) return
    val language = LocalWeaveLanguage.current
    val staged = LocalStagedWeaveLocale.current
    val released = LocalReleasedAppCopy.current
    val zone = java.util.TimeZone.getDefault()
    val until = remember(expireAt, expiry, language, staged, released, zone) {
        subscriptionExpiryText(expireAt, expiry, language, staged, released, zone)
    }
    val tag = Modifier.testTag("subscription-expiry-${subscription.id}")
    val expired = expiry == SubscriptionExpiryStatus.EXPIRED
    if (!expired && expiry != SubscriptionExpiryStatus.EXPIRING_SOON) {
        Spacer(tag.size(1.dp).semantics { text = androidx.compose.ui.text.AnnotatedString(until) })
        return
    }
    val days = ((expireAt - nowMillis + DAY_MS - 1) / DAY_MS).coerceAtLeast(1)
    WeaveToneTag(
        if (expired) copy("已到期") else androidx.compose.ui.res.stringResource(R.string.mt_days, days.toString()),
        if (expired) WeaveStatusTone.NEUTRAL else WeaveStatusTone.CAUTION,
        tag.clearAndSetSemantics { text = androidx.compose.ui.text.AnnotatedString(until) },
    )
}

/** A tag for a subscription that needs the user: failed or awaiting review. */
@Composable
private fun AttentionChip(text: String, modifier: Modifier = Modifier, textTag: String? = null) = WeaveToneTag(
    text, WeaveStatusTone.CAUTION, modifier, translate = true, icon = AddMethodIcons.alert,
    textModifier = if (textTag != null) Modifier.testTag(textTag) else Modifier,
)

private const val MAX_QUERY_LENGTH = 120
/** Fewer cards fit on one screen and need neither search nor filters. */
private const val FIND_FROM = 5
private const val MAX_FAILED_NAMES = 3
private const val DAY_MS = 86_400_000L
private const val CLOCK_TICK_MS = 60_000L

private val SUBSCRIPTION_FILTERS = listOf(
    SubscriptionSourceFilter.ALL to "全部来源",
    SubscriptionSourceFilter.REMOTE to "远程来源",
    SubscriptionSourceFilter.LOCAL to "本地来源",
)

/**
 * The one wall clock for the whole list, so cards never run timers of their own. A fixed value
 * (tests) is used as is; otherwise it refreshes on each resume and then at most once a minute,
 * and `repeatOnLifecycle` cancels the loop when the screen stops, so nothing polls in the background.
 */
@Composable
private fun rememberListClock(fixedMillis: Long?, hasTimeLabels: Boolean): LongState {
    val owner = LocalLifecycleOwner.current
    val current = remember { mutableLongStateOf(fixedMillis ?: System.currentTimeMillis()) }
    LaunchedEffect(owner, fixedMillis, hasTimeLabels) {
        if (fixedMillis != null || !hasTimeLabels) return@LaunchedEffect
        owner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                current.longValue = System.currentTimeMillis()
                delay(CLOCK_TICK_MS)
            }
        }
    }
    return if (fixedMillis == null) current else remember(fixedMillis) { mutableLongStateOf(fixedMillis) }
}

/** Provider names only, capped so a bulk failure cannot flood the notice. */
private fun failedNameList(names: List<String>, copy: (String) -> String): String {
    val distinct = names.distinct()
    val shown = distinct.take(MAX_FAILED_NAMES).joinToString(", ")
    val rest = distinct.size - MAX_FAILED_NAMES
    return if (rest > 0) shown + " · " + copy("另有 $rest 个") else shown
}

@Composable
private fun SubscriptionFindControls(
    actions: @Composable () -> Unit,
    options: PlanOptions,
    onOptions: (PlanOptions) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    source: SubscriptionSourceFilter,
    onSourceChange: (SubscriptionSourceFilter) -> Unit,
    onSearchDone: () -> Unit,
    /** Spoken, not drawn: the cards already show what is left. */
    found: String? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(end = WeaveUiTokens.screenHorizontal - WeaveUiTokens.headerActionSlack), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                if (found != null) Box(Modifier.matchParentSize().testTag("subscription-count").semantics {
                    text = androidx.compose.ui.text.AnnotatedString(found)
                    liveRegion = LiveRegionMode.Polite
                })
                LibrarySearchField("搜索订阅名称", "subscription-search", query, onQueryChange, onSearchDone, endPadding = WeaveUiTokens.headerActionSlack * 2)
            }
            actions()
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = WeaveUiTokens.screenHorizontal + 2.dp, end = WeaveUiTokens.screenHorizontal)
                .horizontalScroll(rememberScrollState()).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            LibraryTools("plan-tools", options, PlanOptions(), onOptions) { draft, change ->
                ToolChoices(R.string.library_state, PlanState.entries, draft.state, {
                    when (it) {
                        PlanState.ANY -> R.string.library_all
                        PlanState.ENABLED -> R.string.library_enabled
                        PlanState.DISABLED -> R.string.library_disabled
                        PlanState.SOON -> R.string.library_soon
                        PlanState.EXPIRED -> R.string.library_expired
                        PlanState.LOW -> R.string.library_low
                    }
                }) { change(draft.copy(state = it)) }
                ToolChoices(R.string.library_sort, PlanOrder.entries, draft.order, {
                    when (it) {
                        PlanOrder.ORIGINAL -> R.string.library_default
                        PlanOrder.EXPIRY -> R.string.library_expiry
                        PlanOrder.REMAINING -> R.string.library_remaining
                        PlanOrder.UPDATED -> R.string.library_updated
                        PlanOrder.NODES -> R.string.library_nodes
                    }
                }) { change(draft.copy(order = it)) }
            }
            SUBSCRIPTION_FILTERS.forEach { (filter, label) ->
                val active = source == filter
                val interaction = remember { MutableInteractionSource() }
                val color by androidx.compose.animation.animateColorAsState(
                    if (active) weaveSelectedColor() else weaveSelectedColor().copy(alpha = 0f), WeaveMotion.quick(), label = "source",
                )
                Box(
                    Modifier.heightIn(min = 48.dp).clip(CircleShape)
                        .pressScale(interaction)
                        .selectable(
                            selected = active,
                            interactionSource = interaction,
                            indication = androidx.compose.foundation.LocalIndication.current,
                            role = Role.Tab,
                            onClick = { onSourceChange(filter) },
                        )
                        .testTag("subscription-filter-${filter.name}"),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label, fontSize = 13.sp,
                        fontWeight = if (active) FontWeight.Medium else FontWeight.Normal,
                        color = if (active) weaveOnSelectedColor() else scheme.onSurfaceVariant,
                        modifier = Modifier.background(color, CircleShape).padding(horizontal = 15.dp, vertical = 8.dp),
                    )
                }
            }
        }
    }
}

/** Shown when search and filters hide every subscription; it offers a way back, not onboarding. */
@Composable
private fun NoMatchingSubscriptions(onClear: () -> Unit) {
    LiquidGlassPanel(
        modifier = Modifier
            .padding(horizontal = WeaveUiTokens.screenHorizontal)
            .fillMaxWidth()
            .testTag("subscription-no-match"),
        shape = RoundedCornerShape(WeaveUiTokens.panelRadius),
    ) {
        Column(modifier = Modifier.padding(WeaveUiTokens.cardPadding)) {
            Text(
                "没有匹配的订阅",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
            )
            Text(
                "试试其他名称，或清除搜索和筛选",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
            TextButton(
                onClick = onClear,
                modifier = Modifier.heightIn(min = 48.dp).testTag("subscription-clear-filters"),
            ) {
                Text("清除搜索和筛选", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

/** Failed-only recovery notice: names the providers and retries just those via its own callback. */
@Composable
private fun FailedRefreshNotice(
    message: String,
    onRetryFailed: (() -> Unit)?,
    modifier: Modifier,
) {
    val copy = rememberAppOwnedCopy()
    val accent = weaveToneColor(WeaveStatusTone.CRITICAL)
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(WeaveUiTokens.actionRadius),
        color = weaveToneContainer(WeaveStatusTone.CRITICAL),
        border = androidx.compose.foundation.BorderStroke(WeaveUiTokens.panelBorderWidth, accent.copy(alpha = 0.28f)),
    ) {
        Column(modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 12.dp, bottom = 4.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Rounded.Warning,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(WeaveUiTokens.iconSize),
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    message,
                    color = MaterialTheme.colorScheme.onSurface,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.weight(1f).testTag("subscription-refresh-failed"),
                    translate = false,
                )
            }
            if (onRetryFailed != null) Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                TextButton(
                    onClick = onRetryFailed,
                    modifier = Modifier.heightIn(min = 48.dp).testTag("subscription-retry-failed"),
                ) {
                    Text(copy("仅重试失败项"), fontWeight = FontWeight.SemiBold, translate = false)
                }
            }
        }
    }
}

private fun relativeTime(then: Long, now: Long): String {
    val minutes = ((now - then) / 60_000).coerceAtLeast(0)
    return when {
        minutes < 1 -> "刚刚更新"
        minutes < 60 -> "$minutes 分钟前更新"
        minutes < 60 * 24 -> "${minutes / 60} 小时前更新"
        else -> "${minutes / (60 * 24)} 天前更新"
    }
}

