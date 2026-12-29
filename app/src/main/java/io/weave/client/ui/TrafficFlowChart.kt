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
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.sp
import io.weave.client.domain.ExitMonogram
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.domain.TrafficFormat
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

@Composable
internal fun TrafficFlowChart(
    flow: TrafficFlow, labels: Map<Int, ConnectionLabel>, selection: FlowSelection?, exitColors: ExitColors,
    select: (FlowSelection?) -> Unit,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val motion = homeMotionAllowed()
    val scheme = MaterialTheme.colorScheme
    val height = maxOf(flow.height.dp, 84.dp * minOf(flow.apps.size, 3))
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
                val alpha = if (active) 1f else .18f
                val from = (flow.apps.indexOf(band.app) + .5f) / flow.apps.size
                val to = (flow.exits.indexOf(band.exit) + .5f) / flow.exits.size
                val start = animateFloatAsState(from, WeaveMotion.standard(), label = "owner")
                val end = animateFloatAsState(to, WeaveMotion.standard(), label = "exit")
                val opacity = animateFloatAsState(alpha, WeaveMotion.quick(), label = "selection")
                val line = remember(band.width) {
                    toolLine(60, (band.width * .6f).coerceIn(2f, 9f)) { i, u -> x[i] = u }
                }
                Canvas(Modifier.matchParentSize()) {
                    val a = (if (motion) start.value else from) * size.height
                    val b = (if (motion) end.value else to) * size.height
                    // Opaque: the segments overlap, so a translucent ink would show stripes.
                    val color = ink.copy(alpha = if (motion) opacity.value else alpha).compositeOver(scheme.background)
                    // A level band still reads as a thread, not as a bar.
                    val wave = (1 - abs(a - b) / 24.dp.toPx()).coerceIn(0f, 1f) * 7.dp.toPx()
                    var last = Offset(visualX(0f, rtl) * size.width, a)
                    for (i in 1 until line.count) {
                        val u = line.x[i]
                        val next = Offset(visualX(u, rtl) * size.width, flowHeight(a, b, u) + wave * sin(2 * PI * u).toFloat())
                        drawLine(color, last, next, line.width[i].dp.toPx(), StrokeCap.Round)
                        last = next
                    }
                }
            }
        }
        Column(Modifier.width(48.dp).fillMaxHeight()) {
            flow.exits.forEachIndexed { index, exit ->
                val name = exitNames.getValue(exit)
                val routes = flow.bands.filter { it.exit == exit }
                val ink = exit.ink(exitColors)
                val text = when (exit.kind) {
                    ConnectionRouteKind.DIRECT -> if (rtl) "←" else "→"
                    ConnectionRouteKind.REJECT -> "×"
                    ConnectionRouteKind.UNKNOWN -> if (exit == FlowExit.Other) "…" else "?"
                    ConnectionRouteKind.PROXY -> ExitMonogram.of(name) ?: name.take(2)
                }
                val paths = routes.joinToString(", ") { "${appNames.getValue(it.app)} ${TrafficFormat.bytes(it.bytes)}" }
                Box(Modifier.weight(1f).fillMaxWidth().testTag("flow-exit-$index")
                    .filterButton(FlowSelection(exit = exit), "$name, $paths"), Alignment.Center) {
                    Box(Modifier.size(36.dp).background(ink, CircleShape), Alignment.Center) {
                        Text(text, translate = false, fontSize = if (text.length == 1) 16.sp else 11.sp, maxLines = 1,
                            color = if (ink.luminance() > .35f) {
                                if (scheme.surface.luminance() < .35f) scheme.surface else scheme.onSurface
                            } else if (scheme.surface.luminance() < .35f) scheme.onSurface else scheme.surface)
                    }
                }
            }
        }
    }
}
