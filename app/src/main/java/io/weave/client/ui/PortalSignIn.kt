package io.weave.client.ui

import androidx.compose.foundation.background
import android.content.Intent
import android.net.ConnectivityManager
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.core.vpn.*
import io.weave.client.domain.ConnectionState

@Composable
internal fun PortalSignIn() {
    val context = LocalContext.current
    val portals = remember(context) { context.getSystemService(ConnectivityManager::class.java).portalWifi() }
    val network by portals.collectAsStateWithLifecycle(null)
    val wifi = network ?: return
    val state by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    var confirm by rememberSaveable(wifi.networkHandle) { mutableStateOf(false) }
    var failed by rememberSaveable { mutableStateOf(false) }
    val canPause = allowPortalPause(state.state == ConnectionState.CONNECTED, state.systemManagedSession,
        state.systemAlwaysOn, SystemVpnProtection.lockdownEnabled())
    fun open(pause: Boolean) {
        confirm = false
        failed = runCatching {
            // Android supplies the CaptivePortal binder only to the system sign-in flow.
            context.startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
            if (pause) WeaveVpnService.pauseForPortal(context, wifi)
        }.isFailure
    }
    val paper = if (LocalMonetPainting.current == null) Modifier else Modifier.background(
        MaterialTheme.colorScheme.surface, androidx.compose.foundation.shape.RoundedCornerShape(WeaveUiTokens.panelRadius),
    )
    Column(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal).then(paper)) {
        WeaveActionRow(WeaveIcons.Plug, stringResource(R.string.portal_open), { open(false) },
            Modifier.testTag("portal-login"), translateTitle = false)
        if (canPause) TextButton({ confirm = true }, Modifier.heightIn(min = 48.dp)) {
            Text(stringResource(R.string.portal_pause), translate = false)
        }
        if (failed) Text(stringResource(R.string.network_settings_unavailable), translate = false, color = MaterialTheme.colorScheme.error)
    }
    if (confirm && canPause) WeaveDialog(onDismissRequest = { confirm = false },
        text = { Text(stringResource(R.string.portal_warning), translate = false) },
        confirmButton = { TextButton({ open(true) }) { Text(stringResource(R.string.portal_pause), translate = false) } },
        dismissButton = { TextButton({ confirm = false }) { Text("取消") } })
}
