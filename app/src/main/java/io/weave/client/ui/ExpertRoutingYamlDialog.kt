package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.weave.client.data.ExpertRoutingYaml
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun ExpertRoutingYamlDialog(close: () -> Unit) {
    val copy = rememberAppOwnedCopy()
    val scope = rememberCoroutineScope()
    var base by rememberToolDraft { mutableStateOf("") }
    var draft by rememberToolDraft { mutableStateOf("") }
    var review by remember { mutableStateOf<ExpertRoutingYaml.Review?>(null) }
    var validated by remember { mutableStateOf(false) }
    var issue by remember { mutableStateOf<ExpertRoutingYaml.Issue?>(null) }
    var busy by remember { mutableStateOf(false) }
    fun edit(input: String, baseline: Boolean) {
        val accepted = input.length <= ExpertRoutingYaml.MAX_TEXT
        val next = if (accepted) input else ""
        if (baseline) base = next else draft = next
        issue = if (accepted) null else ExpertRoutingYaml.Issue(1, ExpertRoutingYaml.Reason.TOO_LARGE, baseline)
    }
    val keyboard = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false)
    WeaveFormSheet(locked = busy, onDismissRequest = { if (!busy) close() },
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("检查路由 YAML") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("只读 · 不保存、不应用、不联网")
                val result = review
                if (result != null) {
                    for ((section, delta) in listOf("proxies" to result.proxies, "proxy-groups" to result.groups, "rules" to result.rules)) {
                        Text("$section  +${delta.added}  −${delta.removed}  ~${delta.changed}", translate = false)
                        if (delta.reordered) Text("顺序变更")
                    }
                    if (result.ruleLines.isNotEmpty()) {
                        Text("规则出口变更")
                        val from = copy("对照 YAML")
                        val to = copy("配置草稿")
                        for ((old, next) in result.ruleLines) Text("$from L$old → $to L$next", translate = false)
                    }
                } else if (validated) {
                    Text("草稿符合此处支持的格式。")
                } else {
                    val mono = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
                    PrivateInput {
                        OutlinedTextField(base, { edit(it, true) }, Modifier.fillMaxWidth(), enabled = !busy,
                            label = { Text("对照 YAML") }, keyboardOptions = keyboard, minLines = 3, maxLines = 5, textStyle = mono)
                    }
                    PrivateInput {
                        OutlinedTextField(draft, { edit(it, false) }, Modifier.fillMaxWidth(), enabled = !busy,
                            label = { Text("配置草稿") }, keyboardOptions = keyboard, minLines = 3, maxLines = 5, textStyle = mono)
                    }
                    Text("仅支持静态 SOCKS5、select 组和 DOMAIN、DOMAIN-SUFFIX、MATCH。")
                }
                issue?.let { error ->
                    val field = copy(if (error.baseline) "对照 YAML" else "配置草稿")
                    val reason = copy(when (error.reason) {
                        ExpertRoutingYaml.Reason.TOO_LARGE -> "配置过长"
                        ExpertRoutingYaml.Reason.YAML -> "YAML 格式错误"
                        ExpertRoutingYaml.Reason.UNSUPPORTED -> "不支持此字段或类型"
                        ExpertRoutingYaml.Reason.DUPLICATE -> "存在重复项"
                        ExpertRoutingYaml.Reason.VALUE -> "缺少必填项或值无效"
                        ExpertRoutingYaml.Reason.REFERENCE -> "引用不存在"
                        ExpertRoutingYaml.Reason.RULE_ORDER -> "MATCH 须为最后一条规则"
                    })
                    Text("$field · L${error.line}: $reason", color = MaterialTheme.colorScheme.error, translate = false)
                }
            }
        },
        confirmButton = {
            Button(enabled = !busy && (validated || review != null || (draft.isNotBlank() && issue?.reason != ExpertRoutingYaml.Reason.TOO_LARGE)), onClick = {
                if (validated || review != null) { validated = false; review = null }
                else {
                    busy = true
                    issue = null
                    val a = base; val b = draft
                    scope.launch {
                        try {
                            if (a.isBlank()) { withContext(Dispatchers.Default) { ExpertRoutingYaml.validate(b) }; validated = true }
                            else review = withContext(Dispatchers.Default) { ExpertRoutingYaml.compare(a, b) }
                        } catch (e: ExpertRoutingYaml.Issue) { issue = e }
                        finally { busy = false }
                    }
                }
            }) { Text(when { validated || review != null -> "返回编辑"; base.isBlank() -> "验证草稿"; else -> "预览差异" }) }
        },
        dismissButton = { TextButton(onClick = close, enabled = !busy) { Text("关闭") } })
}
