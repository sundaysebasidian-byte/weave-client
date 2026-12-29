package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.ui.unit.dp
import io.weave.client.core.vpn.VpnRuntimeState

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
    timerRequest: suspend (String?, Int) -> Pair<String, Long>? = CoreClient::timer,
) {
    var timer by rememberSaveable { mutableStateOf(false) }
    if (timer && state == ConnectionState.CONNECTED) {
        TimerSheet(request = timerRequest, close = { timer = false }, onApplied = {
            timer = false
            onDismiss()
        })
        return
    }
    WeaveSheet(onDismissRequest = onDismiss) {
        WeaveToolSection(contentPadding = PaddingValues(6.dp)) {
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
}

@Composable
private fun TimerSheet(
    request: suspend (String?, Int) -> Pair<String, Long>?, close: () -> Unit, onApplied: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var timer by remember { mutableStateOf<Pair<String, Long>?>(null) }
    var loading by remember { mutableStateOf(true) }
    var input by rememberSaveable { mutableStateOf("30") }
    val minutes = input.toIntOrNull()
    LaunchedEffect(Unit) {
        timer = request(null, -1)
        loading = false
    }
    fun send(duration: Int) {
        val token = timer?.first ?: return
        if (loading) return
        loading = true
        scope.launch {
            timer = request(token, duration)
            loading = false
            if (timer != null) {
                if (duration > 0) onApplied() else close()
            }
        }
    }
    PowerSheet(R.string.power_timer, close, loading,
        apply = if (timer != null && minutes != null && minutes in 1..1440) ({ send(minutes) }) else null) {
        if (timer == null && !loading) item { Text(stringResource(R.string.power_unavailable), translate = false) }
        if (timer != null) item {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                val at = timer?.second ?: 0
                if (at > 0) {
                    val wall = System.currentTimeMillis() + (at - android.os.SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                    Text(java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT)
                        .format(java.util.Date(wall)), translate = false)
                    PowerButton(R.string.power_unschedule, "unschedule", !loading) { send(0) }
                }
                OutlinedTextField(input, { if (it.length <= 4 && it.all(Char::isDigit)) input = it },
                    modifier = Modifier.fillMaxWidth(), singleLine = true, isError = minutes == null || minutes !in 1..1440,
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                    label = { Text(stringResource(R.string.auto_minutes_range), translate = false) })
                ChoiceChips(listOf(30, 60, 120), minutes ?: -1, { duration ->
                    when (duration) {
                        60 -> stringResource(R.string.rule_hour)
                        120 -> stringResource(R.string.auto_two_hours)
                        else -> stringResource(R.string.auto_minutes, duration)
                    }
                }, enabled = !loading) { input = it.toString() }
                Text(
                    stringResource(R.string.power_timer_note), translate = false,
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@Composable
internal fun SessionAutomationStatus() {
    val state by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    val at = state.disconnectAt
    if (at <= 0L) return
    fun remainingSeconds() = (at - android.os.SystemClock.elapsedRealtime() + 999).coerceAtLeast(0) / 1000
    var remaining by remember(at) { mutableLongStateOf(remainingSeconds()) }
    val scope = rememberCoroutineScope()
    val lifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    LaunchedEffect(at, lifecycle) {
        if (!lifecycle.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return@LaunchedEffect
        do {
            remaining = remainingSeconds()
            kotlinx.coroutines.delay(1000)
        } while (remaining > 0)
    }
    val clock = "%02d:%02d:%02d".format(remaining / 3600, remaining / 60 % 60, remaining % 60)
    val notice = LocalDialogNotice.current
    val error = stringResource(R.string.power_failed)
    TextButton(onClick = {
        scope.launch {
            val timer = CoreClient.timer()
            if (timer?.second != at || CoreClient.timer(timer.first, 0) == null) notice.show(error)
        }
    }, modifier = Modifier.padding(horizontal = 16.dp).heightIn(min = 48.dp).testTag("timer-cancel")
        .then(if (LocalMonetPainting.current == null) Modifier else Modifier.background(
            MaterialTheme.colorScheme.surface, androidx.compose.foundation.shape.CircleShape,
        ))) {
        Icon(WeaveIcons.Timer, null)
        Text(" $clock · ${stringResource(R.string.power_unschedule)}", translate = false)
    }
}
