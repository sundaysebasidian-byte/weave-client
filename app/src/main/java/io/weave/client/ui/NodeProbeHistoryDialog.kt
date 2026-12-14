package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.quality.AndroidProbeHistory
import io.weave.client.core.quality.ProbeHistory
import io.weave.client.core.quality.ProbeTransport
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ProbeHistoryView(val retention: Int, val rows: List<ProbeHistory.Daily>)
private enum class HistoryRemoval { CLEAR, DISABLE }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NodeProbeHistoryDialog(subscriptionId: String, node: ProxyNode, checkTime: Long?, close: () -> Unit) {
    val archive = AndroidProbeHistory.archive(LocalContext.current)
    val scope = rememberCoroutineScope()
    var view by remember(subscriptionId, node.id) { mutableStateOf<ProbeHistoryView?>(null) }
    var failed by remember(subscriptionId, node.id) { mutableStateOf(false) }
    var busy by remember(subscriptionId, node.id) { mutableStateOf(false) }
    var refresh by remember(subscriptionId, node.id) { mutableStateOf(0) }
    var removal by remember(subscriptionId, node.id) { mutableStateOf<HistoryRemoval?>(null) }
    var link by remember { mutableStateOf(ProbeTransport.ALL) }
    LaunchedEffect(subscriptionId, node.id, checkTime, refresh, link) {
        val snapshot = try {
            withContext(Dispatchers.IO) {
                ProbeHistoryView(archive.consent()?.days ?: 0, archive.daily(
                    AndroidProbeHistory.today(), System.currentTimeMillis(), subscriptionId, node.id, link,
                ).orEmpty())
            }
        } catch (_: IOException) { null }
        view = snapshot
        failed = snapshot == null
    }
    fun update(action: () -> Unit) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { action() }
                view = null
                failed = false
                refresh++
            } catch (_: IOException) {
                // A failed clear may have already revoked consent. Never keep showing old rows.
                view = null
                failed = true
            } finally { busy = false }
        }
    }
    // Show confirmation in the same window so manual clear does not stack two
    // dialog compositions that can be disposed during the same frame.
    val pendingRemoval = removal
    WeaveDialog(
        onDismissRequest = { if (pendingRemoval != null) removal = null else if (!busy) close() },
        title = {
            if (pendingRemoval == null) Text(NodeDisplayName.core(node.name), translate = false)
            else Text(stringResource(if (pendingRemoval == HistoryRemoval.CLEAR)
                R.string.probe_history_clear else R.string.probe_history_off), translate = false)
        },
        confirmButton = {
            if (pendingRemoval == null) {
                TextButton(onClick = close, enabled = !busy, modifier = Modifier.testTag("probe-history-close")) { Text("关闭") }
            } else {
                TextButton(onClick = {
                    removal = null
                    update {
                        val today = AndroidProbeHistory.today()
                        if (pendingRemoval == HistoryRemoval.CLEAR) archive.clear(today) else archive.configure(0, today)
                    }
                }, modifier = Modifier.testTag("probe-confirm-clear")) {
                    Text(stringResource(if (pendingRemoval == HistoryRemoval.CLEAR)
                        R.string.probe_history_clear else R.string.probe_history_off), translate = false)
                }
            }
        },
        dismissButton = {
            if (pendingRemoval != null) TextButton(onClick = { removal = null }) { Text("取消") }
        },
        text = {
            if (pendingRemoval != null) {
                Text(stringResource(R.string.probe_history_delete_warning), translate = false)
            } else {
                Column(Modifier.verticalScroll(rememberScrollState()).testTag("node-probe-history"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val current = view
                    when {
                        failed -> {
                            Text(stringResource(R.string.probe_history_error), translate = false)
                            TextButton(onClick = { failed = false; refresh++ }) { Text("重试") }
                        }
                        current == null || busy -> CircularProgressIndicator()
                        else -> {
                            Text(stringResource(R.string.probe_history_scope), translate = false)
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                for (days in listOf(0, 1, 7)) {
                                    val label = when (days) {
                                        0 -> R.string.probe_history_off
                                        1 -> R.string.probe_history_day
                                        else -> R.string.probe_history_week
                                    }
                                    FilterChip(
                                        selected = current.retention == days,
                                        onClick = {
                                            if (current.retention != days) {
                                                if (days == 0) removal = HistoryRemoval.DISABLE
                                                else update { archive.configure(days, AndroidProbeHistory.today()) }
                                            }
                                        },
                                        label = { Text(stringResource(label), translate = false) },
                                        modifier = Modifier.testTag("probe-retain-$days"),
                                    )
                                }
                            }
                            if (current.retention == 0) {
                                Text(stringResource(R.string.probe_history_off_detail), translate = false,
                                    style = MaterialTheme.typography.bodySmall)
                            } else {
                                ChoiceChips(ProbeTransport.entries, link, { category ->
                                    stringResource(when (category) {
                                        ProbeTransport.ALL -> R.string.net_any
                                        ProbeTransport.WIFI -> R.string.net_wifi
                                        ProbeTransport.MOBILE -> R.string.net_cell
                                    })
                                }) { link = it }
                                ProbeSparkline(current.rows, AndroidProbeHistory.today())
                                for (entry in current.rows) {
                                    Column(Modifier.testTag("probe-day-${entry.day}")) {
                                        Text(LocalDate.ofEpochDay(entry.day).toString(), translate = false,
                                            style = MaterialTheme.typography.labelMedium)
                                        Text(stringResource(R.string.probe_history_counts, entry.runs, entry.successes,
                                            entry.attempts, entry.median?.toString() ?: "—"), translate = false,
                                            style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers))
                                    }
                                }
                                if (current.rows.isEmpty()) Text(stringResource(R.string.probe_history_empty), translate = false)
                                TextButton(onClick = { removal = HistoryRemoval.CLEAR }, modifier = Modifier.testTag("probe-clear")) {
                                    Text(stringResource(R.string.probe_history_clear), translate = false)
                                }
                            }
                        }
                    }
                }
            }
        },
    )
}
