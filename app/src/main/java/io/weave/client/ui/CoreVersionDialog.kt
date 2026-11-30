package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text as MaterialText
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.BuildConfig
import io.weave.client.R
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.matchesBundledCoreStamp
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.isCurrentTun
import kotlinx.coroutines.launch

@Composable
internal fun CoreVersionDialog(onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val api = remember(app) { CoreApi(app) }
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    WeaveDialog(
        onDismissRequest = onDismiss,
        title = { MaterialText(stringResource(R.string.core_version_title)) },
        text = {
            CoreVersionEvidence(BuildConfig.BUNDLED_MIHOMO_COMMIT, runtime) { revision ->
                if (!VpnRuntimeState.acceptsEvidence(revision)) return@CoreVersionEvidence null
                val stamp = api.reportedMihomoRevision()
                stamp.takeIf { VpnRuntimeState.acceptsEvidence(revision) }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("完成") } },
    )
}

@Composable
internal fun CoreVersionEvidence(pin: String, runtime: VpnRuntimeSnapshot, read: suspend (Long) -> String?) {
    val ready = runtime.isCurrentTun(runtime.revision)
    key(runtime.revision, ready) {
        val scope = rememberCoroutineScope()
        var reading by remember { mutableStateOf(false) }
        var attempted by remember { mutableStateOf(false) }
        var reported by remember { mutableStateOf<String?>(null) }
        Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
            MaterialText(stringResource(R.string.core_version_pin), style = MaterialTheme.typography.titleSmall)
            MaterialText(pin, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
            TextButton(enabled = ready && !reading, onClick = {
                if (!reading) {
                    reading = true
                    reported = null
                    scope.launch {
                        try {
                            reported = read(runtime.revision)
                            attempted = true
                        } finally {
                            reading = false
                        }
                    }
                }
            }) { MaterialText(stringResource(R.string.core_version_read)) }
            val value = reported
            val status = when {
                !ready -> stringResource(R.string.core_version_connect)
                reading -> stringResource(R.string.core_version_reading)
                value != null && matchesBundledCoreStamp(pin, value) -> stringResource(R.string.core_version_match, value)
                value != null -> stringResource(R.string.core_version_different, value)
                attempted -> stringResource(R.string.core_version_unavailable)
                else -> null
            }
            if (status != null) MaterialText(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            MaterialText(stringResource(R.string.core_version_scope), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
