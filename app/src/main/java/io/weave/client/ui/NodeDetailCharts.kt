package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.core.quality.AndroidProbeHistory
import io.weave.client.core.quality.ProbeHistory
import io.weave.client.domain.ProxyNode
import io.weave.client.subscription.NodeDetails
import io.weave.client.subscription.convert.CoreProtocol
import io.weave.client.subscription.multiplierLabel
import io.weave.client.subscription.nodeMultiplier

@Composable
internal fun NodeLatencyCard(
    node: ProxyNode, health: NodeHealthSnapshot?, checks: SubscriptionHealthState,
    history: List<ProbeHistory.Daily>, canProbe: Boolean, onProbe: () -> Unit, onHistory: () -> Unit,
) {
    val checked = checks.checkedAtMillis != null
    val evidence = nodeProbeResultText(health, checked, LocalWeaveLanguage.current,
        LocalStagedWeaveLocale.current, LocalReleasedAppCopy.current)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val today = AndroidProbeHistory.today()
    val days = remember(history, today, rtl) { probeDays(history, today, rtl) }
    val historyTag = Modifier.testTag("probe-history-${node.id}")
    val historyLabel = stringResource(R.string.node_history)
    WeaveToolSection {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            // Before this session's first test, show the latest recorded day, without a verdict colour.
            val recorded = if (health == null && !checked) days.lastOrNull { it.median != null }?.median?.toLong() else null
            val latency = health?.latencyMs?.toLong() ?: recorded
            val reading = if (recorded != null) "$historyLabel, $recorded ms" else evidence
            val value = Modifier.weight(1f).clearAndSetSemantics { contentDescription = reading }
            val color = if (recorded != null) MaterialTheme.colorScheme.onSurface else weaveToneColor(nodeHealthTone(health, checked))
            if (latency == null) {
                Text(evidence.substringBefore('\n'), value, translate = false, color = color,
                    style = MaterialTheme.typography.titleLarge)
            } else {
                val unit = SpanStyle(fontSize = MaterialTheme.typography.titleSmall.fontSize,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                androidx.compose.material3.Text(buildAnnotatedString {
                    append(latency.toString())
                    withStyle(unit) { append(" ms") }
                }, value, color = color,
                    style = MaterialTheme.typography.headlineLarge.merge(TabularNumbers).copy(textDirection = TextDirection.Ltr))
            }
            CoreProtocol.entries.find { it.type == node.protocol }?.let { Attribute(it.type) }
        }
        if (node.alias != null) Text(node.name, translate = false, style = MaterialTheme.typography.bodySmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (days.isNotEmpty()) {
            NodeTrend(days, historyTag.clickable(role = Role.Button, onClickLabel = historyLabel, onClick = onHistory))
        } else {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!node.hidden) TextButton(onProbe,
                    Modifier.weight(1f).heightIn(min = 48.dp).testTag("node-probe"), enabled = canProbe) {
                    if (checks.running) WeaveBusy(Modifier.size(18.dp))
                    else Text(stringResource(R.string.power_probe), translate = false)
                }
                TextButton(onHistory, historyTag.weight(1f).heightIn(min = 48.dp)) {
                    Text(historyLabel, translate = false)
                }
            }
            checks.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

@Composable
private fun NodeTrend(days: List<ProbeDay>, modifier: Modifier) {
    val gap = stringResource(R.string.plot_gap)
    val timeout = localizedContentDescription("超时")
    val summary = stringResource(R.string.plot_history, days.size) + ", " +
        stringResource(R.string.mt_latency) + ", " + stringResource(R.string.node_success) + ", " +
        days.joinToString(", ") { day ->
            if (day.rate == null) gap else (day.median?.let { "$it ms" } ?: timeout) + " · " + percent(day.rate)
        }
    val grid = MaterialTheme.colorScheme.outlineVariant
    val ink = MaterialTheme.colorScheme.primary
    val dots = days.map { weaveToneColor(it.median?.let { ms -> latencyTone(ms.toLong()) } ?: WeaveStatusTone.NEUTRAL) }
    val rates = days.map { weaveToneColor(it.rate?.let(::successTone) ?: WeaveStatusTone.NEUTRAL) }
    val peak = days.maxOf { it.median ?: 0 }.coerceAtLeast(1)
    val hasTimes = days.any { it.median != null }
    Canvas(modifier.fillMaxWidth().height(if (hasTimes) 132.dp else 48.dp)
        .semantics { contentDescription = summary }) {
        val step = size.width / days.size
        val dot = minOf(step * 0.3f, 4.dp.toPx())
        val base = size.height - 22.dp.toPx()
        var previous: Offset? = null
        days.forEachIndexed { i, day ->
            val x = day.x * size.width
            if (day.median == null) previous = null else {
                val point = Offset(x, base * (0.9f - 0.78f * day.median / peak))
                drawLine(grid.copy(alpha = 0.55f), Offset(x, 0f), Offset(x, base), 1.dp.toPx())
                previous?.let { drawProbeSegment(it, point, ink) }
                drawCircle(dots[i], dot, point)
                previous = point
            }
            val rate = day.rate ?: return@forEachIndexed
            val mark = Offset(x, if (hasTimes) size.height - 8.dp.toPx() else center.y)
            if (rate == 0.0) {
                drawCircle(rates[i], dot, mark, style = Stroke(1.5.dp.toPx()))
            } else {
                val length = minOf(14.dp.toPx(), step * 0.5f) * rate.toFloat()
                val half = Offset(length / 2, 0f)
                drawLine(rates[i], mark - half, mark + half, minOf(5.dp.toPx(), step * 0.38f), StrokeCap.Round)
            }
        }
    }
}

@Composable
private fun Attribute(label: String, description: String = label, disabled: Boolean = false) {
    val scheme = MaterialTheme.colorScheme
    Text(label, Modifier.clip(CircleShape)
        .background(if (disabled) scheme.surfaceVariant.copy(alpha = 0.5f) else weaveSelectedColor())
        .padding(horizontal = 13.dp, vertical = 6.dp).clearAndSetSemantics { contentDescription = description },
        translate = false, color = if (disabled) scheme.onSurfaceVariant else weaveOnSelectedColor(),
        style = MaterialTheme.typography.labelLarge.copy(textDirection = TextDirection.Ltr,
            textDecoration = if (disabled) TextDecoration.LineThrough else TextDecoration.None))
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NodeAttributes(node: ProxyNode, details: NodeDetails?) {
    val multiplier = nodeMultiplier(node.name)
    if (details?.transport == null && details?.udp == null && details?.encryption == null && multiplier == null) return
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        details?.transport?.takeUnless { it.equals("UDP", ignoreCase = true) && details.udp == true }?.let {
            Attribute(it, stringResource(R.string.node_transport) + " " + it)
        }
        details?.udp?.let { enabled ->
            val status = stringResource(if (enabled) R.string.library_enabled else R.string.library_disabled)
            Attribute("UDP", "UDP $status", disabled = !enabled)
        }
        details?.encryption?.let { Attribute(it, stringResource(R.string.mt_cipher) + " " + it) }
        multiplier?.let { Attribute(multiplierLabel(it), stringResource(R.string.node_multiplier) + " " + multiplierLabel(it)) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NodeActions(
    id: String, hidden: Boolean, editable: Boolean, canHide: Boolean, onRename: () -> Unit,
    onHide: () -> Unit, onShare: () -> Unit, onCopy: (() -> Unit)?,
) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val count = if (onCopy == null) 3 else 4
        val columns = if (maxWidth < 72.dp * count || LocalDensity.current.fontScale >= 1.3f) 2 else count
        FlowRow(Modifier.fillMaxWidth(), maxItemsInEachRow = columns) {
            @Composable
            fun Action(tag: String, label: String, description: String, icon: ImageVector, enabled: Boolean, click: () -> Unit) {
                val color = if (enabled) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline
                Column(Modifier.weight(1f).heightIn(min = 48.dp).testTag(tag)
                    .clickable(enabled = enabled, role = Role.Button, onClick = click)
                    .semantics { contentDescription = description }.padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(icon, null, Modifier.size(44.dp).background(weaveSelectedColor(), CircleShape).padding(10.dp), tint = color)
                    Text(label, translate = false, color = color, fontWeight = FontWeight.Medium,
                        textAlign = TextAlign.Center, style = MaterialTheme.typography.labelMedium)
                }
            }
            Action("node-rename", stringResource(R.string.share_grant_rename), stringResource(R.string.node_alias),
                WeaveIcons.Pencil, editable, onRename)
            Action("node-hide", stringResource(if (hidden) R.string.node_unhide else R.string.plot_hide),
                stringResource(if (hidden) R.string.node_unhide else R.string.node_hide),
                if (hidden) WeaveIcons.Eye else WeaveIcons.EyeOff, editable && canHide, onHide)
            Action("node-share", stringResource(R.string.rep_share), stringResource(R.string.node_share),
                AddMethodIcons.qr, true, onShare)
            if (onCopy != null) Action("copy-node-$id", localizedContentDescription("复制"), stringResource(R.string.node_copy_here),
                WeaveIcons.Copy, true, onCopy)
        }
    }
}
