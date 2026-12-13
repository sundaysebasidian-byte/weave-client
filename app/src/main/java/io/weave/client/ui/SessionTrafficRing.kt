package io.weave.client.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.selectable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material3.Icon
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text as MaterialText
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.domain.SessionTraffic
import io.weave.client.domain.TrafficFormat
import java.text.DecimalFormatSymbols
import java.text.NumberFormat
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** Preserve the existing headline size. Longer translations use the header action instead. */
@Composable
internal fun trafficRingDiameter(width: Dp): Dp {
    val density = LocalDensity.current
    if (density.fontScale > 1.25f) return 0.dp
    val measure = rememberTextMeasurer()
    val copy = rememberAppOwnedCopy()
    val headline = MaterialTheme.typography.displayMedium.copy(fontWeight = FontWeight.Medium)
    val detail = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Medium)
    val needed = remember(measure, density, copy, headline, detail) {
        val titleWidth = measure.measure(copy(HeroHeadline.CONNECTED.source), headline, softWrap = false).size.width
        val widestStatus = listOf(
            HeroDetail.REACHABILITY_UNCHECKED, HeroDetail.EXIT_VERIFIED,
            HeroDetail.WAITING_NETWORK, HeroDetail.RECOVERING,
        ).maxOf { measure.measure(copy(it.source), detail, softWrap = false).size.width }
        with(density) { maxOf(titleWidth.toDp(), widestStatus.toDp() + 26.dp) }
    }
    val available = width - 60.dp - needed
    return if (available >= 92.dp) minOf(112.dp, available) else 0.dp
}

@Composable
private fun trafficReading(bytes: Long): String {
    val tag = LocalReleasedAppCopy.current?.renderer?.languageTag
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val symbols = remember(tag) { tag?.let { DecimalFormatSymbols.getInstance(Locale.forLanguageTag(it)) } }
    return remember(bytes, symbols, rtl) {
        ReleaseMeasurementText.reading(TrafficFormat.bytes(bytes), symbols, rtl)
    }
}

@Composable
internal fun TrafficButton(traffic: SessionTraffic, diameter: Dp, modifier: Modifier = Modifier) {
    var expanded by rememberSaveable { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val total = trafficReading(traffic.totalBytes)
    val label = rememberAppOwnedCopy()("本次总流量")
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.4f
    val download = if (dark) Color(0xFF80E6CF) else Color(0xFF15736F)
    val upload = if (dark) Color(0xFFD0B5FF) else Color(0xFF7258A6)
    Box(
        modifier.size(diameter).testTag("home-session-total")
            .pressScale(interaction, 0.94f)
            .clip(CircleShape)
            .semantics { contentDescription = "$label $total" }
            .clickable(interaction, WeaveIndication, role = Role.Button) { expanded = true },
    ) {
        Box(Modifier.clearAndSetSemantics {}) {
            TrafficRing(traffic.downloadShare, total, diameter, download, upload, dark)
        }
    }
    if (expanded) {
        val close = { expanded = false }
        val share = traffic.downloadShare
        var focus by remember(share == null) { mutableStateOf<Direction?>(null) }
        val toggle: (Direction) -> Unit = { focus = if (focus == it) null else it }
        WeaveDialog(
            onDismissRequest = close,
            confirmButton = { TextButton(onClick = close) { Text("关闭") } },
            text = {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).testTag("session-breakdown"),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    MaterialText(
                        label, color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.titleLarge, fontFamily = FontFamily.Serif,
                    )
                    Spacer(Modifier.height(16.dp))
                    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                        TrafficRing(share, total, minOf(maxWidth, 206.dp), download, upload, dark, focus)
                    }
                    Spacer(Modifier.height(20.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        DirectionAmount(
                            Direction.DOWN, traffic.downloadedBytes, download, focus, toggle,
                            Modifier.weight(1f), enabled = share != null,
                        )
                        DirectionAmount(
                            Direction.UP, traffic.uploadedBytes, upload, focus, toggle,
                            Modifier.weight(1f), enabled = share != null,
                        )
                    }
                }
            },
        )
    }
}

private enum class Direction(val label: String) { DOWN("下载"), UP("上传") }

@Composable
private fun DirectionAmount(
    direction: Direction,
    bytes: Long,
    ink: Color,
    focus: Direction?,
    onSelect: (Direction) -> Unit,
    modifier: Modifier,
    enabled: Boolean,
) {
    val selected = direction == focus
    Column(
        modifier.heightIn(min = WeaveUiTokens.minTouchTarget).clip(RoundedCornerShape(16.dp))
            .background(ink.copy(alpha = if (selected) 0.13f else 0.055f))
            .selectable(selected, enabled = enabled, role = Role.Button) { onSelect(direction) }
            .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Box(Modifier.size(8.dp).background(ink, CircleShape))
            Text(direction.label, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Spacer(Modifier.height(4.dp))
        MaterialText(
            trafficReading(bytes), style = MaterialTheme.typography.titleMedium.merge(TabularNumbers),
            color = MaterialTheme.colorScheme.onSurface, textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun TrafficRing(
    share: Float?,
    total: String,
    diameter: Dp,
    download: Color,
    upload: Color,
    dark: Boolean,
    focus: Direction? = null,
) {
    val empty = share == null
    val progress = key(empty) {
        animateFloatAsState(share ?: 0f, tween(480), label = "download-share")
    }
    val downAlpha = animateFloatAsState(if (focus == Direction.UP) 0.16f else 1f, label = "down-emphasis")
    val upAlpha = animateFloatAsState(if (focus == Direction.DOWN) 0.16f else 1f, label = "up-emphasis")
    val ink = MaterialTheme.colorScheme.onSurface
    val tag = LocalReleasedAppCopy.current?.renderer?.languageTag ?: LocalWeaveLanguage.current.localeTag
    val percent = if (focus != null && share != null) {
        val formatter = remember(tag) { NumberFormat.getPercentInstance(Locale.forLanguageTag(tag)) }
        formatter.format(if (focus == Direction.DOWN) share.toDouble() else 1.0 - share)
    } else null
    val parts = remember(total) { total.trim('\u2066', '\u2069').replace('\u00a0', ' ') }
    val number = percent ?: parts.substringBeforeLast(' ')
    val unit = when (focus) {
        Direction.DOWN -> "↓"
        Direction.UP -> "↑"
        null -> parts.substringAfterLast(' ')
    }
    Box(
        Modifier.size(diameter).drawWithCache {
            val radius = size.minDimension * 0.5f
            val center = Offset(size.width / 2, size.height / 2)
            val threads = wovenContours(radius, center)
            val line = Stroke(width = radius * 0.009f)
            val gleam = Brush.radialGradient(
                0f to Color.White.copy(alpha = if (dark) 0.18f else 0.95f),
                0.60f to download.copy(alpha = 0.055f), 1f to Color.Transparent,
                center = center + Offset(-0.15f, -0.17f) * radius, radius = radius * 0.76f,
            )
            val sea = Brush.sweepGradient(listOf(download, Color(0xFF69CEBF), Color(0xFF558AB7), download), center)
            val iris = Brush.sweepGradient(listOf(upload, Color(0xFFE6A6B5), Color(0xFF9795E0), upload), center)
            val sector = Path()
            val bounds = Rect(center, radius * 1.5f)
            val rim = radius * 0.624f
            val stroke = Stroke(radius * 0.024f)
            onDrawBehind {
                drawCircle(gleam)
                val fraction = progress.value
                val sweep = fraction * 360f
                rotate(-90f) {
                    if (empty) {
                        drawPath(threads, ink.copy(alpha = 0.26f), style = line)
                        drawCircle(ink.copy(alpha = 0.14f), rim, style = stroke)
                    } else {
                        val downOpacity = downAlpha.value
                        val upOpacity = upAlpha.value
                        if (fraction > 0f && fraction < 1f) {
                            sector.rewind()
                            sector.moveTo(center.x, center.y)
                            sector.arcTo(bounds, 0f, sweep, false)
                            sector.close()
                            clipPath(sector) { drawPath(threads, sea, downOpacity, style = line) }
                            clipPath(sector, ClipOp.Difference) { drawPath(threads, iris, upOpacity, style = line) }
                        } else if (fraction == 1f) {
                            drawPath(threads, sea, downOpacity, style = line)
                        } else {
                            drawPath(threads, iris, upOpacity, style = line)
                        }
                        val corner = center - Offset(rim, rim)
                        val arcSize = Size(2 * rim, 2 * rim)
                        drawArc(download, 0f, sweep, false, corner, arcSize, alpha = downOpacity, style = stroke)
                        drawArc(upload, sweep, 360f - sweep, false, corner, arcSize, alpha = upOpacity, style = stroke)
                        val angle = fraction * 2 * PI
                        val pearl = center + Offset(cos(angle).toFloat(), sin(angle).toFloat()) * rim
                        drawCircle(download.copy(alpha = 0.22f), radius * 0.102f, pearl)
                        drawCircle(Color.White, radius * 0.051f, pearl)
                    }
                }
            }
        },
        contentAlignment = Alignment.Center,
    ) {
        if (diameter < 88.dp) {
            Icon(Icons.Rounded.SwapVert, contentDescription = null, modifier = Modifier.size(18.dp))
        } else {
            val density = LocalDensity.current
            val description = if (focus == null) total else rememberAppOwnedCopy()(focus.label) + " " + percent
            Column(
                Modifier.fillMaxWidth(0.6f).clearAndSetSemantics { contentDescription = description },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                MaterialText(
                    number, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    style = TabularNumbers, fontFamily = FontFamily.Serif,
                    color = when (focus) {
                        Direction.DOWN -> download
                        Direction.UP -> upload
                        null -> ink
                    },
                    fontSize = with(density) { (diameter * if (number.length > 5) 0.15f else 0.19f).toSp() },
                    lineHeight = with(density) { (diameter * 0.222f).toSp() },
                    fontWeight = FontWeight.Medium, maxLines = 1,
                )
                MaterialText(
                    unit, modifier = Modifier.fillMaxWidth(), textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = with(density) { (diameter * 0.105f).toSp() },
                    lineHeight = with(density) { (diameter * 0.133f).toSp() },
                    fontWeight = FontWeight.Medium, letterSpacing = 1.sp,
                )
            }
        }
    }
}

/** Phase-shifted loops meet at varying angles, like strands twisted around a circular loom. */
private fun wovenContours(radius: Float, center: Offset): Path = Path().apply {
    for (thread in 0..19) {
        val phase = (thread / 19.0 - 0.5) * PI
        for (point in 0..144) {
            val a = point * 2.0 * PI / 144
            val r = radius * (0.812 + 0.097 * sin(3 * a + phase) + 0.064 * cos(2 * a - phase * 1.45))
            val x = center.x + (r * cos(a)).toFloat()
            val y = center.y + (r * sin(a)).toFloat()
            if (point == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }
}
