package io.weave.client.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowForwardIos
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.apps.ConnectionOwner
import io.weave.client.apps.InstalledApp
import io.weave.client.apps.InstalledAppRepository
import io.weave.client.core.diagnostics.AppConnectionTrace
import io.weave.client.core.ipc.CoreClient
import io.weave.client.domain.AppRoute
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.RetainedConfiguration
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal data class TraceSelection(val app: InstalledApp, val entry: AppConnectionTrace.Entry)

private data class TracePage(
    val rows: List<AppConnectionTrace.Entry>,
    val owners: Map<Int, ConnectionOwner?>,
)

@Composable
internal fun ConnectionTracePanel(routes: List<AppRoute>, mode: RoutingMode,
    defaultTarget: RouteTarget?, onSelect: (TraceSelection) -> Unit) {
    val context = LocalContext.current
    val l = rememberAppOwnedCopy()
    val deadline by CoreClient.traceDeadline.collectAsState()
    val capturing = deadline != 0L
    var page by remember(deadline) { mutableStateOf<TracePage?>(null) }
    var traceError by remember(deadline) { mutableStateOf(false) }
    val bound by CoreClient.connectionReady.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val traceRequests = remember(deadline) { TraceSnapshotRequests() }
    val runtime by io.weave.client.core.vpn.VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    var coreEntries by remember(bound, runtime.revision) { mutableStateOf(emptyList<io.weave.client.core.diagnostics.PrivateCoreConnections.Entry>()) }
    var coreError by remember(bound, runtime.revision) { mutableStateOf(false) }
    var coreBusy by remember { mutableStateOf(false) }
    var snapshotRevision by remember(bound, runtime.revision) { mutableLongStateOf(0L) }
    LaunchedEffect(snapshotRevision) {
        if (snapshotRevision > 0) { delay(120_000); coreEntries = emptyList(); snapshotRevision = 0 }
    }
    DisposableEffect(Unit) {
        onDispose { CoreClient.stopTrace() }
    }
    Column {
        Text(l("内核实际命中"), style = MaterialTheme.typography.titleSmall)
        Text(l("仅手动读取当前活跃连接；不保存域名或地址，结果两分钟后清除。链路按内核返回顺序显示。"), fontSize = 12.sp)
        TextButton(enabled = bound && !coreBusy && runtime.state == ConnectionState.CONNECTED, onClick = {
            if (coreBusy) return@TextButton
            val expectedRevision = runtime.revision
            coreBusy = true
            scope.launch {
                val result = withContext(Dispatchers.IO) { runCatching {
                    io.weave.client.core.diagnostics.PrivateCoreConnections.read(context)
                } }
                if (io.weave.client.core.vpn.VpnRuntimeState.snapshot.value.revision == expectedRevision) {
                    coreEntries = result.getOrDefault(emptyList())
                    coreError = result.isFailure
                    snapshotRevision++
                }
                coreBusy = false
            }
        }) { Text(l("读取实际命中")) }
        if (coreError) Text(stringResource(R.string.trace_retry), fontSize = 12.sp)
        coreEntries.forEach { entry ->
            Text("${entry.app} · ${entry.protocol}\n${entry.rule} · ${entry.chain.joinToString(" ← ")}", fontSize = 12.sp)
        }
        if (!coreError && snapshotRevision > 0 && coreEntries.isEmpty()) Text(l("当前无活跃连接证据"), fontSize = 12.sp)
        Text(l("应用连接记录"), style = MaterialTheme.typography.titleSmall)
        Text(stringResource(R.string.trace_scope),
            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val canStart = bound && runtime.state == ConnectionState.CONNECTED && android.os.Build.VERSION.SDK_INT >= 29
        // Never squeeze one translation into the remainder of another button's line.
        Column(Modifier.fillMaxWidth().testTag("trace-actions")) {
            TextButton(modifier = Modifier.fillMaxWidth(), enabled = capturing || canStart, onClick = {
                traceRequests.invalidate()
                val sent = if (capturing) CoreClient.stopTrace() else CoreClient.startTrace()
                traceError = !sent
            }) { Text(l(if (capturing) "停止记录" else "开始记录"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
            TextButton(modifier = Modifier.fillMaxWidth(), enabled = capturing, onClick = {
                val requestedDeadline = deadline
                val request = traceRequests.begin()
                scope.launch {
                    val rows = CoreClient.traceSnapshot()?.take(12)
                    if (requestedDeadline != CoreClient.traceDeadline.value) return@launch
                    val result = rows?.let {
                        withContext(Dispatchers.IO) {
                            val apps = InstalledAppRepository(context.applicationContext)
                            val owners = rows.mapTo(linkedSetOf()) { it.uid }.associateWith { uid ->
                                ensureActive()
                                apps.connectionOwner(uid)
                            }
                            TracePage(rows, owners)
                        }
                    }
                    if (requestedDeadline != CoreClient.traceDeadline.value) return@launch
                    traceRequests.publishIfCurrent(request) {
                        traceError = result == null
                        if (result != null) page = result
                    }
                }
            }) {
                Text(l("刷新记录"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            }
            TextButton(modifier = Modifier.fillMaxWidth(), enabled = capturing, onClick = {
                traceRequests.invalidate()
                traceError = !CoreClient.clearTrace()
                if (!traceError) page = null
            }) { Text(l("清除记录"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
        }
        if (traceError) Text(l("无法读取内核连接；请确认 VPN 已连接。"), fontSize = 12.sp)
        val current = page
        ConnectionTraceRows(current?.rows.orEmpty(), current?.owners, routes, mode, defaultTarget,
            runtime.retainedConfiguration, onSelect)
        if (capturing && !traceError && current?.rows.isNullOrEmpty()) {
            Text(l(if (current == null) "记录已开启；访问目标应用后返回并刷新" else "当前无活跃连接证据"), fontSize = 12.sp)
        }
    }
}

@Composable
internal fun ConnectionTraceRows(
    records: List<AppConnectionTrace.Entry>,
    owners: Map<Int, ConnectionOwner?>?,
    routes: List<AppRoute>,
    mode: RoutingMode,
    defaultTarget: RouteTarget?,
    retained: RetainedConfiguration?,
    onSelect: (TraceSelection) -> Unit,
) {
    val l = rememberAppOwnedCopy()
    if (retained != null) {
        Text("${l("新配置未生效")} · ${l("原配置")} · ${l(retained.mode.label)}",
            fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
    }
    if (records.isEmpty()) return
    val icons = rememberPickerIcons()
    var routeIndex by remember(routes, owners) { mutableStateOf<Map<Int, AppRoute>?>(null) }
    LaunchedEffect(routes, owners) {
        if (owners == null) return@LaunchedEffect
        routeIndex = withContext(Dispatchers.Default) {
            indexConnectionTraceRoutes(routes, owners.keys) { uid ->
                owners[uid]?.app?.let { arrayOf(it.packageName) }
            }
        }
    }
    for (entry in records) {
        val protocol = when (entry.protocol) {
            6 -> "TCP"
            17 -> "UDP"
            else -> entry.protocol.toString()
        }
        val app = owners?.get(entry.uid)?.appAt(entry.atMillis)
        val target = if (mode == RoutingMode.RULE) routeIndex?.get(entry.uid)?.target ?: defaultTarget else defaultTarget
        val exit = when {
            retained != null || owners == null -> null
            mode == RoutingMode.DIRECT -> l("直连")
            mode == RoutingMode.RULE && (app == null || routeIndex == null) -> null
            target == null -> l("尚未选择出口")
            target.label == INVALID_EXIT_LABEL -> l(target.label)
            target.kind == RouteKind.FIXED || target.kind == RouteKind.GROUP -> target.label
            else -> l(target.label)
        }
        val supported = entry.protocol == 6 || entry.protocol == 17
        val action = if (app != null && supported) {
            Modifier.clip(RoundedCornerShape(14.dp)).clickable(role = Role.Button) {
                onSelect(TraceSelection(app, entry))
            }
        } else Modifier
        Row(
            modifier = Modifier.fillMaxWidth().then(action).padding(vertical = 8.dp, horizontal = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (app != null) PickerAppIcon(app, icons)
            Column(Modifier.weight(1f)) {
                Text(app?.label ?: "UID ${entry.uid}", color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text("$protocol :${entry.port}", color = MaterialTheme.colorScheme.primary,
                    style = MaterialTheme.typography.labelMedium.copy(textDirection = TextDirection.Ltr))
                if (exit != null) Text("${l("配置出口")} · $exit",
                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (app != null && supported) {
                Icon(Icons.AutoMirrored.Rounded.ArrowForwardIos, null, Modifier.size(14.dp),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
