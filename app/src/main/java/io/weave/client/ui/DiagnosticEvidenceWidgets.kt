package io.weave.client.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp

internal enum class EvidenceTone { QUIET, RUNNING, OBSERVED, UNKNOWN, ATTENTION }

@Composable
private fun EvidenceTone.ink(): Color = when (this) {
    EvidenceTone.QUIET -> MaterialTheme.colorScheme.onSurfaceVariant
    EvidenceTone.RUNNING, EvidenceTone.OBSERVED -> MaterialTheme.colorScheme.primary
    EvidenceTone.UNKNOWN -> MaterialTheme.colorScheme.tertiary
    EvidenceTone.ATTENTION -> MaterialTheme.colorScheme.error
}

@Composable
internal fun DiagnosticStatusStrip(title: String, status: String?, tone: EvidenceTone) {
    val ink = tone.ink()
    Row(
        Modifier.fillMaxWidth()
            .clip(RoundedCornerShape(WeaveUiTokens.evidenceTileRadius))
            .background(ink.copy(alpha = 0.09f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(7.dp).background(ink, CircleShape))
        Text(title, modifier = Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
        status?.let { Text(it, color = ink, style = MaterialTheme.typography.labelMedium) }
    }
}

/**
 * One arc per evidence area in that area's own tone, so what passed, what needs a look and what
 * has not been tested can be told apart at a glance. The rows below carry the same facts as text.
 */
@Composable
internal fun EvidenceRing(tones: List<EvidenceTone>, reading: String, status: String?, tone: EvidenceTone, description: String) {
    val quiet = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    val inks = tones.map {
        val target = if (it == EvidenceTone.QUIET) quiet else it.ink().copy(alpha = if (it == EvidenceTone.RUNNING) 0.4f else 1f)
        animateColorAsState(target, tween(420), label = "evidence-arc")
    }
    Box(Modifier.size(148.dp).semantics(mergeDescendants = true) { contentDescription = description }, contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(148.dp)) {
            val stroke = 7.dp.toPx()
            val step = 360f / inks.size
            val gap = 13f
            val topLeft = Offset(stroke / 2, stroke / 2)
            val arc = Size(size.width - stroke, size.height - stroke)
            inks.forEachIndexed { index, ink ->
                val turn = if (layoutDirection == LayoutDirection.Rtl) inks.lastIndex - index else index
                drawArc(ink.value, -90f + turn * step + gap / 2, step - gap, false, topLeft, arc, style = Stroke(stroke, cap = StrokeCap.Round))
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(reading, style = MaterialTheme.typography.headlineLarge.merge(TextStyle(fontFeatureSettings = "tnum")))
            status?.let {
                Text(it, color = tone.ink(), style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center,
                    maxLines = 2, modifier = Modifier.widthIn(max = 104.dp))
            }
        }
    }
}

@Composable
internal fun EvidenceAreaRow(icon: ImageVector, label: String, value: String, tone: EvidenceTone, onClick: () -> Unit) {
    val ink = tone.ink()
    Row(
        Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.rowMinHeight).clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, Modifier.size(22.dp), tint = if (tone == EvidenceTone.QUIET) MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f) else ink)
        Text(label, Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium)
        Text(value, Modifier.weight(1f), color = ink, textAlign = TextAlign.End, style = MaterialTheme.typography.bodyMedium.merge(TabularEvidence))
        Icon(Icons.Rounded.ChevronRight, null, Modifier.size(18.dp).mirrorInRtl(), tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f))
    }
}

private val TabularEvidence = TextStyle(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")

/** Numeric labels beside the bar are the accessible values; meters are purely decorative. */
@Composable
internal fun DiagnosticMeasureBar(
    fraction: Float, split: Boolean = false, color: Color = MaterialTheme.colorScheme.primary,
) {
    val track = if (split) MaterialTheme.colorScheme.secondary.copy(alpha = 0.60f)
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.13f)
    val segment = color.copy(alpha = 0.80f)
    Canvas(
        Modifier.fillMaxWidth().height(WeaveUiTokens.evidenceMeterHeight)
            .clip(RoundedCornerShape(WeaveUiTokens.evidenceMeterHeight)),
    ) {
        drawRect(track)
        val length = size.width * fraction
        if (length > 0f) {
            val start = if (layoutDirection == LayoutDirection.Rtl) size.width - length else 0f
            drawRect(segment, topLeft = Offset(start, 0f), size = Size(length, size.height))
        }
    }
}
