package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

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
    LIST(R.string.power_import), DOMAINS(R.string.rule_domains), EXCHANGE(R.string.rule_exchange),
    HOSTS(R.string.power_hosts), TEST(R.string.power_simulate), ORDER(R.string.power_order), AUDIT(R.string.power_audit),
}

internal data class RuleBatch(val rows: List<LocalRouteRule>, val invalid: List<Int>, val duplicates: Int, val unknown: Set<Int> = emptySet())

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

private val HOST_FIELDS = Regex("\\s+")
private val LOCAL_HOSTS_REJECT_ADDRESSES = setOf("0.0.0.0", "127.0.0.1", "::", "::1")

private fun hostsLine(text: String): List<LocalRouteRule> {
    val words = text.split(HOST_FIELDS)
    val domains = if (words.size == 1) words else {
        require(words.first() in LOCAL_HOSTS_REJECT_ADDRESSES)
        words.drop(1)
    }
    return domains.map { name ->
        require(name.contains('.') && name.any(Char::isLetter) && !name.startsWith("."))
        LocalRouteRule(type = LocalRuleType.DOMAIN, value = name, action = LocalRuleAction.REJECT)
    }
}

internal fun parseRuleBatch(input: String, base: List<LocalRouteRule>, page: RulePage, domainExit: RuleExit = RuleExit(LocalRuleAction.REJECT)): RuleBatch {
    if (page == RulePage.EXCHANGE && input.isNotEmpty()) return parseLocalExchange(input)
    require(input.length <= MAX_TOOL_INPUT)
    val rows = mutableListOf<LocalRouteRule>()
    val invalid = mutableListOf<Int>()
    val seen = base.mapTo(hashSetOf()) { it.copy(id = "") }
    var duplicates = 0
    input.lineSequence().forEachIndexed { i, raw ->
        val line = if (page == RulePage.DOMAINS) raw.trim() else raw.substringBefore('#').trim()
        if (line.isEmpty() || page != RulePage.DOMAINS && line == "rules:") return@forEachIndexed
        runCatching {
            require(line.length <= 1024)
            val parsed = when (page) {
                RulePage.LIST -> listOf(clashRule(line))
                RulePage.HOSTS -> hostsLine(line)
                RulePage.DOMAINS -> listOf(LocalRouteRule(type = LocalRuleType.DOMAIN, value = line,
                    action = domainExit.action, groupId = domainExit.group))
                else -> error("format")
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
internal fun RuleWorkshop(initial: List<LocalRouteRule>, commit: LocalRuleCommit, close: () -> Unit, groups: Map<String, String> = emptyMap()) {
    val base = rememberToolDraft { initial }
    var edits by rememberToolDraft { mutableStateOf(listOf(base)) }
    val draft = edits.last()
    fun stage(rows: List<LocalRouteRule>) {
        if (draft != rows) edits = (edits + listOf(rows)).takeLast(40)
    }
    var page by rememberSaveable { mutableStateOf(RulePage.LIST) }
    // These are independent unsaved documents, not one value owned by whichever tab is visible.
    // Keep them in this dialog only; neither switching tabs nor entering text applies a rule.
    val inputDrafts = rememberToolDraft { mutableStateMapOf<RulePage, String>() }
    val inputPage = page
    val input = inputDrafts[inputPage].orEmpty()
    val updateInput: (String) -> Unit = { inputDrafts[inputPage] = it }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    val simulation = page == RulePage.TEST
    val rulesInput = if (simulation) "" else input
    var domainExit by rememberToolDraft { mutableStateOf(RuleExit(LocalRuleAction.REJECT)) }
    val choices = rememberToolDraft(rulesInput, page) { mutableStateMapOf<Int, RuleExit>() }
    val project = remember(rulesInput, page, draft, domainExit) {
        { _: () -> Unit -> parseRuleBatch(rulesInput, draft, page, domainExit) }
    }
    val batch = rememberNodeProjection(rulesInput.length, project, project, debounceMillis = 140, asyncAbove = 256)
    val cases = if (simulation && input.isNotBlank()) {
        val run = remember(input, draft) { { check: () -> Unit -> simulateRules(input, base, draft, check) } }
        rememberNodeProjection(Int.MAX_VALUE, run, run, debounceMillis = 160)
    } else emptyList()
    val conflicts = if (page == RulePage.AUDIT) remember(draft) { ruleConflicts(draft) } else emptyList()
    val rows = batch?.rows?.mapIndexed { index, row ->
        choices[index]?.let { row.copy(action = it.action, groupId = it.group) } ?: row
    }.orEmpty()
    val next = draft + rows
    val overlaps = remember(next) { if (rows.isNotEmpty() && next.size <= 512) LocalRuleOrder.explain(next) else emptyMap() }
    val canApply = batch != null && next != base && next.size <= LocalRouteRuleValidator.MAX_RULES && batch.invalid.isEmpty() &&
        batch.unknown.all { it in choices.keys } && rows.all { it.groupId == null || it.groupId in groups }
    PowerSheet(
        R.string.power_rules, close, busy, failed,
        apply = if (canApply) {
            {
                busy = true
                commit(base, next) { ok ->
                    busy = false
                    failed = !ok
                    if (ok) close()
                }
            }
        } else null,
        bar = { PowerTabs(RulePage.entries, page, { it.label }) { if (!busy) page = it } },
    ) {
        if (simulation) {
            item {
                DocumentInput(input, "example.org tcp 443\n192.0.2.1 udp 53", updateInput)
                Text(stringResource(R.string.power_simulate), translate = false)
            }
            if (cases == null) item { LinearProgressIndicator() }
            else itemsIndexed(cases) { i, result ->
                Column {
                    Text(result.input, translate = false)
                    if (!result.valid) Text(stringResource(R.string.power_lines, (i + 1).toString()), translate = false)
                    else {
                        val copy = rememberAppOwnedCopy()
                        fun explain(rule: LocalRouteRule?) = rule?.let { (it.groupId ?: copy(it.action.label)) + " · " + it.value } ?: "—"
                        Text(explain(result.saved) + " → " + explain(result.draft), translate = false,
                            color = if (result.saved != result.draft) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.primary)
                    }
                }
            }
            return@PowerSheet
        }
        if (page == RulePage.AUDIT) {
            item {
                Text(stringResource(R.string.power_covered, conflicts.size), translate = false)
                val redundant = conflicts.filter { it.redundant }.mapTo(hashSetOf()) { it.index }
                if (redundant.isNotEmpty()) {
                    PowerButton(R.string.power_clean, "disable-covered") {
                        stage(draft.mapIndexed { index, rule -> if (index in redundant) rule.copy(enabled = false) else rule })
                    }
                }
                PowerButton(R.string.power_undo, "undo-audit", edits.size > 1) { edits = edits.dropLast(1) }
            }
            itemsIndexed(conflicts) { _, issue ->
                val earlier = draft[issue.before]
                val current = draft[issue.index]
                LiquidGlassPanel {
                    Column(Modifier.padding(12.dp)) {
                        Text("#${issue.before + 1} · ${earlier.value}", translate = false)
                        Text(earlier.groupId ?: earlier.action.label, translate = earlier.groupId == null)
                        RuleSummary(current)
                        if (!issue.redundant) PowerButton(R.string.power_promote, "promote-${issue.index}") {
                            stage(draft.toMutableList().apply { add(issue.before, removeAt(issue.index)) })
                        }
                    }
                }
            }
            return@PowerSheet
        }
        if (page == RulePage.ORDER) {
            item {
                Row {
                    PowerButton(R.string.power_undo, "undo", edits.size > 1) { edits = edits.dropLast(1) }
                    PowerButton(R.string.library_reset, "reset-order", draft != base) { stage(base) }
                }
            }
            itemsIndexed(draft, key = { _, rule -> rule.id }) { index, rule ->
                OrderedRule(rule, index, draft.size) { updated, position ->
                    stage(draft.toMutableList().apply {
                        removeAt(index)
                        add(position, updated)
                    })
                }
            }
            return@PowerSheet
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (page == RulePage.EXCHANGE) ExportRuleActions(draft)
                if (page == RulePage.DOMAINS) RuleExitPicker(groups, domainExit) { domainExit = it }
                DocumentInput(input, when (page) {
                    RulePage.HOSTS -> "0.0.0.0 ads.example.org"
                    RulePage.DOMAINS -> "example.org\nexample.com"
                    RulePage.EXCHANGE -> RULE_HEADER
                    else -> "DOMAIN-SUFFIX,example.org,DIRECT"
                }, updateInput)
            }
        }
        if (batch == null) item { LinearProgressIndicator() }
        else {
            item {
                if (batch.duplicates > 0) Text(stringResource(R.string.power_batch, batch.rows.size, batch.duplicates), translate = false)
                if (draft.size + batch.rows.size > LocalRouteRuleValidator.MAX_RULES) Text("最多保存 256 条本地规则")
            }
            itemsIndexed(batch.invalid.chunked(12)) { _, lines ->
                Text(stringResource(R.string.power_lines, lines.joinToString()),
                    color = MaterialTheme.colorScheme.error, translate = false)
            }
            itemsIndexed(rows.take(LocalRouteRuleValidator.MAX_RULES)) { index, rule ->
                Column {
                    Text(rule.value, translate = false)
                    val copy = rememberAppOwnedCopy()
                    val details = buildList {
                        add(copy(rule.type.label))
                        if (index !in batch.unknown) add(groups[rule.groupId] ?: copy(rule.action.label))
                        if (!rule.enabled) add(stringResource(R.string.library_disabled))
                    }
                    Text(details.joinToString(" · "), style = MaterialTheme.typography.bodySmall, translate = false)
                    if (index in batch.unknown) RuleExitPicker(groups, choices[index]) { choices[index] = it }
                    overlaps[rule.id]?.let {
                        Text(stringResource(R.string.rule_conflict, it.earlierIndex + 1),
                            color = MaterialTheme.colorScheme.error, translate = false)
                    }
                }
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

@Composable
private fun OrderedRule(rule: LocalRouteRule, index: Int, size: Int, replace: (LocalRouteRule, Int) -> Unit) {
    var editing by rememberSaveable { mutableStateOf(false) }
    LiquidGlassPanel(onClick = { editing = true }) {
        Column(Modifier.padding(12.dp)) {
            Text("#${index + 1}", style = MaterialTheme.typography.labelSmall, translate = false)
            RuleSummary(rule)
        }
    }
    if (!editing) return
    var value by rememberToolDraft { mutableStateOf(rule.value) }
    var position by rememberSaveable { mutableStateOf((index + 1).toString()) }
    var action by rememberSaveable { mutableStateOf(rule.action) }
    val valid = remember(value, action) {
        runCatching { LocalRouteRuleValidator.normalize(rule.copy(value = value, action = action)) }.getOrNull()
    }
    val target = position.toIntOrNull()?.takeIf { it in 1..size }
    WeaveFormSheet(
        onDismissRequest = { editing = false },
        title = { Text(rule.type.label) },
        text = {
            Column {
                PrivateInput {
                    OutlinedTextField(value, { value = it }, isError = valid == null, maxLines = 3)
                }
                OutlinedTextField(position, { position = it }, isError = target == null,
                    label = { Text("# 1–$size", translate = false) }, singleLine = true)
                if (rule.groupId == null) {
                    ChoiceChips(LocalRuleAction.entries, action, { rememberAppOwnedCopy()(it.label) }) { action = it }
                }
            }
        },
        confirmButton = {
            PowerButton(R.string.power_apply, "move-rule", valid != null && target != null) {
                replace(requireNotNull(valid), requireNotNull(target) - 1)
                editing = false
            }
        },
    )
}

internal data class RuleConflict(val index: Int, val before: Int, val redundant: Boolean)

internal fun ruleConflicts(rules: List<LocalRouteRule>): List<RuleConflict> {
    val matches = LocalRuleOrder.explain(rules)
    return rules.mapIndexedNotNull { index, row ->
        val match = matches[row.id]?.takeIf { it.fullyCovered } ?: return@mapIndexedNotNull null
        val prior = rules[match.earlierIndex]
        RuleConflict(index, match.earlierIndex, prior.action == row.action && prior.groupId == row.groupId)
    }
}

internal data class RuleCase(val input: String, val valid: Boolean, val saved: LocalRouteRule?, val draft: LocalRouteRule?)

internal fun simulateRules(
    text: String, saved: List<LocalRouteRule>, draft: List<LocalRouteRule>, check: () -> Unit,
): List<RuleCase> {
    val lines = text.lineSequence().take(257).toList()
    if (lines.size > 256) return listOf(RuleCase("> 256", false, null, null))
    return lines.map { raw ->
        check()
        val parts = raw.trim().lowercase().split(Regex("\\s+"))
        val host = parts.first()
        val protocol = parts.getOrNull(1)
        val port = parts.getOrNull(2)?.toIntOrNull()
        val ip = LocalRouteRuleValidator.parseIpv4Address(host, host.length) != null ||
            (':' in host && LocalRouteRuleValidator.parseIpv6Address(host) != null)
        if ((!ip && !LocalRouteRuleValidator.isDomain(host)) ||
            !(parts.size == 1 || parts.size == 3 && protocol in listOf("tcp", "udp") && port != null && port in 1..65535)
        ) return@map RuleCase(raw, false, null, null)
        fun match(rules: List<LocalRouteRule>) =
            LocalRuleMatcher.firstMatch(if (ip) "" else host, host.takeIf { ip }, rules, protocol, port)
        RuleCase(raw, true, match(saved), match(draft))
    }
}
