package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.PowerSettingsNew
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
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
    WeaveDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.usage_guide), translate = false) },
        text = {
            LazyColumn(Modifier.testTag("usage-guide"), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                item(key = "quick-start") { GuideQuickStart() }
                item(key = "connect") { GuideTopic(Icons.Rounded.PowerSettingsNew, "连接", R.string.guide_connect, onConnect) }
                item(key = "routes") { GuideTopic(Icons.Rounded.Route, "分流", R.string.guide_routes, onRoutes) }
                item(key = "privacy") { GuideTopic(Icons.Rounded.Visibility, "网络与隐私检测", R.string.guide_privacy, onPrivacy) }
                item(key = "share") { GuideTopic(Icons.Rounded.Wifi, "Weave Share", R.string.guide_share, onShare) }
                if (onDns != null) item(key = "dns") { GuideTopic(Icons.Rounded.Dns, "DNS", R.string.guide_dns_setup, onDns) }
                if (onBackup != null) item(key = "backup") { GuideTopic(Icons.Rounded.Lock, "备份与恢复", R.string.guide_backup, onBackup) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

/** The three steps every first connection takes, drawn as a numbered rail. */
@Composable
private fun GuideQuickStart() {
    val steps = listOf(R.string.guide_step_import, R.string.guide_step_exit, R.string.guide_step_connect)
    val scheme = MaterialTheme.colorScheme
    LiquidGlassPanel(modifier = Modifier.fillMaxWidth().testTag("usage-guide-steps"), shape = RoundedCornerShape(WeaveUiTokens.compactPanelRadius)) {
        Column(Modifier.fillMaxWidth().padding(14.dp)) {
            Text(
                stringResource(R.string.guide_quick_start),
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                translate = false,
                modifier = Modifier.semantics { heading() },
            )
            Spacer(Modifier.height(10.dp))
            steps.forEachIndexed { index, step ->
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(
                            modifier = Modifier.size(24.dp).clip(CircleShape).background(scheme.primary),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                (index + 1).toString(),
                                color = scheme.onPrimary,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                translate = false,
                            )
                        }
                        if (index < steps.lastIndex) {
                            Box(
                                Modifier
                                    .width(2.dp)
                                    .weight(1f)
                                    .padding(vertical = 2.dp)
                                    .background(scheme.primary.copy(alpha = 0.3f)),
                            )
                        }
                    }
                    Spacer(Modifier.width(10.dp))
                    Text(
                        stringResource(step),
                        style = MaterialTheme.typography.bodyMedium,
                        translate = false,
                        modifier = Modifier.padding(top = 2.dp, bottom = if (index < steps.lastIndex) 12.dp else 0.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun GuideTopic(icon: ImageVector, title: String, body: Int, open: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    LiquidGlassPanel(modifier = Modifier.fillMaxWidth(), onClick = open) {
        Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.Top) {
            Box(
                modifier = Modifier
                    .size(34.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(scheme.primary.copy(alpha = 0.12f)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(icon, contentDescription = null, tint = scheme.primary, modifier = Modifier.size(18.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(title, style = MaterialTheme.typography.titleSmall, color = scheme.primary)
                Text(stringResource(body), translate = false, style = MaterialTheme.typography.bodyMedium)
            }
            Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = scheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 4.dp).size(20.dp).graphicsLayer { scaleX = if (rtl) -1f else 1f },
            )
        }
    }
}
