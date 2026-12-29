package io.weave.client.ui

import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.LocalActivity
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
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
    }, modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.capsuleButton)) {
        Text(stringResource(R.string.auto_secure), translate = false)
    }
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
        Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            ToolStage(bar = {
                if (secure) Button(onClick = { lock.authenticate(title, password) }, enabled = !lock.prompting,
                    modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.capsuleButton).testTag("unlock-weave")) {
                    Text(title, translate = false)
                } else Column { SecureDeviceAction() }
            }) { LockPicture(true, null) }
        }
    }
}

/** The shackle closes when the lock is on. */
@Composable
private fun LockPicture(closed: Boolean, description: String?) {
    val open by animateFloatAsState(if (closed) 0f else 1f, WeaveMotion.settle(), label = "shackle")
    val line = remember { OneStroke(260) }
    val ink = MaterialTheme.colorScheme.onSurface
    // Landscape phones: leave room for the status below the picture.
    val short = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() } < 480.dp
    Canvas(Modifier.widthIn(max = if (short) 260.dp else 420.dp).fillMaxWidth().aspectRatio(2f)
        .then(if (description == null) Modifier else Modifier.semantics { contentDescription = description })) {
        line.padlock(open)
        inkLine(line, ink)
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
    val label: @Composable (Int) -> String = { value ->
        when (value) {
            -1 -> stringResource(R.string.net_off)
            0 -> stringResource(R.string.auto_now)
            else -> stringResource(R.string.auto_minutes, value)
        }
    }
    val title = stringResource(R.string.auto_lock)
    // A saved timeout cannot protect anything once the system screen lock is gone.
    val minutes = if (secure) lock.minutes else -1
    WeaveToolScreen(title = title, translateTitle = false, onDismiss = close, secure = true) {
        ToolStage(bar = {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                if (failed) ToolCaption(stringResource(R.string.power_failed))
                if (!secure) SecureDeviceAction()
                else ChoiceChips(listOf(-1, 0, 1, 5, 15), lock.minutes, label, enabled = !busy) { value ->
                    busy = true
                    scope.launch {
                        failed = !lock.configure(value)
                        busy = false
                    }
                }
            }
        }) {
            LockPicture(minutes >= 0, stringResource(R.string.tool_summary, title, label(minutes)))
            ToolNumber(label(minutes), Modifier.padding(horizontal = 20.dp), numeric = false)
        }
    }
}
