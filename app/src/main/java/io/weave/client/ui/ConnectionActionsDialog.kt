package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.core.ipc.CoreClient
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import io.weave.client.domain.ConnectionState

@Composable
internal fun ConnectionActionsDialog(
    state: ConnectionState, onDismiss: () -> Unit, onChooseExit: () -> Unit,
    onDiagnostics: () -> Unit, onConnections: () -> Unit, onLogs: () -> Unit, onRecovery: () -> Unit,
    onRecords: (diagnose: Boolean) -> Unit = {},
) {
    var timer by remember { mutableStateOf(false) }
    if (timer && state == ConnectionState.CONNECTED) {
        TimerSheet { timer = false }
        return
    }
    WeaveDialog(onDismissRequest = onDismiss,
        title = { Text("连接操作") },
        text = {
            // Each row opens the same real feature as before; enabled rules are unchanged.
            Column(
                Modifier.bleed(8.dp).heightIn(max = 400.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                WeaveActionRow(Icons.Rounded.Route, "更换出口", onChooseExit,
                    enabled = state != ConnectionState.CONNECTING,
                    modifier = Modifier.testTag("connection-actions-exit"))
                WeaveActionRow(WeaveIcons.Shield, "网络与隐私检测", onDiagnostics,
                    modifier = Modifier.testTag("connection-actions-diagnostics"))
                WeaveActionRow(Icons.Rounded.SyncAlt, "实时连接", onConnections,
                    enabled = state == ConnectionState.CONNECTED,
                    supporting = if (state != ConnectionState.CONNECTED) "连接后可查看实时连接。" else null,
                    modifier = Modifier.testTag("connection-actions-records"))
                WeaveActionRow(Icons.Rounded.History, stringResource(R.string.rec_title), { onRecords(false) },
                    enabled = state == ConnectionState.CONNECTED,
                    modifier = Modifier.testTag("connection-actions-history"))
                WeaveActionRow(Icons.Rounded.TravelExplore, stringResource(R.string.diag_title), { onRecords(true) },
                    enabled = state == ConnectionState.CONNECTED,
                    modifier = Modifier.testTag("connection-actions-diagnose"))
                WeaveActionRow(Icons.Rounded.Tune, "内核日志", onLogs)
                if (state == ConnectionState.CONNECTED) {
                    WeaveActionRow(WeaveIcons.Timer, stringResource(R.string.power_timer), { timer = true })
                }
                WeaveActionRow(Icons.Rounded.RestartAlt, "恢复中心", onRecovery)
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("关闭") } },
    )
}

@Composable
private fun TimerSheet(close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var timer by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var input by remember { mutableStateOf("30") }
    val minutes = input.toIntOrNull()
    LaunchedEffect(Unit) {
        timer = CoreClient.timer()
        loading = false
    }
    fun send(duration: Int) {
        val token = timer?.first ?: return
        if (loading) return
        loading = true
        scope.launch {
            timer = CoreClient.timer(token, duration)
            loading = false
            if (timer != null) close()
        }
    }
    PowerSheet(R.string.power_timer, close, loading,
        apply = if (timer != null && minutes != null && minutes in 1..1440) ({ send(minutes) }) else null) {
        if (timer == null && !loading) item { Text(stringResource(R.string.power_unavailable), translate = false) }
        if (timer != null) item {
            val at = timer?.second ?: 0
            if (at > 0) {
                val wall = System.currentTimeMillis() + (at - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                    .format(java.util.Date(wall)), translate = false)
                PowerButton(R.string.power_unschedule, "unschedule", !loading) { send(0) }
            }
            OutlinedTextField(input, { if (it.length <= 4 && it.all(Char::isDigit)) input = it },
                singleLine = true, isError = minutes == null || minutes !in 1..1440,
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                label = { Text("1 – 1440 min") })
            Row { for (n in listOf(15, 30, 60, 120)) TextButton(onClick = { input = n.toString() }) { Text("$n") } }
            Text(stringResource(R.string.power_timer_note), translate = false)
        }
    }
}
