package io.weave.client.ui

import androidx.compose.foundation.Canvas
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import io.weave.client.domain.NetworkPreferences
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.graphicsLayer
import io.weave.client.R

@Composable
internal fun UsageGuideDialog(
    onDismiss: () -> Unit,
    onConnect: () -> Unit,
    onRoutes: () -> Unit,
    onPrivacy: () -> Unit,
    onShare: () -> Unit,
    onDns: (() -> Unit)? = null,
    onBackup: (() -> Unit)? = null,
) {
    WeaveToolScreen(title = stringResource(R.string.usage_guide), translateTitle = false, onDismiss = onDismiss) {
        val scroll = rememberLazyListState()
        LazyColumn(Modifier.weight(1f).fadeBelow { scroll.canScrollForward }.testTag("usage-guide"), state = scroll, contentPadding = WeavePagePadding, verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item(key = "quick-start") { GuideQuickStart() }
            item(key = "connect") { GuideTopic(GuidePicture.CONNECT, "连接", R.string.guide_connect, onConnect) }
            item(key = "routes") { GuideTopic(GuidePicture.ROUTES, "分流", R.string.guide_routes, onRoutes) }
            item(key = "privacy") { GuideTopic(GuidePicture.PRIVACY, "网络与隐私检测", R.string.guide_privacy, onPrivacy) }
            item(key = "share") { GuideTopic(GuidePicture.SHARE, "Weave Share", R.string.guide_share, onShare) }
            if (onDns != null) item(key = "dns") { GuideTopic(GuidePicture.DNS, "DNS", R.string.guide_dns_setup, onDns) }
            if (onBackup != null) item(key = "backup") { GuideTopic(GuidePicture.BACKUP, "备份与恢复", R.string.guide_backup, onBackup) }
        }
    }
}

/** The three steps every first connection takes, on one line. */
@Composable
private fun GuideQuickStart() {
    val copy = rememberAppOwnedCopy()
    val spoken = listOf(R.string.guide_step_import, R.string.guide_step_exit, R.string.guide_step_connect).map { stringResource(it) }.joinToString(" ")
    val line = MaterialTheme.colorScheme.primary
    WeaveToolSection(Modifier.testTag("usage-guide-steps")) {
        Text(
            stringResource(R.string.guide_quick_start), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold,
            translate = false, modifier = Modifier.semantics { heading() },
        )
        PathRow(Modifier.padding(vertical = 6.dp).clearAndSetSemantics { contentDescription = spoken }) {
            PathStop(WeaveIcons.CloudDown, copy("订阅"))
            PathLine(line, Modifier.weight(1f))
            PathStop(Icons.Rounded.Route, copy("选择出口"))
            PathLine(line, Modifier.weight(1f))
            PathStop(Icons.Rounded.PowerSettingsNew, copy("连接"))
        }
    }
}

private enum class GuidePicture { CONNECT, ROUTES, PRIVACY, SHARE, DNS, BACKUP }

/** The picture says what the page does; the sentence behind it is read out. */
@Composable
private fun GuideTopic(picture: GuidePicture, title: String, body: Int, open: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val spoken = stringResource(body)
    LiquidGlassPanel(modifier = Modifier.fillMaxWidth(), onClick = open) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp).semantics { contentDescription = spoken },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            when (picture) {
                GuidePicture.PRIVACY -> ShortcutEngraving(SettingsIllustration.PRIVACY, GuideLook, 56.dp)
                GuidePicture.SHARE -> ShortcutEngraving(SettingsIllustration.SHARE, GuideLook, 56.dp)
                GuidePicture.DNS -> ShortcutEngraving(SettingsIllustration.DNS, GuideLook, 56.dp)
                else -> GuideDrawing(picture)
            }
            Spacer(Modifier.width(16.dp))
            Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp).size(20.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f },
            )
        }
    }
}

private val GuideLook = NetworkPreferences(lanSharing = true)

@Composable
private fun GuideDrawing(picture: GuidePicture) {
    val scheme = MaterialTheme.colorScheme
    val tints = RouteDot.entries.map { routeDotColor(it) }
    Canvas(Modifier.size(56.dp)) {
        val pen = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round)
        val w = size.width
        val h = size.height
        when (picture) {
            GuidePicture.ROUTES -> {
                // An app carried from the first column to the second.
                tints.forEachIndexed { i, tint ->
                    drawRoundRect(tint.copy(alpha = 0.22f), Offset(w * (0.04f + 0.33f * i), h * 0.34f), Size(w * 0.26f, h * 0.58f), CornerRadius(4.dp.toPx()))
                }
                drawRoundRect(tints[0].copy(alpha = 0.5f), Offset(w * 0.09f, h * 0.44f), Size(w * 0.16f, h * 0.16f), CornerRadius(2.dp.toPx()), style = pen)
                drawRoundRect(tints[1], Offset(w * 0.42f, h * 0.44f), Size(w * 0.16f, h * 0.16f), CornerRadius(2.dp.toPx()))
                val hop = Path().apply { moveTo(w * 0.17f, h * 0.36f); quadraticTo(w * 0.33f, h * 0.02f, w * 0.50f, h * 0.36f) }
                drawPath(hop, scheme.onSurfaceVariant, style = pen)
                drawLine(scheme.onSurfaceVariant, Offset(w * 0.50f, h * 0.36f), Offset(w * 0.40f, h * 0.30f), pen.width, StrokeCap.Round)
                drawLine(scheme.onSurfaceVariant, Offset(w * 0.50f, h * 0.36f), Offset(w * 0.54f, h * 0.24f), pen.width, StrokeCap.Round)
            }
            GuidePicture.BACKUP -> {
                // From the old phone to the new one.
                val phone = Size(w * 0.28f, h * 0.56f)
                drawRoundRect(scheme.outline, Offset(w * 0.04f, h * 0.22f), phone, CornerRadius(4.dp.toPx()), style = pen)
                drawRoundRect(scheme.primary, Offset(w * 0.68f, h * 0.22f), phone, CornerRadius(4.dp.toPx()), style = pen)
                drawLine(scheme.primary, Offset(w * 0.40f, h * 0.5f), Offset(w * 0.60f, h * 0.5f), pen.width, StrokeCap.Round)
                drawLine(scheme.primary, Offset(w * 0.60f, h * 0.5f), Offset(w * 0.53f, h * 0.43f), pen.width, StrokeCap.Round)
                drawLine(scheme.primary, Offset(w * 0.60f, h * 0.5f), Offset(w * 0.53f, h * 0.57f), pen.width, StrokeCap.Round)
            }
            else -> {
                // The single line and its loop, as on the home page.
                val line = Path().apply {
                    moveTo(w * 0.02f, h * 0.66f)
                    cubicTo(w * 0.45f, h * 0.66f, w * 0.80f, h * 0.60f, w * 0.72f, h * 0.30f)
                    cubicTo(w * 0.64f, h * 0.08f, w * 0.36f, h * 0.08f, w * 0.28f, h * 0.30f)
                    cubicTo(w * 0.20f, h * 0.60f, w * 0.55f, h * 0.66f, w * 0.98f, h * 0.66f)
                }
                drawPath(line, scheme.primary, style = pen)
            }
        }
    }
}
