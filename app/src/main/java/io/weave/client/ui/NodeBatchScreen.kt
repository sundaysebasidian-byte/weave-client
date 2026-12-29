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
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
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
    var confirm by rememberSaveable { mutableStateOf(false) }
    val speeds = rememberToolDraft(download) { mutableStateMapOf<MeasureLine, SpeedReport?>() }
    val entries = rememberToolDraft(download) { mutableStateMapOf<Pair<MeasureLine, String>, Long?>() }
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
        if (download) R.string.plot_batch else R.string.plot_entries, run, ready,
        target = lines.firstOrNull()?.let { labels[it] ?: it.label() } ?: stringResource(R.string.mt_pick_node),
        parameter = if (download) "$limit MB" else if (lines.isEmpty()) stringResource(R.string.mt_line) else lines.size.toString(),
        hasResult = speeds.isNotEmpty() || entries.isNotEmpty(),
        note = if (download) stringResource(R.string.mt_contacts, MeasureEndpoints.SPEED_HOST)
            else stringResource(R.string.node_evidence),
        onStart = { start(false) }, onDismiss = close,
        inputs = {
            CompareChips(lines, { lines = it; reset() }, nodes, !run.running, nodesOnly = true, labels = labels)
            if (download) {
                Text(stringResource(R.string.node_limit), translate = false)
                ChoiceChips(listOf(10, 50, 200), limit, { leftToRight("$it MB") }, enabled = !run.running) {
                    limit = it
                    reset()
                }
            }
        },
    ) {
        val noAnswers = if (download) speeds.isNotEmpty() && speeds.values.all { it == null }
            else entries.isNotEmpty() && entries.values.all { it == null }
        if (!run.running && !run.cancelled && run.failure == null && noAnswers) {
            ToolActivity(stringResource(if (download) R.string.plot_batch else R.string.plot_entries),
                running = false, failure = stringResource(R.string.mt_silent))
        }
        if (download && speeds.isNotEmpty()) WeaveToolSection(
            Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal).testTag("batch-result"),
        ) {
            val fastest = speeds.values.maxOfOrNull { it?.mbps ?: 0.0 } ?: 0.0
            for (line in lines) {
                if (line !in speeds) continue
                val measured = speeds[line]
                Column(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        NodeName(labels[line].orEmpty(), Modifier.weight(1f))
                        Text(measured?.let { compactReading(it.mbps, 2) + " Mbps" } ?: "—", translate = false,
                            color = if (measured == null) weaveToneColor(WeaveStatusTone.CAUTION) else MaterialTheme.colorScheme.onSurface,
                            style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers).copy(textDirection = TextDirection.Ltr))
                    }
                    meterFraction(measured?.mbps, fastest)?.let { WeaveMeterBar(it, Modifier.fillMaxWidth().mirrorInRtl()) }
                }
            }
            if (speeds.size == lines.size && speeds.values.none { it == null }) {
                val total = speeds.values.filterNotNull().fold(0L) { sum, report -> saturatedSum(sum, report.bytes.coerceAtLeast(0)) }
                StepRow(stringResource(R.string.mt_used), leftToRight(TrafficFormat.bytes(total).replace(".0 ", " ")),
                    WeaveStatusTone.NEUTRAL)
            }
        }
        if (!download && entries.isNotEmpty()) EntryMatrix(lines, labels, entries, run.running)
        if (confirm && !run.running) WeaveDialog(onDismissRequest = { confirm = false },
            title = { Text(stringResource(R.string.node_metered), translate = false) },
            text = { Text(estimate, translate = false) },
            confirmButton = {
                Button({ confirm = false; start(true) }, Modifier.testTag("node-metered-confirm"), enabled = ready) {
                    Text(stringResource(R.string.mt_start), translate = false)
                }
            }, dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
    }
}

@Composable
private fun NodeName(name: String, modifier: Modifier = Modifier) = Text(name, modifier, translate = false,
    maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleSmall)

@Composable
private fun EntryMatrix(
    lines: List<MeasureLine>, labels: Map<MeasureLine, String>, entries: Map<Pair<MeasureLine, String>, Long?>,
    running: Boolean,
) {
    var choice by rememberSaveable { mutableIntStateOf(-1) }
    val services = entrySites.size
    WeaveToolSection(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal).testTag("node-matrix")) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth < 320.dp || LocalDensity.current.fontScale >= 1.3f
            val nameWidth = if (stacked) 0.dp else maxWidth * 0.28f
            Column {
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.width(nameWidth))
                    entrySites.forEach { site ->
                        Text(site.label, Modifier.weight(1f), translate = false, textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
                lines.forEachIndexed { row, line ->
                    val name = labels[line] ?: line.label()
                    if (stacked) NodeName(name, Modifier.padding(top = 6.dp))
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (!stacked) NodeName(name, Modifier.width(nameWidth))
                        entrySites.forEachIndexed { column, site ->
                            val key = line to site.id
                            val id = row * services + column
                            val ms = entries[key]
                            val waiting = running && key !in entries
                            val value = when {
                                ms != null -> "$ms ms"
                                waiting -> localizedContentDescription("检测中…")
                                key in entries -> stringResource(R.string.mt_silent)
                                else -> localizedContentDescription("未检测")
                            }
                            val description = "$name, ${site.label}, $value"
                            // Any answer is reachable, so a slow one must not look blocked.
                            val ink = when {
                                ms == null -> MaterialTheme.colorScheme.onSurfaceVariant
                                ms < 500 -> weaveToneColor(WeaveStatusTone.POSITIVE)
                                else -> weaveToneColor(WeaveStatusTone.CAUTION)
                            }
                            val active = choice == id
                            Box(Modifier.weight(1f).height(48.dp).testTag("entry-$row-$column")
                                .clickable(enabled = !waiting, role = Role.Button) { choice = if (active) -1 else id }
                                .semantics { contentDescription = description; selected = active },
                                contentAlignment = Alignment.Center) {
                                Canvas(Modifier.size(30.dp)) {
                                    val r = 7.dp.toPx()
                                    when {
                                        ms != null -> drawCircle(ink, r)
                                        key in entries -> drawCircle(ink, r, style = Stroke(1.5.dp.toPx()))
                                        else -> drawLine(ink, center - Offset(r, 0f), center + Offset(r, 0f),
                                            1.5.dp.toPx(), StrokeCap.Round)
                                    }
                                    if (active) drawCircle(ink, 12.dp.toPx(), style = Stroke(1.5.dp.toPx()))
                                }
                            }
                        }
                    }
                    if (choice >= 0 && choice / services == row) {
                        val site = entrySites[choice % services]
                        val key = line to site.id
                        val reading = entries[key]?.let { "$it ms" }
                            ?: if (key in entries) stringResource(R.string.mt_silent) else localizedContentDescription("未检测")
                        Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text(site.label, Modifier.weight(1f), translate = false, style = MaterialTheme.typography.bodySmall)
                            Text(reading, translate = false, style = MaterialTheme.typography.bodySmall.merge(TabularNumbers)
                                .copy(textDirection = readingDirection(reading)))
                        }
                    }
                }
            }
        }
    }
}
