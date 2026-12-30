package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.diagnostics.TrafficCount
import io.weave.client.core.diagnostics.TrafficDay
import io.weave.client.core.diagnostics.EvidenceRoute
import io.weave.client.core.diagnostics.calendarTrafficRoutes
import io.weave.client.core.diagnostics.trafficCsv
import io.weave.client.domain.TrafficFormat
import java.time.LocalDate
import java.time.YearMonth
import java.time.format.TextStyle
import java.time.temporal.WeekFields
import kotlin.math.sqrt

@Composable
internal fun TrafficCalendar(totals: Map<Long, TrafficCount>, routes: List<TrafficDay>) {
    val latestByMonth = remember(totals) { latestTrafficDayByMonth(totals.keys) }
    val months = remember(latestByMonth) { latestByMonth.keys.sorted() }
    var selected by remember(totals) { mutableLongStateOf(totals.keys.max()) }
    val month = YearMonth.from(LocalDate.ofEpochDay(selected))
    // MainActivity can localize app resources without replacing the window configuration.
    val locale = LocalResources.current.configuration.locales[0]
    val start = WeekFields.of(locale).firstDayOfWeek
    val inset = (month.atDay(1).dayOfWeek.value - start.value + 7) % 7
    val colors = MaterialTheme.colorScheme
    val maximum = remember(totals) { totals.values.maxOf { it.down.toDouble() + it.up }.coerceAtLeast(1.0) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        val peak = remember(totals) { peakDay(totals) }
        if (peak != null && totals.size > 1) {
            androidx.compose.material3.TextButton(
                onClick = { selected = peak },
                modifier = Modifier.testTag("traffic-peak"),
            ) {
                Text(
                    androidx.compose.ui.res.stringResource(io.weave.client.R.string.library_peak,
                        LocalDate.ofEpochDay(peak).toString(), TrafficFormat.bytes(totals.getValue(peak).volume)),
                    translate = false,
                )
            }
        }
        if (months.size > 1) {
            ChoiceChips(months, month, { it.toString() }) { next ->
                selected = latestByMonth.getValue(next)
            }
        } else Text(month.toString(), style = MaterialTheme.typography.titleSmall, translate = false)
        Row {
            repeat(7) { offset ->
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(start.plus(offset.toLong()).getDisplayName(TextStyle.NARROW_STANDALONE, locale),
                        style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant, translate = false,
                        modifier = if (offset == 0) Modifier.testTag("traffic-week-start") else Modifier)
                }
            }
        }
        repeat((inset + month.lengthOfMonth() + 6) / 7) { week ->
            Row {
                repeat(7) { column ->
                    val number = week * 7 + column + 1 - inset
                    if (number !in 1..month.lengthOfMonth()) {
                        Spacer(Modifier.weight(1f))
                    } else {
                        val date = month.atDay(number)
                        val key = date.toEpochDay()
                        val count = totals[key]
                        val strength = count?.let { sqrt((it.down.toDouble() + it.up) / maximum).toFloat() } ?: 0f
                        val action = if (count == null) Modifier else Modifier
                            .semantics { contentDescription = date.toString() }
                            .selectable(selected = key == selected) { selected = key }
                        Box(Modifier.weight(1f).heightIn(min = 44.dp).then(action), contentAlignment = Alignment.Center) {
                            val ring = if (key == selected) Modifier.border(1.dp, colors.primary, CircleShape) else Modifier
                            Box(Modifier.sizeIn(minWidth = 34.dp, minHeight = 34.dp).then(ring)
                                .background(colors.primary.copy(alpha = if (count == null) 0f else 0.06f + strength * 0.24f), CircleShape),
                                contentAlignment = Alignment.Center) {
                                Text(number.toString(), style = MaterialTheme.typography.labelMedium,
                                    color = if (count == null) colors.onSurfaceVariant.copy(alpha = 0.55f) else colors.onSurface,
                                    translate = false)
                            }
                        }
                    }
                }
            }
        }
        TrafficEvidenceRow(selected, null, totals.getValue(selected))
        DayComparison(selected, totals)
        val selectedRoutes = remember(routes, selected) { calendarTrafficRoutes(routes, selected) }
        val breakdown = remember(selectedRoutes) { selectedRoutes.associate { it.key.name to it.count } }
        val labels = listOf(
            EvidenceRoute.DIRECT to R.string.net_direct,
            EvidenceRoute.PROXY to R.string.net_proxy,
            EvidenceRoute.REJECT to R.string.library_block,
            EvidenceRoute.UNKNOWN to R.string.library_unknown,
        ).filter { (route, _) ->
            route == EvidenceRoute.DIRECT || route == EvidenceRoute.PROXY || route.name in breakdown
        }
        // Keep each pair readable on small windows while making every measured route visible.
        for (pair in labels.chunked(2)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                for ((route, label) in pair) {
                    val count = breakdown[route.name]
                    Column(Modifier.weight(1f).testTag("traffic-day-route-${route.name}")) {
                        Text(stringResource(label), style = MaterialTheme.typography.labelMedium, translate = false)
                        Text(if (count == null) "—" else "↓ ${TrafficFormat.bytes(count.down)}  ↑ ${TrafficFormat.bytes(count.up)}",
                            style = MaterialTheme.typography.bodySmall, translate = false)
                    }
                }
                if (pair.size == 1) Spacer(Modifier.weight(1f))
            }
        }
        if (selectedRoutes.isNotEmpty()) key(selected) {
            val filename = "weave-traffic-${LocalDate.ofEpochDay(selected)}.csv"
            DiagnosticExportButton(R.string.local_traffic_day_export, filename, "text/csv") {
                trafficCsv(selectedRoutes) { error("Calendar export is measured route classes only") }
            }
        }
    }
}
