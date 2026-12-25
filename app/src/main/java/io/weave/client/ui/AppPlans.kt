package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import io.weave.client.R
import io.weave.client.subscription.subscriptionNameOr
import io.weave.client.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.weave.client.apps.InstalledApp
import io.weave.client.apps.InstalledAppRepository

private enum class PlanMode(val title: Int) {
    APPS(R.string.net_apps), CATEGORY(R.string.power_category), MOVE(R.string.power_move),
    CLEAN(R.string.power_missing), PACKAGES(R.string.power_packages), SHARE(R.string.power_transfer),
}

@Suppress("DEPRECATION")
internal fun notVisible(context: android.content.Context, pkg: String): Boolean = try {
    context.packageManager.getApplicationInfo(pkg, 0)
    false
} catch (_: android.content.pm.PackageManager.NameNotFoundException) {
    true
}

internal fun packageList(raw: String) = raw.lineSequence().map { it.substringBefore('#').trim() }
    .filter { it.isNotEmpty() }.toCollection(linkedSetOf())

internal fun plannedRoutes(base: List<AppRoute>, changes: Map<String, AppRoute?>): List<AppRoute> {
    require(changes.size in 1..AppPickerFilter.MAX_BATCH_SIZE)
    val result = base.associateByTo(linkedMapOf(), AppRoute::packageName)
    for ((pkg, route) in changes) {
        if (route == null) requireNotNull(result.remove(pkg))
        else {
            require(pkg == route.packageName)
            result[pkg] = route
        }
    }
    return result.values.toList()
}

@Composable
internal fun PickRow(title: String, detail: String, checked: Boolean, toggle: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(checked, onValueChange = toggle),
        verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, null)
        Column(Modifier.padding(start = 12.dp)) {
            Text(title, translate = false)
            Text(detail, style = MaterialTheme.typography.bodySmall, translate = false)
        }
    }
}

@Composable
internal fun <T : Any> PickValue(title: Int, options: List<T>, current: T?, name: (T) -> String, pick: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    OutlinedButton(onClick = { open = true }, enabled = options.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
        Text(stringResource(title) + (current?.let { " · " + name(it) } ?: ""), translate = false)
    }
    if (open) PowerSheet(title, { open = false }) {
        items(options.size) { i ->
            TextButton(onClick = { pick(options[i]); open = false }, modifier = Modifier.fillMaxWidth()) {
                Text(name(options[i]), translate = false)
            }
        }
    }
}

/** Keep catalog order without a full provider search and a filtered node list on the UI thread. */
internal fun MutableList<RouteTarget>.appendAppPlanFixedExits(
    runtimeSubscriptions: List<Subscription>, nodes: List<ProxyNode>,
) {
    if (runtimeSubscriptions.isEmpty() || nodes.isEmpty()) return
    val subscriptionIds = if (runtimeSubscriptions.size == 1) setOf(runtimeSubscriptions.single().id)
        else runtimeSubscriptions.mapTo(hashSetOf(), Subscription::id)
    for (node in nodes) {
        if (node.subscriptionId in subscriptionIds) {
            add(RouteTarget(RouteKind.FIXED, node.name, subscriptionId = node.subscriptionId, nodeId = node.id))
        }
    }
}

@Composable
internal fun AppPlans(viewModel: AppViewModel, close: () -> Unit) {
    val context = LocalContext.current
    val currentEpoch by viewModel.groupProfileEpoch.collectAsStateWithLifecycle()
    if (currentEpoch == null) {
        PowerSheet(R.string.power_plans, close, error = true) {}
        return
    }
    val epoch = rememberSaveable { requireNotNull(currentEpoch) }
    val base = rememberToolDraft { viewModel.routes.value }
    val subscriptions = remember { viewModel.subscriptions.value.filter { it.hasRuntimePayload } }
    val exits = remember {
        buildList {
            add(RouteTarget(RouteKind.DIRECT, "直连"))
            add(RouteTarget(RouteKind.BLOCK, "阻止联网"))
            subscriptions.forEach { add(RouteTarget(RouteKind.AUTO, it.name, subscriptionId = it.id)) }
            appendAppPlanFixedExits(subscriptions, viewModel.nodes.value)
            liveGroupNames(viewModel.customGroups.value, subscriptions, viewModel.nodes.value).forEach { (id, name) ->
                add(RouteTarget(RouteKind.GROUP, name, groupId = id))
            }
        }
    }
    var missing by remember { mutableStateOf(emptySet<String>()) }
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            runCatching {
                val installed = InstalledAppRepository(context).listLaunchableApps()
                val known = installed.mapTo(hashSetOf()) { it.packageName }
                installed to base.map { it.packageName }.filterTo(hashSetOf()) { it !in known && notVisible(context, it) }
            }
        }.onFailure { failed = true }.onSuccess { (rows, absent) -> apps = rows; missing = absent }
    }
    if (apps == null || epoch != currentEpoch) {
        val error = failed || epoch != currentEpoch
        PowerSheet(R.string.power_plans, close, error = error) { if (!error) item { LinearProgressIndicator() } }
        return
    }
    AppPlanEditor(base, apps.orEmpty(), exits, saving, failed, close, missing) { changes ->
        saving = true
        viewModel.applyAppPlan(epoch, base, changes) { result ->
            saving = false
            if (result.isSuccess) close() else failed = true
        }
    }
}

@Composable
internal fun AppPlanEditor(
    base: List<AppRoute>, apps: List<InstalledApp>, exits: List<RouteTarget>,
    saving: Boolean, failed: Boolean, close: () -> Unit, missing: Set<String>, save: (Map<String, AppRoute?>) -> Unit,
) {
    val old = remember(base) { base.associateBy { it.packageName } }
    val installed = remember(apps) { apps.associateBy { it.packageName } }
    var mode by rememberSaveable { mutableStateOf(PlanMode.APPS) }
    var raw by rememberToolDraft(mode) { mutableStateOf("") }
    var target by rememberToolDraft(mode) { mutableStateOf<RouteTarget?>(null) }
    var source by rememberToolDraft(mode) { mutableStateOf<RouteTarget?>(null) }
    val sources = remember(base) { base.map { it.target }.distinctBy { it.copy(label = "") } }
    val transfer = remember(mode, raw, exits) {
        if (mode == PlanMode.SHARE) runCatching { decodePlan(raw, exits) }.getOrNull() else null
    }
    var categories by rememberToolDraft(mode) { mutableStateOf(emptySet<Int>()) }
    var overwrite by remember(mode) { mutableStateOf(false) }
    var picked by rememberToolDraft(mode) { mutableStateOf(emptySet<String>()) }
    var query by rememberSaveable(mode) { mutableStateOf("") }
    val found = remember(apps, query) {
        apps.filter { query.isBlank() || it.label.contains(query.trim(), true) || it.packageName.contains(query.trim(), true) }.chunked(APPS_ABREAST)
    }
    val packages = remember(raw, mode, categories, overwrite, installed, source, picked) {
        when (mode) {
            PlanMode.APPS -> picked
            PlanMode.SHARE -> transfer.orEmpty().keys
            PlanMode.CLEAN -> missing
            PlanMode.MOVE -> base.filter { it.target.copy(label = "") == source?.copy(label = "") }
                .mapTo(linkedSetOf()) { it.packageName }
            PlanMode.CATEGORY -> apps.filter { it.category in categories && (overwrite || it.packageName !in old) }
                .mapTo(linkedSetOf()) { it.packageName }
            PlanMode.PACKAGES -> packageList(raw)
        }
    }
    val unknown = remember(mode, packages, installed) {
        if (mode == PlanMode.PACKAGES || mode == PlanMode.SHARE) packages - installed.keys else emptySet()
    }
    val candidates = remember(mode, packages, installed, old, target, transfer) {
        buildMap<String, AppRoute?> {
            for (pkg in packages) {
                if (mode == PlanMode.CLEAN) {
                    put(pkg, null)
                    continue
                }
                if (pkg in unknown) continue
                val next = target ?: transfer?.get(pkg) ?: continue
                val prior = old[pkg]
                if (prior != null) {
                    if (prior.target.copy(label = "") != next.copy(label = "")) put(pkg, prior.copy(target = next))
                } else {
                    val app = installed[pkg] ?: continue
                    put(pkg, AppRoute(pkg, app.label, app.monogram, next, app.tint))
                }
            }
        }
    }
    var excluded by remember(mode, candidates) { mutableStateOf(if (mode == PlanMode.CLEAN) candidates.keys.toSet() else emptySet()) }
    val keys = remember(candidates) { candidates.keys.toList() }
    val count = keys.size - excluded.size
    val limit = AppPickerFilter.MAX_BATCH_SIZE
    val direct = stringResource(R.string.net_direct)
    val block = stringResource(R.string.library_block)
    val unnamed = subscriptionDisplayName("")
    fun label(t: RouteTarget) = when (t.kind) {
        RouteKind.DIRECT -> direct
        RouteKind.BLOCK -> block
        else -> {
            val name = if (t.kind == RouteKind.AUTO) t.label.subscriptionNameOr(unnamed) else t.label
            "${t.kind} · $name · ${(t.groupId ?: t.subscriptionId).orEmpty().takeLast(6)}"
        }
    }
    PowerSheet(R.string.power_plans, close, saving, failed,
        apply = if (count in 1..limit && (target != null || transfer?.containsValue(null) != true)) ({ save(candidates - excluded) }) else null,
        bar = { PowerTabs(PlanMode.entries, mode, { it.title }) { mode = it } }) {
        if (mode == PlanMode.SHARE) item {
            PlanExport(base)
            DocumentInput(raw, PLAN_HEADER) { raw = it }
            if (raw.isNotBlank() && transfer == null) Text(stringResource(R.string.power_failed), translate = false)
            if (transfer?.containsValue(null) == true && target == null) {
                Text(stringResource(R.string.power_remap), translate = false)
            }
            if (target != null) PowerButton(R.string.library_reset, "reset-map") { target = null }
        }
        if (mode == PlanMode.MOVE) item { PickValue(R.string.power_from, sources, source, ::label) { source = it } }
        if (mode == PlanMode.CATEGORY) {
            apps.groupingBy { it.category }.eachCount().toSortedMap().forEach { (category, total) ->
                item {
                    val name = android.content.pm.ApplicationInfo.getCategoryTitle(LocalContext.current, category)
                    PickRow(name?.toString() ?: stringResource(R.string.library_unknown), total.toString(), category in categories) {
                        categories = if (it) categories + category else categories - category
                    }
                }
            }
            item { PickRow(stringResource(R.string.power_overwrite), old.size.toString(), overwrite) { overwrite = it } }
        }
        if (mode == PlanMode.PACKAGES) item { DocumentInput(raw, "org.example.browser\norg.example.reader") { raw = it } }
        if (mode == PlanMode.CLEAN) item { Text(stringResource(R.string.power_hidden), translate = false) }
        else item { PickValue(R.string.library_exit, exits, target, ::label) { target = it } }
        if (unknown.isNotEmpty()) item {
            Text(stringResource(R.string.power_missing) + " · " + unknown.size + "\n" + unknown.take(4).joinToString(), translate = false)
        }
        if (mode == PlanMode.APPS) {
            item {
                LibrarySearchField("搜索应用或包名", "plan-search", query, { query = boundedSearchInput(it, 100) }, {}, horizontalPadding = 0.dp)
            }
            items(found.size, key = { found[it].first().packageName }) { line ->
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    found[line].forEach { app ->
                        val chosen = app.packageName in picked
                        PlanApp(app, chosen, Modifier.weight(1f)) { picked = if (chosen) picked - app.packageName else picked + app.packageName }
                    }
                    repeat(APPS_ABREAST - found[line].size) { Spacer(Modifier.weight(1f)) }
                }
            }
            return@PowerSheet
        }
        item { Text("$count / $limit", color = if (count > limit) MaterialTheme.colorScheme.error else LocalContentColor.current) }
        items(keys.size) { i ->
            val pkg = keys[i]
            val before = old[pkg]
            val after = candidates[pkg]
            val detail = (before?.let { label(it.target) } ?: "—") + " → " + (after?.let { label(it.target) } ?: "×")
            PickRow(after?.appName ?: before!!.appName, "$pkg\n$detail", pkg !in excluded) {
                excluded = if (it) excluded - pkg else excluded + pkg
            }
        }
    }
}

private const val APPS_ABREAST = 4

@Composable
private fun PlanApp(app: InstalledApp, chosen: Boolean, modifier: Modifier, toggle: () -> Unit) {
    Column(
        modifier
            .clip(RoundedCornerShape(WeaveUiTokens.radiusMedium))
            .background(if (chosen) weaveSelectedColor() else Color.Transparent)
            .toggleable(chosen, role = Role.Checkbox, onValueChange = { toggle() })
            .testTag("plan-app-${app.packageName}")
            .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        RouteAppBadge(rememberRouteIconArtwork(app.packageName, 44.dp), app.monogram, app.tint, 46.dp, 42.dp, 14.dp)
        Text(app.label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, translate = false)
    }
}

private const val PLAN_HEADER = "Weave-App-Routes/1"

private fun RouteTarget.identity(): String {
    val ids = listOf(subscriptionId, nodeId, groupId).map {
        java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(it.orEmpty().toByteArray())
    }
    return kind.name + ":" + ids.joinToString(":")
}

internal fun encodePlan(routes: List<AppRoute>): String = buildString {
    appendLine(PLAN_HEADER)
    routes.forEach { appendLine("${it.packageName},${it.target.identity()}") }
}.also { require(it.length <= MAX_TOOL_INPUT) }

internal fun decodePlan(raw: String, exits: List<RouteTarget>): Map<String, RouteTarget?> {
    require(raw.length <= MAX_TOOL_INPUT && raw.substringBefore('\n').trimEnd() == PLAN_HEADER)
    val available = exits.associateBy { it.identity() }
    val format = Regex("[A-Za-z0-9_.]+,(AUTO|DIRECT|BLOCK|FIXED|GROUP)(:[a-zA-Z0-9_-]*){3}")
    return buildMap {
        for (line in raw.lineSequence().drop(1).filter(String::isNotBlank)) {
            val pkg = line.substringBefore(',')
            require(format.matches(line) && pkg !in this)
            put(pkg, available[line.substringAfter(',')])
        }
    }
}

@Composable
private fun PlanExport(base: List<AppRoute>) {
    val resolver = LocalContext.current.contentResolver
    val scope = rememberCoroutineScope()
    var success by remember { mutableStateOf<Boolean?>(null) }
    var writing by remember { mutableStateOf(false) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri != null) scope.launch {
            writing = true
            success = withContext(Dispatchers.IO) {
                runCatching {
                    val payload = encodePlan(base)
                    require(uri.scheme == "content")
                    requireNotNull(resolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(payload) }
                }.isSuccess
            }
            writing = false
        }
    }
    PowerButton(R.string.power_export, "plan-export", base.isNotEmpty() && !writing) {
        if (runCatching { create.launch("weave-routes.txt") }.isFailure) success = false
    }
    if (writing) LinearProgressIndicator()
    success?.let { Text(if (it) "✓" else stringResource(R.string.power_failed), translate = false) }
}
