package io.weave.client.ui

import io.weave.client.R
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.progressSemantics
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import io.weave.client.domain.ProxyNode
import androidx.compose.ui.platform.LocalFocusManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.horizontalScroll
import androidx.compose.runtime.LongState
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.semantics.stateDescription
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text as MaterialText
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.Lifecycle
import io.weave.client.apps.InstalledApp
import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionSourceKind
import io.weave.client.ui.LocalWeaveLanguage
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator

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
    onAddFrom: (SubscriptionSourceKind) -> Unit = { onAdd() },
    onCancelRefresh: (() -> Unit)? = null,
    onCreateManual: (() -> Unit)? = null,
    onManageManual: (() -> Unit)? = null,
    nodes: List<ProxyNode>? = null,
    reselectRevision: Int = 0,
    onTools: (() -> Unit)? = null,
    onRefreshMatching: ((Set<String>) -> Unit)? = null,
) {
    val focusManager = LocalFocusManager.current
    var showExactReview by remember { mutableStateOf(false) }
    if (showExactReview) ExactNodeReviewDialog { showExactReview = false }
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
    val hasManual = remember(subscriptions) { subscriptions.any { it.manualNode } }
    val now = rememberListClock(nowMillis, projection?.hasTimeLabels == true)
    val visibleNodes = projection?.nodeCount ?: 0L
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
    val listState = rememberSmoothLazyListState()
    var previewId by remember { mutableStateOf<String?>(null) }
    previewId?.let { id ->
        val subscription = subscriptions.firstOrNull { it.id == id }
        if (subscription != null && nodes != null) {
            SubscriptionNodesPreview(subscription, nodes) { previewId = null }
        } else {
            LaunchedEffect(id) { previewId = null }
        }
    }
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
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        entranceItem("subscriptions", "header", 0) {
            SubscriptionsHeader(
                onTools = onTools,
                empty = empty,
                hasRemote = hasRemote,
                refreshing = refreshState.running,
                onRefresh = onRefresh,
                onAdd = onAdd,
                onCreateManual = onCreateManual,
            )
        }

        if (status.running || status.message != null || hasOutcomes) {
            entranceItem("subscriptions", "refresh-status", 1) {
                RefreshStatus(status, onRefresh, onRetryFailed, onCancelRefresh)
            }
        }

        if (empty) {
            entranceItem("subscriptions", "empty", 2) {
                EmptySubscriptions(
                    migrationSubtitle = migrationSubtitle,
                    onAdd = onAdd,
                    onMigrate = onMigrate,
                    onTransfer = onTransfer,
                )
            }
        } else {
            entranceItem("subscriptions", "summary", 3) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = WeaveUiTokens.sectionLabelHorizontal),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (projection == null) "—" else listOf(
                            if (filtering) "显示 ${visible.size} / ${subscriptions.size} 个订阅" else "${subscriptions.size} 个订阅",
                            "共 $visibleNodes 个节点",
                        ).joinToString(" · ", transform = copy),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("subscription-count")
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        translate = false,
                    )
                    if (onManageManual != null && hasManual) {
                        TextButton(onClick = onManageManual) { Text("整理手动节点") }
                    }
                    if (subscriptions.size > 1) {
                        androidx.compose.material3.TextButton(onClick = { focusManager.clearFocus(); showExactReview = true }) { Text("相同节点") }
                    }
                }
            }
            entranceItem("subscriptions", "find", 4, contentType = "subscription-find") {
                SubscriptionFindControls(
                    actions = {
                        PlanDashboard(visible, onSubscriptionClick)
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
                    onPreview = if (nodes == null || subscription.nodeCount <= 0) null else ({
                        focusManager.clearFocus()
                        previewId = subscription.id
                    }),
                    // Only a declared remote source can be fetched again; local files have no URL.
                    onRefresh = onRefreshSubscription?.takeIf { subscription.remote }
                        ?.let { refresh -> { refresh(subscription.id) } },
                )
            }
            item(key = "more-import") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    WeaveSectionHeading("添加方式")
                    AddMethodTiles(onAddFrom = onAddFrom)
                    LiquidGlassPanel(
                        modifier = Modifier
                            .padding(horizontal = WeaveUiTokens.screenHorizontal)
                            .fillMaxWidth(),
                        shape = RoundedCornerShape(22.dp),
                    ) {
                        Column {
                            ImportOptionRow(
                                icon = Icons.Rounded.SyncAlt,
                                title = "从其他客户端迁移",
                                subtitle = migrationSubtitle,
                                onClick = onMigrate,
                            )
                            WeaveDivider()
                            ImportOptionRow(
                                icon = Icons.Rounded.Wifi,
                                title = "订阅互传",
                                subtitle = null,
                                onClick = onTransfer,
                            )
                        }
                    }
                }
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
    onCreateManual: (() -> Unit)?,
) {
    val scheme = MaterialTheme.colorScheme
    LibraryHeader(
        title = "订阅",
        pill = { if (onCreateManual != null) ManualNodeButton(onCreateManual) },
    ) {
        if (onTools != null) IconButton(onClick = onTools, modifier = Modifier.size(WeaveUiTokens.headerActionSize)) {
            Icon(Icons.Rounded.Tune, androidx.compose.ui.res.stringResource(io.weave.client.R.string.power_groups))
        }
        if (hasRemote || refreshing) {
            IconButton(
                onClick = onRefresh,
                enabled = !refreshing,
                modifier = Modifier.size(WeaveUiTokens.headerActionSize).testTag("subscription-refresh-all"),
            ) {
                if (refreshing) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                } else {
                    Icon(Icons.Rounded.Sync, localizedContentDescription("刷新远程订阅"), tint = scheme.onSurfaceVariant)
                }
            }
        }
        if (!empty) {
            Surface(
                onClick = onAdd,
                modifier = Modifier.size(WeaveUiTokens.headerActionSize),
                color = scheme.primary,
                contentColor = scheme.onPrimary,
                shape = CircleShape,
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(Icons.Rounded.Add, localizedContentDescription("添加订阅"), Modifier.size(WeaveUiTokens.iconSize))
                }
            }
        }
    }
}

@Composable
private fun ManualNodeButton(onClick: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    Box(Modifier.heightIn(min = 48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center) {
        Text(
            androidx.compose.ui.res.stringResource(io.weave.client.R.string.net_manual_add), translate = false, style = MaterialTheme.typography.labelMedium, color = scheme.onSurfaceVariant,
            modifier = Modifier.background(scheme.surfaceVariant, CircleShape).padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

/** The guide and the subscription library expose the same three real actions. */
@Composable
internal fun AddMethodTiles(
    onAddFrom: (SubscriptionSourceKind) -> Unit,
    modifier: Modifier = Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal),
) {
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val compact = maxWidth / LocalDensity.current.fontScale < 270.dp
        val methods = listOf(
            Triple(SubscriptionSourceKind.REMOTE, "链接", AddMethodIcons.link),
            Triple(SubscriptionSourceKind.QR_CODE, "二维码", AddMethodIcons.qr),
            Triple(SubscriptionSourceKind.LOCAL_FILE, "文件", AddMethodIcons.file),
        )
        if (compact) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                methods.forEach { (kind, label, icon) ->
                    AddMethodTile(Modifier.fillMaxWidth(), kind, label, icon, true, onAddFrom)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                methods.forEach { (kind, label, icon) ->
                    AddMethodTile(Modifier.weight(1f), kind, label, icon, false, onAddFrom)
                }
            }
        }
    }
}

@Composable
private fun AddMethodTile(
    modifier: Modifier,
    kind: SubscriptionSourceKind,
    label: String,
    icon: ImageVector,
    compact: Boolean,
    onAddFrom: (SubscriptionSourceKind) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(19.dp)
    val tile = modifier
        .heightIn(min = if (compact) WeaveUiTokens.minTouchTarget else 84.dp)
        .pressScale(interaction, pressedScale = 0.96f)
        .clip(shape)
        .background(Brush.linearGradient(listOf(scheme.surface, scheme.primaryContainer.copy(alpha = 0.46f))))
        .border(0.5.dp, weaveRimBrush(), shape)
        .clickable(
            interactionSource = interaction,
            indication = androidx.compose.foundation.LocalIndication.current,
            role = Role.Button,
        ) { onAddFrom(kind) }
        .testTag("subscription-add-${kind.name}")
        .padding(14.dp)
    val content: @Composable () -> Unit = {
        Icon(icon, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(20.dp))
        Text(label, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
    if (compact) {
        Row(tile, horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            content()
        }
    } else {
        Column(tile, verticalArrangement = Arrangement.spacedBy(18.dp)) { content() }
    }
}

private object AddMethodIcons {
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
    val cloud by lazy { strokeIcon("subscription-cloud", "M7 18a4.5 4.5 0 0 1-.6-9 6 6 0 0 1 11.5 1.6A3.8 3.8 0 0 1 17.5 18z") }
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
                                refreshState.currentName ?: copy("远程订阅"),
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
            icon = Icons.Rounded.Info,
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
            icon = Icons.Rounded.Info,
            message = refreshState.message.orEmpty(),
            tone = WeaveStatusTone.NEUTRAL,
            modifier = modifier,
        )
    }
}

@Composable
private fun EmptySubscriptions(
    migrationSubtitle: String?,
    onAdd: () -> Unit,
    onMigrate: () -> Unit,
    onTransfer: () -> Unit,
) {
    LiquidGlassPanel(
        modifier = Modifier
            .padding(horizontal = WeaveUiTokens.screenHorizontal)
            .fillMaxWidth(),
        shape = RoundedCornerShape(WeaveUiTokens.panelRadius),
    ) {
        Column {
            Column(modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 22.dp, bottom = 16.dp)) {
                WeaveIconTile(
                    icon = Icons.Rounded.CloudDownload,
                    container = MaterialTheme.colorScheme.primaryContainer,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Spacer(Modifier.height(14.dp))
                Text(
                    "还没有订阅",
                    style = MaterialTheme.typography.titleLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    "添加订阅链接、文件或二维码",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    modifier = Modifier.padding(top = 6.dp),
                )
                Spacer(Modifier.height(18.dp))
                Button(
                    onClick = onAdd,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = WeaveUiTokens.actionHeight),
                    shape = RoundedCornerShape(WeaveUiTokens.actionRadius),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                    ),
                ) {
                    Icon(Icons.Rounded.Add, contentDescription = null, modifier = Modifier.size(WeaveUiTokens.iconSize))
                    Spacer(Modifier.width(8.dp))
                    Text("添加订阅", fontWeight = FontWeight.Bold, fontSize = 15.sp)
                }
            }
            WeaveDivider()
            Text(
                "其他导入方式",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 2.dp),
            )
            ImportOptionRow(
                icon = Icons.Rounded.SyncAlt,
                title = "从其他客户端迁移",
                subtitle = migrationSubtitle,
                onClick = onMigrate,
            )
            WeaveDivider()
            ImportOptionRow(
                icon = Icons.Rounded.Wifi,
                title = "订阅互传",
                subtitle = null,
                onClick = onTransfer,
            )
            Spacer(Modifier.height(4.dp))
        }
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
            modifier = Modifier.mirrorInRtl(),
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
    onPreview: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val scheme = MaterialTheme.colorScheme
    val showSourceIcon = onPreview == null || libraryWidthAtFontScale() >= 360.dp
    val quota = subscription.quota
    val hasBar = quota != null && quota.totalBytes > 0
    val fraction = quota?.usedFraction ?: 0f
    val copy = rememberAppOwnedCopy()
    val language = LocalWeaveLanguage.current
    val now = nowMillis
    // Expiry is evaluated on its own so a provider that declares no traffic limit still shows it.
    val expireAt = quota?.expireAtMillis
    val expiry = subscriptionExpiryStatus(expireAt, now)
    val expired = expiry == SubscriptionExpiryStatus.EXPIRED
    val attention = expired || expiry == SubscriptionExpiryStatus.EXPIRING_SOON
    val showUsage = quota != null && (hasBar || quota.usedBytes > 0)
    val showExpiry = expiry != SubscriptionExpiryStatus.UNKNOWN && expireAt != null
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
        Column(modifier = Modifier.padding(start = 18.dp, end = 10.dp, top = 16.dp, bottom = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showSourceIcon) {
                    Box(
                        modifier = Modifier
                            .size(36.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(if (subscription.enabled) scheme.primaryContainer else scheme.surfaceVariant),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            AddMethodIcons.cloud,
                            contentDescription = null,
                            tint = if (subscription.enabled) scheme.primary else scheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp),
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                }
                Column(modifier = Modifier.weight(1f)) {
                    // The user's own subscription name leads and is never translated.
                    Text(
                        subscription.name,
                        fontSize = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        translate = false,
                    )
                    Text(
                        listOfNotNull(
                            copy("${subscription.nodeCount} 个节点"),
                            subscription.updatedAtMillis?.let { copy(relativeTime(it, now)) },
                        ).joinToString(" · "),
                        color = scheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        modifier = Modifier.padding(top = 1.dp),
                        translate = false,
                    )
                    // Progress or a quiet success stays in the text column; problems become a chip.
                    val outcomeModifier = Modifier
                        .padding(top = 2.dp)
                        .testTag("subscription-outcome-${subscription.id}")
                    when {
                        refreshing -> Text(
                            "正在刷新",
                            color = scheme.primary,
                            fontSize = 12.sp,
                            modifier = outcomeModifier,
                        )
                        refreshResult?.reviewRequired == true -> AttentionChip(
                            "需确认更新",
                            Modifier.padding(top = 6.dp),
                            textTag = "subscription-outcome-${subscription.id}",
                        )
                        failed -> AttentionChip(
                            "更新失败",
                            Modifier.padding(top = 6.dp),
                            textTag = "subscription-outcome-${subscription.id}",
                        )
                        outcome == true -> Text(
                            "已更新",
                            color = scheme.onSurfaceVariant,
                            fontSize = 12.sp,
                            modifier = outcomeModifier,
                        )
                        !subscription.enabled -> WeaveStatusPill(
                            text = "已停用",
                            tone = WeaveStatusTone.NEUTRAL,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                        expired -> AttentionChip("已到期", Modifier.padding(top = 6.dp))
                    }
                }
                if (onPreview != null) {
                    SubscriptionOrbitButton(subscription, onPreview)
                }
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
                        if (refreshing) {
                            CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Rounded.Sync, contentDescription = null, tint = scheme.onSurfaceVariant)
                        }
                    }
                } else {
                    Spacer(Modifier.width(8.dp))
                }
            }
            // Usage is shown only when the provider reports it; an empty bar would be noise. A
            // missing total is never presented as unlimited or as "0 B" left: only the bar needs it.
            // Provider-declared expiry informs only; it never blocks connecting.
            if (showUsage || showExpiry) {
                Spacer(Modifier.height(16.dp))
                Box(
                    Modifier
                        .padding(end = 8.dp)
                        .fillMaxWidth()
                        .height(0.5.dp)
                        .background(scheme.outlineVariant),
                )
                Spacer(Modifier.height(14.dp))
                Row(
                    modifier = Modifier.padding(end = 8.dp),
                    verticalAlignment = Alignment.Bottom,
                ) {
                    if (showUsage) {
                        val used = remember(quota.usedBytes) { io.weave.client.domain.TrafficFormat.bytes(quota.usedBytes) }
                        val total = remember(hasBar, quota.totalBytes) {
                            if (hasBar) io.weave.client.domain.TrafficFormat.bytes(quota.totalBytes) else null
                        }
                        MaterialText(
                            androidx.compose.ui.text.buildAnnotatedString {
                                withStyle(androidx.compose.ui.text.SpanStyle(fontWeight = FontWeight.SemiBold)) {
                                    append(used)
                                }
                                if (total != null) {
                                    withStyle(androidx.compose.ui.text.SpanStyle(color = scheme.onSurfaceVariant)) {
                                        append(" / $total")
                                    }
                                }
                            },
                            style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers),
                            fontSize = 13.sp,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("subscription-usage-${subscription.id}")
                                .semantics { contentDescription = copy("已用") + " " + used + if (total != null) " / $total" else "" },
                        )
                    } else {
                        Spacer(Modifier.weight(1f))
                    }
                    if (showExpiry) {
                        val staged = LocalStagedWeaveLocale.current
                        val released = LocalReleasedAppCopy.current
                        val zone = java.util.TimeZone.getDefault()
                        val expiryText = remember(expireAt, expiry, language, staged, released, zone) {
                            subscriptionExpiryText(expireAt, expiry, language, staged, released, zone)
                        }
                        Text(
                            expiryText,
                            color = if (attention) scheme.tertiary else scheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                            fontSize = 12.sp,
                            fontWeight = if (attention) FontWeight.SemiBold else null,
                            modifier = Modifier
                                .padding(start = 12.dp)
                                .testTag("subscription-expiry-${subscription.id}"),
                            translate = false,
                        )
                    }
                }
                if (hasBar) {
                    val animatedFraction by androidx.compose.animation.core.animateFloatAsState(
                        targetValue = fraction,
                        animationSpec = WeaveMotion.standard(),
                        label = "quota",
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(
                        modifier = Modifier
                            .padding(end = 8.dp)
                            .fillMaxWidth()
                            .height(4.dp)
                            .testTag("subscription-quota-${subscription.id}")
                            .progressSemantics(fraction)
                            .clip(CircleShape)
                            .background(scheme.surfaceVariant),
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(animatedFraction.coerceIn(0f, 1f))
                                .height(4.dp)
                                .clip(CircleShape)
                                .background(if (expired || fraction >= 0.8f) scheme.tertiary else scheme.primary),
                        )
                    }
                }
            }
            if (failed && onRefresh != null) {
                Spacer(Modifier.height(14.dp))
                Button(
                    onClick = onRefresh,
                    enabled = refreshEnabled,
                    shape = CircleShape,
                    contentPadding = PaddingValues(horizontal = 14.dp),
                    modifier = Modifier
                        .height(36.dp)
                        .testTag("subscription-retry-${subscription.id}"),
                ) {
                    Text("重试", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

/** A small ochre chip for a subscription that needs the user: failed, awaiting review or expired. */
@Composable
private fun AttentionChip(text: String, modifier: Modifier = Modifier, textTag: String? = null) {
    val ochre = MaterialTheme.colorScheme.tertiary
    Row(
        modifier = modifier
            .heightIn(min = 22.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(ochre.copy(alpha = 0.12f))
            .padding(horizontal = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(AddMethodIcons.alert, contentDescription = null, tint = ochre, modifier = Modifier.size(12.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            text,
            color = ochre,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            modifier = if (textTag != null) Modifier.testTag(textTag) else Modifier,
        )
    }
}

private const val MAX_QUERY_LENGTH = 120
private const val MAX_FAILED_NAMES = 3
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
) {
    val scheme = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(Modifier.fillMaxWidth().padding(end = WeaveUiTokens.screenHorizontal), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.weight(1f)) {
                LibrarySearchField("搜索订阅名称", "subscription-search", query, onQueryChange, onSearchDone)
            }
            actions()
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal)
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
                    if (active) scheme.secondaryContainer else Color.Transparent, WeaveMotion.quick(), label = "source",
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
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        color = if (active) scheme.onSecondaryContainer else scheme.onSurfaceVariant,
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
        shape = RoundedCornerShape(22.dp),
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

