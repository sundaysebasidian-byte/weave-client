package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForward
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One measured part of a whole. `valueText` is shown verbatim beside the translated label. */
@Immutable
internal data class WeaveShare(
    val label: String,
    val value: Long,
    val valueText: String,
    val color: Color,
    val translateLabel: Boolean = true,
)

/**
 * A stacked proportion bar with its legend. The bar is decorative to TalkBack; every share is
 * also written out as label and value in the legend, so nothing is conveyed by color alone.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WeaveShareBar(
    shares: List<WeaveShare>,
    modifier: Modifier = Modifier,
    height: Dp = 8.dp,
) {
    val visible = shares.filter { it.value > 0L }
    if (visible.isEmpty()) return
    val total = visible.fold(0.0) { sum, share -> sum + share.value.toDouble() }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(height)
                .clip(RoundedCornerShape(height / 2)),
        ) {
            val gap = if (visible.size > 1) 2.dp.toPx() else 0f
            val usable = (size.width - gap * (visible.size - 1)).coerceAtLeast(0f)
            var start = 0f
            visible.forEachIndexed { index, share ->
                val width = if (index == visible.lastIndex) {
                    (size.width - start).coerceAtLeast(0f)
                } else {
                    (usable * (share.value / total)).toFloat()
                }
                val left = if (rtl) size.width - start - width else start
                drawRect(color = share.color, topLeft = Offset(left, 0f), size = Size(width, size.height))
                start += width + gap
            }
        }
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            visible.forEach { share ->
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {},
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(share.color))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        share.label,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        translate = share.translateLabel,
                        modifier = Modifier.widthIn(max = 160.dp),
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        share.valueText,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumbers),
                        translate = false,
                    )
                }
            }
        }
    }
}

/** A ranked value: `label` is user data (an app or node name) and is never translated. */
@Immutable
internal data class WeaveRank(val key: String, val label: String, val value: Long, val valueText: String)

/** Top values as labelled bars scaled to the largest value in the same list. */
@Composable
internal fun WeaveRankBars(
    ranks: List<WeaveRank>,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    if (ranks.isEmpty()) return
    val max = ranks.maxOf { it.value }.coerceAtLeast(1L).toDouble()
    Column(modifier = modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        ranks.forEach { rank ->
            Column(
                modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        rank.label,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        translate = false,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        rank.valueText,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumbers),
                        translate = false,
                    )
                }
                WeaveMeterBar(
                    fraction = (rank.value / max).toFloat(),
                    color = color,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

/** A static ring for a fraction the caller computed; [content] carries the exact number. */
@Composable
internal fun WeaveRing(
    fraction: Float,
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    stroke: Dp = 6.dp,
    color: Color = MaterialTheme.colorScheme.primary,
    trackColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    content: @Composable BoxScope.() -> Unit,
) {
    val clamped = fraction.coerceIn(0f, 1f)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Box(modifier = modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(size)) {
            val width = stroke.toPx()
            val inset = width / 2f
            val arcSize = Size(this.size.width - width, this.size.height - width)
            val style = Stroke(width = width, cap = StrokeCap.Round)
            drawArc(trackColor, 0f, 360f, false, Offset(inset, inset), arcSize, style = style)
            if (clamped > 0f) {
                val sweep = 360f * clamped
                drawArc(color, -90f, if (rtl) -sweep else sweep, false, Offset(inset, inset), arcSize, style = style)
            }
        }
        content()
    }
}

/**
 * An area sparkline over measured samples, oldest first. Nothing is drawn until two samples exist,
 * so a fresh screen never shows an invented trend.
 */
@Composable
internal fun WeaveAreaSparkline(
    samples: List<Long>,
    modifier: Modifier = Modifier,
    color: Color = MaterialTheme.colorScheme.primary,
) {
    if (samples.size < 2) return
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val strokeWidth = with(LocalDensity.current) { 1.6.dp.toPx() }
    val fillBrush = remember(color) { Brush.verticalGradient(listOf(color.copy(alpha = 0.26f), color.copy(alpha = 0f))) }
    val stroke = remember(strokeWidth) { Stroke(width = strokeWidth, cap = StrokeCap.Round) }
    Spacer(
        modifier.drawWithCache {
            val line = Path()
            val fill = Path()
            val width = size.width
            val height = size.height
            fun mirror(x: Float): Float = if (rtl) width - x else x
            writeSparklineGeometry(
                samples = samples,
                width = width,
                height = height,
                moveTo = { x, y ->
                    val mx = mirror(x)
                    line.moveTo(mx, y)
                    fill.moveTo(mx, y)
                },
                cubicTo = { x1, y1, x2, y2, x3, y3 ->
                    val mx1 = mirror(x1)
                    val mx2 = mirror(x2)
                    val mx3 = mirror(x3)
                    line.cubicTo(mx1, y1, mx2, y2, mx3, y3)
                    fill.cubicTo(mx1, y1, mx2, y2, mx3, y3)
                },
                finish = { firstX, lastX ->
                    fill.lineTo(mirror(lastX), height)
                    fill.lineTo(mirror(firstX), height)
                    fill.close()
                },
            )
            onDrawBehind {
                drawPath(fill, fillBrush)
                drawPath(line, color, style = stroke)
            }
        },
    )
}

/**
 * A relay path drawn as node chips joined by arrows. Node names are user data; the optional
 * [leadingLabel] is product copy and goes through translation.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WeaveHopChain(
    hops: List<String>,
    modifier: Modifier = Modifier,
    leadingLabel: String? = null,
    color: Color = MaterialTheme.colorScheme.secondary,
) {
    if (hops.isEmpty()) return
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        if (leadingLabel != null) {
            WeaveStateTag(leadingLabel, color, modifier = Modifier.align(Alignment.CenterVertically).padding(end = 2.dp))
        }
        hops.forEachIndexed { index, hop ->
            if (index > 0) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowForward,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(14.dp).align(Alignment.CenterVertically),
                )
            }
            Surface(
                color = color.copy(alpha = if (index == 0) 0.16f else 0.08f),
                shape = RoundedCornerShape(8.dp),
                modifier = Modifier.align(Alignment.CenterVertically),
            ) {
                Text(
                    hop,
                    color = if (index == 0) color else MaterialTheme.colorScheme.onSurface,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = if (index == 0) FontWeight.SemiBold else FontWeight.Normal,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    translate = false,
                    modifier = Modifier.widthIn(max = 168.dp).padding(horizontal = 8.dp, vertical = 3.dp),
                )
            }
        }
    }
}

/** Filled segments out of [max]; decorative, the caller states the rule in text. */
@Composable
internal fun WeaveSegmentMeter(
    filled: Int,
    max: Int,
    color: Color,
    modifier: Modifier = Modifier,
    trackColor: Color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    height: Dp = 4.dp,
) {
    if (max <= 0) return
    val count = filled.coerceIn(0, max)
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.fillMaxWidth().height(height)) {
        val gap = 4.dp.toPx()
        val segment = (size.width - gap * (max - 1)) / max
        val radius = CornerRadius(size.height / 2f, size.height / 2f)
        for (index in 0 until max) {
            val x = index * (segment + gap)
            drawRoundRect(
                color = if (index < count) color else trackColor,
                topLeft = Offset(if (rtl) size.width - x - segment else x, 0f),
                size = Size(segment, size.height),
                cornerRadius = radius,
            )
        }
    }
}

/** An icon beside an already-localized count phrase from the app catalog. */
@Immutable
internal data class WeaveIconFact(val icon: ImageVector, val text: String, val emphasized: Boolean = true)

/** Facts as icon tiles, two per row (one at very large font scales). */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun WeaveIconFactGrid(facts: List<WeaveIconFact>, modifier: Modifier = Modifier) {
    if (facts.isEmpty()) return
    val columns = if (LocalDensity.current.fontScale >= 1.5f) 1 else 2
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        maxItemsInEachRow = columns,
    ) {
        facts.forEach { fact ->
            Surface(
                modifier = Modifier.weight(1f),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f),
                shape = RoundedCornerShape(WeaveUiTokens.radiusSmall),
            ) {
                Row(
                    modifier = Modifier.semantics(mergeDescendants = true) {}.padding(horizontal = 10.dp, vertical = 9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        fact.icon,
                        contentDescription = null,
                        tint = if (fact.emphasized) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        fact.text,
                        color = if (fact.emphasized) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        translate = false,
                    )
                }
            }
        }
    }
}
