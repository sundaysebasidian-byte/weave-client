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
