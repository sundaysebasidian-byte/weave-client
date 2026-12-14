package io.weave.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.NotificationsNone
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R

@Composable
internal fun NotificationStatusCard(enabled: Boolean, onRequest: () -> Unit) {
    LiquidGlassPanel(
        shape = RoundedCornerShape(WeaveUiTokens.panelRadius),
        modifier = Modifier.fillMaxWidth(),
    ) {
        val action = stringResource(R.string.notification_control_action)
        Row(
            Modifier.fillMaxWidth()
                .clickable(enabled = !enabled, onClickLabel = action, role = Role.Button, onClick = onRequest)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Rounded.NotificationsNone, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(stringResource(R.string.notification_control_title), style = MaterialTheme.typography.titleSmall, translate = false)
                Text(
                    stringResource(if (enabled) R.string.notification_control_enabled else R.string.notification_control_disabled),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    translate = false,
                )
            }
            if (!enabled) {
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                Icon(Icons.Rounded.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(WeaveUiTokens.iconSize).graphicsLayer { scaleX = if (rtl) -1f else 1f })
            }
        }
    }
}
