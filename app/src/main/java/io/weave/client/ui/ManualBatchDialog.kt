package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import io.weave.client.subscription.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ManualBatchDialog(load: suspend () -> List<ManualBatchRow>,
    save: suspend (List<ManualBatchRow>, String?, Boolean, String?) -> Unit, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var rows by remember { mutableStateOf(emptyList<ManualBatchRow>()) }
    var selected by rememberSaveable { mutableStateOf(emptySet<String>()) }
    var prefix by rememberSaveable { mutableStateOf("") }
    var changeTag by rememberSaveable { mutableStateOf(false) }
    var tag by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(true) }
    var stale by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try { rows = load() } catch (e: CancellationException) { throw e }
        catch (_: Exception) { stale = true } finally { busy = false }
    }
    val selectedRows = rows.filter { it.sourceId in selected }
    val namePrefix = prefix.takeIf { it.isNotBlank() }
    val names = remember(selectedRows, namePrefix) { runCatching { ManualNodeBatch.names(selectedRows, namePrefix) }.getOrNull() }
    val label = remember(tag) { runCatching { ReviewNodeTags.normalize(tag) } }
    val editable = !busy && !stale
    val canSave = editable && names != null && (!changeTag || label.isSuccess) && selectedRows.any {
        names[it.sourceId] != it.name || changeTag && it.label != label.getOrNull()
    }
    WeaveFormSheet(locked = busy, onDismissRequest = { if (!busy) close() }, title = { Text("整理手动节点") }, text = {
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 460.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                if (stale) Text("无法保存手动节点，请重新打开重试", color = MaterialTheme.colorScheme.error)
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedTextField(prefix, { prefix = it.take(65) }, Modifier.fillMaxWidth().testTag("manual-batch-prefix"), enabled = editable,
                    singleLine = true, label = { Text("新名称前缀（可选）") },
                    isError = selectedRows.isNotEmpty() && names == null)
                Row(Modifier.fillMaxWidth().testTag("manual-batch-change-tag").toggleable(changeTag, enabled = editable, role = Role.Checkbox,
                    onValueChange = { changeTag = it }), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(changeTag, null, enabled = editable)
                    Text("同时修改标签")
                }
                if (changeTag) OutlinedTextField(tag, { tag = it.take(65) }, Modifier.fillMaxWidth().testTag("manual-batch-tag"), enabled = editable,
                    singleLine = true, label = { Text("本地标签") }, isError = label.isFailure)
                Text("选择节点并核对预览", style = MaterialTheme.typography.labelLarge)
            }
            items(rows, key = { it.sourceId }) { row ->
                val checked = row.sourceId in selected
                val enabled = editable && (checked || selected.size < ManualNodeBatch.LIMIT)
                Row(Modifier.fillMaxWidth().testTag("manual-batch-row-" + row.sourceId).toggleable(checked, enabled = enabled, role = Role.Checkbox,
                    onValueChange = { selected = if (it) selected + row.sourceId else selected - row.sourceId }),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked, null, enabled = enabled)
                    Column(Modifier.weight(1f)) {
                        val next = names?.get(row.sourceId)
                        Text(if (next != null && next != row.name) "${row.name} → $next" else row.name,
                            translate = false, style = MaterialTheme.typography.bodyLarge)
                        val nextTag = if (checked && changeTag && label.isSuccess) label.getOrNull() else row.label
                        if (nextTag != row.label) Text("${row.label ?: "∅"} → ${nextTag ?: "∅"}", translate = false,
                            style = MaterialTheme.typography.bodySmall)
                        else if (row.label != null) Text(row.label, translate = false, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        }
    }, confirmButton = {
        Button(modifier = Modifier.testTag("manual-batch-save"), enabled = canSave, onClick = {
            busy = true
            scope.launch {
                try { save(selectedRows, namePrefix, changeTag, if (changeTag) label.getOrNull() else null); close() }
                catch (e: CancellationException) { throw e } catch (_: Exception) { stale = true }
                finally { busy = false }
            }
        }) { Text("保存") }
    }, dismissButton = { TextButton(enabled = !busy, onClick = close) { Text("取消") } })
}
