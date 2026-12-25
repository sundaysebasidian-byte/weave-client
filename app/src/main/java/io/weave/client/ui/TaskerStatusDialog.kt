package io.weave.client.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.Modifier
import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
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

    WeavePage(
        title = "Tasker", translateTitle = false, secure = true, onDismiss = { if (!busy) dismiss() },
    ) {
        val on = access == Access.ON
        val flow = if (on) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
        WeaveToolSection {
            PathRow(Modifier.padding(vertical = 10.dp)) {
                PathStop(WeaveIcons.Shield, "Weave", tint = MaterialTheme.colorScheme.primary)
                PathLine(flow, Modifier.weight(1f), dashed = !on)
                PathStop(WeaveIcons.Plug, "Tasker", tint = flow)
            }
        }
        AutomationGrants()
        WeaveToolSection {
            val message = when (access) {
                Access.NOT_INSTALLED -> R.string.tasker_status_missing
                Access.OFF -> R.string.tasker_status_scope
                Access.ON -> R.string.tasker_status_on
                null -> if (failed) R.string.tasker_status_failed else R.string.tasker_status_reading
            }
            Text(stringResource(message), translate = false, style = MaterialTheme.typography.bodyMedium)
        }
        if (failed && access != null) {
            Text(stringResource(R.string.tasker_status_failed), translate = false, color = MaterialTheme.colorScheme.error)
        }
        if (on) WeaveToolSection(contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp)) {
            WeaveActionRow(
                icon = WeaveIcons.Document, title = stringResource(if (copied) R.string.share_copied else R.string.tasker_status_copy),
                translateTitle = false, supporting = stringResource(R.string.tasker_status_query), translateSupporting = false,
                onClick = {
                    val ok = runCatching {
                        context.getSystemService(ClipboardManager::class.java)
                            .setPrimaryClip(ClipData.newPlainText("Weave Tasker URI", TaskerStatusAccess.uri(context).toString()))
                    }.isSuccess
                    copied = ok
                    if (!ok) failed = true
                },
            )
        }
        if (access == Access.ON || access == Access.OFF) {
            val revoking = access == Access.ON
            Button(enabled = !busy, modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.actionHeight), onClick = {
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
    }
}
