package io.weave.client.ui

import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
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
        LazyColumn(Modifier.weight(1f).fadeBelow { scroll.canScrollForward }.testTag("usage-guide"), state = scroll, contentPadding = WeavePagePadding, verticalArrangement = Arrangement.spacedBy(WeaveUiTokens.listGap)) {
            item(key = "quick-start") { GuideQuickStart() }
            item(key = "connect") { GuideTopic(Icons.Rounded.PowerSettingsNew, "连接", R.string.guide_connect, onConnect) }
            item(key = "routes") { GuideTopic(SettingsCategoryIcons.routing, "分流", R.string.guide_routes, onRoutes) }
            item(key = "privacy") { GuideTopic(WeaveIcons.Eye, "网络与隐私检测", R.string.guide_privacy, onPrivacy) }
            item(key = "share") { GuideTopic(WeaveIcons.Wifi, "Weave Share", R.string.guide_share, onShare) }
            if (onDns != null) item(key = "dns") { GuideTopic(WeaveIcons.Globe, "DNS", R.string.guide_dns_setup, onDns) }
            if (onBackup != null) item(key = "backup") { GuideTopic(WeaveIcons.Archive, "备份与恢复", R.string.guide_backup, onBackup) }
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
            stringResource(R.string.guide_quick_start), style = io.weave.client.ui.theme.WeaveSectionTitle,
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

/** One card per page; the sentence behind it is read out. */
@Composable
private fun GuideTopic(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, body: Int, open: () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val spoken = stringResource(body)
    LiquidGlassPanel(modifier = Modifier.fillMaxWidth(), onClick = open) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.rowMinHeight).padding(horizontal = 16.dp, vertical = 12.dp).semantics { contentDescription = spoken },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            WeaveRowIcon(icon, scheme.primary)
            Spacer(Modifier.width(WeaveUiTokens.rowIconGap))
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
