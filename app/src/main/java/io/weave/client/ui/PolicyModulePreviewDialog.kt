package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import io.weave.client.policy.PolicyModuleReview
import io.weave.client.policy.PolicyRule

@Composable
internal fun PolicyModulePreviewDialog(review: PolicyModuleReview, cancel: () -> Unit, confirm: () -> Unit) {
    val pack = review.next
    val copy = rememberLaneACopy()
    val needsKeyReview = review.signerFingerprint != null &&
        review.previous?.signaturePublicKey == null
    var keyReviewed by remember(review) { mutableStateOf(false) }
    fun ruleText(rule: PolicyRule) = "${rule.type}  ${rule.value}  →  ${rule.action}"
    WeaveFormSheet(onDismissRequest = cancel, title = { Text(copy("模块变更预览"), translate = false) }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            item { Column {
                Text(pack.name, translate = false, style = MaterialTheme.typography.titleMedium)
                Text(listOfNotNull(review.previous?.let { "v${it.version}" }, "v${pack.version}").joinToString(" → "), translate = false)
                Text(copy("来源：本地文件。仅能更改匹配流量的路由。导入后需手动启用。"), translate = false)
                if (review.replacesActiveVersion) {
                    Text(copy("导入会替换并停用当前版本。"), translate = false, color = MaterialTheme.colorScheme.error)
                }
                val signer = review.signerFingerprint
                if (signer == null) Text(copy("无发布者签名"), translate = false)
                else {
                    Text(copy(if (needsKeyReview) "首次使用，请独立核对签名密钥" else "与上次签名密钥一致"), translate = false)
                    androidx.compose.foundation.text.selection.SelectionContainer {
                        Text(signer, translate = false, fontFamily = FontFamily.Monospace)
                    }
                }
                if (needsKeyReview) {
                    Row(Modifier.toggleable(keyReviewed, role = Role.Checkbox, onValueChange = { keyReviewed = it }),
                        verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(checked = keyReviewed, onCheckedChange = null)
                        Text(copy("我已核对发布者密钥"), translate = false, style = MaterialTheme.typography.bodySmall)
                    }
                }
                Text("+${review.added.size}  −${review.removed.size}", translate = false)
                if (review.orderChanged) Text(copy("规则顺序已改变"), translate = false)
            } }
            item {
                Column {
                    Text(copy("规则权限"), translate = false, style = MaterialTheme.typography.titleSmall)
                    Text(copy("按匹配类型和动作比较去重后的规则数。"), translate = false, style = MaterialTheme.typography.bodySmall)
                }
            }
            itemsIndexed(review.capabilities) { _, scope ->
                val kind = scope.type.name.replace('_', '-')
                Text("$kind · ${scope.action}  ${scope.before} → ${scope.after}", translate = false,
                    style = MaterialTheme.typography.bodySmall)
            }
            // Show complete ordered rules, not just the first handful of changes, before activation.
            itemsIndexed(pack.rules) { i, rule ->
                Text("${i + 1}. ${ruleText(rule)}", translate = false, style = MaterialTheme.typography.bodySmall)
            }
            itemsIndexed(review.removed) { _, rule -> Text("− ${ruleText(rule)}", translate = false) }
        }
    }, confirmButton = { TextButton(enabled = !needsKeyReview || keyReviewed, onClick = confirm) { Text("导入") } },
        dismissButton = { TextButton(onClick = cancel) { Text("取消") } })
}
