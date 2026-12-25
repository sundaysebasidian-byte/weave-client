package io.weave.client.ui

import android.Manifest
import android.content.Intent
import android.net.ConnectivityManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.vpn.TrustedWifiId
import io.weave.client.core.vpn.TrustedWifiWatcher
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.data.TrustedLanStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun TrustedPauseSetting(managed: Boolean) {
    val app = LocalContext.current.applicationContext
    val store = remember(app) { TrustedLanStore(app, forPause = true) }
    val scope = rememberCoroutineScope()
    var pin by rememberToolDraft { mutableStateOf<TrustedWifiId?>(null) }
    var confirming by rememberSaveable { mutableStateOf(false) }
    var permitted by remember { mutableStateOf(hasWifiIdentityPermission(app)) }
    var passwordless by remember { mutableStateOf(false) }
    var current by remember { mutableStateOf<TrustedWifiId?>(null) }
    var busy by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        permitted = hasWifiIdentityPermission(app)
        failed = !permitted
    }
    LaunchedEffect(store) {
        val result = withContext(Dispatchers.IO) { runCatching { store.policy() } }
        pin = result.getOrNull()?.wifi
        failed = result.isFailure
        busy = false
    }
    DisposableEffect(confirming, permitted, managed) {
        var active = true
        val watcher = if (confirming && permitted && !managed) {
            TrustedWifiWatcher(
                app.getSystemService(ConnectivityManager::class.java),
                onPasswordless = { open -> scope.launch { if (active) passwordless = open } },
            ) { links ->
                scope.launch { if (active) current = links.singleOrNull()?.id }
            }.also { if (runCatching(it::start).isFailure) failed = true }
        } else null
        onDispose {
            active = false
            watcher?.close()
            current = null
            passwordless = false
        }
    }
    fun update(id: TrustedWifiId?) {
        busy = true
        scope.launch {
            val saved = withContext(Dispatchers.IO) {
                runCatching {
                    if (id == null) store.clear() else store.pin(id)
                    app.sendBroadcast(Intent(WeaveVpnService.ACTION_WIFI_POLICY).setPackage(app.packageName))
                }
            }
            failed = saved.isFailure
            if (!failed) pin = id
            busy = false
            confirming = false
        }
    }
    val title = stringResource(R.string.auto_trust)
    WeaveToolSection(contentPadding = PaddingValues(6.dp)) {
        WeaveChoiceRow(title, pin != null && !managed, {
            if (pin != null) update(null) else {
                permitted = hasWifiIdentityPermission(app)
                confirming = true
            }
        }, enabled = !busy && (!managed || pin != null), translateTitle = false, role = androidx.compose.ui.semantics.Role.Switch,
            supporting = if (managed) stringResource(R.string.guard_always) else pin?.ssid, translateSupporting = false)
        if (failed) Text(stringResource(R.string.power_failed), translate = false)
    }
    if (confirming && !managed) WeaveFormSheet(
        properties = androidx.compose.ui.window.DialogProperties(securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn),
        onDismissRequest = { confirming = false }, locked = busy,
        title = { Text(title, translate = false) },
        text = { Text(stringResource(R.string.auto_trust_info), Modifier.verticalScroll(rememberScrollState()), translate = false) },
        confirmButton = {
            Button(enabled = !busy && (!permitted || !passwordless && current != null), onClick = {
                if (!permitted) request.launch(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION, Manifest.permission.ACCESS_FINE_LOCATION))
                else current?.let(::update)
            }) {
                val label = when {
                    !permitted -> stringResource(android.R.string.ok)
                    passwordless -> stringResource(R.string.auto_wifi_open)
                    else -> current?.ssid ?: stringResource(R.string.share_wait_trust)
                }
                Text(label, translate = false, maxLines = if (passwordless) Int.MAX_VALUE else 1,
                    overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
            }
        },
        dismissButton = { TextButton(onClick = { confirming = false }) { Text("取消") } },
    )
}
