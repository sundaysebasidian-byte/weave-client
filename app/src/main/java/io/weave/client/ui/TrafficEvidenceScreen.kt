package io.weave.client.ui

import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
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
@Composable internal fun TrafficEvidenceScreen(archive: TrafficArchive, finishPending: () -> Unit, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val currentFinish by rememberUpdatedState(finishPending)
    var state by remember(archive) { mutableStateOf<TrafficHistory?>(null) }
    var busy by remember(archive) { mutableStateOf(true) }
    var error by remember(archive) { mutableStateOf(false) }
    var viewDays by remember { mutableIntStateOf(7) }
    var axis by remember { mutableStateOf<EvidenceAxis?>(null) }
    var copied by remember { mutableStateOf(false) }
    suspend fun load(retention: Int? = null) {
        try {
            state = withContext(Dispatchers.IO) {
                currentFinish()
                val today = TrafficArchive.today()
                if (retention == null) archive.read(today) else archive.configure(retention, today)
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
    val view = remember(state, today, viewDays) { state?.let { value ->
        value.copy(days = value.days.filter { it.epochDay in today - minOf(viewDays, enabled) + 1..today })
    } }
    val totals = remember(view) { view?.totals()?.entries?.toList().orEmpty() }
    val breakdown = remember(view, axis) { view?.days?.filter { it.key.axis == axis }.orEmpty() }

    WeaveToolScreen(title = stringResource(R.string.local_traffic_title), onDismiss = onDismiss, secure = true) {
        LazyColumn(Modifier.fillMaxSize().testTag("traffic-history-list"), contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item("retention") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(stringResource(R.string.local_traffic_scope), style = MaterialTheme.typography.bodySmall, translate = false)
                    Text(stringResource(R.string.local_traffic_keep), style = MaterialTheme.typography.titleSmall, translate = false)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        for (choice in listOf(0) + TrafficHistoryCodec.periods) {
                            FilterChip(
                                modifier = Modifier.testTag("traffic-retention-$choice"),
                                enabled = !busy && (choice == 0 || !error),
                                selected = !error && enabled == choice,
                                onClick = { if (!busy && (choice != enabled || error)) { busy = true; scope.launch { load(choice) } } },
                                label = { Text(if (choice == 0) stringResource(R.string.local_traffic_off)
                                    else stringResource(R.string.local_traffic_days, choice), translate = false) },
                            )
                        }
                    }
                    if (error) {
                        Text(stringResource(R.string.local_evidence_error), color = MaterialTheme.colorScheme.error, translate = false)
                        TextButton(modifier = Modifier.testTag("traffic-history-retry"), enabled = !busy, onClick = { if (!busy) { busy = true; scope.launch { load() } } }) { Text("重试") }
                    }
                }
            }
            if (enabled == 0 || view == null) return@LazyColumn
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
                            FilterChip(selected = axis == mode, onClick = { axis = mode },
                                label = { Text(stringResource(label), translate = false) })
                        }
                    }
                }
            }
            if (totals.isNotEmpty()) item("copy") {
                TextButton(onClick = {
                    copySensitiveText(context, "Weave foreground totals", TrafficHistoryCodec.share(view))
                    copied = true
                }) { Text(stringResource(if (copied) R.string.local_traffic_copied else R.string.local_traffic_copy), translate = false) }
            }
            if (if (axis == null) totals.isEmpty() else breakdown.isEmpty()) item("empty") {
                Text(stringResource(R.string.local_evidence_empty), translate = false)
            }
            if (axis == null) items(totals, key = { it.key }) { (day, count) -> TrafficEvidenceRow(day, null, count) }
            else items(breakdown, key = { "${it.epochDay}:${it.key.axis}:${it.key.name}" }) {
                TrafficEvidenceRow(it.epochDay, it.key.name, it.count)
            }
        }
    }
}

@Composable private fun TrafficEvidenceRow(day: Long, label: String?, value: TrafficCount) {
    val title = if (label == null) LocalDate.ofEpochDay(day).toString() else "${LocalDate.ofEpochDay(day)} · $label"
    Column {
        Text(title, style = MaterialTheme.typography.labelMedium, translate = false)
        Text(stringResource(R.string.local_traffic_counts, TrafficFormat.bytes(value.up), TrafficFormat.bytes(value.down), value.appearances),
            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), translate = false)
    }
}
