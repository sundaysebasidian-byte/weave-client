package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.core.quality.AndroidProbeHistory
import io.weave.client.core.quality.NodeReport
import io.weave.client.core.quality.ProbeHistory
import io.weave.client.domain.ProxyNode
import java.util.Locale
import kotlin.math.floor
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal interface NodeReportSource {
    /** Null while no speed test history is kept. */
    suspend fun report(days: Int, nodes: List<ProxyNode>): NodeReport?
    suspend fun keepMonth()
    suspend fun alerts(): Boolean
    suspend fun setAlerts(on: Boolean)
}

private class StoredNodeReports(context: android.content.Context) : NodeReportSource {
    private val archive = AndroidProbeHistory.archive(context)
    private val controls = StoredAppControls(context)
    override suspend fun report(days: Int, nodes: List<ProxyNode>) = withContext(Dispatchers.IO) {
        archive.report(AndroidProbeHistory.today(), System.currentTimeMillis(), days, nodes)
    }
    override suspend fun keepMonth() = withContext(Dispatchers.IO) { archive.configure(ProbeHistory.MONTH, AndroidProbeHistory.today()) }
    override suspend fun alerts() = controls.book().nodeAlerts
    override suspend fun setAlerts(on: Boolean) {
        controls.setNodeAlerts(on)
        controls.live(changed = true)
    }
}

@Composable
internal fun NodeReportScreen(nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    NodeReportScreen(remember(app) { StoredNodeReports(app) }, nodes, onDismiss)
}

@Composable
internal fun NodeReportScreen(source: NodeReportSource, nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    var month by rememberSaveable { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var report by remember { mutableStateOf<NodeReport?>(null) }
    var alerts by remember { mutableStateOf<Boolean?>(null) }
    val days = if (month) NodeReport.MONTH_DAYS else NodeReport.WEEK_DAYS

    var selected by rememberToolDraft(days) { mutableStateOf<NodeReport.Row?>(null) }
    LaunchedEffect(Unit) { alerts = runCatching { source.alerts() }.getOrNull() }
    LaunchedEffect(days, refresh, nodes) {
        loading = true
        failed = false
        try {
            report = source.report(days, nodes)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
        }
        loading = false
    }
    fun change(action: suspend () -> Unit) {
        scope.launch {
            try {
                action()
                refresh++
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            }
        }
    }

    WeaveToolScreen(title = stringResource(R.string.rpt_title), onDismiss = onDismiss, secure = true) {
        val rateWidth = reportRateWidth()
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.Top,
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    WeaveSegmentedTabs(listOf(stringResource(R.string.rpt_week), stringResource(R.string.rpt_month)), if (month) 1 else 0,
                        { month = it == 1 }, testTags = listOf("report-week", "report-month"))
                    val current = report
                    when {
                        failed -> WeaveNotice(Icons.Rounded.Warning, stringResource(R.string.probe_history_error), WeaveStatusTone.CRITICAL,
                            translateMessage = false)
                        loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
                        current == null -> WeaveStateBlock(title = stringResource(R.string.rpt_off), translate = false,
                            actionLabel = stringResource(R.string.rpt_keep), onAction = { change(source::keepMonth) })
                        else -> {
                            if (current.keptDays < current.days) WeaveNotice(WeaveIcons.Info,
                                stringResource(R.string.rpt_short, current.keptDays.toString()), WeaveStatusTone.NEUTRAL,
                                translateMessage = false, actionLabel = stringResource(R.string.rpt_keep),
                                onAction = { change(source::keepMonth) }, modifier = Modifier.testTag("report-short"))
                            if (current.rows.isEmpty()) WeaveStateBlock(title = stringResource(R.string.rpt_empty), translate = false)
                        }
                    }
                }
            }
            val rows = if (!loading && !failed) report?.rows.orEmpty() else emptyList()
            itemsIndexed(rows, key = { _, row -> "${row.node.subscriptionId}:${row.node.id}" }) { index, row ->
                ReportRow(row, index == 0, index == rows.lastIndex, rateWidth) { selected = row }
            }
            item("alerts") {
                Column(Modifier.padding(top = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    WeaveToolSection(contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp)) {
                        Column(Modifier.testTag("report-alerts")) {
                            ControlSwitch(stringResource(R.string.rpt_alert), alerts == true, enabled = alerts != null) { on ->
                                change { source.setAlerts(on); alerts = on }
                            }
                        }
                    }
                    if (alerts == true) AlertsOffNotice(lifecycle.isAtLeast(Lifecycle.State.RESUMED))
                }
            }
        }
        selected?.let { ReportDetails(it) { selected = null } }
    }
}

/** Rounded down, so a node with one failure never reads 100 %. */
internal fun percent(rate: Double): String {
    val tenths = floor(rate * 1000 + 1e-9).toInt()
    val pattern = if (tenths % 10 == 0) "%.0f%%" else "%.1f%%"
    return String.format(Locale.getDefault(), pattern, tenths / 10.0)
}

internal fun successTone(rate: Double) = when {
    rate >= 0.95 -> WeaveStatusTone.POSITIVE
    rate >= 0.8 -> WeaveStatusTone.CAUTION
    else -> WeaveStatusTone.CRITICAL
}

@Composable
private fun reportRateWidth(): Dp {
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.labelLarge.merge(TabularNumbers).copy(fontWeight = FontWeight.SemiBold)
    val few = stringResource(R.string.rpt_few)
    val locale = LocalConfiguration.current.locales[0]
    val width = remember(measurer, style, few, locale) {
        val sample = String.format(locale, "%.1f%%", 100.0)
        maxOf(measurer.measure(sample, style, softWrap = false).size.width,
            measurer.measure(few, style, softWrap = false).size.width)
    }
    return with(LocalDensity.current) { width.toDp() }
}

@Composable
private fun ReportRow(row: NodeReport.Row, first: Boolean, last: Boolean, rateWidth: Dp, open: () -> Unit) {
    val gap = stringResource(R.string.plot_gap)
    val summary = stringResource(R.string.plot_days, row.dailyRates.size,
        row.dailyRates.joinToString(", ") { it?.let(::percent) ?: gap })
    val rate = if (row.enough) percent(row.rate) else stringResource(R.string.rpt_few)
    val median = row.median?.let { stringResource(R.string.rpt_median, it.toString()) }
    val description = listOfNotNull(row.node.displayName, median, rate, summary).joinToString(", ")
    val top = if (first) WeaveUiTokens.radiusLarge else 0.dp
    val bottom = if (last) WeaveUiTokens.radiusLarge else 0.dp
    LiquidGlassPanel(
        shape = RoundedCornerShape(top, top, bottom, bottom), elevation = 0.dp,
        modifier = Modifier.fillMaxWidth().padding(top = if (first) 10.dp else 0.dp)
            .testTag("report-node-${row.node.id}").clickable(onClick = open)
            .semantics(mergeDescendants = true) { contentDescription = description },
    ) {
        BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp)) {
            val columnWidth = minOf(rateWidth, maxWidth / 3)
            Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Column(Modifier.weight(0.9f)) {
                    Text(row.node.displayName, fontWeight = FontWeight.SemiBold, translate = false,
                        style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    row.median?.let {
                        Text("$it ms", translate = false, color = weaveToneColor(latencyTone(it.toLong())),
                            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers).copy(textDirection = androidx.compose.ui.text.style.TextDirection.Ltr))
                    }
                }
                DailyCells(row.dailyRates, Modifier.weight(1.35f).testTag("report-cells-${row.node.id}"))
                Text(rate, Modifier.width(columnWidth), fontWeight = FontWeight.SemiBold, translate = false,
                    textAlign = TextAlign.End, maxLines = if (row.enough) 1 else 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelLarge.merge(TabularNumbers),
                    color = if (row.enough) weaveToneColor(successTone(row.rate)) else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun DailyCells(rates: List<Double?>, modifier: Modifier) {
    val missing = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.07f)
    val colors = rates.map { if (it == null) missing else weaveToneColor(successTone(it)).copy(alpha = 0.64f) }
    Canvas(modifier.height(38.dp)) {
        if (rates.isEmpty()) return@Canvas
        val lines = if (rates.size == NodeReport.MONTH_DAYS && size.width < 210.dp.toPx()) 2 else 1
        val columns = rates.size / lines
        val slot = size.width / columns
        val gap = minOf(4.dp.toPx(), slot * 0.24f)
        val step = size.height / lines
        val rtl = layoutDirection == LayoutDirection.Rtl
        rates.forEachIndexed { index, value ->
            val fraction = when (value?.let(::successTone)) {
                WeaveStatusTone.CRITICAL -> 0.48f
                WeaveStatusTone.CAUTION -> 0.75f
                else -> 1f
            }
            val height = (step - gap) * fraction
            val x = dayCenter(index, columns, rtl) * size.width
            val y = (index / columns + 1) * step - gap / 2
            val radius = minOf((slot - gap) / 2, 5.dp.toPx())
            drawRoundRect(colors[index], Offset(x - (slot - gap) / 2, y - height),
                Size(slot - gap, height), CornerRadius(radius))
        }
    }
}

@Composable
private fun ReportDetails(row: NodeReport.Row, dismiss: () -> Unit) {
    DiagnosticSheet(row.node.displayName, dismiss) {
        WeaveMetricGrid(listOf(
            WeaveMetric(stringResource(R.string.mt_latency), row.median?.let { "$it ms" } ?: "—"),
            WeaveMetric(stringResource(R.string.rpt_spread), row.spread?.let { "$it ms" } ?: "—"),
            WeaveMetric(stringResource(R.string.rpt_runs), row.runs.toString()),
            WeaveMetric(stringResource(R.string.rpt_days), row.days.toString()),
        ), columns = 2)
        if (row.enough && row.poorDays > 0) Detail(stringResource(R.string.rpt_poor, row.poorDays.toString()))
        row.previousRate?.let { rate ->
            val rtl = androidx.compose.ui.platform.LocalLayoutDirection.current == LayoutDirection.Rtl
            val previous = row.previousMedian?.let { if (rtl) leftToRight("$it ms") else "$it ms" }
            Detail(stringResource(R.string.rpt_previous, listOfNotNull(percent(rate), previous).joinToString(" · ")))
        }
    }
}

@Composable
private fun Detail(text: String) {
    if (text.isNotEmpty()) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers), translate = false)
}
