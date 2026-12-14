package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import io.weave.client.data.RoutingPreset
import io.weave.client.data.RoutingPresetOverride
import io.weave.client.data.RoutingPresetSlot
import io.weave.client.data.RoutingPresetSnapshot
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.RoutingMode
import io.weave.client.domain.StrategyScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun RoutingPresetsDialog(
    load: suspend () -> RoutingPresetSnapshot,
    save: suspend (RoutingPresetSnapshot, RoutingPresetSlot, RoutingPreset) -> Unit,
    apply: (RoutingPresetSnapshot, RoutingPreset, (String?) -> Unit) -> Unit,
    overlayOwner: AppViewModel? = null,
    close: () -> Unit,
) {
    var showOverlay by remember { mutableStateOf(false) }
    var yamlReview by remember { mutableStateOf(false) }
    val copy = rememberLaneACopy()
    val owned = rememberAppOwnedCopy()
    val scope = rememberCoroutineScope()
    var snapshot by remember { mutableStateOf<RoutingPresetSnapshot?>(null) }
    var source by remember { mutableStateOf<RoutingPreset?>(null) }
    var loadedSlot by remember { mutableStateOf<RoutingPresetSlot?>(null) }
    var draft by remember { mutableStateOf(RoutingPresetOverride()) }
    var reviewed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var savedSlot by remember { mutableStateOf<RoutingPresetSlot?>(null) }

    fun edit(next: RoutingPresetOverride = RoutingPresetOverride()) {
        draft = next
        reviewed = false
        savedSlot = null
        error = null
    }
    suspend fun loadFresh() {
        val latest = load()
        snapshot = latest
        source = latest.active
        loadedSlot = null
        edit()
    }
    suspend fun runLocal(action: suspend () -> Unit) {
        busy = true
        try { action() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = "本地方案未能读取或保存，请重新载入。" }
        finally { busy = false }
    }
    LaunchedEffect(Unit) { runLocal { loadFresh() } }
    val current = snapshot
    val target = source?.let(draft::resolve)
    val changes = if (current == null || target == null) emptyList() else current.active.changesTo(target)

    if (showOverlay && overlayOwner != null) {
        ClashOverlayDialog(overlayOwner) { showOverlay = false }
        return
    }
    if (yamlReview) { ExpertRoutingYamlDialog { yamlReview = false }; return }
    WeaveDialog(onDismissRequest = { if (!busy) close() },
        title = { Text(copy("路由方案"), translate = false) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (overlayOwner != null) TextButton(enabled = !busy, onClick = { showOverlay = true }) {
                    Text(androidx.compose.ui.res.stringResource(io.weave.client.R.string.overlay_title), translate = false)
                }
                TextButton(enabled = !busy, onClick = { yamlReview = true }) { Text("检查路由 YAML") }
                Text(copy("仅保存下列四项设置，不包含节点、密钥或完整配置。"), translate = false,
                    style = MaterialTheme.typography.bodySmall)
                if (current != null && target != null) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        RoutingPresetSlot.entries.forEach { slot ->
                            FilterChip(selected = loadedSlot == slot, enabled = !busy, onClick = {
                                loadedSlot = slot
                                source = current.slots[slot] ?: current.active
                                edit()
                            }, label = { Text(slot.name, translate = false) })
                        }
                        if (current.previous != null) {
                            TextButton(enabled = !busy, onClick = { source = current.previous; loadedSlot = null; edit() }) {
                                Text(copy("载入上一方案"), translate = false)
                            }
                        }
                    }
                    PresetField("运行模式", RoutingMode.entries, target.mode, { it.label }, !busy) {
                        edit(draft.copy(mode = it))
                    }
                    PresetField("国内智能直连", listOf(true, false), target.domesticDirect, RoutingPreset.Companion::toggleLabel, !busy) {
                        edit(draft.copy(domesticDirect = it))
                    }
                    PresetField("自动节点策略", AutomaticStrategy.entries, target.strategy, { it.label }, !busy) {
                        edit(draft.copy(strategy = it))
                    }
                    PresetField("策略组范围", StrategyScope.entries, target.scope, { it.label }, !busy) {
                        edit(draft.copy(scope = it))
                    }
                    if (reviewed) {
                        Text(copy("与当前方案的差异"), translate = false, style = MaterialTheme.typography.titleSmall)
                        if (changes.isEmpty()) Text(copy("没有变化"), translate = false)
                        changes.forEach { change ->
                            Text("${owned(change.label)}: ${owned(change.before)} → ${owned(change.after)}", translate = false)
                        }
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            RoutingPresetSlot.entries.forEach { slot ->
                                TextButton(enabled = !busy && current.slots[slot] != target, onClick = {
                                    scope.launch {
                                        runLocal {
                                            save(current, slot, target)
                                            snapshot = current.copy(slots = current.slots + (slot to target))
                                            savedSlot = slot
                                        }
                                    }
                                }) {
                                    val key = if (slot in current.slots) "覆盖方案" else "保存到方案"
                                    Text("${copy(key)} ${slot.name}", translate = false)
                                }
                            }
                        }
                        savedSlot?.let { Text("${copy("方案已保存")} · ${it.name}", translate = false) }
                    }
                }
                error?.let {
                    val localized = copy(it)
                    Text(if (localized == it) owned(it) else localized, translate = false, color = MaterialTheme.colorScheme.error)
                    TextButton(enabled = !busy, onClick = { scope.launch { runLocal { loadFresh() } } }) {
                        Text(copy("重新载入方案"), translate = false)
                    }
                }
            }
        },
        confirmButton = {
            TextButton(enabled = !busy && current != null && target != null && (!reviewed || changes.isNotEmpty()), onClick = {
                if (current == null || target == null) return@TextButton
                if (!reviewed) reviewed = true
                else {
                    busy = true
                    apply(current, target) { message ->
                        busy = false
                        if (message == null) close() else error = message
                    }
                }
            }) { Text(copy(if (reviewed) "切换到此方案" else "对照预览"), translate = false) }
        },
        dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("取消") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun <T> PresetField(label: String, options: List<T>, value: T, text: (T) -> String, enabled: Boolean, select: (T) -> Unit) {
    Column {
        Text(label, style = MaterialTheme.typography.titleSmall)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            options.forEach { option ->
                FilterChip(selected = value == option, enabled = enabled, onClick = { select(option) },
                    label = { Text(text(option)) })
            }
        }
    }
}
