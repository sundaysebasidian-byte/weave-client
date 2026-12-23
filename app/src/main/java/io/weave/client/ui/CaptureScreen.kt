package io.weave.client.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.PacketCapture
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.TrafficFormat
import java.nio.file.Files
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal interface CaptureSource {
    suspend fun status(): PacketCapture
    suspend fun start(packageName: String, bytes: Long, seconds: Int): PacketCapture
    suspend fun stop(): PacketCapture
    /** Zero when there is no capture file. */
    suspend fun saved(): Long
    suspend fun export(target: Uri)
    suspend fun delete()
}

private class CoreCaptureSource(private val context: Context) : CaptureSource {
    private val api = CoreApi(context)
    private val file = PacketCapture.file(context)
    override suspend fun status() = api.captureStatus()
    override suspend fun start(packageName: String, bytes: Long, seconds: Int): PacketCapture {
        @Suppress("DEPRECATION")
        val uid = withContext(Dispatchers.IO) { context.packageManager.getPackageUid(packageName, 0) }
        return api.startCapture(uid, bytes, seconds)
    }
    override suspend fun stop() = api.stopCapture()
    override suspend fun saved() = withContext(Dispatchers.IO) { if (file.isFile) file.length() else 0L }
    override suspend fun export(target: Uri) = withContext(Dispatchers.IO) {
        require(target.scheme == "content")
        checkNotNull(context.contentResolver.openOutputStream(target, "wt")).use { output ->
            file.inputStream().use { it.copyTo(output) }
        }
        Unit
    }
    override suspend fun delete() = withContext(Dispatchers.IO) { Files.deleteIfExists(file.toPath()); Unit }
}

@Composable
internal fun CaptureScreen(apps: List<InstalledApp>, appsStatus: InstalledAppsStatus, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    CaptureScreen(remember(app) { CoreCaptureSource(app) }, apps, appsStatus, runtime.state == ConnectionState.CONNECTED, onDismiss)
}

@Composable
internal fun CaptureScreen(
    source: CaptureSource, apps: List<InstalledApp>, appsStatus: InstalledAppsStatus, connected: Boolean, onDismiss: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    val visible = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    var app by remember { mutableStateOf<InstalledApp?>(null) }
    var megabytes by remember { mutableIntStateOf(10) }
    var minutes by remember { mutableIntStateOf(5) }
    var picking by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var capture by remember { mutableStateOf<PacketCapture?>(null) }
    var file by remember { mutableLongStateOf(0L) }
    var message by remember { mutableStateOf<Pair<Int, WeaveStatusTone>?>(null) }
    val running = connected && capture?.running == true

    LaunchedEffect(visible, connected, running) {
        while (visible) {
            try {
                capture = if (connected) source.status() else null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                capture = null
            }
            file = source.saved()
            if (!connected) break
            delay(if (capture?.running == true) 1_000 else 3_000)
        }
    }
    fun act(failure: Int, success: Int? = null, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        message = null
        scope.launch {
            try {
                action()
                message = success?.let { it to WeaveStatusTone.POSITIVE }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = failure to WeaveStatusTone.CRITICAL
            } finally {
                busy = false
            }
            file = source.saved()
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.tcpdump.pcap")) { uri ->
        if (uri != null) act(R.string.cap_save_failed, R.string.cap_saved) { source.export(uri) }
    }

    WeaveToolScreen(title = stringResource(R.string.cap_title), onDismiss = onDismiss, secure = true) {
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!connected) WeaveStateBlock(title = stringResource(R.string.rec_need_vpn), icon = Icons.Rounded.SyncAlt, translate = false)
            else {
                WeaveToolSection {
                    FilterChip(app != null, { picking = true }, enabled = !running && !busy, modifier = Modifier.testTag("capture-app"),
                        label = { Text(app?.label ?: stringResource(R.string.cap_app), translate = false) })
                    Text(stringResource(R.string.cap_size), style = MaterialTheme.typography.labelMedium, translate = false)
                    ChoiceChips(listOf(10, 50, 100), megabytes, { "$it MB" }, enabled = !running && !busy) { megabytes = it }
                    Text(stringResource(R.string.cap_time), style = MaterialTheme.typography.labelMedium, translate = false)
                    ChoiceChips(listOf(1, 5, 15), minutes, { "$it min" }, enabled = !running && !busy) { minutes = it }
                }
                val button = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget).testTag("capture-run")
                if (running) OutlinedButton(onClick = { act(R.string.cap_failed) { capture = source.stop() } }, enabled = !busy, modifier = button) {
                    Text(stringResource(R.string.cap_stop), translate = false)
                } else Button(onClick = {
                    app?.let { chosen -> act(R.string.cap_failed) { capture = source.start(chosen.packageName, megabytes * MEGABYTE, minutes * 60) } }
                }, enabled = app != null && !busy, modifier = button) { Text(stringResource(R.string.cap_start), translate = false) }
            }
            message?.let { (text, tone) -> WeaveNotice(if (tone == WeaveStatusTone.CRITICAL) Icons.Rounded.Warning else WeaveIcons.Info,
                stringResource(text), tone, translateMessage = false, modifier = Modifier.testTag("capture-message")) }
            val current = capture?.takeIf { it.startedAt > 0 }
            if (current != null || file > 0) WeaveToolSection {
                if (current != null) {
                    if (current.running) LinearProgressIndicator({ progress(current, System.currentTimeMillis()) }, Modifier.fillMaxWidth())
                    val state = when (current.end.takeIf { !current.running }) {
                        null -> R.string.cap_running
                        PacketCapture.End.SIZE -> R.string.cap_end_size
                        PacketCapture.End.TIME -> R.string.cap_end_time
                        PacketCapture.End.USER -> R.string.cap_end_user
                        PacketCapture.End.TUNNEL -> R.string.cap_end_tunnel
                        PacketCapture.End.STORAGE -> R.string.cap_end_storage
                    }
                    Text(stringResource(state), translate = false, modifier = Modifier.testTag("capture-state"))
                    Text(stringResource(R.string.cap_packets, current.packets.toString(), TrafficFormat.bytes(current.bytes)),
                        style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers), translate = false)
                    if (current.dropped > 0) Text(stringResource(R.string.cap_dropped, current.dropped.toString()),
                        color = weaveToneColor(WeaveStatusTone.CAUTION), style = MaterialTheme.typography.bodySmall, translate = false)
                    if (current.unknown > 0) Text(stringResource(R.string.cap_unknown, current.unknown.toString()),
                        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, translate = false)
                }
                if (!running && file > 0) {
                    Button(onClick = {
                        if (runCatching { export.launch("weave-capture.pcap") }.isFailure) message = R.string.cap_save_failed to WeaveStatusTone.CRITICAL
                    }, enabled = !busy && file > PacketCapture.HEADER_BYTES, modifier = Modifier.fillMaxWidth().testTag("capture-export")) {
                        Text(stringResource(R.string.cap_export, TrafficFormat.bytes(file)), translate = false)
                    }
                    TextButton(onClick = { deleting = true }, enabled = !busy, modifier = Modifier.testTag("capture-delete")) {
                        Text(stringResource(R.string.cap_delete), translate = false)
                    }
                }
            }
            Text(stringResource(R.string.cap_note), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, translate = false)
        }
    }
    if (picking) AppPickerDialog(apps = apps, status = appsStatus, onDismiss = { picking = false },
        onSelect = { name -> app = apps.find { it.packageName == name }; picking = false })
    if (deleting) WeaveDialog(
        onDismissRequest = { deleting = false },
        title = { Text(stringResource(R.string.cap_delete), translate = false) },
        text = { Text(stringResource(R.string.cap_delete_ask), translate = false) },
        confirmButton = {
            TextButton(onClick = { deleting = false; act(R.string.cap_failed) { source.delete() } }, modifier = Modifier.testTag("capture-delete-confirm")) {
                Text(stringResource(R.string.cap_delete), translate = false)
            }
        },
        dismissButton = { TextButton(onClick = { deleting = false }) { Text("取消") } },
    )
}

private const val MEGABYTE = 1L shl 20

/** Whichever limit is closer ends the capture. */
private fun progress(capture: PacketCapture, now: Long): Float = maxOf(
    capture.bytes.toFloat() / capture.limitBytes.coerceAtLeast(1),
    (now - capture.startedAt) / 1000f / capture.limitSeconds.coerceAtLeast(1),
).coerceIn(0f, 1f)
