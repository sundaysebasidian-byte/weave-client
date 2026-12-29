package io.weave.client.ui

import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.graphics.lerp
import io.weave.client.ui.theme.WeaveSectionTitle

/*
 * Shared building blocks for the secondary pages (pickers, tool screens, choice and information
 * dialogs). They keep one selected treatment, one section rhythm and one way of presenting
 * empty/loading/error states, so each feature screen can stay small and keep its own callbacks.
 *
 * The data marks here (meter bars and sample meters) only ever draw values the caller already
 * shows as text; they are static Canvas draws that recompose with their inputs and never animate.
 */

/** Row radius shared by choice rows, node rows and picker targets. */
internal val WeaveRowShape = RoundedCornerShape(WeaveUiTokens.radiusMedium)

/** The one colour of anything chosen: the pale primary under the current tab of the dock. */
@Composable
internal fun weaveSelectedColor(): Color =
    if (isGraphite()) Graphite.raised else MaterialTheme.colorScheme.primaryContainer

@Composable
internal fun weaveOnSelectedColor(): Color =
    if (isGraphite()) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onPrimaryContainer

/** The track of every segmented control, and the key that slides in it. */
@Composable
internal fun weaveSegmentTrack(): Color = MaterialTheme.colorScheme.surfaceVariant

@Composable
internal fun weaveSegmentKey(): Color = with(MaterialTheme.colorScheme) {
    if (isGraphite()) lerp(surfaceVariant, Color.White, 0.11f) else surface
}

/**
 * The single "this is the current choice" treatment: a faint primary wash that fades in and out.
 * It is always paired with a choice mark or selected semantics so the state is not carried by
 * color alone.
 */
@Composable
internal fun Modifier.weaveSelectionSurface(selected: Boolean, shape: Shape = WeaveRowShape): Modifier {
    val tone = weaveSelectedColor()
    val wash by androidx.compose.animation.animateColorAsState(
        if (selected) tone else tone.copy(alpha = 0f),
        WeaveMotion.quick(),
        label = "selection-wash",
    )
    return this
        .clip(shape)
        .background(wash)
}

/** A round choice mark: an empty ring that fills and shows a check when chosen. */
@Composable
internal fun WeaveChoiceMark(selected: Boolean, enabled: Boolean = true, selectedDescription: String = "已选择") {
    val scheme = MaterialTheme.colorScheme
    val progress by androidx.compose.animation.core.animateFloatAsState(
        if (selected) 1f else 0f,
        androidx.compose.animation.core.spring(dampingRatio = 0.72f, stiffness = 620f),
        label = "choice-mark",
    )
    val tint = if (enabled) scheme.primary else scheme.onSurface.copy(alpha = 0.38f)
    val ring = if (enabled) scheme.outline.copy(alpha = 0.55f) else scheme.onSurface.copy(alpha = 0.2f)
    val description = if (selected) localizedContentDescription(selectedDescription) else null
    Box(
        modifier = Modifier
            .size(22.dp)
            .then(if (description != null) Modifier.semantics { contentDescription = description } else Modifier),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(22.dp)) {
            val radius = size.minDimension / 2f
            val stroke = 1.5.dp.toPx()
            drawCircle(ring.copy(alpha = ring.alpha * (1f - progress)), radius - stroke / 2f, style = androidx.compose.ui.graphics.drawscope.Stroke(stroke))
            if (progress > 0f) drawCircle(tint, radius * progress.coerceAtMost(1.08f))
        }
        Icon(
            Icons.Rounded.Check,
            contentDescription = null,
            tint = scheme.onPrimary,
            modifier = Modifier
                .size(14.dp)
                .graphicsLayer {
                    alpha = progress.coerceIn(0f, 1f)
                    scaleX = 0.6f + 0.4f * progress
                    scaleY = 0.6f + 0.4f * progress
                },
        )
    }
}

/**
 * A selectable option with optional leading icon, supporting copy and trailing slot. Long titles
 * and supporting copy wrap inside the weighted column; only fixed-size icons sit beside it, so a
 * narrow width or a large font can never squeeze text into one glyph per line.
 */
@Composable
internal fun WeaveChoiceRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    translateTitle: Boolean = true,
    translateSupporting: Boolean = true,
    role: Role = Role.RadioButton,
    selectedDescription: String = "已选择",
    /** On a page every option is a card of its own; in a sheet the sheet is the card. */
    card: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    val disabled = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val haptics = LocalHapticFeedback.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(if (card) Modifier.weaveCard(selected) else Modifier.weaveSelectionSurface(selected))
            .heightIn(min = if (card) WeaveUiTokens.rowMinHeight else 52.dp)
            .selectable(selected = selected, enabled = enabled, role = role, onClick = {
                haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                onClick()
            })
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(
                icon,
                contentDescription = null,
                tint = when {
                    !enabled -> disabled
                    selected -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
                modifier = Modifier.size(WeaveUiTokens.iconSize),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(
                title,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) MaterialTheme.colorScheme.onSurface else disabled,
                translate = translateTitle,
            )
            if (!supporting.isNullOrBlank()) {
                Text(
                    supporting,
                    color = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else disabled,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    translate = translateSupporting,
                )
            }
        }
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
        Spacer(Modifier.width(12.dp))
        WeaveChoiceMark(selected = selected, enabled = enabled, selectedDescription = selectedDescription)
    }
}

/** The leading glyph of a row: a plain line icon. Only a thing with a face of its own (an app, a node) gets a disc. */
@Composable
internal fun WeaveRowIcon(icon: ImageVector, tint: Color = MaterialTheme.colorScheme.onSurfaceVariant) {
    Box(Modifier.size(WeaveUiTokens.rowIconBox), contentAlignment = Alignment.Center) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
    }
}

/**
 * A navigation-style action row: icon, title, optional supporting copy and a chevron. Used for
 * short action menus where every entry opens a real feature; disabled rows keep their explanation.
 */
@Composable
internal fun WeaveActionRow(
    icon: ImageVector?,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
    translateTitle: Boolean = true,
    translateSupporting: Boolean = true,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val disabled = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .clip(WeaveRowShape)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            WeaveRowIcon(icon, if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else disabled)
            Spacer(Modifier.width(WeaveUiTokens.rowIconGap))
        }
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = if (enabled) MaterialTheme.colorScheme.onSurface else disabled, translate = translateTitle)
            if (!supporting.isNullOrBlank()) {
                Text(
                    supporting,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    translate = translateSupporting,
                )
            }
        }
        Icon(
            Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else disabled,
            modifier = Modifier.size(WeaveUiTokens.iconSize)
                .graphicsLayer { scaleX = if (isRtl) -1f else 1f },
        )
    }
}

/**
 * Two or three mutually exclusive modes (for example export / import). Every segment is at least
 * 48dp tall; long translations wrap to two centred lines and all segments share the row height.
 */
@Composable
internal fun WeaveSegmentedTabs(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    testTags: List<String> = emptyList(),
) {
    val track = RoundedCornerShape(WeaveUiTokens.radiusMedium)
    val segment = RoundedCornerShape(WeaveUiTokens.radiusSmall)
    val haptics = LocalHapticFeedback.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // One key slides between the segments, so the eye follows the change instead of finding it.
    val position by androidx.compose.animation.core.animateFloatAsState(
        selectedIndex.coerceIn(0, (options.size - 1).coerceAtLeast(0)).toFloat(), WeaveSprings.fastSpatial(), label = "segment",
    )
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .clip(track)
            .background(weaveSegmentTrack())
            .padding(3.dp),
    ) {
    Row(Modifier.matchParentSize(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        Box(
            Modifier.weight(1f).fillMaxHeight()
                .graphicsLayer { translationX = (size.width + 3.dp.toPx()) * position * if (rtl) -1f else 1f }
                .clip(segment)
                .background(weaveSegmentKey()),
        )
        repeat(options.size - 1) { Spacer(Modifier.weight(1f)) }
    }
    Row(Modifier.fillMaxWidth().fillMaxHeight().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .heightIn(min = WeaveUiTokens.minTouchTarget)
                    .clip(segment)
                    .selectable(selected = selected, enabled = enabled, role = Role.Tab, onClick = {
                        if (!selected) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        onSelect(index)
                    })
                    .then(testTags.getOrNull(index)?.let { Modifier.testTag(it) } ?: Modifier)
                    .padding(horizontal = 8.dp, vertical = 8.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    label,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    }
}

/**
 * A titled glass section for tool screens and dense dialogs. The header column is weighted; the
 * optional trailing slot is meant for compact badges, not for long buttons.
 */
@Composable
internal fun WeaveToolSection(
    modifier: Modifier = Modifier,
    title: String? = null,
    supporting: String? = null,
    icon: ImageVector? = null,
    translateTitle: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    content: @Composable ColumnScope.() -> Unit,
) {
    LiquidGlassPanel(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(WeaveUiTokens.compactPanelRadius),
        elevation = 0.dp,
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (title != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (icon != null) {
                        Icon(
                            icon,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(Modifier.width(8.dp))
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            title,
                            style = WeaveSectionTitle,
                            translate = translateTitle,
                            modifier = Modifier.semantics { heading() },
                        )
                        if (!supporting.isNullOrBlank()) {
                            Text(
                                supporting,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                            )
                        }
                    }
                    if (trailing != null) {
                        Spacer(Modifier.width(8.dp))
                        trailing()
                    }
                }
            }
            content()
        }
    }
}

/**
 * Empty, loading and error states for secondary pages. Loading and error states are announced
 * politely by TalkBack. The spinner only exists while real work is running.
 */
@Composable
internal fun WeaveStateBlock(
    title: String,
    modifier: Modifier = Modifier,
    message: String? = null,
    icon: ImageVector = WeaveIcons.Info,
    tone: WeaveStatusTone = WeaveStatusTone.NEUTRAL,
    loading: Boolean = false,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    translate: Boolean = true,
    singleStroke: Boolean = false,
) {
    val announce = loading || tone == WeaveStatusTone.CRITICAL || tone == WeaveStatusTone.CAUTION
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = 24.dp, horizontal = 12.dp)
            .then(if (announce) Modifier.semantics { liveRegion = LiveRegionMode.Polite } else Modifier),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (loading) {
            WeaveBusy(
                modifier = Modifier.size(24.dp),
                color = weaveToneColor(WeaveStatusTone.PROGRESS),
            )
        } else if (singleStroke) {
            ToolMotifPicture(ToolMotif.LOOP, if (translate) rememberAppOwnedCopy()(title) else title)
        } else {
            StrandPicture(icon, if (tone == WeaveStatusTone.NEUTRAL) MaterialTheme.colorScheme.primary else weaveToneColor(tone))
        }
        Text(
            title,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            translate = translate,
        )
        if (!message.isNullOrBlank()) {
            Text(
                message,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                textAlign = TextAlign.Center,
                translate = translate,
            )
        }
        if (actionLabel != null && onAction != null) {
            Button(onClick = onAction, modifier = Modifier.padding(top = 6.dp).heightIn(min = WeaveUiTokens.actionHeight)) { Text(actionLabel) }
        }
    }
}

/** One strand running through the subject's icon: the small drawing shared by every empty page. */
@Composable
private fun StrandPicture(icon: ImageVector, ink: Color) {
    Box(Modifier.size(width = 148.dp, height = 58.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val middle = size.height / 2f
            val radius = 24.dp.toPx()
            val swing = 11.dp.toPx()
            val center = size.width / 2f
            fun strand(from: Float, to: Float, up: Float) = Path().apply {
                moveTo(from, middle)
                cubicTo(from + (to - from) * 0.35f, middle - up, from + (to - from) * 0.65f, middle + up, to, middle)
            }
            val pen = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
            val fade = androidx.compose.ui.graphics.Brush.horizontalGradient(
                0f to ink.copy(alpha = 0f), 0.34f to ink.copy(alpha = 0.6f), 0.66f to ink.copy(alpha = 0.6f), 1f to ink.copy(alpha = 0f),
            )
            drawPath(strand(0f, center - radius, swing), fade, style = pen)
            drawPath(strand(center + radius, size.width, swing), fade, style = pen)
            drawCircle(ink.copy(alpha = 0.6f), radius, style = pen)
        }
        Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(22.dp))
    }
}

/** A short state in its tone's own container: the one shape of every tag in a list. */
@Composable
internal fun WeaveToneTag(
    label: String,
    tone: WeaveStatusTone,
    modifier: Modifier = Modifier,
    translate: Boolean = false,
    icon: ImageVector? = null,
    textModifier: Modifier = Modifier,
) {
    val ink = weaveToneColor(tone)
    Row(
        modifier.clip(CircleShape).background(weaveToneContainer(tone)).padding(horizontal = 9.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (icon != null) Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(12.dp))
        Text(label, color = ink, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.SemiBold,
            maxLines = 1, translate = translate, modifier = textModifier)
    }
}

/** A short state label tinted with its evidence color (for example 已确认 / 注意 / 未知). */
@Composable
internal fun WeaveStateTag(
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
    translate: Boolean = true,
) {
    Surface(
        modifier = modifier,
        color = color.copy(alpha = 0.12f),
        shape = CircleShape,
    ) {
        Text(
            label,
            color = color,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Medium,
            translate = translate,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
        )
    }
}

/**
 * One piece of evidence: state icon, title with its state tag, then detail. The title and tag
 * share a FlowRow so the tag moves to the next line instead of compressing a long title.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WeaveEvidenceRow(
    icon: ImageVector,
    color: Color,
    stateLabel: String,
    title: String,
    detail: String?,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = null, tint = color, modifier = Modifier.padding(top = 1.dp).size(20.dp))
        Spacer(Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    title,
                    fontWeight = FontWeight.Medium,
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                    modifier = Modifier.align(Alignment.CenterVertically),
                )
                WeaveStateTag(stateLabel, color, modifier = Modifier.align(Alignment.CenterVertically))
            }
            if (!detail.isNullOrBlank()) {
                Text(
                    detail,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                )
            }
        }
    }
}

/** A name and its value at the two ends of a line; a pair too long for one breaks into two. */
@Composable
internal fun WeaveFact(label: String, value: String, color: Color = MaterialTheme.colorScheme.onSurface) {
    FlowRow(
        Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, horizontalArrangement = Arrangement.SpaceBetween,
        itemVerticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp, lineHeight = 20.sp, translate = false,
            modifier = Modifier.padding(end = 12.dp))
        Text(value, color = color, fontWeight = FontWeight.Medium, fontSize = 14.sp, lineHeight = 20.sp, translate = false,
            style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers).copy(textDirection = readingDirection(value)))
    }
}

/** One way onward from a page, as a card of its own. */
@Composable
internal fun WeaveLinkCard(
    title: String, onClick: () -> Unit, modifier: Modifier = Modifier, icon: ImageVector? = null, enabled: Boolean = true,
) {
    val ink = if (enabled) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val quiet = if (enabled) MaterialTheme.colorScheme.onSurfaceVariant else ink
    LiquidGlassPanel(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .heightIn(min = WeaveUiTokens.rowMinHeight).padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                WeaveRowIcon(icon, quiet)
                Spacer(Modifier.width(WeaveUiTokens.rowIconGap))
            }
            Text(title, Modifier.weight(1f), color = ink, fontSize = 15.sp, fontWeight = FontWeight.Medium, translate = false)
            Spacer(Modifier.width(8.dp))
            Icon(Icons.Rounded.ChevronRight, contentDescription = null, tint = quiet, modifier = Modifier.size(WeaveUiTokens.iconSize).mirrorInRtl())
        }
    }
}

/** A real, already-measured value with its label. `value` is shown verbatim. */
@Immutable
internal data class WeaveMetric(
    val label: String,
    val value: String,
    val tone: WeaveStatusTone = WeaveStatusTone.NEUTRAL,
)

/**
 * Compact numeric tiles. Columns drop automatically for large system fonts so values keep a full
 * line; labels may wrap, values use tabular figures and never change between frames on their own.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WeaveMetricGrid(
    metrics: List<WeaveMetric>,
    modifier: Modifier = Modifier,
    columns: Int = 3,
) {
    if (metrics.isEmpty()) return
    val fontScale = LocalDensity.current.fontScale
    val effectiveColumns = when {
        fontScale >= 1.7f -> 1
        fontScale >= 1.3f -> minOf(columns, 2)
        else -> columns
    }.coerceIn(1, metrics.size)
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = effectiveColumns,
    ) {
        metrics.forEach { metric ->
            WeaveMetricTile(metric, Modifier.weight(1f).fillMaxRowHeight())
        }
    }
}

@Composable
private fun WeaveMetricTile(metric: WeaveMetric, modifier: Modifier) {
    Surface(
        modifier = modifier,
        color = if (metric.tone == WeaveStatusTone.NEUTRAL) {
            MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f)
        } else {
            weaveToneContainer(metric.tone)
        },
        shape = RoundedCornerShape(WeaveUiTokens.radiusSmall),
    ) {
        Column(
            modifier = Modifier
                .semantics(mergeDescendants = true) {}
                .padding(horizontal = 11.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                metric.label,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (metric.tone != WeaveStatusTone.NEUTRAL) {
                    Box(
                        Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(weaveToneColor(metric.tone)),
                    )
                    Spacer(Modifier.width(6.dp))
                }
                Text(
                    metric.value,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    style = MaterialTheme.typography.bodyLarge.merge(TabularNumbers)
                        .copy(textDirection = readingDirection(metric.value)),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    translate = false,
                )
            }
        }
    }
}

/**
 * A thin static bar for a fraction the caller computed from real data (a 0–100 score, a value
 * relative to the largest measured value in the same list). Decorative to TalkBack: the exact
 * number is always rendered as text next to it.
 */
@Composable
internal fun WeaveMeterBar(
    fraction: Float,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    height: Dp = 4.dp,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    Canvas(modifier = modifier.height(height)) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(color = trackColor, cornerRadius = radius)
        if (clamped > 0f) {
            drawRoundRect(
                color = color,
                size = Size(maxOf(size.width * clamped, size.height), size.height),
                cornerRadius = radius,
            )
        }
    }
}

/**
 * Successful vs attempted probe rounds as small segments. It is a count gauge, not a timeline:
 * the core does not report which rounds failed, so successes are always drawn first. Above ten
 * rounds the segments merge into one proportional bar.
 */
@Composable
internal fun WeaveSampleMeter(
    successes: Int,
    attempts: Int,
    modifier: Modifier = Modifier,
    color: Color = weaveToneColor(WeaveStatusTone.POSITIVE),
    failureColor: Color = weaveToneColor(WeaveStatusTone.CRITICAL),
) {
    if (attempts <= 0) return
    val valid = successes.coerceIn(0, attempts)
    Canvas(modifier = modifier.size(width = 26.dp, height = 6.dp)) {
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        if (attempts > 10) {
            drawRoundRect(color = failureColor.copy(alpha = 0.32f), cornerRadius = radius)
            val width = size.width * valid / attempts
            if (width > 0f) drawRoundRect(color = color, size = Size(maxOf(width, size.height), size.height), cornerRadius = radius)
            return@Canvas
        }
        val gap = 1.5.dp.toPx()
        val segment = (size.width - gap * (attempts - 1)) / attempts
        for (index in 0 until attempts) {
            drawRoundRect(
                color = if (index < valid) color else failureColor.copy(alpha = 0.32f),
                topLeft = Offset(index * (segment + gap), 0f),
                size = Size(segment, size.height),
                cornerRadius = radius,
            )
        }
    }
}

/** A compact count, e.g. how many subscriptions are selected. */
@Composable
internal fun WeaveCountBadge(
    text: String,
    modifier: Modifier = Modifier,
    active: Boolean = true,
    translate: Boolean = true,
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = if (active) weaveToneContainer(WeaveStatusTone.PROGRESS) else weaveToneContainer(WeaveStatusTone.NEUTRAL),
    ) {
        Text(
            text,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium.merge(TabularNumbers),
            translate = translate,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
        )
    }
}

/** The rounded chevron has no auto-mirrored variant in the bundled icon set. */
@Composable
internal fun Modifier.mirrorInRtl(): Modifier =
    if (LocalLayoutDirection.current == LayoutDirection.Rtl) graphicsLayer { scaleX = -1f } else this
