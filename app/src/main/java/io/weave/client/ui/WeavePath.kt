package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** One stop of a drawn path. [label] is already translated. */
@Composable
internal fun PathStop(
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    tint: Color = MaterialTheme.colorScheme.primary,
    onClick: (() -> Unit)? = null,
) {
    val scheme = MaterialTheme.colorScheme
    Column(
        modifier
            .width(92.dp)
            .clip(androidx.compose.foundation.shape.RoundedCornerShape(WeaveUiTokens.radiusMedium))
            .then(if (onClick == null) Modifier else Modifier.selectable(selected, role = Role.Tab, onClick = onClick))
            .padding(vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Box(
            Modifier.size(STOP_SIZE).clip(CircleShape)
                .background(if (selected) weaveSelectedColor() else tint.copy(alpha = 0.10f))
                .border(if (selected) 1.5.dp else 0.5.dp, if (selected) tint else tint.copy(alpha = 0.35f), CircleShape),
            contentAlignment = Alignment.Center,
        ) { Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(24.dp)) }
        Text(
            label, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, textAlign = TextAlign.Center, translate = false,
            color = if (selected) scheme.onSurface else scheme.onSurfaceVariant,
        )
    }
}

/** The line between two stops, level with the middle of their circles; dashed where nothing passes. */
@Composable
internal fun PathLine(color: Color, modifier: Modifier = Modifier, dashed: Boolean = false) = Canvas(modifier.height(STOP_SIZE + 8.dp)) {
    val y = size.height / 2f
    drawLine(
        color, Offset(0f, y), Offset(size.width, y), 1.8.dp.toPx(), StrokeCap.Round,
        if (dashed) PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx())) else null,
    )
}

/** Stops reach under the ends of the lines, so the row reads as one stroke. */
@Composable
internal fun PathRow(modifier: Modifier = Modifier, content: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit) =
    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy((-18).dp), content = content)

internal val STOP_SIZE = 54.dp
