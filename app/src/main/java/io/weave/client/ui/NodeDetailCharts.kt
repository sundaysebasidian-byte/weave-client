package io.weave.client.ui

import android.icu.text.RelativeDateTimeFormatter
import android.icu.util.ULocale
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.History
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.R
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.core.quality.AndroidProbeHistory
import io.weave.client.core.quality.ProbeHistory
import io.weave.client.domain.ProxyNode
import io.weave.client.subscription.NodeDetails
import io.weave.client.subscription.convert.CoreProtocol
import io.weave.client.subscription.multiplierLabel
import io.weave.client.subscription.nodeMultiplier

/** What this page knows about the node's speed: this session's test, else the latest recorded day. */
internal class NodeReading(val latency: Long?, val recorded: Boolean, val checked: Boolean)

@Composable
internal fun rememberNodeDays(history: List<ProbeHistory.Daily>): List<ProbeDay> {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val today = AndroidProbeHistory.today()
    return remember(history, today, rtl) { probeDays(history, today, rtl) }
}

internal fun nodeReading(health: NodeHealthSnapshot?, checks: SubscriptionHealthState, days: List<ProbeDay>): NodeReading {
    val checked = checks.checkedAtMillis != null
    val recorded = if (health == null && !checked) days.lastOrNull { it.median != null }?.median?.toLong() else null
    return NodeReading(health?.latencyMs?.toLong() ?: recorded, recorded != null, checked)
}

internal fun nodeStroke(reading: NodeReading, health: NodeHealthSnapshot?, running: Boolean): UpdateStroke = when {
    running -> UpdateStroke.CHECK
    reading.latency != null -> UpdateStroke.COMPLETE
    reading.checked && health != null -> UpdateStroke.BROKEN
    else -> UpdateStroke.START
}

/** The one answer of the page: a large reading, what the node is, and the name it was given by its source. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NodeHeadline(
    node: ProxyNode, details: NodeDetails?, health: NodeHealthSnapshot?, reading: NodeReading, checkedAtMillis: Long?,
) {
    val evidence = nodeProbeResultText(health, reading.checked, LocalWeaveLanguage.current,
        LocalStagedWeaveLocale.current, LocalReleasedAppCopy.current)
    val historyLabel = stringResource(R.string.node_history)
    val latency = reading.latency
    val spoken = if (reading.recorded) "$historyLabel, $latency ms" else evidence
    val tone = nodeHealthTone(health, reading.checked)
    val color = if (!reading.recorded && (tone == WeaveStatusTone.CAUTION || tone == WeaveStatusTone.CRITICAL))
        weaveToneColor(tone) else MaterialTheme.colorScheme.onSurface
    val value = Modifier.fillMaxWidth().testTag("node-latency").clearAndSetSemantics { contentDescription = spoken }
    val face = TextStyle(fontFamily = FontFamily.Serif, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center)
    if (latency == null) {
        Text(evidence.substringBefore('\n'), value, translate = false, color = color,
            style = face.copy(fontSize = 32.sp, lineHeight = 42.sp))
    } else {
        val unit = SpanStyle(fontSize = 24.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        androidx.compose.material3.Text(buildAnnotatedString {
            append(latency.toString())
            withStyle(unit) { append(" ms") }
        }, value, color = color,
            style = face.copy(fontSize = 48.sp, lineHeight = 58.sp, textDirection = TextDirection.Ltr).merge(TabularNumbers))
    }
    NodeFacts(node, details, if (health != null) checkedAtMillis else null)
    if (node.alias != null) Text(node.name, Modifier.fillMaxWidth().padding(top = 2.dp), translate = false,
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
        textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

/** Protocol, transport and the other fixed traits in one quiet line; a capability that is off is struck through. */
@Composable
internal fun NodeFacts(node: ProxyNode, details: NodeDetails?, checkedAtMillis: Long?, modifier: Modifier = Modifier) {
    val facts = mutableListOf<NodeFact>()
    CoreProtocol.entries.find { it.type == node.protocol }?.let { facts += NodeFact(it.type) }
    details?.transport?.takeUnless { it.equals("UDP", ignoreCase = true) && details.udp == true }?.let {
        facts += NodeFact(it, stringResource(R.string.node_transport) + " " + it)
    }
    details?.udp?.let { enabled ->
        val status = stringResource(if (enabled) R.string.library_enabled else R.string.library_disabled)
        facts += NodeFact("UDP", "UDP $status", disabled = !enabled)
    }
    details?.encryption?.let { facts += NodeFact(it, stringResource(R.string.mt_cipher) + " " + it) }
    nodeMultiplier(node.name)?.let {
        facts += NodeFact(multiplierLabel(it), stringResource(R.string.node_multiplier) + " " + multiplierLabel(it))
    }
    checkedAtMillis?.let { facts += NodeFact(timeAgo(it)) }
    if (facts.isEmpty()) return
    val spoken = facts.joinToString(", ") { it.description }
    androidx.compose.material3.Text(buildAnnotatedString {
        facts.forEachIndexed { i, fact ->
            if (i > 0) append(" · ")
            if (fact.disabled) withStyle(SpanStyle(textDecoration = TextDecoration.LineThrough)) { append(fact.label) }
            else append(fact.label)
        }
    }, modifier.fillMaxWidth().padding(top = 4.dp).clearAndSetSemantics { contentDescription = spoken },
        color = MaterialTheme.colorScheme.onSurfaceVariant, textAlign = TextAlign.Center,
        style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp, lineHeight = 19.sp))
}

private class NodeFact(val label: String, val description: String = label, val disabled: Boolean = false)

/** "3 minutes ago" in the app's own language. */
@Composable
private fun timeAgo(then: Long): String {
    val language = LocalWeaveLanguage.current
    val tag = LocalStagedWeaveLocale.current?.languageTag
        ?: LocalReleasedAppCopy.current?.renderer?.languageTag ?: language.localeTag
    val minutes = ((System.currentTimeMillis() - then) / 60_000).coerceAtLeast(0)
    val format = RelativeDateTimeFormatter.getInstance(ULocale.forLanguageTag(tag))
    return when {
        minutes < 1 -> format.format(RelativeDateTimeFormatter.Direction.PLAIN, RelativeDateTimeFormatter.AbsoluteUnit.NOW)
        minutes < 60 -> format.format(minutes.toDouble(), RelativeDateTimeFormatter.Direction.LAST,
            RelativeDateTimeFormatter.RelativeUnit.MINUTES)
        minutes < 60 * 24 -> format.format((minutes / 60).toDouble(), RelativeDateTimeFormatter.Direction.LAST,
            RelativeDateTimeFormatter.RelativeUnit.HOURS)
        else -> format.format((minutes / (60 * 24)).toDouble(), RelativeDateTimeFormatter.Direction.LAST,
            RelativeDateTimeFormatter.RelativeUnit.DAYS)
    }
}

/** Test and history side by side, as download and save sit on the update sheet. */
@Composable
internal fun NodeProbeButtons(
    node: ProxyNode, running: Boolean, canProbe: Boolean, onProbe: () -> Unit, onHistory: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val historyLabel = stringResource(R.string.node_history)
    val historyTag = Modifier.testTag("probe-history-${node.id}")
    val quiet = ButtonDefaults.buttonColors(containerColor = scheme.surfaceVariant, contentColor = scheme.onSurface)
    val shape = RoundedCornerShape(WeaveUiTokens.actionRadius)
    Row(
        Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(WeaveUiTokens.itemGap, Alignment.CenterHorizontally),
    ) {
        if (node.hidden) {
            Button(onHistory, historyTag.weight(1f).heightIn(min = WeaveUiTokens.actionHeight),
                shape = shape, elevation = null, colors = quiet) {
                Text(historyLabel, translate = false, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            }
        } else {
            WeavePrimaryAction(onProbe, Modifier.weight(1f).testTag("node-probe"), enabled = canProbe) {
                if (running) WeaveBusy(Modifier.size(18.dp))
                else Text(stringResource(R.string.power_probe), translate = false, fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
            }
            Button(onHistory, historyTag.size(WeaveUiTokens.actionHeight), shape = shape, elevation = null,
                contentPadding = PaddingValues(0.dp), colors = quiet) {
                Icon(Icons.Rounded.History, historyLabel, Modifier.size(22.dp))
            }
        }
    }
}

@Composable
internal fun NodeTrend(days: List<ProbeDay>, modifier: Modifier) {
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
                val scheme = MaterialTheme.colorScheme
                val color = if (enabled) scheme.onSurface else scheme.outline
                Column(Modifier.weight(1f).heightIn(min = 48.dp).testTag(tag)
                    .clickable(enabled = enabled, role = Role.Button, onClick = click)
                    .semantics { contentDescription = description }.padding(6.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Icon(icon, null, Modifier.size(52.dp).background(scheme.surfaceVariant, CircleShape).padding(15.dp), tint = color)
                    Text(label, translate = false, color = if (enabled) scheme.onSurfaceVariant else color,
                        fontWeight = FontWeight.Medium,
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
