package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.routing.*

internal enum class RulePage(val label: Int) {
    LIST(R.string.power_import), HOSTS(R.string.power_hosts),
}

internal data class RuleBatch(val rows: List<LocalRouteRule>, val invalid: List<Int>, val duplicates: Int)

private fun clashRule(text: String): LocalRouteRule {
    val parts = text.removePrefix("- ").split(',').map(String::trim)
    require(parts.size == 3)
    val type = when (parts.first().uppercase()) {
        "DOMAIN" -> LocalRuleType.DOMAIN
        "DOMAIN-SUFFIX" -> LocalRuleType.DOMAIN_SUFFIX
        "DOMAIN-KEYWORD" -> LocalRuleType.DOMAIN_KEYWORD
        "IP-CIDR" -> LocalRuleType.IP_CIDR
        "IP-CIDR6" -> LocalRuleType.IP_CIDR6
        else -> error("type")
    }
    val action = when (parts.last().uppercase()) {
        "DIRECT" -> LocalRuleAction.DIRECT
        "REJECT" -> LocalRuleAction.REJECT
        "DEFAULT" -> LocalRuleAction.DEFAULT
        else -> error("action")
    }
    return LocalRouteRule(type = type, value = parts[1], action = action)
}

private fun hostsLine(text: String): List<LocalRouteRule> {
    val words = text.split(Regex("\\s+"))
    val domains = if (words.size == 1) words else {
        require(words.first() in setOf("0.0.0.0", "127.0.0.1", "::", "::1"))
        words.drop(1)
    }
    return domains.map { name ->
        require(name.contains('.') && name.any(Char::isLetter) && !name.startsWith("."))
        LocalRouteRule(type = LocalRuleType.DOMAIN, value = name, action = LocalRuleAction.REJECT)
    }
}

internal fun parseRuleBatch(input: String, base: List<LocalRouteRule>, page: RulePage): RuleBatch {
    require(input.length <= MAX_TOOL_INPUT)
    val rows = mutableListOf<LocalRouteRule>()
    val invalid = mutableListOf<Int>()
    val seen = base.mapTo(hashSetOf()) { it.copy(id = "") }
    var duplicates = 0
    input.lineSequence().forEachIndexed { i, raw ->
        val line = raw.substringBefore('#').trim()
        if (line.isEmpty() || line == "rules:") return@forEachIndexed
        runCatching {
            require(line.length <= 1024)
            val parsed = when (page) {
                RulePage.LIST -> listOf(clashRule(line))
                RulePage.HOSTS -> hostsLine(line)
            }
            parsed.map(LocalRouteRuleValidator::normalize)
        }.onFailure { invalid.add(i + 1) }.onSuccess { rules ->
            for (rule in rules) if (seen.add(rule.copy(id = ""))) rows.add(rule) else duplicates++
        }
    }
    return RuleBatch(rows, invalid, duplicates)
}

internal typealias LocalRuleCommit = (List<LocalRouteRule>, List<LocalRouteRule>, (Boolean) -> Unit) -> Unit

@Composable
internal fun RuleWorkshop(initial: List<LocalRouteRule>, commit: LocalRuleCommit, close: () -> Unit) {
    val base = remember { initial }
    var page by remember { mutableStateOf(RulePage.LIST) }
    var input by remember(page) { mutableStateOf("") }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val project = remember(input, page) { { _: () -> Unit -> parseRuleBatch(input, base, page) } }
    val batch = rememberNodeProjection(input.length, project, project, debounceMillis = 140, asyncAbove = 256)
    val next = batch?.let { base + it.rows }
    val canApply = next != null && next != base && next.size <= LocalRouteRuleValidator.MAX_RULES && batch.invalid.isEmpty()
    PowerSheet(
        R.string.power_rules, close, busy, failed,
        apply = if (canApply) {
            {
                busy = true
                commit(base, requireNotNull(next)) { ok ->
                    busy = false
                    failed = !ok
                    if (ok) close()
                }
            }
        } else null,
        bar = { PowerTabs(RulePage.entries, page, { it.label }) { if (!busy) page = it } },
    ) {
        item { DocumentInput(input, if (page == RulePage.HOSTS) "0.0.0.0 ads.example.org" else "DOMAIN-SUFFIX,example.org,DIRECT") { input = it } }
        if (batch == null) item { LinearProgressIndicator() }
        else {
            item {
                Text(stringResource(R.string.power_batch, batch.rows.size, batch.duplicates), translate = false)
                if (batch.invalid.isNotEmpty()) Text(
                    stringResource(R.string.power_lines, batch.invalid.take(12).joinToString()),
                    color = MaterialTheme.colorScheme.error, translate = false,
                )
                if (base.size + batch.rows.size > LocalRouteRuleValidator.MAX_RULES) Text("最多保存 256 条本地规则")
            }
            itemsIndexed(batch.rows.take(LocalRouteRuleValidator.MAX_RULES)) { _, rule ->
                RuleSummary(rule)
            }
        }
    }
}

@Composable
private fun RuleSummary(rule: LocalRouteRule) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        Text(rule.value, translate = false)
        Text(rule.type.label, style = MaterialTheme.typography.bodySmall)
        Text(rule.groupId ?: rule.action.label, color = MaterialTheme.colorScheme.primary, translate = rule.groupId == null)
    }
}
