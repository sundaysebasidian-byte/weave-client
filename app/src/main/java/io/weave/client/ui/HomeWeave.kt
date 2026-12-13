package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ExpandMore
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.RoutingMode

/** What the woven line under the headline shows. One value per connection state. */
internal enum class WeaveStage { IDLE, WEAVING, WOVEN, FRAYED }

internal fun weaveStage(state: ConnectionState): WeaveStage = when (state) {
    ConnectionState.DISCONNECTED -> WeaveStage.IDLE
    ConnectionState.CONNECTING -> WeaveStage.WEAVING
    ConnectionState.CONNECTED -> WeaveStage.WOVEN
    ConnectionState.ERROR -> WeaveStage.FRAYED
}

/** A loop binds all flows, a fork splits them, a straight stitch passes through.
 * Connection state still controls whether a knot exists; routing is never proof of connectivity. */
internal fun DrawScope.drawModeKnot(center: Offset, mode: RoutingMode, reveal: Float, ink: Color, ground: Color) {
    val r = 9.dp.toPx() * reveal
    val stroke = 2.dp.toPx() * reveal
    drawCircle(ground, r + stroke, center)
    when (mode) {
        RoutingMode.GLOBAL -> {
            drawCircle(ink, r, center, style = Stroke(stroke))
            drawCircle(ink, stroke, center)
        }
        RoutingMode.RULE -> {
            drawLine(ink, center - Offset(r, 0f), center, stroke, StrokeCap.Round)
            drawLine(ink, center, center + Offset(r * 0.8f, -r * 0.72f), stroke, StrokeCap.Round)
            drawLine(ink, center, center + Offset(r * 0.8f, r * 0.72f), stroke, StrokeCap.Round)
        }
        RoutingMode.DIRECT -> {
            drawLine(ink, center - Offset(r, 0f), center + Offset(r, 0f), stroke, StrokeCap.Round)
        }
    }
}

/** Keep directional keyboard navigation in the existing order. */
internal val DialModes = listOf(RoutingMode.GLOBAL, RoutingMode.RULE, RoutingMode.DIRECT)

internal fun strokeIcon(name: String, vararg paths: String): ImageVector =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f).apply {
        paths.forEach { data ->
            addPath(
                pathData = PathParser().parsePathString(data).toNodes(),
                fill = null,
                stroke = SolidColor(Color.Black),
                strokeLineWidth = 1.8f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round,
            )
        }
    }.build()

/** Global merges every flow into one exit; rule forks; direct goes straight through. */
internal val ModeIcons: Map<RoutingMode, ImageVector> by lazy {
    mapOf(
        RoutingMode.GLOBAL to strokeIcon("mode-global", "M4 6c5 0 6 6 10 6M4 18c5 0 6-6 10-6M4 12h16M17 9l3 3-3 3"),
        RoutingMode.RULE to strokeIcon("mode-rule", "M5 19v-4a4 4 0 0 1 4-4h6M5 5v6M15 7l4 4-4 4"),
        RoutingMode.DIRECT to strokeIcon("mode-direct", "M4 12h15M14 7l5 5-5 5"),
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ModeChip(
    selected: RoutingMode,
    onModeSelected: (RoutingMode) -> Unit,
    modifier: Modifier = Modifier,
    expanded: Boolean = false,
) {
    var open by remember { mutableStateOf(false) }
    val scheme = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        modifier = modifier
            .testTag("home-mode-chip")
            .clip(RoundedCornerShape(16.dp))
            .clickable(role = Role.Button) { open = true }
            .heightIn(min = WeaveUiTokens.minTouchTarget)
            .padding(horizontal = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(ModeIcons.getValue(selected), null, Modifier.size(18.dp))
        androidx.compose.foundation.layout.BoxWithConstraints(Modifier.weight(1f, fill = expanded)) {
            val style = fitLongestWord(listOf(selected.label), MaterialTheme.typography.titleSmall, null, constraints.maxWidth)
            Text(selected.label, modifier = if (expanded) Modifier.fillMaxWidth() else Modifier, style = style)
        }
        Icon(Icons.Rounded.ExpandMore, null, Modifier.size(18.dp))
    }
    if (!open) return

    var preview by remember(selected) { mutableIntStateOf(DialModes.indexOf(selected)) }
    val focus = remember { FocusRequester() }
    fun pick(mode: RoutingMode) {
        open = false
        if (mode != selected) {
            haptics.performHapticFeedback(HapticFeedbackType.Confirm)
            onModeSelected(mode)
        }
    }
    ModalBottomSheet(
        onDismissRequest = { open = false },
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = scheme.surface,
    ) {
        LaunchedEffect(Unit) { focus.requestFocus() }
        Column(
            Modifier.fillMaxWidth().testTag("home-mode-selector").selectableGroup()
                // Cancel the pressed option as soon as a horizontal drag takes over.
                .weaveSwipe(threshold = 24.dp, onStep = {})
                .focusRequester(focus)
                .onKeyEvent { event ->
                    val step = when (event.key) {
                        Key.DirectionLeft -> if (rtl) 1 else -1
                        Key.DirectionRight -> if (rtl) -1 else 1
                        Key.DirectionUp -> -1
                        Key.DirectionDown -> 1
                        Key.Enter, Key.NumPadEnter, Key.Spacebar -> 0
                        else -> return@onKeyEvent false
                    }
                    if (event.type == KeyEventType.KeyUp) {
                        if (step == 0) pick(DialModes[preview])
                        else preview = (preview + step).coerceIn(DialModes.indices)
                    }
                    true
                }
                .focusable()
                .verticalScroll(rememberScrollState())
                .padding(start = 20.dp, end = 20.dp, bottom = 20.dp),
        ) {
            DialModes.forEachIndexed { index, mode ->
                val description = when (mode) {
                    RoutingMode.GLOBAL -> "应用分流暂停，流量统一走默认出口"
                    RoutingMode.RULE -> "应用与域名规则优先，其余流量走默认出口"
                    RoutingMode.DIRECT -> "不使用任何代理节点"
                }
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp))
                        .background(if (index == preview) scheme.primaryContainer.copy(alpha = 0.55f) else Color.Transparent)
                        .selectable(mode == selected, role = Role.RadioButton, onClick = { pick(mode) })
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(ModeIcons.getValue(mode), null, Modifier.size(22.dp))
                    Column(Modifier.weight(1f)) {
                        Text(mode.label, style = MaterialTheme.typography.titleMedium)
                        Text(description, style = MaterialTheme.typography.bodySmall, color = scheme.onSurfaceVariant)
                    }
                    if (mode == selected) Icon(Icons.Rounded.Check, null, tint = scheme.primary)
                }
            }
        }
    }
}
