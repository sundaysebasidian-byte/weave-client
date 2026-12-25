package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.RestartAlt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.core.ipc.CoreClient
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import io.weave.client.domain.ConnectionState

@Composable
internal fun ConnectionActionsDialog(
    state: ConnectionState, onDismiss: () -> Unit,
    onConnections: () -> Unit, onRecovery: () -> Unit,
    onRecords: (diagnose: Boolean) -> Unit = {},
) {
    var timer by remember { mutableStateOf(false) }
    if (timer && state == ConnectionState.CONNECTED) {
        TimerSheet { timer = false }
        return
    }
    WeaveSheet(onDismissRequest = onDismiss) {
        WeaveActionRow(Icons.Rounded.SyncAlt, "实时连接", onConnections,
            enabled = state == ConnectionState.CONNECTED,
            modifier = Modifier.testTag("connection-actions-records"))
        WeaveActionRow(Icons.Rounded.History, stringResource(R.string.rec_title), { onRecords(false) },
            enabled = state == ConnectionState.CONNECTED,
            modifier = Modifier.testTag("connection-actions-history"))
        WeaveActionRow(Icons.Rounded.TravelExplore, stringResource(R.string.diag_title), { onRecords(true) },
            enabled = state == ConnectionState.CONNECTED,
            modifier = Modifier.testTag("connection-actions-diagnose"))
        if (state == ConnectionState.CONNECTED) {
            WeaveActionRow(WeaveIcons.Timer, stringResource(R.string.power_timer), { timer = true })
        }
        WeaveActionRow(Icons.Rounded.RestartAlt, "恢复中心", onRecovery)
    }
}

@Composable
private fun TimerSheet(close: () -> Unit) {
    val scope = rememberCoroutineScope()
    var timer by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var input by rememberSaveable { mutableStateOf("30") }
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
