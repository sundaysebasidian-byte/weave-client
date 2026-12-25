package io.weave.client.ui

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.routing.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal const val RULE_HEADER = "WEAVE-LOCAL-RULES/1"

// The wire format carries predicates, never an internal identifier, group name or proxy address.
internal fun exportLocalRules(rows: List<LocalRouteRule>): String = buildString {
    appendLine(RULE_HEADER)
    for (row in rows) {
        val rule = LocalRouteRuleValidator.normalize(row)
        append(rule.type.name).append('\t').append(rule.value).append('\t')
        append(if (rule.groupId == null) rule.action.name else "CHOOSE").append('\t')
        appendLine(if (rule.enabled) "1" else "0")
    }
}

internal fun parseLocalExchange(input: String): RuleBatch {
    require(input.length <= MAX_TOOL_INPUT)
    val rows = mutableListOf<LocalRouteRule>()
    val invalid = mutableListOf<Int>()
    val unknown = mutableSetOf<Int>()
    for ((index, line) in input.lineSequence().withIndex()) {
        if (index == 0) {
            if (line != RULE_HEADER) return RuleBatch(emptyList(), listOf(1), 0)
            continue
        }
        if (line.isEmpty()) continue
        if (rows.size >= LocalRouteRuleValidator.MAX_RULES) {
            invalid.add(index + 1)
            break
        }
        try {
            val fields = line.split('\t', limit = 5)
            require(fields.size == 4 && fields[2].isNotBlank() && fields[3] in listOf("0", "1"))
            val action = LocalRuleAction.entries.find { it.name == fields[2] }
            val rule = LocalRouteRuleValidator.normalize(LocalRouteRule(type = LocalRuleType.valueOf(fields[0]),
                value = fields[1], action = action ?: LocalRuleAction.REJECT, enabled = fields[3] == "1"))
            if (action == null) unknown += rows.size
            rows.add(rule)
        } catch (_: IllegalArgumentException) {
            invalid.add(index + 1)
        }
    }
    return RuleBatch(rows, invalid, 0, unknown)
}

internal data class RuleExit(val action: LocalRuleAction, val group: String? = null, val pinned: io.weave.client.domain.RouteTarget? = null)

@Composable
internal fun RuleExitPicker(groups: Map<String, String>, selected: RuleExit?, observed: RuleExit? = null, select: (RuleExit) -> Unit) {
    val copy = rememberAppOwnedCopy()
    val choices = LocalRuleAction.entries.map { RuleExit(it) } + groups.keys.map { RuleExit(LocalRuleAction.REJECT, it) }
    PickValue(R.string.library_exit, choices + listOfNotNull(observed?.takeIf { it.pinned != null }), selected,
        { it.pinned?.label ?: groups[it.group] ?: copy(it.action.label) }, select)
}

@Composable
internal fun ExportRuleActions(rows: List<LocalRouteRule>) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var failed by rememberSaveable { mutableStateOf(false) }
    var pending by rememberToolDraft { mutableStateOf<String?>(null) }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        val content = pending
        pending = null
        if (uri != null && content != null) scope.launch {
            failed = withContext(Dispatchers.IO + kotlinx.coroutines.NonCancellable) {
                runCatching {
                    require(uri.scheme == "content")
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).bufferedWriter().use { it.write(content) }
                }.isFailure
            }
        }
    }
    Column {
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PowerButton(R.string.rule_export, "rule-export", rows.isNotEmpty()) {
                pending = exportLocalRules(rows)
                failed = runCatching { create.launch("weave-rules.txt") }.isFailure
            }
            PowerButton(R.string.rep_share, "rule-share", rows.isNotEmpty()) {
                val intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, exportLocalRules(rows))
                failed = runCatching { context.startActivity(Intent.createChooser(intent, null)) }.isFailure
            }
        }
        if (failed) Text(stringResource(R.string.power_failed), translate = false, color = MaterialTheme.colorScheme.error)
    }
}
