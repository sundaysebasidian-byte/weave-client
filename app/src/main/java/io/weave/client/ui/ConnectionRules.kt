package io.weave.client.ui

import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.routing.*

internal val LocalConnectionRule = staticCompositionLocalOf<((String, String) -> Unit)?> { null }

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

@Composable
internal fun ConnectionRuleHost(
    add: (LocalRuleType, String, LocalRuleAction, (Boolean) -> Unit) -> Unit, content: @Composable () -> Unit,
) {
    var options by remember { mutableStateOf<List<LocalRouteRule>?>(null) }
    val select = remember { { host: String, network: String -> options = destinationRules(host, network) } }
    CompositionLocalProvider(LocalConnectionRule provides select) { content() }
    val choices = options ?: return
    var rule by remember(choices) { mutableStateOf(choices.firstOrNull()) }
    var action by remember(choices) { mutableStateOf<LocalRuleAction?>(null) }
    var saving by remember { mutableStateOf(false) }
    var failed by remember(choices) { mutableStateOf(false) }
    val copy = rememberAppOwnedCopy()
    val selected = rule
    val target = action
    PowerSheet(R.string.power_new_rule, { options = null }, saving, failed || choices.isEmpty(),
        apply = if (selected != null && target != null) ({
            saving = true
            add(selected.type, selected.value, target) { ok ->
                saving = false
                if (ok) options = null else failed = true
            }
        }) else null) {
        if (selected != null) item {
            PowerTabsForRule(choices, selected) { rule = it }
            Text(selected.value, translate = false)
            PickValue(R.string.library_exit, LocalRuleAction.entries, action, { copy(it.label) }) { action = it }
        }
    }
}

@Composable
private fun PowerTabsForRule(choices: List<LocalRouteRule>, selected: LocalRouteRule, pick: (LocalRouteRule) -> Unit) {
    val copy = rememberAppOwnedCopy()
    if (choices.size > 1) PickValue(R.string.power_rules, choices, selected, { copy(it.type.label) }, pick)
    else Text(selected.type.label)
}
