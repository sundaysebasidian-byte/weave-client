package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.weave.client.apps.InstalledApp
import io.weave.client.apps.InstalledAppRepository

private enum class PlanMode(val title: Int) {
    PACKAGES(R.string.power_packages), CATEGORY(R.string.power_category), MOVE(R.string.power_move),
    CLEAN(R.string.power_missing),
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

@Composable
internal fun AppPlans(viewModel: AppViewModel, close: () -> Unit) {
    val context = LocalContext.current
    val epoch = remember { viewModel.groupProfileEpoch.value }
    val base = remember { viewModel.routes.value }
    val subscriptions = remember { viewModel.subscriptions.value.filter { it.hasRuntimePayload } }
    val exits = remember {
        buildList {
            add(RouteTarget(RouteKind.DIRECT, "直连"))
            add(RouteTarget(RouteKind.BLOCK, "阻止联网"))
            subscriptions.forEach { add(RouteTarget(RouteKind.AUTO, it.name, subscriptionId = it.id)) }
            viewModel.nodes.value.filter { n -> subscriptions.any { it.id == n.subscriptionId } }.forEach {
                add(RouteTarget(RouteKind.FIXED, it.name, subscriptionId = it.subscriptionId, nodeId = it.id))
            }
            liveGroupNames(viewModel.customGroups.value, subscriptions, viewModel.nodes.value).forEach { (id, name) ->
                add(RouteTarget(RouteKind.GROUP, name, groupId = id))
            }
        }
    }
    var missing by remember { mutableStateOf(emptySet<String>()) }
    var apps by remember { mutableStateOf<List<InstalledApp>?>(null) }
    var failed by remember { mutableStateOf(epoch == null) }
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
    if (apps == null || epoch == null) {
        PowerSheet(R.string.power_plans, close, error = failed) { if (!failed) item { LinearProgressIndicator() } }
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
    var mode by remember { mutableStateOf(PlanMode.PACKAGES) }
    var raw by remember(mode) { mutableStateOf("") }
    var target by remember(mode) { mutableStateOf<RouteTarget?>(null) }
    var source by remember(mode) { mutableStateOf<RouteTarget?>(null) }
    val sources = remember(base) { base.map { it.target }.distinctBy { it.copy(label = "") } }
    var categories by remember(mode) { mutableStateOf(emptySet<Int>()) }
    var overwrite by remember(mode) { mutableStateOf(false) }
    val packages = remember(raw, mode, categories, overwrite, installed, source) {
        when (mode) {
            PlanMode.CLEAN -> missing
            PlanMode.MOVE -> base.filter { it.target.copy(label = "") == source?.copy(label = "") }
                .mapTo(linkedSetOf()) { it.packageName }
            PlanMode.CATEGORY -> apps.filter { it.category in categories && (overwrite || it.packageName !in old) }
                .mapTo(linkedSetOf()) { it.packageName }
            PlanMode.PACKAGES -> packageList(raw)
        }
    }
    val unknown = remember(mode, packages, installed) { if (mode != PlanMode.PACKAGES) emptySet() else packages - installed.keys }
    val candidates = remember(mode, packages, installed, old, target) {
        buildMap<String, AppRoute?> {
            for (pkg in packages) {
                if (mode == PlanMode.CLEAN) {
                    put(pkg, null)
                    continue
                }
                val next = target ?: continue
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
    fun label(t: RouteTarget) = when (t.kind) {
        RouteKind.DIRECT -> direct
        RouteKind.BLOCK -> block
        else -> "${t.kind} · ${t.label} · ${(t.groupId ?: t.subscriptionId).orEmpty().takeLast(6)}"
    }
    PowerSheet(R.string.power_plans, close, saving, failed,
        apply = if (count in 1..limit) ({ save(candidates - excluded) }) else null,
        bar = { PowerTabs(PlanMode.entries, mode, { it.title }) { mode = it } }) {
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
