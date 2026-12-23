package io.weave.client.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.ServiceRuleCompiler

/** Finds what the user called a saved group or node behind one of the core's own names. */
internal val LocalExitNames = staticCompositionLocalOf<(String) -> String?> { { null } }

private const val GROUP = "group."
private const val NODE = "node."
private val NODE_PREFIX = Regex("^(own\\.)?(chain:[^:]+:)?(weave:[^:]+:)?")

internal fun exitNames(groups: List<CustomProxyGroup>, nodes: List<ProxyNode>): (String) -> String? = { exit ->
    when {
        exit.startsWith(GROUP) -> groups.find { it.id == exit.removePrefix(GROUP) }?.name
        exit.startsWith(NODE) -> nodes.find { exit == "$NODE${it.subscriptionId}.${it.id}" }?.let { NodeDisplayName.core(it.name) }
        else -> null
    }
}

@Composable
internal fun ExitNamesHost(viewModel: AppViewModel, content: @Composable () -> Unit) {
    val groups by viewModel.customGroups.collectAsStateWithLifecycle()
    val nodes by viewModel.nodes.collectAsStateWithLifecycle()
    CompositionLocalProvider(LocalExitNames provides remember(groups, nodes) { exitNames(groups, nodes) }, content = content)
}

/** Selectors Weave creates itself. The node they picked follows them in a chain and says more. */
private fun isAutomatic(exit: String) = exit == "WEAVE-CROSS-AUTO" || exit.startsWith("sub.") && exit.endsWith(".auto")

internal data class ExitWords(val direct: String, val default: String, val automatic: String, val group: String)

internal fun exitText(exit: String, words: ExitWords, names: (String) -> String?): String = when {
    exit == "DIRECT" || exit == "WEAVE-DIRECT" -> words.direct
    exit == "DEFAULT" -> words.default
    isAutomatic(exit) -> words.automatic
    else -> names(exit) ?: if (exit.startsWith(GROUP)) words.group else NodeDisplayName.core(exit.replace(NODE_PREFIX, ""))
}

/** [chain] is ordered like the core reports it: the hop really used first, the rule's exit last. */
internal fun readableChain(chain: List<String>, words: ExitWords, names: (String) -> String?): List<String> =
    chain.filterIndexed { index, hop -> index == 0 || !isAutomatic(hop) && !hop.startsWith(NODE) }
        .map { exitText(it, words, names) }

@Composable
private fun exitWords(): ExitWords {
    val language = LocalWeaveLanguage.current
    return remember(language) {
        ExitWords(localizeWeaveText("直连", language), localizeWeaveText("默认出口", language),
            localizeWeaveText("自动选择", language), localizeWeaveText("策略组", language))
    }
}

@Composable
internal fun exitText(exit: String): String {
    val words = exitWords()
    val names = LocalExitNames.current
    return remember(exit, words, names) { exitText(exit, words, names) }
}

/** The matched rule and the path the core really used, from the rule's exit down to the node. */
@Composable
internal fun exitPath(rule: String, chain: List<String>): String {
    val words = exitWords()
    val names = LocalExitNames.current
    val service = ServiceRuleCompiler.category(rule.substringAfter(" · "))?.let { stringResource(it.title) }
    return remember(rule, chain, words, names, service) { ConnectionRowLabel.format(service ?: rule, readableChain(chain, words, names)) }
}
