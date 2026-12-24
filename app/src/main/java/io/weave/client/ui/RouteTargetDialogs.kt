package io.weave.client.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import io.weave.client.ui.LocalWeaveLanguage

@Composable
internal fun RouteTargetDialog(
    favorites: Set<String>,
    onFavorite: (ProxyNode) -> Unit,
    onSubscriptionSelected: (String?) -> Unit,
    appName: String,
    packageName: String,
    selectedTarget: RouteTarget?,
    subscriptions: List<Subscription>,
    nodes: List<ProxyNode>,
    health: SubscriptionHealthState,
    vpnConnected: Boolean,
    onCheckHealth: (String) -> Unit,
    onDismiss: () -> Unit,
    onSelect: (RouteTarget) -> Unit,
    onDelete: (() -> Unit)?,
    proxyOnly: Boolean = false,
    customGroups: List<io.weave.client.routing.CustomProxyGroup> = emptyList(),
) {
    var confirmingDelete by remember(packageName) { mutableStateOf(false) }

    if (confirmingDelete && onDelete != null) {
        WeaveDialog(
            onDismissRequest = { confirmingDelete = false },
            title = { Text("删除分流规则？", fontWeight = FontWeight.Bold) },
            text = {
                Text("删除后，$appName 将改用默认出口。")
            },
            confirmButton = {
                TextButton(onClick = onDelete) {
                    Text("删除", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmingDelete = false }) {
                    Text("取消")
                }
            },
        )
        return
    }

    ExitPickerPage(
        pickerKey = "app:$packageName",
        title = appName,
        translateTitle = false,
        favorites = favorites,
        onFavorite = onFavorite,
        onSubscriptionSelected = onSubscriptionSelected,
        selectedTarget = selectedTarget,
        subscriptions = subscriptions,
        nodes = nodes,
        health = health,
        vpnConnected = vpnConnected,
        onCheckHealth = onCheckHealth,
        allowBlock = true,
        proxyOnly = proxyOnly,
        onDismiss = onDismiss,
        onSelect = onSelect,
        onDelete = onDelete?.let { { confirmingDelete = true } },
        customGroups = customGroups,
    )
}

@Composable
internal fun DefaultRouteTargetDialog(
    favorites: Set<String>,
    onFavorite: (ProxyNode) -> Unit,
    onSubscriptionSelected: (String?) -> Unit,
    selectedTarget: RouteTarget?,
    subscriptions: List<Subscription>,
    nodes: List<ProxyNode>,
    health: SubscriptionHealthState,
    vpnConnected: Boolean,
    onCheckHealth: (String) -> Unit,
    onDismiss: () -> Unit,
    onSelect: (RouteTarget) -> Unit,
    customGroups: List<io.weave.client.routing.CustomProxyGroup> = emptyList(),
) {
    ExitPickerPage(
        pickerKey = "default",
        title = "默认出口",
        favorites = favorites,
        onFavorite = onFavorite,
        onSubscriptionSelected = onSubscriptionSelected,
        selectedTarget = selectedTarget,
        subscriptions = subscriptions,
        nodes = nodes,
        health = health,
        vpnConnected = vpnConnected,
        onCheckHealth = onCheckHealth,
        allowBlock = false,
        onDismiss = onDismiss,
        onSelect = onSelect,
        customGroups = customGroups,
    )
}

/**
 * Protocol plus real probe evidence for one node, in one wrapping line. Both parts of
 * [nodeProbeResultText] are kept verbatim as their own text: the status (latency, 超时 or 未检测)
 * and, for a checked node, the failure rate with success counts. The small sample meter repeats
 * only those counts; nothing is shortened, estimated or rewritten as a success.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NodeHealthEvidence(
    protocol: String,
    health: io.weave.client.core.engine.NodeHealthSnapshot?,
    checked: Boolean,
    modifier: Modifier = Modifier,
    protocolModifier: Modifier = Modifier,
) {
    val language = LocalWeaveLanguage.current
    val staged = LocalStagedWeaveLocale.current
    val released = LocalReleasedAppCopy.current
    val text = remember(health, checked, language, staged, released) {
        nodeProbeResultText(health, checked, language, staged, released)
    }
    val tone = nodeHealthTone(health, checked)
    val status = text.substringBefore('\n')
    val detail = text.substringAfter('\n', missingDelimiterValue = "")
    FlowRow(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        Box(
            modifier = Modifier
                .align(Alignment.CenterVertically)
                .clip(RoundedCornerShape(6.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f))
                .padding(horizontal = 6.dp, vertical = 1.dp),
        ) {
            Text(
                protocol,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                translate = false,
                modifier = protocolModifier,
            )
        }
        NodeStatusLabel(status, tone, Modifier.align(Alignment.CenterVertically))
        if (detail.isNotEmpty() && health != null) {
            Row(
                modifier = Modifier.align(Alignment.CenterVertically),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                WeaveSampleMeter(successes = health.successfulSamples, attempts = health.samples)
                Spacer(Modifier.width(6.dp))
                Text(
                    detail,
                    translate = false,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    lineHeight = 16.sp,
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
                )
            }
        }
    }
}

/**
 * Measured and failed states get a tinted pill with a tone dot; an unchecked node is plain muted
 * text so a never-tested list stays quiet.
 */
@Composable
private fun NodeStatusLabel(status: String, tone: WeaveStatusTone, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val textColor = when (tone) {
        WeaveStatusTone.NEUTRAL -> colors.onSurfaceVariant
        WeaveStatusTone.CRITICAL -> colors.error
        else -> colors.onSurface
    }
    if (tone == WeaveStatusTone.NEUTRAL || LocalDensity.current.fontScale >= 1.5f) {
        Text(
            status,
            translate = false,
            color = textColor,
            lineHeight = 16.sp,
            fontWeight = if (tone == WeaveStatusTone.NEUTRAL) FontWeight.Normal else FontWeight.SemiBold,
            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
            modifier = modifier,
        )
        return
    }
    Row(
        modifier = modifier
            .clip(CircleShape)
            .background(weaveToneContainer(tone))
            .padding(horizontal = 7.dp, vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(6.dp).clip(CircleShape).background(weaveToneColor(tone)))
        Spacer(Modifier.width(5.dp))
        Text(
            status,
            translate = false,
            color = textColor,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers),
        )
    }
}

/** Same thresholds as before: loss with a delay is caution, no delay after a check is a failure. */
internal fun nodeHealthTone(
    health: io.weave.client.core.engine.NodeHealthSnapshot?,
    checked: Boolean,
): WeaveStatusTone = when {
    health?.latencyMs != null && health.packetLossPercent > 0 -> WeaveStatusTone.CAUTION
    health?.latencyMs != null -> WeaveStatusTone.POSITIVE
    health != null && checked -> WeaveStatusTone.CRITICAL
    else -> WeaveStatusTone.NEUTRAL
}

/**
 * Section heading with a trailing action. Wide dialogs keep them on one line, but the action is
 * capped at 60% of the width so a long translated label wraps instead of crushing the heading.
 * Narrow dialogs and large system fonts stack the action beneath the heading.
 */
@Composable
internal fun AdaptiveHeadingAction(
    heading: @Composable (Modifier) -> Unit,
    action: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    val largeFont = LocalDensity.current.fontScale >= 1.3f
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val actionMaxWidth = maxWidth * 0.6f
        if (maxWidth < 300.dp || largeFont) {
            Column(modifier = Modifier.fillMaxWidth()) {
                heading(Modifier.fillMaxWidth())
                action()
            }
        } else {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                heading(Modifier.weight(1f))
                Box(modifier = Modifier.widthIn(max = actionMaxWidth)) { action() }
            }
        }
    }
}

@Composable
internal fun TargetSectionLabel(text: String, inset: androidx.compose.ui.unit.Dp = 0.dp) {
    Text(
        text = text,
        style = MaterialTheme.typography.labelLarge,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        letterSpacing = 0.8.sp,
        modifier = Modifier.padding(start = inset, top = 14.dp, bottom = 6.dp),
    )
}
