package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.LinearProgressIndicator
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.core.quality.AndroidProbeHistory
import io.weave.client.core.quality.NodeReport
import io.weave.client.core.quality.ProbeHistory
import io.weave.client.domain.NodeDisplayName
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
        LazyColumn(
            Modifier.fillMaxSize().padding(horizontal = 20.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = androidx.compose.foundation.layout.PaddingValues(vertical = 8.dp),
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    WeaveToolSection {
                        Column(Modifier.testTag("report-alerts")) {
                            ControlSwitch(stringResource(R.string.rpt_alert), alerts == true, enabled = alerts != null) { on ->
                                change { source.setAlerts(on); alerts = on }
                            }
                        }
                        Text(stringResource(R.string.rpt_alert_note), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall, translate = false)
                    }
                    if (alerts == true) AlertsOffNotice(lifecycle.isAtLeast(Lifecycle.State.RESUMED))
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
                            else Text(stringResource(R.string.rpt_source, current.measuredDays.toString(), current.days.toString()),
                                color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, translate = false)
                        }
                    }
                }
            }
            if (!loading && !failed) items(report?.rows.orEmpty(), key = { "${it.node.subscriptionId}:${it.node.id}" }) { ReportRow(it) }
        }
    }
}

/** Rounded down, so a node with one failure never reads 100 %. */
internal fun percent(rate: Double): String = String.format(Locale.getDefault(), "%.1f%%", floor(rate * 1000 + 1e-9) / 10)

@Composable
private fun ReportRow(row: NodeReport.Row) {
    val tone = when {
        !row.enough -> WeaveStatusTone.NEUTRAL
        row.rate >= 0.95 -> WeaveStatusTone.POSITIVE
        row.rate >= 0.8 -> WeaveStatusTone.CAUTION
        else -> WeaveStatusTone.CRITICAL
    }
    LiquidGlassPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth().testTag("report-node-${row.node.id}")) {
        Column(Modifier.fillMaxWidth().padding(14.dp).semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(NodeDisplayName.core(row.node.name), fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f), translate = false)
                Text(if (row.enough) percent(row.rate) else stringResource(R.string.rpt_few), fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    color = if (row.enough) weaveToneColor(tone) else MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
            }
            val latency = row.median?.let { stringResource(R.string.rpt_median, it.toString()) }
            val spread = row.spread?.let { stringResource(R.string.rpt_spread, it.toString()) }
            Detail(listOfNotNull(latency, spread).joinToString(" · "))
            Detail(stringResource(R.string.rpt_runs, row.runs.toString(), row.days.toString()))
            if (row.enough && row.poorDays > 0) Detail(stringResource(R.string.rpt_poor, row.poorDays.toString()))
            row.previousRate?.let { rate ->
                Detail(stringResource(R.string.rpt_previous, listOfNotNull(percent(rate), row.previousMedian?.let { "$it ms" }).joinToString(" · ")))
            }
        }
    }
}

@Composable
private fun Detail(text: String) {
    if (text.isNotEmpty()) Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), translate = false)
}
