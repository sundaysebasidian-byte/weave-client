package io.weave.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ExpandLess
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.R
import io.weave.client.apps.InstalledApp

/** Installed apps as a wall of icons. One tap picks one; the checklist picks several. */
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
    val gridState = key(term, selected) { rememberLazyGridState() }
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
    WeaveToolScreen(
        title = stringResource(R.string.app_picker_title),
        translateTitle = false,
        subtitle = categoryLabel,
        translateSubtitle = false,
        onDismiss = onDismiss,
        actions = {
            if (onBatch != null) HeaderActionButton(
                if (manual) Icons.Rounded.Close else Icons.Rounded.Checklist,
                stringResource(if (manual) R.string.batch_cancel else R.string.batch_select),
                onClick = {
                    picks = if (manual) null else emptySet()
                    showPicked = false
                },
                enabled = manual || ready,
                modifier = Modifier.testTag("app-multi"),
            )
        },
    ) {
        val side = WeaveUiTokens.screenHorizontal
        if (reviewing) androidx.activity.compose.BackHandler { showPicked = false }
        if (!reviewing) LibrarySearchField(
            stringResource(R.string.app_picker_search), "app-picker-search", query,
            onQueryChange = { query = boundedSearchInput(it, 100) },
            onSearch = { keyboard?.hide() },
        )
        val filters = !reviewing && ready && (visibleCategories.size > 1 || selected != null)
        if (manual || filters) {
            val context = androidx.compose.ui.platform.LocalContext.current
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = side),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (manual) FilterChip(
                    selected = reviewing,
                    onClick = {
                        keyboard?.hide()
                        showPicked = !reviewing
                    },
                    enabled = ready && chosen.isNotEmpty(),
                    label = { Text(stringResource(R.string.batch_count, picks?.size ?: 0, AppPickerFilter.MAX_BATCH_SIZE), translate = false) },
                    trailingIcon = { Icon(if (reviewing) Icons.Rounded.ExpandLess else Icons.Rounded.ExpandMore, null) },
                    modifier = Modifier.testTag("app-review"),
                )
                if (filters) for (value in listOf(null) + visibleCategories) {
                    val name = if (value == null) stringResource(R.string.batch_all)
                        else android.content.pm.ApplicationInfo.getCategoryTitle(context, value)?.toString()
                            ?: stringResource(R.string.batch_other)
                    FilterChip(selected == value, { category = value },
                        { Text(name, translate = false) }, modifier = Modifier.testTag("app-category-$value"))
                }
            }
        }
        if (!reviewing && scoped && filtered != null && filtered.size > AppPickerFilter.MAX_BATCH_SIZE) Text(
            stringResource(R.string.batch_limit, filtered.size, AppPickerFilter.MAX_BATCH_SIZE),
            modifier = Modifier.padding(horizontal = side).testTag("app-batch-limit")
                .semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall,
            translate = false,
        )
        when {
            status == InstalledAppsStatus.FAILED -> Box(Modifier.padding(side)) {
                WeaveStateBlock(title = "无法读取应用列表", actionLabel = "重试", onAction = onRetry)
            }
            filtered == null -> LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal = side, vertical = 16.dp))
            filtered.isEmpty() -> Text(
                stringResource(R.string.app_picker_empty), translate = false,
                color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(horizontal = side, vertical = 20.dp),
            )
            else -> {
                val cell = 76.dp * LocalDensity.current.fontScale.coerceIn(1f, 1.5f)
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(cell),
                    state = if (reviewing) rememberLazyGridState() else gridState,
                    modifier = Modifier.weight(1f).fillMaxWidth().testTag("app-picker-results"),
                    contentPadding = PaddingValues(start = side - 6.dp, end = side - 6.dp, top = 6.dp, bottom = 20.dp),
                ) {
                    items(filtered, key = { it.packageName }, contentType = { "installed-app" }) { app ->
                        val checked = app.packageName in picks.orEmpty()
                        val enabled = checked || chosen.size < AppPickerFilter.MAX_BATCH_SIZE
                        val action = if (manual) {
                            Modifier.toggleable(checked, enabled = enabled, role = Role.Checkbox) { add ->
                                val current = picks ?: return@toggleable
                                if (add && current.size >= AppPickerFilter.MAX_BATCH_SIZE) return@toggleable
                                picks = if (add) current + app.packageName else current - app.packageName
                                if (picks.isNullOrEmpty()) showPicked = false
                            }
                        } else Modifier.clickable(
                            role = Role.Button, onClickLabel = stringResource(R.string.app_picker_add, app.label),
                        ) { onSelect(app.packageName) }
                        Column(
                            Modifier
                                .weaveSelectionSurface(manual && checked)
                                .then(action)
                                .testTag("app-cell-${app.packageName}")
                                .alpha(if (enabled) 1f else 0.4f)
                                .heightIn(min = 88.dp)
                                .padding(horizontal = 4.dp, vertical = 10.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Box {
                                PickerAppIcon(app, icons, 48.dp)
                                if (manual && checked) Box(Modifier.align(Alignment.TopEnd).offset(x = 7.dp, y = (-7).dp)) {
                                    WeaveChoiceMark(true)
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            Text(
                                app.label, fontSize = 12.sp, lineHeight = 15.sp, textAlign = TextAlign.Center,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, translate = false,
                            )
                        }
                    }
                }
            }
        }
        if (onBatch != null && batch.isNotEmpty()) androidx.compose.material3.Button(
            onClick = { onBatch(batch) },
            shape = androidx.compose.foundation.shape.RoundedCornerShape(WeaveUiTokens.actionRadius),
            modifier = Modifier.padding(horizontal = side, vertical = 10.dp).fillMaxWidth()
                .heightIn(min = WeaveUiTokens.actionHeight).testTag("app-batch"),
        ) { Text(stringResource(if (manual) R.string.batch_selected else R.string.batch_route, batch.size), translate = false) }
    }
}
