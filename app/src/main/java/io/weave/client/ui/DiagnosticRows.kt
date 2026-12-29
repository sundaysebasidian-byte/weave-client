package io.weave.client.ui

import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.automirrored.rounded.HelpOutline
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import io.weave.client.R
import io.weave.client.domain.TrafficFormat

@Composable
internal fun FlowExit.label(): String = when {
    this == FlowExit.Other -> stringResource(R.string.library_other)
    kind == ConnectionRouteKind.PROXY -> exitText(name)
    kind == ConnectionRouteKind.DIRECT -> stringResource(R.string.net_direct)
    kind == ConnectionRouteKind.REJECT -> stringResource(R.string.library_block)
    else -> stringResource(R.string.library_unknown)
}

@Composable
internal fun OwnerIcon(packageName: String?, unknown: Boolean = false, dns: Boolean = false) {
    val image = packageName?.let { rememberAppIcon(it, WeaveUiTokens.iconTile) }
    when {
        image != null -> Image(image, null, Modifier.size(WeaveUiTokens.iconTile))
        dns -> WeaveIconTile(WeaveIcons.Servers)
        unknown -> WeaveIconTile(Icons.AutoMirrored.Rounded.HelpOutline)
        else -> WeaveIconTile(WeaveIcons.Apps)
    }
}

@Composable
internal fun DiagnosticRow(
    host: String, value: String, description: String, onClick: () -> Unit,
    packageName: String? = null, unknown: Boolean = false, dns: Boolean = false,
    failed: Boolean = false, blocked: Boolean = false, live: Boolean = false, inlineDot: Boolean = false,
    first: Boolean = true, last: Boolean = true,
    graph: @Composable () -> Unit = {},
) {
    val top = if (first) WeaveUiTokens.radiusLarge else 0.dp
    val bottom = if (last) WeaveUiTokens.radiusLarge else 0.dp
    LiquidGlassPanel(
        shape = RoundedCornerShape(top, top, bottom, bottom),
        showEdge = !live,
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick)
            .semantics(mergeDescendants = true) { contentDescription = description },
    ) {
        val valueColor = if (failed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant
        val minHeight = if (live || inlineDot) WeaveUiTokens.minTouchTarget else WeaveUiTokens.rowMinHeight
        val inset = if (inlineDot || live) 6.dp else 8.dp
        if (!first) WeaveInsetDivider(Modifier.padding(start = 12.dp))
        Row(Modifier.fillMaxWidth().heightIn(min = minHeight).padding(start = 12.dp, end = 16.dp, top = inset, bottom = inset),
            horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            OwnerIcon(packageName, unknown, dns)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(host, Modifier.weight(1f), fontWeight = FontWeight.Medium, translate = false,
                        style = MaterialTheme.typography.titleSmall.copy(textDirection = TextDirection.Ltr),
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (blocked) Icon(Icons.Rounded.Block, null, Modifier.size(16.dp), tint = valueColor)
                    if (inlineDot) Box(Modifier.size(8.dp)) { graph() }
                    androidx.compose.material3.Text(value, Modifier.widthIn(max = if (live) 132.dp else 108.dp),
                        maxLines = 1, overflow = TextOverflow.Ellipsis, color = valueColor,
                        autoSize = if (live) androidx.compose.foundation.text.TextAutoSize.StepBased(
                            9.sp,
                            MaterialTheme.typography.bodySmall.fontSize) else null,
                        style = MaterialTheme.typography.bodySmall.merge(TabularNumbers).copy(textDirection = readingDirection(value)))
                }
                if (!live && !inlineDot) graph()
            }
        }
    }
}

@Composable
internal fun ConnectionMetrics(
    upload: Long, download: Long, measured: Boolean, durationMs: Long?, established: WeaveMetric?,
) {
    WeaveMetricGrid(listOfNotNull(
        if (measured) WeaveMetric(stringResource(R.string.rec_up), TrafficFormat.bytes(upload).replace(".0 ", " ")) else null,
        if (measured) WeaveMetric(stringResource(R.string.rec_down), TrafficFormat.bytes(download).replace(".0 ", " ")) else null,
        durationMs?.let { WeaveMetric(stringResource(R.string.rec_elapsed), recordDuration(it)) },
        established,
    ), columns = 2)
}

@Composable
internal fun ConnectionPath(host: String, rule: String, chain: List<String>) {
    val path = exitPath(detailRule(rule, host), chain)
    if (path.isNotBlank()) Text(path, translate = false)
}

@Composable
internal fun DiagnosticSheet(
    title: String, dismiss: () -> Unit, seed: ConnectionSeed? = null,
    diagnose: (() -> Unit)? = null, close: (() -> Unit)? = null, closeEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val create = LocalConnectionRule.current
    WeaveFormSheet(
        onDismissRequest = dismiss,
        properties = DialogProperties(securePolicy = SecureFlagPolicy.SecureOn),
        text = {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(title, translate = false, style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Ltr),
                    color = MaterialTheme.colorScheme.onSurface)
                content()
                val canCreate = create != null && seed != null && seed.destination.isNotBlank()
                if (diagnose != null || close != null || canCreate) WeaveToolSection(contentPadding = PaddingValues(6.dp)) {
                    if (close != null) WeaveActionRow(WeaveIcons.Plug, localizedContentDescription("断开连接"),
                        { dismiss(); close() }, enabled = closeEnabled, translateTitle = false, modifier = Modifier.testTag("socket-close"))
                    if (diagnose != null) WeaveActionRow(Icons.Rounded.TravelExplore, stringResource(R.string.diag_title),
                        { dismiss(); diagnose() }, translateTitle = false, modifier = Modifier.testTag("record-check"))
                    if (canCreate) WeaveActionRow(WeaveIcons.Rules, stringResource(R.string.power_new_rule),
                        { dismiss(); create(seed) }, translateTitle = false, modifier = Modifier.testTag("record-rule"))
                }
            }
        },
        dismissButton = {
            androidx.compose.material3.TextButton(dismiss, Modifier.heightIn(min = 48.dp).testTag("diagnostic-dismiss")) {
                Text(stringResource(R.string.overlay_close), translate = false)
            }
        },
    )
}
