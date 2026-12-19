package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.diagnostics.TrafficCount
import io.weave.client.domain.TrafficFormat

internal val TrafficCount.volume: Long get() = saturatedSum(up, down)

@Composable
internal fun PeriodSummary(data: TrafficEvidencePresentation, days: Int) {
    val colors = MaterialTheme.colorScheme
    val total = data.period
    LiquidGlassPanel(modifier = Modifier.fillMaxWidth().testTag("period-summary")) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(stringResource(R.string.library_coverage, data.totals.size, days), translate = false)
            Text(TrafficFormat.bytes(total.volume), style = MaterialTheme.typography.headlineMedium, translate = false)
            WeaveShareBar(listOf(
                WeaveShare(stringResource(R.string.library_down), total.down, TrafficFormat.bytes(total.down), colors.secondary, false),
                WeaveShare(stringResource(R.string.library_up), total.up, TrafficFormat.bytes(total.up), colors.tertiary, false),
            ))
        }
    }
}

internal fun trafficDifference(current: Long, reference: Long): String {
    val delta = current - reference
    val sign = when {
        delta > 0 -> "+"
        delta < 0 -> "−"
        else -> ""
    }
    return sign + TrafficFormat.bytes(kotlin.math.abs(delta))
}

@Composable
internal fun DayComparison(selected: Long, totals: Map<Long, TrafficCount>) {
    if (totals.size < 2) return
    var baseline by remember(totals) { mutableStateOf<Long?>(null) }
    val anchor = baseline
    androidx.compose.material3.OutlinedButton(
        onClick = { baseline = if (anchor == null) selected else null },
        modifier = Modifier.testTag("traffic-pin"),
    ) {
        val label = if (anchor == null) stringResource(R.string.library_pin)
            else "${java.time.LocalDate.ofEpochDay(anchor)} ×"
        Text(label, translate = false)
    }
    if (anchor == null) return
    if (anchor == selected) {
        Text(stringResource(R.string.library_another), translate = false)
        return
    }
    val from = totals.getValue(anchor)
    val to = totals.getValue(selected)
    Column(Modifier.fillMaxWidth().testTag("traffic-delta")) {
        Text("${java.time.LocalDate.ofEpochDay(anchor)} → ${java.time.LocalDate.ofEpochDay(selected)}", translate = false)
        for ((label, diff) in listOf(
            R.string.library_total to trafficDifference(to.volume, from.volume),
            R.string.library_down to trafficDifference(to.down, from.down),
            R.string.library_up to trafficDifference(to.up, from.up),
        )) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text(stringResource(label), translate = false)
                Text(diff, translate = false)
            }
        }
    }
}
