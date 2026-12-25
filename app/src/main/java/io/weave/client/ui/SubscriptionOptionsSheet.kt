package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.weave.client.R
import io.weave.client.subscription.SubscriptionOptions
import io.weave.client.subscription.SubscriptionSecretStore
import io.weave.client.subscription.multiplierLabel
import io.weave.client.subscription.nodeMultiplier
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private val agents = listOf("", "Clash", "mihomo", "sing-box", "v2rayNG")

@Composable
internal fun SubscriptionOptionsSheet(id: String, remote: Boolean, connected: Boolean,
    load: suspend (String) -> SubscriptionSecretStore.OptionsEditor,
    save: suspend (String, SubscriptionSecretStore.OptionsEditor, SubscriptionOptions) -> Unit,
    close: () -> Unit) {
    var initial by rememberToolDraft(id) { mutableStateOf<SubscriptionSecretStore.OptionsEditor?>(null) }
    var agent by rememberToolDraft(id) { mutableStateOf("") }
    var words by rememberToolDraft(id) { mutableStateOf("") }
    var limit by rememberToolDraft(id) { mutableStateOf<Double?>(null) }
    var retry by rememberToolDraft(id) { mutableStateOf(false) }
    var busy by remember(id) { mutableStateOf(false) }
    var error by remember(id) { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(id) {
        if (initial != null) return@LaunchedEffect
        try {
            val editor = load(id)
            agent = editor.options.userAgent
            words = editor.options.hiddenWords.joinToString(", ")
            limit = editor.options.maxMultiplier
            retry = editor.options.retryViaProxy
            initial = editor
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            error = "无法读取此订阅设置"
        }
    }
    val keywords = remember(words) { SubscriptionOptions.words(words) }
    val unreadable = initial?.unreadable == true
    val valid = SubscriptionOptions.validAgent(agent)
    val next = if (valid && keywords != null) initial?.options?.copy(
        userAgent = agent, retryViaProxy = retry, hiddenWords = keywords, maxMultiplier = limit) else null
    WeaveFormSheet(
        locked = busy, onDismissRequest = close,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        title = { Text("订阅设置") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                val editor = initial
                if (editor != null) {
                    if (unreadable) Text("无法读取此订阅设置", color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.testTag("subscription-options-unreadable"))
                    if (remote) {
                        Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("subscription-auto-retry").toggleable(
                            value = retry, enabled = !busy && (connected || retry), role = Role.Switch,
                            onValueChange = { retry = it },
                        ), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text("失败后走代理重试")
                                Text("节点服务商可见订阅域名", style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(retry, onCheckedChange = null, enabled = !busy && (connected || retry))
                        }
                        PrivateInput {
                            OutlinedTextField(agent, { agent = it.take(SubscriptionOptions.MAX_AGENT_LENGTH + 1) },
                                Modifier.fillMaxWidth().testTag("subscription-user-agent"),
                                label = { Text("User-Agent", translate = false) }, singleLine = true,
                                enabled = !busy, isError = !valid)
                        }
                        if (!valid) Text("User-Agent 格式无效", color = MaterialTheme.colorScheme.error)
                        val default = rememberAppOwnedCopy()("默认")
                        ChoiceChips(agents, agent, { it.ifEmpty { default } }, enabled = !busy) { agent = it }
                    }
                    PrivateInput {
                        OutlinedTextField(words, { words = it.take(SubscriptionOptions.MAX_WORDS *
                            (SubscriptionOptions.MAX_WORD_LENGTH + 2) + 1) },
                            Modifier.fillMaxWidth().testTag("subscription-hidden-words"), enabled = !busy,
                            label = { Text("隐藏关键词") }, placeholder = { Text("用逗号或换行分隔") },
                            minLines = 2, maxLines = 4, isError = keywords == null)
                    }
                    HiddenWordSuggestions(editor.nodeNames, keywords, busy) { words = it.joinToString(", ") }
                    val rated = remember(editor.nodeNames) { editor.nodeNames.any { nodeMultiplier(it) != null } }
                    if (rated || limit != null) {
                        Text(stringResource(R.string.node_auto_limit), translate = false)
                        ChoiceChips(listOf(null, 0.5, 1.0, 1.5, 2.0, 3.0, 5.0), limit,
                            { it?.let(::multiplierLabel) ?: stringResource(R.string.node_no_limit) },
                            enabled = !busy) { limit = it }
                    }
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        confirmButton = {
            Button(modifier = Modifier.testTag("subscription-options-save"),
                enabled = !busy && initial != null && next != null && (unreadable || next != initial?.options), onClick = {
                val editor = initial ?: return@Button
                val value = next ?: return@Button
                busy = true
                scope.launch {
                    try {
                        save(id, editor, value)
                        close()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        error = "保存失败，请重新打开"
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (unreadable && next == SubscriptionOptions.DEFAULT) "重置设置" else "保存") }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("取消") } },
    )
}

@Composable
private fun HiddenWordSuggestions(names: List<String>, keywords: List<String>?, busy: Boolean,
    change: (List<String>) -> Unit) {
    val matches = remember(names) { { check: () -> Unit -> matchingHiddenWords(names, check) } }
    val suggestions = rememberNodeProjection(names.size, matches, matches).orEmpty()
    if (keywords == null) {
        Text("最多 24 个词，每个不超过 48 个字符", color = MaterialTheme.colorScheme.error)
    } else {
        val filter = remember(keywords) { SubscriptionOptions(hiddenWords = keywords) }
        val count = remember(names, filter) { { check: () -> Unit -> filter.hiddenCount(names, check) } }
        val hidden = if (keywords.isEmpty()) 0 else rememberNodeProjection(names.size, count, count)
        if (hidden != null && hidden > 0) Text(stringResource(R.string.hidden_node_count, hidden), translate = false,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.testTag("subscription-hidden-preview"))
    }
    if (suggestions.isEmpty()) return
    FlowRow(Modifier.fillMaxWidth().testTag("subscription-word-suggestions"),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (word in suggestions) {
            val selected = keywords.orEmpty().any { it.equals(word, ignoreCase = true) }
            FilterChip(selected, onClick = {
                val list = keywords ?: return@FilterChip
                change(if (selected) list.filterNot { it.equals(word, ignoreCase = true) } else list + word)
            }, enabled = !busy && keywords != null && (selected || keywords.size < SubscriptionOptions.MAX_WORDS),
                label = { Text(word, translate = false) }, modifier = Modifier.heightIn(min = 48.dp))
        }
    }
}
