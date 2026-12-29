package io.weave.client.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.data.RecoveryEvidence
import io.weave.client.data.localEvidence
import io.weave.client.BuildConfig
import io.weave.client.policy.PolicyPack
import io.weave.client.policy.PolicyPackIntegrity

@Composable
internal fun RecoveryCenterDialog(
    recovery: RecoveryCenterState,
    onClearSafeMode: () -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val state = (recovery as? RecoveryCenterState.Ready)?.snapshot
    val reading = recovery == RecoveryCenterState.Loading
    var copyStatus by remember(state) { mutableStateOf<String?>(null) }
    WeavePage(title = "恢复中心", onDismiss = onDismiss) {
        val copy = rememberAppOwnedCopy()
        val status = when {
            reading -> copy("正在刷新")
            state == null -> copy("请求失败")
            state.safeMode || state.failureCount > 0 -> copy("注意")
            state.localEvidence() == RecoveryEvidence.EMPTY -> stringResource(R.string.local_recovery_empty)
            else -> stringResource(R.string.local_recovery_past)
        }
        ToolMotifPicture(ToolMotif.RETURN, stringResource(R.string.tool_summary, copy("恢复中心"), status),
            active = state != null && !state.safeMode && state.failureCount == 0 && state.lastHealthyAtMillis != null)
        if (state == null) {
            if (reading) {
                WeaveBusy(Modifier.size(22.dp))
                Text("正在刷新")
            } else {
                WeaveNotice(icon = Icons.Rounded.Warning, message = "请求失败", tone = WeaveStatusTone.CRITICAL)
                Button(onClick = onRefresh, modifier = Modifier.fillMaxWidth()) { Text("刷新") }
            }
        } else {
            // Every value shown comes from RecoveryState; nothing is estimated.
            val evidence = state.localEvidence()
            val scheme = MaterialTheme.colorScheme
            val good = weaveToneColor(WeaveStatusTone.POSITIVE)
            val now = when {
                state.safeMode -> scheme.error
                state.failureCount > 0 -> weaveToneColor(WeaveStatusTone.CAUTION)
                else -> good
            }
            val healthy = state.lastHealthyAtMillis
            val failures = state.failureCount.coerceIn(0, 6)
            if (evidence == RecoveryEvidence.EMPTY) ToolCaption(status)
            else WeaveToolSection(Modifier.testTag("recovery-timeline")) {
                val locale = androidx.compose.ui.platform.LocalResources.current.configuration.locales[0]
                val alone = failures == 0 && !state.safeMode
                Column {
                    if (healthy != null) LensStation(good, first = true, last = alone, line = if (alone) good else now) {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(
                                remember(healthy, locale) {
                                    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT, locale)
                                        .format(java.util.Date(healthy))
                                },
                                translate = false, fontWeight = FontWeight.Medium,
                            )
                            if (alone) Text(
                                stringResource(R.string.local_recovery_past), translate = false,
                                style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant,
                            )
                        }
                    }
                    // One mark for each start that failed since then; the last one says why.
                    repeat((failures - 1).coerceAtLeast(0)) { index -> LensStation(now, first = healthy == null && index == 0, hollow = true, line = now) {} }
                    if (!alone) LensStation(now, first = healthy == null && failures < 2, last = true, line = now) {
                        Column(Modifier.padding(vertical = 8.dp)) {
                            Text(
                                stringResource(when (evidence) {
                                    RecoveryEvidence.SAFE_BOTH -> R.string.local_recovery_both
                                    RecoveryEvidence.SAFE -> R.string.local_recovery_safe
                                    RecoveryEvidence.RESTORED -> R.string.local_recovery_restored
                                    RecoveryEvidence.REJECTED -> R.string.local_recovery_rejected
                                    RecoveryEvidence.NO_UNDERLAY -> R.string.local_recovery_underlay
                                    RecoveryEvidence.NO_INTERFACE -> R.string.local_recovery_interface
                                    else -> R.string.local_recovery_unknown
                                }),
                                translate = false,
                            )
                            if (failures > 0) Text(
                                "连续失败：${state.failureCount} 次", color = scheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                            )
                        }
                    }
                }
            }
            if (state.safeMode) Button(
                onClick = onClearSafeMode, modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.actionHeight),
            ) { Text("解除安全模式") }
            if (evidence != RecoveryEvidence.EMPTY) WeaveActionRow(
                icon = WeaveIcons.Document, title = copyStatus ?: "复制诊断摘要",
                supporting = "仅包含版本、系统 API、恢复状态和错误代码；不包含原始日志、地址或订阅数据。",
                onClick = {
                    val summary = io.weave.client.data.SupportDiagnostics.build(
                        BuildConfig.VERSION_NAME, Build.VERSION.SDK_INT, state,
                    )
                    val copied = copySensitiveText(context, "Weave diagnostics", summary, expireAfterCopy = false)
                    copyStatus = if (copied) "诊断摘要已复制" else "无法访问剪贴板"
                },
            )
        }
    }
}

@Composable
internal fun PolicyPackDialog(
    state: PolicyPackState,
    onImport: (Uri) -> Unit,
    onToggle: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val copy = rememberLaneACopy()
    var pickerUnavailable by remember(state) { mutableStateOf(false) }
    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument(),
    ) { uri -> uri?.let(onImport) }
    WeaveToolScreen(title = "离线策略包", onDismiss = onDismiss) {
        LazyColumn(
            modifier = Modifier.weight(1f),
            contentPadding = WeavePagePadding,
            verticalArrangement = Arrangement.spacedBy(WeaveUiTokens.listGap),
        ) {
            item(key = "packs", contentType = "policy-overview") {
                val active = state.packs.any { it.active }
                val status = when {
                    state.packs.isEmpty() -> copy("还没有策略包")
                    active -> stringResource(R.string.guard_enabled)
                    else -> stringResource(R.string.guard_off)
                }
                ToolMotifPicture(ToolMotif.PACK, stringResource(R.string.tool_summary, copy("离线策略包"), status), active)
            }
            item(key = "import", contentType = "policy-import") {
                Button(
                    onClick = {
                        pickerUnavailable = false
                        try {
                            filePicker.launch(arrayOf("application/json", "text/*", "application/octet-stream"))
                        } catch (_: ActivityNotFoundException) {
                            pickerUnavailable = true
                        } catch (_: SecurityException) {
                            pickerUnavailable = true
                        }
                    },
                    enabled = !state.running,
                    modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget),
                ) {
                    Icon(WeaveIcons.CloudDown, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(7.dp))
                    Text("导入 .weave-policy JSON", textAlign = TextAlign.Center)
                }
            }
            // Result of the last import/toggle/delete, shown above the list so it is seen
            // without scrolling past every pack.
            val notice = if (pickerUnavailable) "无法打开系统文件选择器。请安装或启用文件管理应用后重试。" else state.error ?: state.message
            notice?.let { message ->
                item(key = "status", contentType = "policy-status") {
                    WeaveNotice(
                        icon = if (pickerUnavailable || state.error != null) Icons.Rounded.Warning else Icons.Rounded.CheckCircle,
                        message = copy(message),
                        tone = if (pickerUnavailable || state.error != null) WeaveStatusTone.CRITICAL else WeaveStatusTone.POSITIVE,
                    )
                }
            }
            if (state.packs.isEmpty()) {
                item(key = "empty", contentType = "policy-empty") {
                    ToolCaption(copy("还没有策略包"))
                }
            }
            items(
                items = state.packs,
                key = { it.id },
                contentType = { "policy-pack" },
            ) { pack ->
                PolicyPackRow(pack, !state.running, onToggle, onDelete)
            }
        }
    }
}

@Composable
private fun PolicyPackRow(
    pack: PolicyPack,
    enabled: Boolean,
    onToggle: (String, Boolean) -> Unit,
    onDelete: (String) -> Unit,
) {
    val integrityLabel = when (pack.integrity) {
        PolicyPackIntegrity.VERIFIED_SIGNATURE -> "签名已验证"
        PolicyPackIntegrity.VERIFIED_HASH -> "哈希已验证"
        PolicyPackIntegrity.UNSIGNED_REVIEW -> "无签名·需复核"
        PolicyPackIntegrity.INVALID -> "无效"
    }
    val integrityColor = when (pack.integrity) {
        PolicyPackIntegrity.VERIFIED_SIGNATURE, PolicyPackIntegrity.VERIFIED_HASH -> MaterialTheme.colorScheme.secondary
        PolicyPackIntegrity.UNSIGNED_REVIEW -> MaterialTheme.colorScheme.tertiary
        PolicyPackIntegrity.INVALID -> MaterialTheme.colorScheme.error
    }
    LiquidGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(WeaveUiTokens.radiusLarge),
        elevation = 0.dp,
    ) {
        Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            // Same integrity label as the metadata line, as a tinted tag so review/invalid packs
            // stand out; the value comes straight from PolicyPack.integrity.
            WeaveStateTag(integrityLabel, integrityColor)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(pack.name, fontWeight = FontWeight.SemiBold, translate = false)
                    Text(
                        "v${pack.version} · ${pack.ruleCount} 条 · $integrityLabel",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                WeaveSwitch(checked = pack.active, enabled = enabled, onCheckedChange = { onToggle(pack.id, it) })
            }
            if (pack.description.isNotBlank()) {
                Text(
                    pack.description,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    translate = false,
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    pack.sha256.take(16) + "…",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                    modifier = Modifier.weight(1f),
                    translate = false,
                )
                var confirmDelete by androidx.compose.runtime.saveable.rememberSaveable(pack.id) { mutableStateOf(false) }
                if (confirmDelete) {
                    WeaveDialog(
                        onDismissRequest = { confirmDelete = false },
                        title = { Text(stringResource(R.string.settings_delete_confirm_title), translate = false) },
                        text = { Text(stringResource(R.string.settings_delete_confirm_body, pack.name), translate = false) },
                        confirmButton = {
                            TextButton(onClick = { confirmDelete = false; onDelete(pack.id) }) {
                                Text("删除", color = MaterialTheme.colorScheme.error)
                            }
                        },
                        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("取消") } },
                    )
                }
                TextButton(
                    onClick = { confirmDelete = true },
                    enabled = enabled,
                    modifier = Modifier.heightIn(min = WeaveUiTokens.minTouchTarget),
                ) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
internal fun VpnShortcutConfirmation(connect: Boolean, onDismiss: () -> Unit, onConfirm: () -> Unit) {
    WeaveDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("vpn-shortcut-confirmation"),
        title = {
            Text(stringResource(if (connect) R.string.shortcut_connect_long else R.string.shortcut_disconnect_long),
                translate = false)
        },
        text = { Text(stringResource(R.string.vpn_shortcut_confirmation), translate = false) },
        dismissButton = {
            TextButton(onClick = onDismiss, modifier = Modifier.testTag("vpn-shortcut-cancel")) { Text("取消") }
        },
        confirmButton = {
            Button(onClick = onConfirm) {
                Text(stringResource(if (connect) R.string.action_connect else R.string.action_disconnect), translate = false)
            }
        },
    )
}
