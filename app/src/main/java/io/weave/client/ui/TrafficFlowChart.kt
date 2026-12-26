package io.weave.client.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.domain.TrafficFormat

@Composable
internal fun TrafficFlowChart(
    flow: TrafficFlow, labels: Map<Int, ConnectionLabel>, selection: FlowSelection?, exitColors: ExitColors,
    select: (FlowSelection?) -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val motion = homeMotionAllowed()
    val scheme = MaterialTheme.colorScheme
    val height = flow.height.dp
    val appNames = flow.apps.associateWith { uid ->
        val first = flow.owners[uid]
        if (first == null) stringResource(R.string.library_other)
        else connectionAppLabel(first, labels[uid], stringResource(R.string.library_unknown))
    }
    val exitNames = flow.exits.associateWith { it.label() }
    val summary = stringResource(R.string.plot_flow, flow.apps.size, flow.exits.size)
    fun Modifier.filterButton(target: FlowSelection, label: String): Modifier {
        val active = selection == target
        return clip(RoundedCornerShape(WeaveUiTokens.radiusSmall))
            .then(if (active) Modifier.background(scheme.primary.copy(alpha = 0.16f)) else Modifier)
            .clickable { select(if (active) null else target) }
            .semantics {
                selected = active
                contentDescription = label
            }
    }
    Row(Modifier.fillMaxWidth().height(height).testTag("traffic-flow")) {
        Column(Modifier.width(48.dp).fillMaxHeight()) {
            for (uid in flow.apps) {
                val owner = flow.owners[uid]
                val pkg = labels[uid]?.takeIf { owner != null && it.appliesTo(owner) }?.packageName
                val paths = flow.bands.filter { it.app == uid }.joinToString(", ") {
                    "${exitNames.getValue(it.exit)} ${TrafficFormat.bytes(it.bytes)}"
                }
                Box(Modifier.weight(1f).fillMaxWidth().testTag("flow-app-$uid")
                    .filterButton(FlowSelection(app = uid), "${appNames.getValue(uid)}, $paths"), Alignment.Center) {
                    if (uid == OTHER_APPS || uid == 0) {
                        Text(appNames.getValue(uid), style = MaterialTheme.typography.labelSmall, translate = false,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    } else OwnerIcon(pkg)
                }
            }
        }
        Box(Modifier.weight(1f).fillMaxHeight().clip(androidx.compose.ui.graphics.RectangleShape).semantics { contentDescription = summary }) {
            for (band in flow.bands) key(band.app, band.exit) {
                val active = selection == null || selection.app == band.app || selection.exit == band.exit
                val ink = band.exit.ink(exitColors)
                val alpha = if (active) 0.88f else 0.10f
                val from = band.appY
                val to = band.exitY
                val start = animateFloatAsState(from, WeaveMotion.standard(), label = "owner")
                val end = animateFloatAsState(to, WeaveMotion.standard(), label = "exit")
                val width = animateFloatAsState(band.width, WeaveMotion.standard(), label = "traffic")
                val opacity = animateFloatAsState(alpha, WeaveMotion.quick(), label = "selection")
                Canvas(Modifier.matchParentSize()) {
                    val x = size.width * visualX(0f, rtl)
                    val y = (if (motion) start.value else from).dp.toPx()
                    val dest = (if (motion) end.value else to).dp.toPx()
                    val path = Path().apply {
                        moveTo(x, y)
                        cubicTo(center.x, y, center.x, dest, size.width - x, dest)
                    }
                    drawPath(path, ink, alpha = if (motion) opacity.value else alpha,
                        style = Stroke(width = (if (motion) width.value else band.width).dp.toPx()))
                }
            }
        }
        Column(Modifier.fillMaxWidth(0.32f).fillMaxHeight()) {
            flow.exits.forEachIndexed { index, exit ->
                val name = exitNames.getValue(exit)
                val routes = flow.bands.filter { it.exit == exit }
                val weight = routes.sumOf { it.width.toDouble() }.toFloat()
                val markerHeight = key(exit) {
                    animateFloatAsState(weight, WeaveMotion.standard(), label = "exit-height")
                }
                val paths = routes.joinToString(", ") { "${appNames.getValue(it.app)} ${TrafficFormat.bytes(it.bytes)}" }
                Row(Modifier.weight(1f).fillMaxWidth().testTag("flow-exit-$index")
                    .filterButton(FlowSelection(exit = exit), "$name, $paths"),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Box(Modifier.width(6.dp).height((if (motion) markerHeight.value else weight).dp)
                        .background(exit.ink(exitColors), RoundedCornerShape(3.dp)))
                    Text(name, style = MaterialTheme.typography.labelLarge, translate = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
