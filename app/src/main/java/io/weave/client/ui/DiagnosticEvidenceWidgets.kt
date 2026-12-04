package io.weave.client.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.material3.Surface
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

@Composable
internal fun DiagnosticEvidenceTile(
    modifier: Modifier,
    label: String,
    value: String,
    tone: EvidenceTone,
    onClick: () -> Unit,
) {
    val ink = tone.ink()
    Surface(
        onClick = onClick,
        modifier = modifier.heightIn(min = WeaveUiTokens.minTouchTarget),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.48f),
        border = BorderStroke(WeaveUiTokens.panelBorderWidth, ink.copy(alpha = 0.27f)),
        shape = RoundedCornerShape(WeaveUiTokens.evidenceTileRadius),
    ) {
        Column(Modifier.padding(horizontal = 10.dp, vertical = 9.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
            Text(
                value,
                color = ink,
                style = MaterialTheme.typography.bodyMedium.merge(TabularEvidence),
            )
        }
    }
}

private val TabularEvidence = TextStyle(fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")

/** Numeric labels beside the bar are the accessible values; meters are purely decorative. */
@Composable
internal fun DiagnosticMeasureBar(fraction: Float, split: Boolean = false) {
    val track = if (split) MaterialTheme.colorScheme.secondary.copy(alpha = 0.60f)
        else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.13f)
    val segment = MaterialTheme.colorScheme.primary.copy(alpha = 0.80f)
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
