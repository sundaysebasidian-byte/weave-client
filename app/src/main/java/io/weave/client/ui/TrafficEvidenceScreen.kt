package io.weave.client.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.diagnostics.*
import io.weave.client.domain.TrafficFormat
import java.io.IOException
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun TrafficEvidenceScreen(archive: TrafficArchive, finishPending: () -> Unit, onDismiss: () -> Unit, catalog: TrafficNodes? = null) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val copyLanguage = LocalWeaveLanguage.current
    val listState = androidx.compose.foundation.lazy.rememberLazyListState()
    val currentFinish by rememberUpdatedState(finishPending)
    var state by remember(archive) { mutableStateOf<TrafficHistory?>(null) }
    var busy by remember(archive) { mutableStateOf(true) }
    var error by remember(archive) { mutableStateOf(false) }
    var viewDays by rememberSaveable { mutableIntStateOf(7) }
    var axis by rememberSaveable { mutableStateOf<EvidenceAxis?>(null) }
    var copied by remember { mutableStateOf(false) }
    suspend fun load(retention: Int? = null, nodes: Boolean? = null) {
        try {
            state = withContext(Dispatchers.IO) {
                currentFinish()
                val today = TrafficArchive.today()
                if (retention == null) archive.read(today) else archive.configure(retention, today, nodes)
            }
            error = false
            copied = false
        } catch (_: IOException) {
            state = null
            error = true
        } finally { busy = false }
    }
    LaunchedEffect(archive) { load() }
    val enabled = state?.consent?.keepDays ?: 0
    val today = TrafficArchive.today()
    val prepared = remember(state, today, viewDays) {
        state?.let { prepareTrafficEvidence(it, today, viewDays) }
    }

    var category by remember(prepared, axis) { mutableStateOf<String?>(null) }
    val breakdown = when (axis) {
        EvidenceAxis.ROUTE -> prepared?.routes
        EvidenceAxis.RULE -> prepared?.rules
        EvidenceAxis.NODE -> prepared?.nodes
        null -> null
    }.orEmpty()
    val ranking = remember(breakdown) { rankTraffic(breakdown) }
    val daily = remember(breakdown, category) {
        if (category == null) breakdown else breakdown.filter { it.key.name == category }
    }
    WeaveToolScreen(title = stringResource(R.string.local_traffic_title), onDismiss = onDismiss, secure = true) {
        LazyColumn(Modifier.fillMaxSize().weaveScrollRefreshRate(listState).testTag("traffic-history-list"), state = listState, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item("retention") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.local_traffic_keep), style = MaterialTheme.typography.titleSmall, translate = false)
                    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (choice in listOf(0) + TrafficHistoryCodec.periods) {
                            FilterChip(
                                modifier = Modifier.testTag("traffic-retention-$choice"),
                                enabled = !busy && (choice == 0 || !error),
                                selected = !busy && !error && enabled == choice,
                                onClick = { if (!busy && (choice != enabled || error)) { busy = true; scope.launch { load(choice) } } },
                                label = { Text(if (choice == 0) stringResource(R.string.local_traffic_off)
                                    else stringResource(R.string.local_traffic_days, choice), translate = false) },
                            )
                        }
                    }
                    if (enabled > 0) {
                        val record = state?.consent?.nodes == true
                        WeaveChoiceRow(stringResource(R.string.auto_node_stats), record, {
                            busy = true
                            axis = null
                            scope.launch { load(enabled, !record) }
                        }, enabled = !busy, translateTitle = false, role = androidx.compose.ui.semantics.Role.Switch,
                            modifier = Modifier.testTag("traffic-nodes"))
                    }
                    if (error) {
                        Text(stringResource(R.string.local_evidence_error), color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite }, translate = false)
                        TextButton(modifier = Modifier.testTag("traffic-history-retry"), enabled = !busy, onClick = { if (!busy) { busy = true; scope.launch { load() } } }) { Text("重试") }
                    }
                }
            }
            if (busy || enabled == 0 || prepared == null) return@LazyColumn
            val totals = prepared.totals
            item("filters") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (days in TrafficHistoryCodec.periods.filter { it <= enabled }) {
                            FilterChip(modifier = Modifier.testTag("traffic-view-$days"), selected = minOf(viewDays, enabled) == days, onClick = { viewDays = days; copied = false },
                                label = { Text(stringResource(R.string.local_traffic_days, days), translate = false) })
                        }
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for ((mode, label) in listOf(null to R.string.local_traffic_totals, EvidenceAxis.ROUTE to R.string.local_traffic_routes,
                            EvidenceAxis.RULE to R.string.local_traffic_rules)
                        ) {
                            FilterChip(modifier = Modifier.testTag("traffic-axis-${mode?.name ?: "total"}"),
                                selected = axis == mode, onClick = { axis = mode },
                                label = { Text(stringResource(label), translate = false) })
                        }
                        if (prepared.nodes.isNotEmpty()) FilterChip(
                            modifier = Modifier.testTag("traffic-axis-NODE"),
                            selected = axis == EvidenceAxis.NODE, onClick = { axis = EvidenceAxis.NODE },
                            label = { Text(stringResource(R.string.diag_node), translate = false) },
                        )
                    }
                }
            }
            if (totals.isNotEmpty() && (axis == null || daily.isNotEmpty())) item("export") {
                val rows = if (axis == null) prepared.routes else daily
                DiagnosticExportButton(R.string.auto_csv, "weave-traffic.csv", "text/csv") {
                    trafficCsv(rows) { catalog?.label(it) ?: "…${it.takeLast(8)}" }
                }
            }
            if (axis == EvidenceAxis.NODE && ranking.isNotEmpty()) {
                val peak = ranking.first().second.volume.coerceAtLeast(1)
                items(ranking, key = { "rank:${it.first}" }) { (id, count) ->
                    WeaveToolSection(contentPadding = PaddingValues(6.dp)) {
                        WeaveChoiceRow(catalog?.label(id) ?: "…${id.takeLast(8)}", id == category,
                            { category = if (id == category) null else id }, translateTitle = false,
                            supporting = TrafficFormat.bytes(count.volume), translateSupporting = false)
                        WeaveMeterBar((count.volume.toDouble() / peak).toFloat(), Modifier.fillMaxWidth())
                    }
                }
            } else if (ranking.isNotEmpty()) item("ranking") { TrafficRanking(ranking, category) { category = it } }
            if (axis == null && totals.isNotEmpty()) item("period") { PeriodSummary(prepared, minOf(enabled, viewDays)) }
            if (axis == null && totals.isNotEmpty() && viewDays > 1 && enabled > 1) {
                item("calendar") { TrafficCalendar(totals, prepared.routes) }
            }
            if (totals.isNotEmpty()) item("copy") {
                val notice = LocalDialogNotice.current
                TextButton(onClick = {
                    copied = copySensitiveText(context, "Weave foreground totals", TrafficHistoryCodec.shareTotals(totals))
                    if (!copied) notice.show(localizeWeaveText("无法写入剪贴板，请重试", copyLanguage))
                }) { Text(stringResource(if (copied) R.string.local_traffic_copied else R.string.local_traffic_copy), translate = false) }
            }
            if (if (axis == null) totals.isEmpty() else breakdown.isEmpty()) item("empty") {
                Text(stringResource(R.string.local_evidence_empty), translate = false)
            }
            if (axis == null) items(prepared.totalRows, key = { it.key }) { (day, count) -> TrafficEvidenceRow(day, null, count) }
            else items(daily, key = { "${it.epochDay}:${it.key.axis}:${it.key.name}" }) {
                TrafficEvidenceRow(it.epochDay, if (axis == EvidenceAxis.NODE) catalog?.label(it.key.name) else it.key.name, it.count)
            }
        }
    }
}

@Composable internal fun TrafficEvidenceRow(day: Long, label: String?, value: TrafficCount) {
    val title = if (label == null) LocalDate.ofEpochDay(day).toString() else "${LocalDate.ofEpochDay(day)} · $label"
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        Text(title, style = MaterialTheme.typography.labelMedium, translate = false, maxLines = 1,
            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        Text(stringResource(R.string.local_traffic_counts, TrafficFormat.bytes(value.up), TrafficFormat.bytes(value.down), value.appearances),
            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), translate = false)
    }
}
