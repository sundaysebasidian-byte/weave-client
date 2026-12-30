package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.R
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType

/** The rules in their order. A line on the left says where the traffic goes; adding is a sheet of its own. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LocalRouteRulesDialog(
    state: LocalRouteRuleState,
    onAdd: (LocalRuleType, String, LocalRuleAction, (Boolean) -> Unit) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
    groups: Map<String, String> = emptyMap(),
    onBatch: LocalRuleCommit? = null,
    onGroupAdd: (LocalRuleType, String, String, (Boolean) -> Unit) -> Unit = { _, _, _, done -> done(false) },
) {
    val copy = rememberAppOwnedCopy()
    var workshop by rememberSaveable { mutableStateOf(false) }
    val precedence = remember(state.rules) { io.weave.client.routing.LocalRuleOrder.explain(state.rules) }
    var adding by rememberSaveable { mutableStateOf(false) }
    var group by rememberSaveable { mutableStateOf<String?>(null) }
    var type by rememberSaveable { mutableStateOf(LocalRuleType.DOMAIN_SUFFIX) }
    var action by rememberSaveable { mutableStateOf(LocalRuleAction.DIRECT) }
    var draft by rememberToolDraft { mutableStateOf(LocalRuleValueDraft()) }

    WeaveToolScreen(
        title = "本地域名 / IP 规则",
        onDismiss = onDismiss,
        actions = {
            if (onBatch != null) HeaderActionButton(
                Icons.Rounded.Tune, stringResource(R.string.power_rules), { workshop = true }, Modifier.testTag("rule-workshop"),
            )
            HeaderActionButton(
                Icons.Rounded.Add, localizedContentDescription("添加规则"), { adding = true },
                Modifier.testTag("local-rule-add"), emphasized = true,
            )
        },
    ) {
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth().testTag("local-rule-list"),
            contentPadding = PaddingValues(
                start = WeaveUiTokens.screenHorizontal, end = WeaveUiTokens.screenHorizontal, top = 8.dp, bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (state.error != null && !adding) item(key = "error") {
                WeaveNotice(icon = Icons.Rounded.Warning, message = state.error, tone = WeaveStatusTone.CRITICAL)
            }
            if (state.rules.isEmpty()) item(key = "empty") {
                WeaveEmptyPage(
                    stringResource(R.string.rules_empty_help), Modifier.fillParentMaxSize(),
                    actionLabel = localizedContentDescription("添加规则"), onAction = { adding = true },
                )
            }
            itemsIndexed(state.rules, key = { _, rule -> rule.id }, contentType = { _, _ -> "local-route-rule" }) { position, rule ->
                val owner = rule.groupId
                val output = if (owner == null) copy(rule.action.label) else groups[owner] ?: copy("阻止")
                val dot = when {
                    owner != null -> if (owner in groups) RouteDot.PROXY else RouteDot.BLOCK
                    rule.action == LocalRuleAction.DIRECT -> RouteDot.DIRECT
                    rule.action == LocalRuleAction.REJECT -> RouteDot.BLOCK
                    else -> RouteDot.PROXY
                }
                val overlap = precedence[rule.id]?.let { hint ->
                    copy(if (hint.fullyCovered) "完全覆盖" else "部分重叠") + " · #${hint.earlierIndex + 1}"
                }
                RuleRow(position, rule, output, dot, listOfNotNull(copy(rule.type.label), overlap).joinToString(" · "),
                    onToggle = { onToggle(rule.id, it) }, onDelete = { onDelete(rule.id) })
            }
        }
        if (workshop && onBatch != null) RuleWorkshop(state.rules, onBatch, { workshop = false }, groups)
        if (adding) WeaveSheet({ adding = false }, title = "添加规则") {
            Column(Modifier.padding(horizontal = 14.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LocalRuleType.entries.forEach { option ->
                        FilterChip(selected = type == option, onClick = { type = option }, label = { Text(option.label) })
                    }
                }
                PrivateInput {
                    OutlinedTextField(
                        value = draft.value,
                        onValueChange = { draft = LocalRuleValueDraft(it) },
                        label = {
                            Text(
                                when (type) {
                                    LocalRuleType.EXPRESSION -> "(*.example.test | api.test) & tcp & port:443"
                                    LocalRuleType.DOMAIN_SERVICE -> "+.example.test:443/tcp+udp"
                                    LocalRuleType.DOMAIN -> "例如 example.com"
                                    LocalRuleType.DOMAIN_SUFFIX -> "例如 google.com"
                                    LocalRuleType.DOMAIN_KEYWORD -> "例如 ads"
                                    LocalRuleType.IP_CIDR -> "例如 203.0.113.0/24"
                                    LocalRuleType.IP_CIDR6 -> "例如 2001:db8::/32"
                                },
                            )
                        },
                        singleLine = true,
                        isError = state.error != null || draft.exceedsLimit,
                        supportingText = if (draft.exceedsLimit) ({ Text("规则值长度无效") }) else null,
                        modifier = Modifier.fillMaxWidth().testTag("local-rule-value"),
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    LocalRuleAction.entries.forEach { option ->
                        val dot = when (option) {
                            LocalRuleAction.DIRECT -> RouteDot.DIRECT
                            LocalRuleAction.REJECT -> RouteDot.BLOCK
                            else -> RouteDot.PROXY
                        }
                        FilterChip(
                            selected = group == null && action == option, onClick = { group = null; action = option },
                            label = { Text(option.label) }, leadingIcon = { ExitDot(dot) },
                        )
                    }
                    groups.forEach { (id, label) ->
                        FilterChip(
                            selected = group == id, onClick = { group = id; action = LocalRuleAction.REJECT },
                            label = { Text(label, translate = false) }, leadingIcon = { ExitDot(RouteDot.PROXY) },
                        )
                    }
                }
                state.error?.let { WeaveNotice(icon = Icons.Rounded.Warning, message = it, tone = WeaveStatusTone.CRITICAL) }
                Button(
                    onClick = {
                    val submitted = draft
                    val submittedType = type
                    val submittedAction = action
                    if (submitted.canAdd) {
                        val selected = group
                        val complete: (Boolean) -> Unit = { added ->
                            if (added && draft === submitted && type == submittedType && action == submittedAction && group == selected) {
                                draft = LocalRuleValueDraft()
                                adding = false
                            }
                        }
                        if (selected == null) onAdd(submittedType, submitted.value, submittedAction, complete)
                        else if (selected in groups) onGroupAdd(submittedType, submitted.value, selected, complete)
                    }
                    },
                    enabled = draft.canAdd && (group == null || group in groups),
                    modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget).testTag("local-rule-save"),
                ) { Text("添加规则") }
            }
        }
    }
}

@Composable
private fun ExitDot(dot: RouteDot) = Box(Modifier.size(8.dp).background(routeDotColor(dot), CircleShape))

@Composable
private fun RuleRow(
    position: Int, rule: LocalRouteRule, output: String, dot: RouteDot, detail: String,
    onToggle: (Boolean) -> Unit, onDelete: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val tint = routeDotColor(dot).copy(alpha = if (rule.enabled) 1f else 0.3f)
    var confirmDelete by remember(rule.id) { mutableStateOf(false) }
    if (confirmDelete) WeaveDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text(stringResource(R.string.settings_delete_confirm_title), translate = false) },
        text = { Text(stringResource(R.string.settings_delete_confirm_body, rule.value), translate = false) },
        confirmButton = {
            TextButton(onClick = { confirmDelete = false; onDelete() }) { Text("删除", color = scheme.error) }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
    )
    Row(
        Modifier.fillMaxWidth().weaveCard(false).height(IntrinsicSize.Min).heightIn(min = 60.dp).padding(end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.padding(start = 12.dp, top = 12.dp, bottom = 12.dp).width(3.dp).fillMaxHeight().background(tint, CircleShape))
        Column(Modifier.weight(1f).padding(horizontal = 12.dp, vertical = 9.dp)) {
            Text(
                rule.value, fontWeight = FontWeight.Medium, fontSize = 15.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = if (rule.enabled) scheme.onSurface else scheme.onSurfaceVariant, translate = false,
            )
            Text(
                "#${position + 1} · $detail → $output", translate = false, color = scheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        WeaveSwitch(checked = rule.enabled, onCheckedChange = onToggle)
        IconButton(onClick = { confirmDelete = true }) {
            Icon(Icons.Rounded.DeleteOutline, localizedContentDescription("删除规则"), tint = scheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp))
        }
    }
}
