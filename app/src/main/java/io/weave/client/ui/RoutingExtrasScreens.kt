package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.engine.ConfigOverride
import io.weave.client.core.engine.ConfigOverrideStore
import io.weave.client.core.engine.OverrideProblem
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.StrategyScope
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.ServiceCatalog
import io.weave.client.routing.ServiceCategory
import io.weave.client.routing.ServiceConflicts
import io.weave.client.routing.ServiceConflict
import io.weave.client.routing.ServiceExits
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class RoutingTool(val title: Int, val keywords: List<String>) {
    SERVICES(R.string.svc_title, listOf("AI", "ChatGPT", "Netflix", "Telegram", "streaming", "service")),
    DUPLICATES(R.string.dup_title, listOf("duplicate", "merge", "node")),
    OVERRIDE(R.string.ovr_title, listOf("override", "YAML", "mihomo", "config", "patch")),
}

internal val ServiceCategory.title: Int
    get() = when (this) {
        ServiceCategory.AI -> R.string.svc_ai
        ServiceCategory.MESSAGING -> R.string.svc_messaging
        ServiceCategory.STREAMING -> R.string.svc_streaming
        ServiceCategory.SOCIAL -> R.string.svc_social
        ServiceCategory.GAMES -> R.string.svc_games
        ServiceCategory.DEVELOPMENT -> R.string.svc_development
    }

private val ServiceCategory.icon
    get() = when (this) {
        ServiceCategory.AI -> WeaveIcons.Sparkle
        ServiceCategory.MESSAGING -> WeaveIcons.Chat
        ServiceCategory.STREAMING -> WeaveIcons.Play
        ServiceCategory.SOCIAL -> WeaveIcons.People
        ServiceCategory.GAMES -> WeaveIcons.Gamepad
        ServiceCategory.DEVELOPMENT -> WeaveIcons.Code
    }

/** Runs one storage or network operation at a time and remembers whether the last one failed. */
private class Operation(private val scope: kotlinx.coroutines.CoroutineScope) {
    var busy by mutableStateOf(false)
        private set
    /** The message for the last failure, or null. */
    var failure by mutableStateOf<Int?>(null)
        private set

    fun run(message: Int = R.string.net_error, block: suspend () -> Unit) {
        if (busy) return
        busy = true
        failure = null
        scope.launch {
            try { block() }
            catch (cancelled: CancellationException) { throw cancelled }
            catch (_: Exception) { failure = message }
            finally { busy = false }
        }
    }
}

@Composable
private fun rememberOperation(): Operation {
    val scope = rememberCoroutineScope()
    return remember { Operation(scope) }
}

@Composable
private fun OperationStatus(operation: Operation) {
    if (operation.busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    operation.failure?.let { message -> Text(stringResource(message),
        Modifier.padding(horizontal = 20.dp).semantics { liveRegion = LiveRegionMode.Polite },
        color = MaterialTheme.colorScheme.error, translate = false) }
}

internal class ServiceRoutes(
    val exits: ServiceExits, val catalog: ServiceCatalog, val downloaded: Boolean, val localRules: List<LocalRouteRule>,
)

internal interface ServiceRouteSource {
    suspend fun load(): ServiceRoutes
    suspend fun setExit(category: ServiceCategory, target: RouteTarget?)
    suspend fun update()
    suspend fun rollBack()
}

/** [picker] shows the app's exit picker for a service; a null target gives the service back to the default exit. */
@Composable
internal fun ServiceRoutesScreen(
    source: ServiceRouteSource, rulesActive: Boolean, onDismiss: () -> Unit,
    picker: @Composable (name: String, key: String, selected: RouteTarget?, done: (Boolean, RouteTarget?) -> Unit) -> Unit,
) {
    val operation = rememberOperation()
    var state by remember { mutableStateOf<ServiceRoutes?>(null) }
    var editing by rememberSaveable { mutableStateOf<ServiceCategory?>(null) }
    var host by rememberToolDraft { mutableStateOf("") }
    fun change(message: Int = R.string.net_error, block: suspend () -> Unit) = operation.run(message) { block(); state = source.load() }
    LaunchedEffect(source) { change { } }
    val current = state
    var conflicts by remember { mutableStateOf(emptyList<ServiceConflict>()) }
    LaunchedEffect(current) {
        conflicts = if (current == null) emptyList() else withContext(Dispatchers.Default) {
            ServiceConflicts.find(current.exits, current.catalog, current.localRules)
        }
    }
    WeaveToolScreen(stringResource(R.string.svc_title), onDismiss = onDismiss) {
        OperationStatus(operation)
        if (current == null) return@WeaveToolScreen
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!rulesActive) item { Text(stringResource(R.string.svc_rule_mode), translate = false, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            item {
                PrivateInput {
                    OutlinedTextField(host, { host = it.take(253) }, Modifier.fillMaxWidth().testTag("service-host"),
                        label = { Text(stringResource(R.string.svc_check), translate = false) }, singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
                        supportingText = if (host.isBlank()) null else {
                            {
                                val matches = remember(host, current) {
                                    ServiceCategory.entries.mapNotNull { category -> current.catalog.match(category, host)?.let { category to it } }
                                }
                                // The one that decides comes first: an active category before those without an exit.
                                val used = matches.firstOrNull { it.first in current.exits } ?: matches.firstOrNull()
                                Text(if (used == null) stringResource(R.string.svc_no_match) else "${stringResource(used.first.title)} · ${used.second}",
                                    Modifier.testTag("service-match"), translate = false)
                            }
                        })
                }
            }
            items(ServiceCategory.entries, key = { it.id }) { category ->
                val target = current.exits[category]
                WeaveToolSection(Modifier.testTag("service-${category.id}")) {
                    WeaveActionRow(
                        icon = category.icon, title = stringResource(category.title), translateTitle = false, enabled = !operation.busy, onClick = { editing = category },
                        supporting = target?.let { serviceExitLabel(it) }, translateSupporting = false,
                    )
                    conflicts.filter { it.category == category }.forEach { conflict ->
                        val winner = conflict.winner?.let { stringResource(it.title) } ?: stringResource(R.string.svc_local_rules)
                        Text(stringResource(R.string.svc_conflict, winner, conflict.count, conflict.example), translate = false,
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            item {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text(stringResource(R.string.svc_data, current.catalog.date), Modifier.weight(1f), translate = false,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    if (current.downloaded) TextButton({ change { source.rollBack() } }, Modifier.testTag("service-roll-back"), enabled = !operation.busy) {
                        Text(stringResource(R.string.svc_roll_back), translate = false)
                    }
                    TextButton({ change(R.string.svc_update_failed) { source.update() } }, Modifier.testTag("service-update"), enabled = !operation.busy) {
                        Text(stringResource(R.string.svc_update), translate = false)
                    }
                }
            }
        }
    }
    editing?.let { category ->
        picker(stringResource(category.title), "service.${category.id}", current?.exits?.get(category)) { chosen, target ->
            editing = null
            if (chosen) change { source.setExit(category, target) }
        }
    }
}

@Composable
private fun serviceExitLabel(target: RouteTarget): String {
    val copy = rememberAppOwnedCopy()
    return when (target.kind) {
        RouteKind.DIRECT -> copy("直连")
        RouteKind.BLOCK -> copy("阻止")
        RouteKind.AUTO -> {
            val automatic = copy("自动选择")
            if (target.subscriptionId == null || target.label == "自动选择") automatic
            else listOf(automatic, subscriptionDisplayName(target.label)).distinct().joinToString(" · ")
        }
        RouteKind.FIXED, RouteKind.GROUP -> target.label
    }
}

/** Two names of one server: the kept one, and the one that is no longer tested separately. */
internal class DuplicateRow(val keptSource: String, val keptName: String, val source: String, val name: String)

@Composable
internal fun DuplicateNodesScreen(
    scope: StrategyScope, merging: Boolean, setMerging: (Boolean) -> Unit, load: suspend () -> List<DuplicateRow>, onDismiss: () -> Unit,
) {
    val operation = rememberOperation()
    var rows by remember { mutableStateOf<List<DuplicateRow>?>(null) }
    LaunchedEffect(Unit) { operation.run { rows = load() } }
    WeaveToolScreen(stringResource(R.string.dup_title), onDismiss = onDismiss) {
        OperationStatus(operation)
        val found = rows ?: return@WeaveToolScreen
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item {
                ControlSwitch(stringResource(R.string.dup_merge), merging, change = setMerging)
                if (scope != StrategyScope.CROSS_SUBSCRIPTION) Text(stringResource(R.string.dup_scope), translate = false,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            if (found.isEmpty()) item { WeaveStateBlock(title = stringResource(R.string.dup_none), translate = false) }
            items(found) { row -> NetworkRow("${row.name} · ${subscriptionDisplayName(row.source)}", "= ${row.keptName} · ${subscriptionDisplayName(row.keptSource)}") }
        }
    }
}

internal interface OverrideSource {
    suspend fun load(): ConfigOverrideStore.Saved?
    suspend fun save(value: ConfigOverrideStore.Saved)
}

@Composable
internal fun ConfigOverrideScreen(source: OverrideSource, onDismiss: () -> Unit) {
    val operation = rememberOperation()
    var saved by rememberToolDraft { mutableStateOf<ConfigOverrideStore.Saved?>(null) }
    var text by rememberToolDraft { mutableStateOf("") }
    var enabled by rememberToolDraft { mutableStateOf(true) }
    var reviewed by remember { mutableStateOf<ConfigOverride?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(source) {
        if (saved != null) return@LaunchedEffect
        operation.run {
            source.load().let { stored ->
                saved = stored ?: ConfigOverrideStore.Saved("", true)
                text = stored?.text.orEmpty()
                enabled = stored?.enabled ?: true
            }
        }
    }
    val draft = ConfigOverrideStore.Saved(text, enabled)
    fun store() = operation.run { source.save(draft); saved = draft; reviewed = null }
    WeaveToolScreen(stringResource(R.string.ovr_title), onDismiss = { if (!operation.busy) onDismiss() }, secure = true, actions = {
        val plan = reviewed
        when {
            // Nothing to check in a removed or disabled override.
            text.isBlank() || !enabled -> TextButton(::store, Modifier.testTag("override-save"), enabled = !operation.busy && saved != null && draft != saved) {
                Text(stringResource(R.string.net_save), translate = false)
            }
            plan == null -> TextButton({
                problem = null
                operation.run {
                    try { reviewed = withContext(Dispatchers.Default) { ConfigOverride.parse(text) } }
                    catch (error: OverrideProblem) { problem = error.path }
                }
            }, Modifier.testTag("override-preview"), enabled = !operation.busy && draft != saved) {
                Text(stringResource(R.string.overlay_preview), translate = false)
            }
            else -> TextButton(::store, Modifier.testTag("override-save"), enabled = !operation.busy) {
                Text(stringResource(R.string.net_save), translate = false)
            }
        }
    }) {
        OperationStatus(operation)
        if (saved == null) return@WeaveToolScreen
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { ControlSwitch(stringResource(R.string.ovr_enabled), enabled, !operation.busy) { enabled = it; reviewed = null } }
            problem?.let { path ->
                item {
                    Text(stringResource(R.string.ovr_problem, path), Modifier.testTag("override-problem").semantics { liveRegion = LiveRegionMode.Polite },
                        color = MaterialTheme.colorScheme.error, translate = false)
                }
            }
            reviewed?.let { plan ->
                items(plan.summary) { (section, count) -> NetworkRow(section, count.toString()) }
                if (plan.ignored.isNotEmpty()) item {
                    Column(Modifier.testTag("override-ignored")) {
                        Text(stringResource(R.string.ovr_ignored), translate = false, style = MaterialTheme.typography.labelLarge)
                        Text(plan.ignored.take(20).joinToString("\n"), translate = false, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                PrivateInput {
                    OutlinedTextField(text, { input ->
                        if (input.length <= ConfigOverride.LIMIT) { text = input; reviewed = null; problem = null }
                    }, Modifier.fillMaxWidth().testTag("override-text"), enabled = !operation.busy, minLines = 12,
                        label = { Text("YAML", translate = false) },
                        textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        // Keeps keyboards from learning credentials inside proxies.
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
                }
            }
        }
    }
}
