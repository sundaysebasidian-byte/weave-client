package io.weave.client.ui

import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.routing.*
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class ConnectionSeed(
    val destination: String, val network: String, val uid: Int, val at: Long, val chain: List<String>,
    val owner: String? = null, val app: String? = null,
)

internal val LocalConnectionRule = staticCompositionLocalOf<((ConnectionSeed) -> Unit)?> { null }
internal val LocalRulePanel = staticCompositionLocalOf<@Composable () -> Unit> { {} }

internal fun destinationRules(address: String, network: String): List<LocalRouteRule> {
    if (address.length !in 1..259 || address.any { it.isWhitespace() || it.isISOControl() }) return emptyList()
    val split = address.startsWith('[') || address.count { it == ':' } == 1
    val port = if (split) address.substringAfterLast(':') else null
    if (port != null && (port.any { it !in '0'..'9' } || (port.toIntOrNull() ?: 0) !in 1..65535)) return emptyList()
    val raw = if (split) address.substringBeforeLast(':') else address
    val host = raw.removeSurrounding("[", "]").lowercase()
    val type = when {
        ':' in host && LocalRouteRuleValidator.parseIpv6Address(host) != null -> LocalRuleType.IP_CIDR6
        host != raw.lowercase() -> return emptyList()
        LocalRouteRuleValidator.parseIpv4Address(host, host.length) != null -> LocalRuleType.IP_CIDR
        LocalRouteRuleValidator.isDomain(host) && host.any { it in 'a'..'z' } -> LocalRuleType.DOMAIN
        else -> return emptyList()
    }
    val value = when (type) {
        LocalRuleType.IP_CIDR6 -> "$host/128"
        LocalRuleType.IP_CIDR -> "$host/32"
        else -> host
    }
    val service = "$host:$port/${network.lowercase()}"
    return buildList {
        if (type == LocalRuleType.DOMAIN && port != null && DomainService.parse(service) != null) {
            add(LocalRouteRule(type = LocalRuleType.DOMAIN_SERVICE, value = service, action = LocalRuleAction.DEFAULT))
        }
        add(LocalRouteRule(type = type, value = value, action = LocalRuleAction.DEFAULT))
    }.mapNotNull { runCatching { LocalRouteRuleValidator.normalize(it) }.getOrNull() }
}

/** Use OkHttp's bundled public suffix list offline, including private suffixes. */
internal fun expandedDestinations(
    address: String, network: String,
    rootDomain: (String) -> String? = { "https://$it".toHttpUrlOrNull()?.topPrivateDomain() },
): List<LocalRouteRule> {
    val rows = destinationRules(address, network)
    val host = rows.lastOrNull()?.takeIf { it.type == LocalRuleType.DOMAIN } ?: return rows
    val root = try {
        rootDomain(host.value)
    } catch (_: IllegalStateException) {
        // Keep exact matches available if the platform suffix database cannot be loaded.
        null
    } ?: return rows
    return listOf(host, host.copy(type = LocalRuleType.DOMAIN_SUFFIX, value = root)) + rows.dropLast(1)
}

internal fun observedExit(chain: List<String>, groups: Map<String, String>, pins: List<RouteTarget>): RuleExit? {
    val name = chain.lastOrNull() ?: return null
    return when (name) {
        "DIRECT", "WEAVE-DIRECT" -> RuleExit(LocalRuleAction.DIRECT)
        "REJECT", "REJECT-DROP" -> RuleExit(LocalRuleAction.REJECT)
        "DEFAULT" -> RuleExit(LocalRuleAction.DEFAULT)
        else -> if (name.startsWith("group.")) name.removePrefix("group.").takeIf { it in groups }
            ?.let { RuleExit(LocalRuleAction.REJECT, it) }
        else pins.firstOrNull {
            when (it.kind) {
                RouteKind.AUTO -> name == "sub.${it.subscriptionId}.auto"
                RouteKind.FIXED -> name == "node.${it.subscriptionId}.${it.nodeId}"
                else -> false
            }
        }?.let { RuleExit(LocalRuleAction.REJECT, pinned = it) }
    }
}

@Composable
internal fun ConnectionRuleHost(
    viewModel: AppViewModel, rules: RoutingRulesViewModel, groups: Map<String, String>, content: @Composable () -> Unit,
) {
    var seed by rememberToolDraft { mutableStateOf<ConnectionSeed?>(null) }
    val select = remember { { row: ConnectionSeed -> seed = row } }
    CompositionLocalProvider(LocalConnectionRule provides select, LocalRulePanel provides {
        seed?.let { row ->
            val context = LocalContext.current.applicationContext
            val nodes by viewModel.nodes.collectAsStateWithLifecycle()
            val sources by viewModel.subscriptions.collectAsStateWithLifecycle()
            val exit = remember(row, nodes, sources, groups) {
                val last = row.chain.lastOrNull()
                val node = nodes.firstOrNull { last == "node.${it.subscriptionId}.${it.id}" }
                val source = sources.firstOrNull { last == "sub.${it.id}.auto" }
                observedExit(row.chain, groups, listOfNotNull(
                    node?.let { RouteTarget(RouteKind.FIXED, it.name, it.subscriptionId, it.id) },
                    source?.let { RouteTarget(RouteKind.AUTO, it.name, it.id) },
                ))
            }
            var draft by rememberToolDraft(row) { mutableStateOf<Pair<ConnectionSeed, List<LocalRouteRule>>?>(null) }
            LaunchedEffect(row) {
                if (draft != null) return@LaunchedEffect
                draft = withContext(Dispatchers.IO) {
                    val app = io.weave.client.apps.InstalledAppRepository(context).connectionOwner(row.uid)?.appAt(row.at)
                    row.copy(owner = app?.packageName, app = app?.label) to expandedDestinations(row.destination, row.network)
                }
            }
            draft?.let { (source, choices) ->
                ConnectionRuleEditor(source, choices, exit, groups, rules, close = { seed = null })
            }
        }
    }) { content() }
}

@Composable
private fun ConnectionRuleEditor(
    seed: ConnectionSeed, choices: List<LocalRouteRule>, observed: RuleExit?, groups: Map<String, String>,
    rules: RoutingRulesViewModel, close: () -> Unit,
) {
    var type by rememberSaveable { mutableStateOf(choices.firstOrNull()?.type) }
    var action by rememberToolDraft { mutableStateOf(observed) }
    var scoped by rememberSaveable { mutableStateOf(seed.owner != null) }
    var minutes by rememberSaveable { mutableIntStateOf(0) }
    var saving by rememberToolDraft { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val copy = rememberAppOwnedCopy()
    val selected = choices.find { it.type == type }
    val target = action
    val service = type == LocalRuleType.DOMAIN_SERVICE
    val allowService = !scoped && minutes == 0 && target?.pinned == null
    val visibleChoices = choices.filter { it.type != LocalRuleType.DOMAIN_SERVICE || allowService }
    val canSave = selected != null && target != null && (target.group == null || target.group in groups) &&
        (!service || allowService) && (!scoped || seed.owner != null)
    PowerSheet(R.string.power_new_rule, close, saving, failed || choices.isEmpty(),
        apply = if (canSave) ({
            saving = true
            rules.saveConnectionRule(requireNotNull(selected), seed.takeIf { scoped },
                requireNotNull(target), minutes) { ok ->
                saving = false
                if (ok) close() else failed = true
            }
        }) else null) {
        if (selected != null) item {
            ChoiceChips(visibleChoices, selected, {
                if (it.type == LocalRuleType.DOMAIN_SUFFIX) stringResource(R.string.rule_root) else copy(it.type.label)
            }) { type = it.type }
            Text(selected.value, translate = false)
            if (seed.app != null && !service) ControlSwitch(seed.app, scoped) { scoped = it }
            if (!service) RuleDurationChoices(minutes, allowPermanent = true) { minutes = it }
            RuleExitPicker(groups, target, observed.takeUnless { service }) { action = it }
        }
    }
}
