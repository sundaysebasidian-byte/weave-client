package io.weave.client.ui

import io.weave.client.R

import androidx.compose.ui.res.stringResource

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.ensureActive
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.sp
import io.weave.client.core.diagnostics.AppConnectionTrace
import io.weave.client.core.ipc.CoreClient
import io.weave.client.domain.AppRoute
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun ConnectionTracePanel(routes: List<AppRoute>, mode: RoutingMode,
    defaultTarget: RouteTarget?, onSelect: (AppRoute) -> Unit) {
    val context = LocalContext.current
    val l = rememberAppOwnedCopy()
    var capturing by remember { mutableStateOf(false) }
    var records by remember { mutableStateOf(emptyList<AppConnectionTrace.Entry>()) }
    val needsRouteLabels = records.isNotEmpty()
    var routesByUid by remember(routes, needsRouteLabels) { mutableStateOf(emptyMap<Int, AppRoute>()) }
    var traceError by remember { mutableStateOf(false) }
    val bound by CoreClient.connectionReady.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val traceRequests = remember { TraceSnapshotRequests() }
    val runtime by io.weave.client.core.vpn.VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    var coreEntries by remember { mutableStateOf(emptyList<io.weave.client.core.diagnostics.PrivateCoreConnections.Entry>()) }
    var coreError by remember { mutableStateOf(false) }
    var coreBusy by remember { mutableStateOf(false) }
    var snapshotRevision by remember { mutableStateOf(0L) }
    LaunchedEffect(runtime.revision) { coreEntries = emptyList(); coreError = false; snapshotRevision = 0 }
    LaunchedEffect(snapshotRevision) {
        if (snapshotRevision > 0) { delay(120_000); coreEntries = emptyList(); snapshotRevision = 0 }
    }
    LaunchedEffect(bound) {
        if (!bound) {
            traceRequests.invalidate()
            capturing = false
            records = emptyList()
            traceError = false
        }
    }
    LaunchedEffect(routes, needsRouteLabels) {
        if (!needsRouteLabels) return@LaunchedEffect
        routesByUid = withContext(Dispatchers.IO) {
            indexConnectionTraceRoutes(routes) { packageName ->
                ensureActive()
                runCatching {
                    @Suppress("DEPRECATION")
                    context.packageManager.getApplicationInfo(packageName, 0).uid
                }.getOrNull()
            }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            traceRequests.invalidate()
            if (capturing) CoreClient.stopTrace()
        }
    }
    Column {
        Text(l("内核实际命中"), style = MaterialTheme.typography.titleSmall)
        Text(l("仅手动读取当前活跃连接；不保存域名或地址，结果两分钟后清除。链路按内核返回顺序显示。"), fontSize = 12.sp)
        TextButton(enabled = !coreBusy && runtime.state == io.weave.client.domain.ConnectionState.CONNECTED, onClick = {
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
        // Never squeeze one translation into the remainder of another button's line.
        Column(Modifier.fillMaxWidth().testTag("trace-actions")) {
            TextButton(modifier = Modifier.fillMaxWidth(), enabled = bound, onClick = {
                traceRequests.invalidate()
                val next = !capturing
                val sent = if (next) CoreClient.startTrace() else CoreClient.stopTrace()
                traceError = !sent
                if (sent) { capturing = next; records = emptyList() }
            }) { Text(l(if (capturing) "停止记录" else "开始记录"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
            TextButton(modifier = Modifier.fillMaxWidth(), enabled = capturing, onClick = {
                val request = traceRequests.begin()
                scope.launch {
                    val snapshot = CoreClient.traceSnapshot()
                    if (capturing) traceRequests.publishIfCurrent(request) {
                        traceError = snapshot == null
                        if (snapshot != null) records = snapshot
                    }
                }
            }) {
                Text(l("刷新记录"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center)
            }
            TextButton(modifier = Modifier.fillMaxWidth(), enabled = bound, onClick = {
                traceRequests.invalidate()
                traceError = !CoreClient.clearTrace()
                if (!traceError) records = emptyList()
            }) { Text(l("清除记录"), Modifier.fillMaxWidth(), textAlign = TextAlign.Center) }
        }
        if (traceError) Text(l("无法读取内核连接；请确认 VPN 已连接。"), fontSize = 12.sp)
        records.take(12).forEach { entry ->
            val protocol = if (entry.protocol == 6) "TCP" else if (entry.protocol == 17) "UDP" else entry.protocol.toString()
            val route = routesByUid[entry.uid]
            val target = if (mode == RoutingMode.RULE) route?.target ?: defaultTarget else defaultTarget
            val label = when {
                mode == RoutingMode.DIRECT -> l("直连")
                target == null -> l("未指定应用")
                target.label == INVALID_EXIT_LABEL -> l(target.label)
                target.kind == RouteKind.FIXED || target.kind == RouteKind.GROUP -> target.label
                else -> l(target.label)
            }
            TextButton(enabled = route != null, onClick = { route?.let(onSelect) }) {
                Text("${route?.appName ?: "UID ${entry.uid}"} · $protocol :${entry.port}\n${l("配置出口")} · $label", fontSize = 12.sp)
            }
        }
        if (capturing && !traceError && records.isEmpty()) Text(l("记录已开启；访问目标应用后返回并刷新"), fontSize = 12.sp)
    }
}
