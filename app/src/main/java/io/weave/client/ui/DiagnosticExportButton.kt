package io.weave.client.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Freeze the exact preview before launching the picker. Never reconstruct a lost draft from new rows. */
@Composable
internal fun DiagnosticExportButton(label: Int, filename: String, type: String, icon: Boolean = false, build: () -> String) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val title = stringResource(label)
    val error = stringResource(R.string.power_failed)
    val notice = LocalDialogNotice.current
    var preview by rememberToolDraft { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(type)) { uri ->
        val value = preview
        if (uri == null || value == null) {
            busy = false
            if (uri != null) notice.show(error)
        } else scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    require(uri.scheme == "content")
                    requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { it.write(value.encodeToByteArray()) }
                }.isSuccess
            }
            busy = false
            if (saved) preview = null else notice.show(error)
        }
    }
    val open: () -> Unit = {
        busy = true
        scope.launch {
            try {
                prepareDiagnosticExportDraft(build, publish = { preview = it }, failure = { notice.show(error) })
            } finally { busy = false }
        }
    }
    if (icon) HeaderActionButton(WeaveIcons.Update, title, open, enabled = !busy)
    else WeaveToolSection(contentPadding = PaddingValues(6.dp)) {
        WeaveActionRow(WeaveIcons.Update, title, open, enabled = !busy, translateTitle = false)
    }
    val value = preview ?: return
    WeaveFormSheet(
        properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        onDismissRequest = { if (!busy) preview = null }, locked = busy,
        title = { Text(stringResource(R.string.overlay_preview), translate = false) },
        text = {
            val lines = remember(value) { value.trimEnd().lines() }
            LazyColumn(Modifier.fillMaxWidth()) {
                items(lines.size) { index ->
                    val modifier = if (index == 0) Modifier.testTag("export-preview") else Modifier
                    Text(lines[index], modifier, translate = false)
                }
            }
        },
        dismissButton = { TextButton(onClick = { preview = null }, enabled = !busy) { Text("取消") } },
        confirmButton = {
            Button(enabled = !busy, onClick = {
                busy = true
                runCatching { picker.launch(filename) }.onFailure { busy = false; notice.show(error) }
            }) { Text(title, translate = false) }
        },
    )
}
