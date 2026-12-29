package io.weave.client.ui

import android.content.Context
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.MaterialTheme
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
import io.weave.client.apps.InstalledAppRepository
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
    var app by rememberToolDraft { mutableStateOf<InstalledApp?>(null) }
    var megabytes by rememberSaveable { mutableIntStateOf(10) }
    var minutes by rememberSaveable { mutableIntStateOf(5) }
    var picking by rememberSaveable { mutableStateOf(false) }
    var deleting by rememberSaveable { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var capture by rememberToolDraft { mutableStateOf<PacketCapture?>(null) }
    var file by rememberToolDraft { mutableLongStateOf(0L) }
    var owner by rememberToolDraft { mutableStateOf<Pair<Long, InstalledApp>?>(null) }
    var message by rememberToolDraft { mutableStateOf<Pair<Int, WeaveStatusTone>?>(null) }
    val running = connected && capture?.running == true

    var statusFailed by remember { mutableStateOf(false) }
    LaunchedEffect(visible, connected, running, busy) {
        while (visible && !busy) {
            try {
                capture = if (connected) source.status() else null
                file = source.saved()
                statusFailed = false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                statusFailed = true
            }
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
                file = source.saved()
                message = success?.let { it to WeaveStatusTone.POSITIVE }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                message = failure to WeaveStatusTone.CRITICAL
            } finally {
                busy = false
            }
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/vnd.tcpdump.pcap")) { uri ->
        if (uri != null) act(R.string.cap_save_failed, R.string.cap_saved) { source.export(uri) }
    }

    WeaveToolScreen(title = stringResource(R.string.cap_title), onDismiss = onDismiss, secure = true) {
        val current = capture?.takeIf { connected && it.startedAt > 0 }
        val details: @Composable ColumnScope.() -> Unit = {
            Column(Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                message?.let { (text, tone) -> WeaveNotice(if (tone == WeaveStatusTone.CRITICAL) Icons.Rounded.Warning else WeaveIcons.Info,
                    stringResource(text), tone, translateMessage = false, modifier = Modifier.testTag("capture-message")) }
                if (current != null) {
                    WeaveToolSection {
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
                }
                if (!running && file > 0 && (!connected || !statusFailed)) {
                    WeaveToolSection(contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp)) {
                        WeaveActionRow(WeaveIcons.Archive, stringResource(R.string.cap_export, TrafficFormat.bytes(file)), {
                            if (runCatching { export.launch("weave-capture.pcap") }.isFailure) message = R.string.cap_save_failed to WeaveStatusTone.CRITICAL
                        }, modifier = Modifier.testTag("capture-export"), enabled = !busy && file > PacketCapture.HEADER_BYTES,
                            translateTitle = false)
                        WeaveActionRow(null, stringResource(R.string.cap_delete), { deleting = true },
                            Modifier.testTag("capture-delete"), enabled = !busy, translateTitle = false)
                    }
                }
            }
        }
        if (!connected) NeedsConnection(details)
        else {
            val chosen = owner?.takeIf { it.first == current?.startedAt }?.second
            val context = LocalContext.current.applicationContext
            LaunchedEffect(visible, current?.startedAt, current?.uid) {
                if (visible && current != null && chosen == null) {
                    val restored = withContext(Dispatchers.IO) {
                        InstalledAppRepository(context).connectionOwner(current.uid)?.appAt(current.startedAt)
                    }
                    if (restored != null) owner = current.startedAt to restored
                }
            }
            var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
            LaunchedEffect(visible, running, current?.startedAt) {
                while (visible && running) {
                    now = System.currentTimeMillis()
                    delay(1_000)
                }
            }
            val elapsed = if (current != null && running) ((now - current.startedAt).coerceAtLeast(0) / 1000) else null
            val timer = if (elapsed != null) "${elapsed / 60}:${(elapsed % 60).toString().padStart(2, '0')}" else "$minutes min"
            val target = if (running) chosen?.label ?: "UID ${capture?.uid}" else app?.label ?: stringResource(R.string.cap_app)
            ToolControls(
                target, timer, running, app != null, stringResource(R.string.cap_note),
                stringResource(R.string.cap_start), stringResource(R.string.cap_stop),
                onStart = {
                    app?.let { selected ->
                        act(R.string.cap_failed) {
                            val started = source.start(selected.packageName, megabytes * MEGABYTE, minutes * 60)
                            owner = started.startedAt to selected
                            capture = started
                        }
                    }
                },
                onStop = { act(R.string.cap_failed) { capture = source.stop() } },
                tag = "capture", enabled = !busy && (!statusFailed || running), reviewFirst = true,
                inputs = {
                    FilterChip(app != null, { picking = true }, enabled = !running && !busy, modifier = Modifier.testTag("capture-app"),
                        label = { Text(target, translate = false) })
                    Text(stringResource(R.string.cap_size), style = MaterialTheme.typography.labelMedium, translate = false)
                    ChoiceChips(listOf(10, 50, 100), megabytes, { "$it MB" }, enabled = !running && !busy) { megabytes = it }
                    Text(stringResource(R.string.cap_time), style = MaterialTheme.typography.labelMedium, translate = false)
                    ChoiceChips(listOf(1, 5, 15), minutes, { "$it min" }, enabled = !running && !busy) { minutes = it }
                    if (picking && !running) AppPickerDialog(apps = apps, status = appsStatus, onDismiss = { picking = false },
                        onSelect = { name -> app = apps.find { it.packageName == name }; picking = false })
                },
            ) {
                when {
                    statusFailed -> ToolActivity(stringResource(R.string.cap_title), false, stringResource(R.string.rec_unreadable))
                    current == null && message?.second == WeaveStatusTone.CRITICAL ->
                        LooseStrands(stringResource(R.string.cap_failed))
                    else -> CapturePlot(current, if (current == null) app else chosen)
                }
                details()
            }
        }
        if (deleting && !running && file > 0 && (!connected || !statusFailed)) WeaveDialog(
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
}

private const val MEGABYTE = 1L shl 20

@Composable
private fun CapturePlot(current: PacketCapture?, app: InstalledApp?) {
    val line = remember { captureSpiral() }
    val scheme = MaterialTheme.colorScheme
    val fraction = current?.let { captureFraction(it.bytes, it.limitBytes) } ?: 0f
    val size = current?.let { TrafficFormat.bytes(it.bytes).replace(".0 ", " ") }
    val limit = current?.limitBytes?.takeIf { it > 0 }?.let { TrafficFormat.bytes(it).replace(".0 ", " ") }
    val summary = listOfNotNull(size, limit).joinToString(" / ").ifEmpty { stringResource(R.string.plot_gap) }
    val description = stringResource(R.string.tool_summary, app?.label ?: stringResource(R.string.cap_title), summary)
    val broken = current?.end == PacketCapture.End.STORAGE || current?.end == PacketCapture.End.TUNNEL
    Box(Modifier.fillMaxWidth().aspectRatio(360f / 290), Alignment.Center) {
        Canvas(Modifier.matchParentSize().testTag("capture-plot").semantics { contentDescription = description }) {
            val gap = if (broken) 310..348 else IntRange.EMPTY
            inkLine(line, scheme.outlineVariant, track = true, gap = gap)
            if (fraction > 0) {
                val i = spiralIndex(line, fraction)
                val ink = if (broken) scheme.error else scheme.onSurface
                inkLine(line, ink, i.toFloat() / (line.count - 1), gap = gap)
                drawCircle(ink, 6.dp.toPx(), toolPoint(line.x[i], line.y[i]))
            }
        }
        if (app != null) RouteAppBadge(rememberRouteIconArtwork(app.packageName, 52.dp), app.monogram,
            app.tint, 52.dp, 52.dp, 15.dp)
    }
    if (size != null) Column {
        ToolNumber(size)
        if (limit != null) ToolCaption(stringResource(R.string.tool_limit, leftToRight(limit)))
    }
}
