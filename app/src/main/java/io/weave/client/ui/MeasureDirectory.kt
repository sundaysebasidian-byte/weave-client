package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.weave.client.R

@Composable
internal fun MeasureDirectory(open: (MeasureTool) -> Unit) {
    val single = LocalDensity.current.fontScale >= 1.3f
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(WeavePagePadding),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        MeasureTool.entries.chunked(if (single) 1 else 2).forEach { group ->
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (tool in group) {
                    val description = stringResource(tool.title)
                    val label = when (tool) {
                        MeasureTool.COMPARE -> description
                        MeasureTool.SPEED -> stringResource(R.string.plot_speed)
                        MeasureTool.UDP -> "UDP · NAT"
                        MeasureTool.TLS -> stringResource(R.string.plot_tls)
                        MeasureTool.PATH -> stringResource(R.string.plot_trace)
                        MeasureTool.BATCH -> stringResource(R.string.plot_batch)
                        MeasureTool.ENTRIES -> stringResource(R.string.plot_entries)
                    }
                    LiquidGlassPanel(
                        Modifier.weight(1f).fillMaxHeight().testTag("measure-${tool.name.lowercase()}")
                            .semantics { contentDescription = description },
                        shape = RoundedCornerShape(WeaveUiTokens.radiusLarge), elevation = 0.dp,
                        onClick = { open(tool) },
                    ) {
                        Row(
                            Modifier.fillMaxWidth().fillMaxHeight().heightIn(min = 72.dp).padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Text(label, Modifier.weight(1f), translate = false, style = MaterialTheme.typography.titleSmall)
                            Icon(tool.icon, null, Modifier.size(26.dp), tint = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
    }
}

private val MeasureTool.icon get() = when (this) {
    MeasureTool.COMPARE -> WeaveIcons.Swap
    MeasureTool.SPEED -> WeaveIcons.Gauge
    MeasureTool.UDP -> WeaveIcons.Radio
    MeasureTool.TLS -> WeaveIcons.Lock
    MeasureTool.PATH -> WeaveIcons.Path
    MeasureTool.BATCH -> WeaveIcons.Rules
    MeasureTool.ENTRIES -> WeaveIcons.Grid
}
