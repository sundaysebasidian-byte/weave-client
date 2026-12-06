package io.weave.client.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.ipc.TaskerStatusAccess
import io.weave.client.core.ipc.TaskerStatusAccess.Access
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TaskerStatusDialog(dismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var access by remember { mutableStateOf<Access?>(null) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(context) {
        val result = withContext(Dispatchers.IO) { runCatching { TaskerStatusAccess.state(context) } }
        access = result.getOrNull()
        failed = result.isFailure
    }

    WeaveDialog(onDismissRequest = { if (!busy) dismiss() },
        title = { Text(stringResource(R.string.tasker_status_title), translate = false) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.tasker_status_scope), translate = false)
                val message = when (access) {
                    Access.NOT_INSTALLED -> R.string.tasker_status_missing
                    Access.OFF -> R.string.tasker_status_off
                    Access.ON -> R.string.tasker_status_on
                    null -> if (failed) R.string.tasker_status_failed else R.string.tasker_status_reading
                }
                Text(stringResource(message), translate = false)
                if (failed && access != null) {
                    Text(stringResource(R.string.tasker_status_failed), translate = false, color = MaterialTheme.colorScheme.error)
                }
                if (access == Access.ON) {
                    Text(stringResource(R.string.tasker_status_query), translate = false)
                    TextButton(onClick = {
                        val ok = runCatching {
                            context.getSystemService(ClipboardManager::class.java)
                                .setPrimaryClip(ClipData.newPlainText("Weave Tasker URI", TaskerStatusAccess.uri(context).toString()))
                        }.isSuccess
                        copied = ok
                        if (!ok) failed = true
                    }) { Text(stringResource(if (copied) R.string.share_copied else R.string.tasker_status_copy), translate = false) }
                }
            }
        },
        confirmButton = {
            if (access == Access.ON || access == Access.OFF) {
                val revoking = access == Access.ON
                TextButton(enabled = !busy, onClick = {
                    busy = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            runCatching {
                                if (revoking) TaskerStatusAccess.revoke(context) else TaskerStatusAccess.allow(context)
                                TaskerStatusAccess.state(context)
                            }
                        }
                        access = result.getOrDefault(access)
                        failed = result.isFailure ||
                            (access != Access.NOT_INSTALLED && access != if (revoking) Access.OFF else Access.ON)
                        busy = false
                    }
                }) {
                    Text(stringResource(if (revoking) R.string.tasker_status_revoke else R.string.tasker_status_allow), translate = false)
                }
            }
        },
        dismissButton = { TextButton(onClick = dismiss, enabled = !busy) { Text("完成") } },
    )
}
