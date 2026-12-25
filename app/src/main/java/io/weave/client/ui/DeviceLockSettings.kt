package io.weave.client.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import io.weave.client.DeviceLock
import io.weave.client.MainActivity
import io.weave.client.R
import kotlinx.coroutines.launch

@Composable
private fun SecureDeviceAction() {
    val context = LocalContext.current
    var failed by remember { mutableStateOf(false) }
    Button(onClick = {
        failed = runCatching { context.startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }.isFailure
    }) { Text(stringResource(R.string.auto_secure), translate = false) }
    if (failed) Text(stringResource(R.string.network_settings_unavailable), translate = false)
}

/** Only saveable UI state survives removal. Authentication always belongs to the current Activity. */
@Composable
internal fun LockableContent(locked: Boolean, lockScreen: @Composable () -> Unit, content: @Composable () -> Unit) {
    val state = rememberSaveableStateHolder()
    if (locked) lockScreen() else state.SaveableStateProvider("unlocked", content)
}

@Composable
internal fun UnlockScreen(lock: DeviceLock) {
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val secure = remember(lifecycle) { lock.secure() }
    val title = stringResource(R.string.auto_unlock)
    val password = stringResource(R.string.ovpn_password)
    var attempted by remember { mutableStateOf(false) }
    LaunchedEffect(lifecycle, secure) {
        if (!attempted && lifecycle == Lifecycle.State.RESUMED && secure) {
            attempted = true
            lock.authenticate(title, password)
        }
    }
    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Icon(WeaveIcons.Lock, null, Modifier.size(48.dp), tint = MaterialTheme.colorScheme.primary)
            Spacer(Modifier.height(16.dp))
            if (secure) Button(onClick = { lock.authenticate(title, password) }, enabled = !lock.prompting,
                modifier = Modifier.heightIn(min = 48.dp).testTag("unlock-weave")) {
                Text(title, translate = false)
            } else SecureDeviceAction()
        }
    }
}

@Composable
internal fun DeviceLockSettings(close: () -> Unit) {
    val activity = LocalActivity.current as? MainActivity ?: return
    val lock = activity.deviceLock
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    val secure = remember(lifecycle) { lock.secure() }
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    WeavePage(stringResource(R.string.auto_lock), close, secure = true, translateTitle = false) {
        WeaveToolSection {
            if (!secure) SecureDeviceAction()
            else ChoiceChips(listOf(-1, 0, 1, 5, 15), lock.minutes, { value ->
                when (value) {
                    -1 -> stringResource(R.string.net_off)
                    0 -> stringResource(R.string.auto_now)
                    else -> stringResource(R.string.auto_minutes, value)
                }
            }, enabled = !busy) { value ->
                busy = true
                scope.launch {
                    failed = !lock.configure(value)
                    busy = false
                }
            }
            if (failed) Text(stringResource(R.string.power_failed), translate = false)
        }
    }
}
