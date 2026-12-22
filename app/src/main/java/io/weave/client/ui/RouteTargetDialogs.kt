package io.weave.client.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.ArrowForwardIos
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.StarBorder
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.FilterChip
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text as MaterialText
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.ui.LocalWeaveLanguage
import java.text.DateFormat
import java.util.Date

@Composable
internal fun AppPickerDialog(
    apps: List<InstalledApp>,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
    categoryLabel: String? = null,
    onBatch: ((List<InstalledApp>) -> Unit)? = null,
    status: InstalledAppsStatus = InstalledAppsStatus.READY,
    onRetry: () -> Unit = {},
) {
    val icons = rememberPickerIcons()
    val keyboard = LocalSoftwareKeyboardController.current
    var query by rememberSaveable { mutableStateOf("") }
    val term = query.trim()
    var category by rememberSaveable { mutableStateOf<Int?>(null) }
    // Null keeps the one-tap picker. Only explicit choices survive a change of filter.
    var picks by rememberSaveable { mutableStateOf<Set<String>?>(null) }
    var showPicked by rememberSaveable { mutableStateOf(false) }
    val manual = onBatch != null && picks != null
    val ready = status == InstalledAppsStatus.READY
    val chosen = if (manual && ready && !picks.isNullOrEmpty()) {
        val byPackage = remember(apps) { apps.associateBy { it.packageName } }
        remember(byPackage, picks) { picks.orEmpty().mapNotNull(byPackage::get) }
    } else emptyList()
    if (manual && ready && chosen.size != picks?.size) {
        // Forget uninstalled or already routed apps, even if they reappear later.
        SideEffect {
            picks = chosen.mapTo(linkedSetOf()) { it.packageName }
            if (chosen.isEmpty()) showPicked = false
        }
    }
    val reviewing = manual && showPicked && chosen.isNotEmpty()
    val categories = remember(apps, onBatch != null) {
        if (onBatch == null) emptyList() else apps.map { it.category }.distinct().sorted()
    }
    // A refresh can remove the last app in the chosen category. Keep that empty scope
    // until the user switches it, especially when a text query enables batch actions.
    val selected = if (onBatch != null) category else null
    val visibleCategories = remember(categories, selected) {
        if (selected != null && selected !in categories) (categories + selected).sorted() else categories
    }
    // A new search or category starts at its first result, even when the old top row's key
    // survives in the new list. A catalog refresh in the same scope still preserves that key.
    val listState = key(term, selected) { rememberLazyListState() }
    val candidates = remember(apps, selected) {
        if (selected == null) apps else apps.filter { it.category == selected }
    }
    val catalogSearch = remember(candidates) { InstalledAppSearch(candidates) }
    val filtered = when {
        !ready -> null
        reviewing -> chosen
        term.isEmpty() -> candidates
        else -> {
            // Search a large installed-app catalog away from the keyboard's UI thread.
            val scope = remember(candidates, term) { Any() }
            val queryPlan = remember(scope) { catalogSearch.query(term) }
            queryPlan.cached ?: run {
                val search = remember(queryPlan) { queryPlan::run }
                rememberNodeProjection(candidates.size, scope, search, debounceMillis = queryPlan.debounceMillis)
            }
        }
    }

    val scoped = onBatch != null && !manual && (term.isNotEmpty() || selected != null)
    val batch = when {
        manual -> chosen
        scoped && filtered != null && filtered.size in 2..AppPickerFilter.MAX_BATCH_SIZE -> filtered
        else -> emptyList()
    }
    WeaveDialog(
        onDismissRequest = { if (reviewing) showPicked = false else onDismiss() },
        properties = DialogProperties(decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding(),
        title = {
            Column {
                AppPickerHeading(
                    allowBatch = onBatch != null,
                    ready = ready,
                    count = if (manual) picks?.size else null,
                    reviewing = reviewing,
                    onReview = {
                        keyboard?.hide()
                        showPicked = !reviewing
                    },
                    onToggle = {
                        picks = if (manual) null else emptySet()
                        showPicked = false
                    },
                )
                if (categoryLabel != null) Text(categoryLabel, style = MaterialTheme.typography.bodyMedium, translate = false)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!reviewing) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = boundedSearchInput(it, 100) },
                        label = { Text(stringResource(R.string.app_picker_search), translate = false) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    if (status == InstalledAppsStatus.READY && (visibleCategories.size > 1 || selected != null)) {
                        val context = androidx.compose.ui.platform.LocalContext.current
                        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (value in listOf(null) + visibleCategories) {
                                val title = if (value == null) stringResource(R.string.batch_all)
                                    else android.content.pm.ApplicationInfo.getCategoryTitle(context, value)?.toString()
                                        ?: stringResource(R.string.batch_other)
                                FilterChip(selected == value, { category = value },
                                    { Text(title, translate = false) }, modifier = Modifier.testTag("app-category-$value"))
                            }
                        }
                    }
                    if (scoped && filtered != null && filtered.size > AppPickerFilter.MAX_BATCH_SIZE) {
                        Text(
                            stringResource(R.string.batch_limit, filtered.size, AppPickerFilter.MAX_BATCH_SIZE),
                            modifier = Modifier.testTag("app-batch-limit").semantics { liveRegion = LiveRegionMode.Polite },
                            style = MaterialTheme.typography.bodySmall,
                            translate = false,
                        )
                    }
                }
                if (status == InstalledAppsStatus.FAILED) {
                    WeaveStateBlock(title = "无法读取应用列表", actionLabel = "重试", onAction = onRetry)
                } else if (filtered == null) {
                    androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (filtered.isEmpty()) {
                    Text(
                        stringResource(R.string.app_picker_empty),
                        translate = false,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 20.dp),
                    )
                } else {
                    LazyColumn(
                        state = if (reviewing) rememberLazyListState() else listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(max = 420.dp)
                            .testTag("app-picker-results"),
                    ) {
                        items(
                            items = filtered,
                            key = { it.packageName },
                            contentType = { "installed-app" },
                        ) { app ->
                            val checked = app.packageName in picks.orEmpty()
                            val enabled = checked || chosen.size < AppPickerFilter.MAX_BATCH_SIZE
                            val action = if (manual) {
                                Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox) { add ->
                                    val current = picks ?: return@toggleable
                                    if (add && current.size >= AppPickerFilter.MAX_BATCH_SIZE) return@toggleable
                                    picks = if (add) current + app.packageName else current - app.packageName
                                    if (picks.isNullOrEmpty()) showPicked = false
                                }
                            } else Modifier.clickable { onSelect(app.packageName) }
                            Row(
                                modifier = Modifier.fillMaxWidth().then(action).padding(vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                PickerAppIcon(app, icons)
                                Spacer(Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        app.label,
                                        fontWeight = FontWeight.SemiBold,
                                        translate = false,
                                    )
                                    Text(
                                        app.packageName,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                                        translate = false,
                                    )
                                }
                                if (manual) {
                                    Checkbox(checked, onCheckedChange = null, enabled = enabled)
                                } else {
                                    Icon(Icons.Rounded.Add, stringResource(R.string.app_picker_add, app.label))
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            if (onBatch != null && batch.isNotEmpty()) {
                TextButton(onClick = { onBatch(batch) }, modifier = Modifier.testTag("app-batch")) {
                    val label = if (manual) R.string.batch_selected else R.string.batch_route
                    Text(stringResource(label, batch.size), translate = false)
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.app_picker_close), translate = false) }
        },
    )
}

@Composable
private fun AppPickerHeading(
    allowBatch: Boolean,
    ready: Boolean,
    count: Int?,
    reviewing: Boolean,
    onReview: () -> Unit,
    onToggle: () -> Unit,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (count == null) {
                Text(stringResource(R.string.app_picker_title), fontWeight = FontWeight.Bold, translate = false)
            } else {
                FilterChip(
                    selected = reviewing,
                    onClick = onReview,
                    enabled = ready && count > 0,
                    label = {
                        Text(stringResource(R.string.batch_count, count, AppPickerFilter.MAX_BATCH_SIZE), translate = false)
                    },
                    trailingIcon = {
                        Icon(if (reviewing) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null)
                    },
                    modifier = Modifier.testTag("app-review"),
                )
            }
        }
        if (count != null) {
            IconButton(onClick = onToggle, modifier = Modifier.testTag("app-multi")) {
                Icon(Icons.Rounded.Close, stringResource(R.string.batch_cancel))
            }
        } else if (allowBatch) {
            TextButton(onClick = onToggle, enabled = ready, modifier = Modifier.testTag("app-multi")) {
                Text(stringResource(R.string.batch_select), translate = false)
            }
        }
    }
}

@Composable
internal fun RouteTargetDialog(
    favorites: Set<String>,
    onFavorite: (ProxyNode) -> Unit,
    onSubscriptionSelected: (String?) -> Unit,
    appName: String,
    packageName: String,
    selectedTarget: RouteTarget?,
    subscriptions: List<Subscription>,
    nodes: List<ProxyNode>,
    health: SubscriptionHealthState,
    vpnConnected: Boolean,
    onCheckHealth: (String) -> Unit,
    onDismiss: () -> Unit,
    onSelect: (RouteTarget) -> Unit,
    onDelete: (() -> Unit)?,
    proxyOnly: Boolean = false,
    customGroups: List<io.weave.client.routing.CustomProxyGroup> = emptyList(),
) {
    var confirmingDelete by remember(packageName) { mutableStateOf(false) }

    if (confirmingDelete && onDelete != null) {
        WeaveDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text("删除分流规则？", fontWeight = FontWeight.Bold) },
            text = {
                Text("删除后，$appName 将改用默认出口。")
            },
            confirmButton = {
                TextButton(onClick = onDelete) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) {
                    Text("取消")
                }
            },
        )
        return
    }

    ConditionalTargetDialog(
        pickerKey = "app:$packageName",
        title = appName,
        translateTitle = false,
        favorites = favorites,
        onFavorite = onFavorite,
        onSubscriptionSelected = onSubscriptionSelected,
        selectedTarget = selectedTarget,
        subscriptions = subscriptions,
        nodes = nodes,
        health = health,
        vpnConnected = vpnConnected,
        onCheckHealth = onCheckHealth,
        allowBlock = true,
        proxyOnly = proxyOnly,
        directSubtitle = "不使用任何代理节点",
        onDismiss = onDismiss,
        onSelect = onSelect,
        onDelete = onDelete?.let { { confirmingDelete = true } },
        customGroups = customGroups,
    )
}

@Composable
internal fun DefaultRouteTargetDialog(
    favorites: Set<String>,
    onFavorite: (ProxyNode) -> Unit,
    onSubscriptionSelected: (String?) -> Unit,
    selectedTarget: RouteTarget?,
    subscriptions: List<Subscription>,
    nodes: List<ProxyNode>,
    health: SubscriptionHealthState,
    vpnConnected: Boolean,
    onCheckHealth: (String) -> Unit,
    onDismiss: () -> Unit,
    onSelect: (RouteTarget) -> Unit,
    customGroups: List<io.weave.client.routing.CustomProxyGroup> = emptyList(),
) {
    ConditionalTargetDialog(
        pickerKey = "default",
        title = "默认出口",
        favorites = favorites,
        onFavorite = onFavorite,
        onSubscriptionSelected = onSubscriptionSelected,
        selectedTarget = selectedTarget,
        subscriptions = subscriptions,
        nodes = nodes,
        health = health,
        vpnConnected = vpnConnected,
        onCheckHealth = onCheckHealth,
        allowBlock = false,
        directSubtitle = "未命中应用规则时不使用代理",
        onDismiss = onDismiss,
        onSelect = onSelect,
        customGroups = customGroups,
    )
}

private enum class ExitSection(val label: String) {
    SUBSCRIPTIONS("订阅"), GROUPS("策略组"), LOCAL("本地策略"),
}

@Composable
private fun ConditionalTargetDialog(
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
    proxyOnly: Boolean = false,
    directSubtitle: String,
    onDismiss: () -> Unit,
    onSelect: (RouteTarget) -> Unit,
    onDelete: (() -> Unit)? = null,
    customGroups: List<io.weave.client.routing.CustomProxyGroup> = emptyList(),
    translateTitle: Boolean = true,
) {
    var selectedSubscriptionId by rememberSaveable(pickerKey) { mutableStateOf<String?>(null) }
    var nodeSearch by rememberSaveable(selectedSubscriptionId) { mutableStateOf("") }
    var favoritesOnly by rememberSaveable { mutableStateOf(false) }
    val sections = remember(customGroups.isNotEmpty(), proxyOnly) {
        ExitSection.entries.filter { (it != ExitSection.GROUPS || customGroups.isNotEmpty()) && (!proxyOnly || it != ExitSection.LOCAL) }
    }
    var selectedSection by rememberSaveable(pickerKey) { mutableStateOf(ExitSection.SUBSCRIPTIONS) }
    val section = selectedSection.takeIf { it in sections } ?: ExitSection.SUBSCRIPTIONS
    val selectedSubscription = remember(subscriptions, selectedSubscriptionId) {
        selectedPickerSubscription(subscriptions, selectedSubscriptionId)
    }
    val subscriptionId = selectedSubscription?.id
    DisposableEffect(subscriptionId) {
        if (subscriptionId != null) onSubscriptionSelected(subscriptionId)
        onDispose { if (subscriptionId != null) onSubscriptionSelected(null) }
    }
    val selectedHealth = health.takeIf {
        subscriptionId != null && it.subscriptionId == subscriptionId
    }
    val healthByName = remember(selectedHealth?.nodes) {
        NodeHealthIndex(selectedHealth?.nodes.orEmpty())
    }
    val nameHints = subscriptionId?.let { rememberPickerNameHints(nodes, it) }
    val orderedNodes = if (subscriptionId == null) emptyList() else rememberFilteredPickerNodes(
        rememberRankedPickerNodes(nodes, healthByName, favorites, favoritesOnly, subscriptionId, nameHints), nodeSearch,
    )
    val filtering = nodeSearch.isNotBlank() || favoritesOnly
    val overviewScroll = key(section) { rememberLazyListState() }
    val detailScroll = key(subscriptionId) { rememberLazyListState() }
    // Provider summary and search are the first two detail items.
    val showSearchShortcut by remember(detailScroll) {
        derivedStateOf { detailScroll.firstVisibleItemIndex > 1 }
    }
    var focusSearch by remember(subscriptionId) { mutableStateOf(false) }
    val returnToOverview = { selectedSubscriptionId = null }
    val compact = useCompactDialogChrome()
    val sectionTabs: @Composable () -> Unit = {
        WeaveSegmentedTabs(
            options = sections.map(ExitSection::label),
            selectedIndex = sections.indexOf(section),
            onSelect = { selectedSection = sections[it] },
            modifier = Modifier.padding(top = 16.dp),
        )
    }
    val directOption: @Composable () -> Unit = {
        TargetOptionRow(
            icon = Icons.AutoMirrored.Rounded.ArrowForwardIos,
            title = "直连",
            subtitle = directSubtitle,
            selected = selectedTarget?.kind == RouteKind.DIRECT,
            onClick = { onSelect(RouteTarget(RouteKind.DIRECT, "直连")) },
        )
    }

    WeaveDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(dismissOnBackPress = subscriptionId == null, decorFitsSystemWindows = false),
        modifier = Modifier.safeDrawingPadding(),
        adaptiveViewport = true,
        title = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (compact && selectedSubscription != null) {
                        IconButton(onClick = returnToOverview) {
                            Icon(Icons.AutoMirrored.Rounded.ArrowBack, localizedContentDescription("更换订阅"))
                        }
                    }
                    Text(
                        title,
                        modifier = Modifier.weight(1f),
                        fontWeight = FontWeight.Bold,
                        translate = translateTitle,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (subscriptionId != null && showSearchShortcut) {
                        IconButton(onClick = {
                            focusSearch = true
                            detailScroll.requestScrollToItem(1)
                        }) {
                            Icon(Icons.Rounded.Search, localizedContentDescription("搜索节点或协议"))
                        }
                    }
                    if (compact) {
                        if (onDelete != null) {
                            IconButton(onClick = onDelete) {
                                Icon(Icons.Rounded.DeleteOutline, localizedContentDescription("删除规则"),
                                    tint = MaterialTheme.colorScheme.error)
                            }
                        }
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Rounded.Close, localizedContentDescription("取消"))
                        }
                    }
                }
                if (!compact && selectedSubscription == null && sections.size > 1) sectionTabs()
            }
        },
        text = {
            val tight = LocalWeaveDialogTightViewport.current
            BackHandler(enabled = subscriptionId != null, onBack = returnToOverview)
            Row(Modifier.fillMaxWidth()) {
                key(subscriptionId, section) {
                    LazyColumn(
                        state = if (subscriptionId == null) overviewScroll else detailScroll,
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(max = 460.dp)
                            .testTag("exit-picker-list"),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        if (selectedSubscription == null) {
                            if (compact && sections.size > 1) item { sectionTabs() }
                            when (section) {
                                ExitSection.SUBSCRIPTIONS -> {
                                    item { TargetSectionLabel("选择订阅", inset = 14.dp) }
                                    if (subscriptions.none { it.hasRuntimePayload }) {
                                        item { Text(if (proxyOnly) "还没有订阅" else "没有可用订阅，请先导入或选择直连") }
                                        if (!proxyOnly) item { directOption() }
                                    }
                                    items(
                                        items = subscriptions,
                                        key = { "subscription.${it.id}" },
                                        contentType = { "target-subscription" },
                                    ) { subscription ->
                                        TargetOptionRow(
                                            icon = WeaveIcons.Servers,
                                            title = subscription.name,
                                            subtitle = if (subscription.hasRuntimePayload) "${subscription.nodeCount} 个节点"
                                            else "订阅内容不存在，请重新导入",
                                            selected = selectedTarget?.subscriptionId == subscription.id,
                                            translateTitle = false,
                                            enabled = subscription.hasRuntimePayload,
                                            onClick = { selectedSubscriptionId = subscription.id },
                                        )
                                    }
                                }
                                ExitSection.GROUPS -> {
                                    item { TargetSectionLabel("自定义策略组", inset = 14.dp) }
                                    items(
                                        items = customGroups,
                                        key = { "group.${it.id}" },
                                        contentType = { "target-group" },
                                    ) { group ->
                                        val language = LocalWeaveLanguage.current
                                        TargetOptionRow(
                                            icon = Icons.Rounded.Route,
                                            title = group.name,
                                            subtitle = listOfNotNull(
                                                group.strategy.label,
                                                if (group.advanced) androidx.compose.ui.res.stringResource(
                                                    if (group.memberFilter == null) io.weave.client.R.string.advanced_group_nested else io.weave.client.R.string.advanced_group_filter)
                                                else "${group.members.size} 个节点",
                                                "链式".takeIf { group.entry != null },
                                            ).joinToString(" · ") { localizeWeaveText(it, language) },
                                            selected = selectedTarget?.kind == RouteKind.GROUP && selectedTarget.groupId == group.id,
                                            translateTitle = false,
                                            onClick = {
                                                onSelect(RouteTarget(RouteKind.GROUP, group.name, groupId = group.id))
                                            },
                                        )
                                    }
                                }
                                ExitSection.LOCAL -> {
                                    item { directOption() }
                                    if (allowBlock) {
                                        item {
                                            TargetOptionRow(
                                                icon = Icons.Rounded.Block,
                                                title = "阻止联网",
                                                subtitle = "拒绝这个应用的连接",
                                                selected = selectedTarget?.kind == RouteKind.BLOCK,
                                                onClick = {
                                                    onSelect(RouteTarget(RouteKind.BLOCK, "阻止联网"))
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        } else {
                            // Long provider names belong to the scrollable content, not fixed chrome.
                            item {
                                MaterialText(
                                    selectedSubscription.name,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 13.sp,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(bottom = 8.dp),
                                )
                                selectedTarget?.takeIf { it.subscriptionId == selectedSubscription.id }
                                    ?.selectedPickerLabel(nameHints.orEmpty())?.let { selectedLabel ->
                                        val current = localizedContentDescription("当前选择")
                                        MaterialText(
                                            "$current: $selectedLabel",
                                            style = MaterialTheme.typography.bodyMedium,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.testTag("picker-current-exit").padding(bottom = 8.dp),
                                        )
                                    }
                            }
                            item {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    val keyboard = LocalSoftwareKeyboardController.current
                                    val focus = remember { FocusRequester() }
                                    if (focusSearch) {
                                        LaunchedEffect(focus) {
                                            focus.requestFocus()
                                            keyboard?.show()
                                            focusSearch = false
                                        }
                                    }
                                    OutlinedTextField(
                                        value = nodeSearch,
                                        onValueChange = { nodeSearch = boundedSearchInput(it, 100) },
                                        label = { Text("搜索节点或协议") },
                                        trailingIcon = if (nodeSearch.isEmpty()) null else {
                                            {
                                                IconButton(onClick = { nodeSearch = "" }) {
                                                    Icon(Icons.Rounded.Close, localizedContentDescription("清除搜索"))
                                                }
                                            }
                                        },
                                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth().focusRequester(focus),
                                    )
                                    FilterChip(
                                        selected = favoritesOnly,
                                        onClick = { favoritesOnly = !favoritesOnly },
                                        label = { Text("只看收藏") },
                                        leadingIcon = {
                                            Icon(
                                                if (favoritesOnly) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                                                contentDescription = null,
                                                modifier = Modifier.size(16.dp),
                                            )
                                        },
                                        modifier = Modifier.padding(top = 4.dp),
                                    )
                                }
                            }
                            if (!filtering) item { TargetSectionLabel("出口", inset = 14.dp) }
                            if (!filtering && !selectedSubscription.manualNode) item {
                                TargetOptionRow(
                                    icon = WeaveIcons.Sparkle,
                                    title = "自动选择",
                                    subtitle = "从 ${selectedSubscription.nodeCount} 个节点中自动选择",
                                    selected = selectedTarget?.kind == RouteKind.AUTO &&
                                        selectedTarget.subscriptionId == selectedSubscription.id,
                                    onClick = {
                                        onSelect(
                                            RouteTarget(
                                                kind = RouteKind.AUTO,
                                                label = "自动选择",
                                                subscriptionId = selectedSubscription.id,
                                            ),
                                        )
                                    },
                                )
                            }
                            item {
                                AdaptiveHeadingAction(
                                    heading = { headingModifier ->
                                        Text(
                                            "手动选择节点",
                                            style = MaterialTheme.typography.labelLarge,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            letterSpacing = 0.8.sp,
                                            modifier = headingModifier,
                                        )
                                    },
                                    action = {
                                        TextButton(
                                            onClick = { onCheckHealth(selectedSubscription.id) },
                                            enabled = vpnConnected && selectedHealth?.running != true,
                                        ) {
                                            if (selectedHealth?.running == true) {
                                                CircularProgressIndicator(
                                                    modifier = Modifier.size(15.dp),
                                                    strokeWidth = 2.dp,
                                                )
                                                Spacer(Modifier.width(6.dp))
                                            }
                                            Text(
                                                when {
                                                    selectedHealth?.running == true -> "测速中"
                                                    !vpnConnected -> "连接后测速"
                                                    else -> "测速并排序"
                                                },
                                            )
                                        }
                                    },
                                )
                            }
                            if (selectedHealth?.error != null || selectedHealth?.checkedAtMillis != null) {
                                item {
                                    Column(modifier = Modifier.fillMaxWidth()) {
                                        selectedHealth?.error?.let { error ->
                                            Text(
                                                error,
                                                color = MaterialTheme.colorScheme.error,
                                                style = MaterialTheme.typography.bodySmall,
                                                lineHeight = 16.sp,
                                            )
                                        }
                                        selectedHealth?.checkedAtMillis?.let { time ->
                                            val language = LocalWeaveLanguage.current
                                            Text(
                                                localizeWeaveText("检测时间", language) + " · " +
                                                    java.text.DateFormat.getDateTimeInstance().format(java.util.Date(time)),
                                                translate = false, style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            )
                                        }
                                    }
                                }
                            }
                            if (orderedNodes == null || nameHints == null) {
                                item { CircularProgressIndicator(Modifier.padding(12.dp).size(24.dp), strokeWidth = 2.dp) }
                            } else if (orderedNodes.isEmpty() && filtering) {
                                item { Text("没有匹配的节点", modifier = Modifier.padding(vertical = 12.dp)) }
                            }
                            items(
                                items = if (nameHints == null) emptyList() else orderedNodes.orEmpty(),
                                key = { "node.${it.id}" },
                                contentType = { "target-node" },
                            ) { node ->
                                SelectableNodeOptionRow(
                                    favorite = "${node.subscriptionId}/${node.id}" in favorites,
                                    onFavorite = { onFavorite(node) },
                                    node = node,
                                    displayName = pickerDisplayName(node, nameHints.orEmpty()),
                                    health = healthByName[node.name],
                                    checked = selectedHealth?.checkedAtMillis != null,
                                    selected = selectedTarget?.kind == RouteKind.FIXED &&
                                        selectedTarget.subscriptionId == selectedSubscription.id &&
                                        selectedTarget.nodeId == node.id,
                                    onClick = {
                                        onSelect(
                                            RouteTarget(
                                                kind = RouteKind.FIXED,
                                                label = NodeDisplayName.core(node.name),
                                                subscriptionId = selectedSubscription.id,
                                                nodeId = node.id,
                                            ),
                                        )
                                    },
                                )
                            }
                        }
                        if (tight) item(key = "compact-picker-actions") {
                            TargetDialogFooter {
                                if (selectedSubscription != null) {
                                    TextButton(onClick = returnToOverview) { Text("更换订阅") }
                                }
                                if (onDelete != null) {
                                    TextButton(onClick = onDelete) {
                                        Text("删除规则", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                                TextButton(onClick = onDismiss) { Text("取消") }
                            }
                        }
                    }
                }
                if (tight && subscriptionId != null && showSearchShortcut) {
                    IconButton(onClick = {
                        focusSearch = true
                        detailScroll.requestScrollToItem(1)
                    }) {
                        Icon(Icons.Rounded.Search, localizedContentDescription("搜索节点或协议"))
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            if (!compact) TargetDialogFooter {
                if (onDelete != null) {
                    TextButton(onClick = onDelete) {
                        Icon(
                            Icons.Rounded.DeleteOutline,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.error,
                        )
                        Spacer(Modifier.width(6.dp))
                        Text("删除规则", color = MaterialTheme.colorScheme.error)
                    }
                }
                if (selectedSubscription != null) {
                    TextButton(onClick = returnToOverview) {
                        Text("更换订阅")
                    }
                }
                TextButton(onClick = onDismiss) { Text("取消") }
            }
        },
    )
}

/**
 * One node in the picker: favorite (48dp target) beside a weighted column. The column holds the
 * name with the selection check, then one wrapping line of protocol and probe evidence. Nothing
 * textual sits beside the weighted column, so the protocol always gets the full column width (the
 * old trailing status Text squeezed it into one glyph per line). An unchecked node costs one short
 * inline label instead of its own line; checked nodes show the exact status and success counts.
 */
@Composable
internal fun SelectableNodeOptionRow(
    favorite: Boolean,
    onFavorite: () -> Unit,
    node: ProxyNode,
    health: io.weave.client.core.engine.NodeHealthSnapshot?,
    checked: Boolean,
    selected: Boolean,
    onClick: () -> Unit,
    displayName: String = NodeDisplayName.core(node.name),
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .weaveSelectionSurface(selected)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(start = 0.dp, end = 10.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onFavorite, modifier = Modifier.size(WeaveUiTokens.minTouchTarget)) {
            Icon(if (favorite) Icons.Rounded.Star else Icons.Rounded.StarBorder,
                contentDescription = localizedContentDescription(if (favorite) "取消收藏" else "收藏节点"),
                tint = if (favorite) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(WeaveUiTokens.iconSize))
        }
        Spacer(Modifier.width(2.dp))
        Column(
            modifier = Modifier.weight(1f).padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(verticalAlignment = Alignment.Top) {
                // User-supplied names may be long; wrap a little instead of cutting them to one
                // line, then ellipsize as a last resort.
                Text(
                    displayName,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 19.sp,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    translate = false,
                    modifier = Modifier.weight(1f).testTag("picker-name-${node.id}"),
                )
                if (selected) {
                    Spacer(Modifier.width(6.dp))
                    Icon(
                        Icons.Rounded.CheckCircle,
                        contentDescription = localizedContentDescription("当前选择"),
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }
            NodeHealthEvidence(
                protocol = node.protocol,
                health = health,
                checked = checked,
                protocolModifier = Modifier.testTag("picker-protocol-${node.id}"),
            )
        }
    }
}

/**
 * Protocol plus real probe evidence for one node, in one wrapping line. Both parts of
 * [nodeProbeResultText] are kept verbatim as their own text: the status (latency, 超时 or 未检测)
 * and, for a checked node, the failure rate with success counts. The small sample meter repeats
 * only those counts; nothing is shortened, estimated or rewritten as a success.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NodeHealthEvidence(
    protocol: String,
    health: io.weave.client.core.engine.NodeHealthSnapshot?,
    checked: Boolean,
    modifier: Modifier = Modifier,
    protocolModifier: Modifier = Modifier,
) {
    val language = LocalWeaveLanguage.current
    val staged = LocalStagedWeaveLocale.current
    val released = LocalReleasedAppCopy.current
    val text = remember(health, checked, language, staged, released) {
        nodeProbeResultText(health, checked, language, staged, released)
    }
    val tone = nodeHealthTone(health, checked)
    val status = text.substringBefore('\n')
    val detail = text.substringAfter('\n', missingDelimiterValue = "")
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                .padding(horizontal = 6.dp, vertical = 1.dp),
        ) {
            Text(
                protocol,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                translate = false,
                modifier = protocolModifier,
            )
        }
        NodeStatusLabel(status, tone, Modifier.align(Alignment.CenterVertically))
        if (detail.isNotEmpty() && health != null) {
            Row(
                modifier = Modifier.align(Alignment.CenterVertically),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WeaveSampleMeter(successes = health.successfulSamples, attempts = health.samples)
                Spacer(Modifier.width(6.dp))
                Text(
                    detail,
                    translate = false,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 16.sp,
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                )
            }
        }
    }
}

/**
 * Measured and failed states get a tinted pill with a tone dot; an unchecked node is plain muted
 * text so a never-tested list stays quiet.
 */
@Composable
private fun NodeStatusLabel(status: String, tone: WeaveStatusTone, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val textColor = when (tone) {
        WeaveStatusTone.NEUTRAL -> colors.onSurfaceVariant
        WeaveStatusTone.CRITICAL -> colors.error
        else -> colors.onSurface
    }
    if (tone == WeaveStatusTone.NEUTRAL || LocalDensity.current.fontScale >= 1.5f) {
        Text(
            status,
            translate = false,
            color = textColor,
            lineHeight = 16.sp,
            fontWeight = if (tone == WeaveStatusTone.NEUTRAL) FontWeight.Normal else FontWeight.SemiBold,
            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
            modifier = modifier,
        )
        return
    }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(weaveToneContainer(tone))
            .padding(horizontal = 7.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(weaveToneColor(tone)))
        Spacer(Modifier.width(5.dp))
        Text(
            status,
            translate = false,
            color = textColor,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
        )
    }
}

/** Same thresholds as before: loss with a delay is caution, no delay after a check is a failure. */
internal fun nodeHealthTone(
    health: io.weave.client.core.engine.NodeHealthSnapshot?,
    checked: Boolean,
): WeaveStatusTone = when {
    health?.latencyMs != null && health.packetLossPercent > 0 -> WeaveStatusTone.CAUTION
    health?.latencyMs != null -> WeaveStatusTone.POSITIVE
    health != null && checked -> WeaveStatusTone.CRITICAL
    else -> WeaveStatusTone.NEUTRAL
}

/**
 * Section heading with a trailing action. Wide dialogs keep them on one line, but the action is
 * capped at 60% of the width so a long translated label wraps instead of crushing the heading.
 * Narrow dialogs and large system fonts stack the action beneath the heading.
 */
@Composable
internal fun AdaptiveHeadingAction(
    heading: @Composable (Modifier) -> Unit,
    action: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val largeFont = LocalDensity.current.fontScale >= 1.3f
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val actionMaxWidth = maxWidth * 0.6f
        if (maxWidth < 300.dp || largeFont) {
            Column(modifier = Modifier.fillMaxWidth()) {
                heading(Modifier.fillMaxWidth())
                action()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                heading(Modifier.weight(1f))
                Box(modifier = Modifier.widthIn(max = actionMaxWidth)) { action() }
            }
        }
    }
}

/**
 * Dialog footer buttons. They flow onto further lines when the translated labels or the font scale
 * do not fit on one, instead of overflowing the dialog or shrinking a label to a sliver.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TargetDialogFooter(content: @Composable () -> Unit) {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
    ) {
        content()
    }
}

@Composable
internal fun TargetSectionLabel(text: String, inset: androidx.compose.ui.unit.Dp = 0.dp) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(start = inset, top = 14.dp, bottom = 6.dp),
    )
}

@Composable
private fun TargetOptionRow(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    selected: Boolean,
    translateTitle: Boolean = true,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    // Same selected treatment as node rows and settings choices: a light wash, edge and check.
    WeaveChoiceRow(
        title = title,
        supporting = subtitle,
        selected = selected,
        onClick = onClick,
        icon = icon,
        translateTitle = translateTitle,
        enabled = enabled,
        selectedDescription = "当前选择",
    )
}
