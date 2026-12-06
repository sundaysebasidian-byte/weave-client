package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.Hub
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Smartphone
import androidx.compose.material.icons.rounded.Timer
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.R

/** How far a Weave Share link has come; each stage lights one more part of the flow strip. */
internal enum class ShareFlowStage { OFF, WAITING, READY, SERVING }

internal fun shareFlowStage(enabled: Boolean, active: Boolean, addressReady: Boolean, devices: Int): ShareFlowStage = when {
    !enabled -> ShareFlowStage.OFF
    !active || !addressReady -> ShareFlowStage.WAITING
    devices > 0 -> ShareFlowStage.SERVING
    else -> ShareFlowStage.READY
}

/** Remaining grant time as m:ss (or h:mm:ss); never negative. */
internal fun formatGrantRemaining(remainingMs: Long): String {
    val seconds = ((remainingMs.coerceAtLeast(0L) + 999L) / 1_000L)
    val hours = seconds / 3_600L
    val minutes = (seconds % 3_600L) / 60L
    val rest = seconds % 60L
    return if (hours > 0) "%d:%02d:%02d".format(java.util.Locale.ROOT, hours, minutes, rest)
    else "%d:%02d".format(java.util.Locale.ROOT, minutes, rest)
}

/**
 * Guest device → Weave → exit. The strip is decorative for TalkBack; the status pill above it
 * states the same thing in words.
 */
@Composable
internal fun ShareFlowStrip(stage: ShareFlowStage, modifier: Modifier = Modifier) {
    val scheme = MaterialTheme.colorScheme
    val live = scheme.primary
    val idle = scheme.outlineVariant
    val guestLit = stage == ShareFlowStage.SERVING
    val weaveLit = stage != ShareFlowStage.OFF
    val exitLit = stage == ShareFlowStage.READY || stage == ShareFlowStage.SERVING
    Row(
        modifier = modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.Top,
    ) {
        ShareFlowNode(Icons.Rounded.Smartphone, stringResource(R.string.share_flow_guest), guestLit, Modifier.weight(1f))
        ShareFlowLink(lit = guestLit, live = live, idle = idle, modifier = Modifier.weight(0.6f).padding(top = 19.dp))
        ShareFlowNode(Icons.Rounded.Hub, "Weave", weaveLit, Modifier.weight(1f))
        ShareFlowLink(lit = exitLit, live = live, idle = idle, modifier = Modifier.weight(0.6f).padding(top = 19.dp))
        ShareFlowNode(Icons.Rounded.Public, stringResource(R.string.share_flow_exit), exitLit, Modifier.weight(1f))
    }
}

@Composable
private fun ShareFlowNode(icon: ImageVector, label: String, lit: Boolean, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    Column(modifier = modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .background(if (lit) scheme.primary.copy(alpha = 0.16f) else scheme.surfaceVariant.copy(alpha = 0.6f)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (lit) scheme.primary else scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
        }
        Spacer(Modifier.height(4.dp))
        Text(
            label,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            maxLines = 2,
            textAlign = TextAlign.Center,
            color = if (lit) scheme.onSurface else scheme.onSurfaceVariant,
            fontWeight = if (lit) FontWeight.SemiBold else FontWeight.Normal,
            translate = false,
        )
    }
}

@Composable
private fun ShareFlowLink(lit: Boolean, live: Color, idle: Color, modifier: Modifier) {
    Canvas(modifier.height(2.dp)) {
        val y = size.height / 2f
        drawLine(
            color = if (lit) live else idle,
            start = Offset(0f, y),
            end = Offset(size.width, y),
            strokeWidth = 2.dp.toPx(),
            cap = StrokeCap.Round,
            pathEffect = if (lit) null else PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx())),
        )
    }
}

/**
 * One pairing value with a copy action. Secrets are marked sensitive on the clipboard and the
 * copy is cleared again after a short grace period.
 */
@Composable
internal fun ShareCopyRow(label: String, value: String, monospace: Boolean = false) {
    val context = LocalContext.current
    val copy = rememberAppOwnedCopy()
    val copied = stringResource(R.string.share_copied)
    val failed = copy("无法写入剪贴板，请重试")
    val action = copy("复制") + " · " + label
    Surface(
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.52f),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.heightIn(min = 48.dp).padding(start = 12.dp, end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
                Text(label, fontSize = 11.sp, lineHeight = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
                Text(
                    value,
                    fontSize = 14.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Medium,
                    fontFamily = if (monospace) FontFamily.Monospace else null,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    translate = false,
                )
            }
            IconButton(
                onClick = {
                    val ok = copySensitiveText(context, label, value)
                    // Android 13+ already confirms clipboard writes itself; a second toast would stack on it.
                    if (!ok || android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) {
                        android.widget.Toast.makeText(context, if (ok) copied else failed, android.widget.Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.semantics { contentDescription = action },
            ) {
                Icon(Icons.Rounded.ContentCopy, contentDescription = null, modifier = Modifier.size(18.dp))
            }
        }
    }
}

/** The remaining time and rate limit of one guest grant, as a compact timer chip. */
@Composable
internal fun GrantTimerChip(remainingMs: Long, rate: String) {
    val scheme = MaterialTheme.colorScheme
    val urgent = remainingMs in 1..60_000L
    val tint = if (urgent) scheme.error else scheme.onSurfaceVariant
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(Icons.Rounded.Timer, contentDescription = null, tint = tint, modifier = Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(
            stringResource(R.string.share_grant_timer, formatGrantRemaining(remainingMs), rate),
            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
            color = tint,
            translate = false,
        )
    }
}

/** Downloaded bytes split by guest device; devices whose count is incomplete are left out. */
@Composable
internal fun ShareTrafficBar(devices: List<Pair<String, Long>>, format: (Long) -> String) {
    val palette = listOf(
        MaterialTheme.colorScheme.primary,
        MaterialTheme.colorScheme.secondary,
        MaterialTheme.colorScheme.tertiary,
        MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
        MaterialTheme.colorScheme.secondary.copy(alpha = 0.55f),
    )
    val shares = devices.filter { it.second > 0L }.sortedByDescending { it.second }.mapIndexed { index, (label, bytes) ->
        WeaveShare(label, bytes, format(bytes), palette[index % palette.size], translateLabel = false)
    }
    if (shares.isEmpty()) return
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            stringResource(R.string.share_traffic_split),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            translate = false,
        )
        WeaveShareBar(shares)
    }
}
