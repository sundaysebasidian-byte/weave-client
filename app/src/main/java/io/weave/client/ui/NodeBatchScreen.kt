package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.diagnostics.*
import io.weave.client.core.ipc.CoreClient
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.TrafficFormat
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun NodeBatchScreen(
    source: MeasureSource, nodes: List<ProxyNode>, download: Boolean, close: () -> Unit,
    metered: suspend () -> Boolean = CoreClient::metered,
) {
    val run = rememberMeasureRun()
    var lines by rememberToolDraft(download) { mutableStateOf(emptyList<MeasureLine>()) }
    var limit by rememberSaveable { mutableIntStateOf(10) }
    var confirm by remember { mutableStateOf(false) }
    val speeds = remember { mutableStateMapOf<MeasureLine, SpeedReport?>() }
    val entries = remember { mutableStateMapOf<Pair<MeasureLine, String>, Long?>() }
    val labels = rememberLineLabels(lines, nodes)
    val estimate = stringResource(R.string.node_estimate, limit)
    val ready = lines.isNotEmpty() && labels.size == lines.size
    fun reset() {
        run.clear()
        speeds.clear()
        entries.clear()
    }
    fun start(allowMetered: Boolean) {
        if (!ready) return
        val selected = lines
        val budget = limit * 1_000_000L
        reset()
        run.start {
            if (download && !allowMetered && metered()) {
                confirm = true
                return@start
            }
            source.load(selected)
            if (!download) {
                compareEntries(selected, source::entry) { line, site, ms -> entries[line to site] = ms }
                return@start
            }
            val shares = downloadShares(budget, selected.size)
            val batch = this
            val watch = if (allowMetered) null else launch {
                while (isActive) {
                    delay(1_000)
                    if (metered()) {
                        confirm = true
                        batch.cancel()
                    }
                }
            }
            try {
                for ((index, line) in selected.withIndex()) {
                    currentCoroutineContext().ensureActive()
                    if (!allowMetered && metered()) {
                        confirm = true
                        break
                    }
                    speeds[line] = try {
                        source.speed(line, MeasureEndpoints.DOWNLOAD, false, shares[index])
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        null
                    }
                }
            } finally { watch?.cancel() }
        }
    }
    MeasureToolScreen(
        if (download) R.string.node_batch else R.string.node_entries, run, ready,
        note = if (download) stringResource(R.string.mt_contacts, MeasureEndpoints.SPEED_HOST)
            else stringResource(R.string.node_evidence),
        onStart = { start(false) }, onDismiss = close,
        inputs = {
            CompareChips(lines, { lines = it; reset() }, nodes, !run.running, nodesOnly = true, labels = labels)
            if (download) {
                Text(stringResource(R.string.node_limit), translate = false)
                ChoiceChips(listOf(10, 50, 200), limit, { "$it MB" }, enabled = !run.running) {
                    limit = it
                    reset()
                }
            }
        },
    ) {
        if (download && speeds.isNotEmpty()) WeaveToolSection {
            val fastest = speeds.values.maxOfOrNull { it?.mbps ?: 0.0 } ?: 0.0
            for (line in lines) {
                if (line !in speeds) continue
                val measured = speeds[line]
                Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        NodeName(labels[line].orEmpty(), Modifier.weight(1f))
                        Text(measured?.let { String.format(Locale.ROOT, "%.2f Mbps", it.mbps) } ?: "—", translate = false,
                            color = if (measured == null) weaveToneColor(WeaveStatusTone.CAUTION) else MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers))
                    }
                    WeaveMeterBar(if (fastest > 0.0) ((measured?.mbps ?: 0.0) / fastest).toFloat() else 0f, Modifier.fillMaxWidth())
                }
            }
            if (speeds.size == lines.size && speeds.values.none { it == null }) {
                StepRow(stringResource(R.string.mt_used), TrafficFormat.bytes(speeds.values.filterNotNull().sumOf { it.bytes }),
                    WeaveStatusTone.NEUTRAL)
            }
        }
        if (!download && entries.isNotEmpty()) WeaveToolSection {
            Column(Modifier.testTag("node-matrix"), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                for (line in lines) Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    NodeName(labels[line].orEmpty())
                    WeaveMetricGrid(entrySites.map { site ->
                        val key = line to site.id
                        val waiting = run.running && key !in entries
                        val ms = entries[key]
                        WeaveMetric(site.label, ms?.let { "$it ms" } ?: if (waiting) "…" else "—",
                            if (ms == null && !waiting) WeaveStatusTone.CAUTION else WeaveStatusTone.NEUTRAL)
                    })
                }
            }
        }
    }
    if (confirm && !run.running) WeaveDialog(onDismissRequest = { confirm = false },
        title = { Text(stringResource(R.string.node_metered), translate = false) },
        text = { Text(estimate, translate = false) },
        confirmButton = {
            Button({ confirm = false; start(true) }, Modifier.testTag("node-metered-confirm"), enabled = ready) {
                Text(stringResource(R.string.mt_start), translate = false)
            }
        }, dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}

@Composable
private fun NodeName(name: String, modifier: Modifier = Modifier) = Text(name, modifier, translate = false,
    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)
