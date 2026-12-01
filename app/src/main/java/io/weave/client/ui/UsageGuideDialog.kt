package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R

@Composable
internal fun UsageGuideDialog(
    onDismiss: () -> Unit,
    onConnect: () -> Unit,
    onRoutes: () -> Unit,
    onPrivacy: () -> Unit,
    onShare: () -> Unit,
) {
    WeaveDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.usage_guide), translate = false) },
        text = {
            LazyColumn(Modifier.testTag("usage-guide"), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item { GuideTopic("连接", R.string.guide_connect, onConnect) }
                item { GuideTopic("分流", R.string.guide_routes, onRoutes) }
                item { GuideTopic("网络与隐私检测", R.string.guide_privacy, onPrivacy) }
                item { GuideTopic("Weave Share", R.string.guide_share, onShare) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

@Composable
private fun GuideTopic(title: String, body: Int, open: () -> Unit) {
    LiquidGlassPanel(modifier = Modifier.fillMaxWidth(), onClick = open) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
            Text(stringResource(body), translate = false, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
