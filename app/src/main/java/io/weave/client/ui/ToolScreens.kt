package io.weave.client.ui

import kotlinx.coroutines.NonCancellable
import io.weave.client.core.diagnostics.TrafficArchive
import io.weave.client.core.diagnostics.ForegroundTraffic
import io.weave.client.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.RadioButton
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.FilterList
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.key
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.CoreConnectionsSnapshot
import io.weave.client.core.diagnostics.CoreLogLine
import io.weave.client.core.diagnostics.LogRedactor
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.TrafficFormat
import io.weave.client.subscription.LocalSubscriptionNameLimit
import io.weave.client.subscription.ExternalImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

@Composable
internal fun ExternalImportDialog(
    value: ExternalImport,
    running: Boolean,
    blockedByOtherImport: Boolean,
    error: String?,
    onDismiss: () -> Unit,
    onConfirm: (name: String) -> Unit,
) {
    val suggested = when (value) {
        is ExternalImport.Remote -> value.suggestedName ?: value.host
        is ExternalImport.Document -> value.displayName.orEmpty()
        is ExternalImport.Inline -> ""
    }
    var name by remember(value) { mutableStateOf(LocalSubscriptionNameLimit.truncate(suggested)) }
    WeaveDialog(
        onDismissRequest = { if (!running) onDismiss() },
        title = { Text("导入外部订阅？", fontWeight = FontWeight.Bold) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    when (value) {
                        is ExternalImport.Remote -> "另一个应用请求 Weave 从下面的 HTTPS 地址下载订阅。只有在你信任此来源时才导入。"
                        is ExternalImport.Document -> "另一个应用分享了一个订阅文件。导入前会完整校验，不执行其中的规则或控制面配置。"
                        is ExternalImport.Inline -> "另一个应用分享了一段订阅文本。导入前会完整校验。"
                    },
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                )
                if (value is ExternalImport.Remote) {
                    LiquidGlassPanel(shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("来源", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value.host, fontWeight = FontWeight.SemiBold, translate = false)
                        }
                    }
                }
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = LocalSubscriptionNameLimit.truncate(it) },
                    label = { Text("名称（可选）") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(name) }, enabled = !running && !blockedByOtherImport) {
                if (running) {
                    CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    Spacer(Modifier.width(8.dp))
                }
                Text(if (running) "正在校验" else "导入")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss, enabled = !running) { Text("取消") } },
    )
}

@Composable
internal fun SubscriptionAutoUpdateDialog(
    hours: Int,
    unmeteredOnly: Boolean,
    onDismiss: () -> Unit,
    onSave: (hours: Int, unmeteredOnly: Boolean) -> Unit,
) {
    var selectedHours by rememberSaveable { mutableStateOf(hours) }
    var unmetered by rememberSaveable { mutableStateOf(unmeteredOnly) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val intervals = listOf(0, 6, 12, 24)
    WeaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("自动更新订阅", fontWeight = FontWeight.Bold) },
        text = {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        "只刷新 HTTPS 远程订阅。节点变化通过安全审计后才会生效；影响已固定出口的更新会保留旧版本并提醒你预览。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                    )
                    intervals.forEach { option ->
                        val selected = selectedHours == option
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .heightIn(min = WeaveUiTokens.minTouchTarget)
                                .selectable(selected, role = Role.RadioButton, onClick = { selectedHours = option })
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            RadioButton(selected = selected, onClick = null)
                            Text(
                                if (option == 0) "关闭" else "$option 小时",
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                lineHeight = 24.sp,
                            )
                        }
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = WeaveUiTokens.minTouchTarget)
                            .toggleable(
                                value = unmetered,
                                enabled = selectedHours > 0,
                                role = Role.Switch,
                                onValueChange = { unmetered = it },
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("仅在不计流量的网络", fontWeight = FontWeight.SemiBold)
                            Text("通常是 Wi‑Fi；避免消耗移动数据", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
                        }
                        WeaveSwitch(checked = unmetered, onCheckedChange = null, enabled = selectedHours > 0)
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(selectedHours, unmetered) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** Live view of the core's connection table; destinations stay on screen only. */
@Composable
internal fun ConnectionsScreen(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val api = remember(context.applicationContext) { CoreApi(context.applicationContext) }
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    val archive = remember(context.applicationContext) { TrafficArchive.of(context) }
    ConnectionsWithEvidence(
        archive, onDismiss, { api.connections(latestFirst = true) }, api::close, api::closeAll,
        sessionRevision = runtime.revision.takeIf { runtime.state == ConnectionState.CONNECTED },
        connecting = runtime.state == ConnectionState.CONNECTING,
    )
}

@Composable
internal fun ConnectionsWithEvidence(
    archive: TrafficArchive,
    onDismiss: () -> Unit,
    read: suspend () -> CoreConnectionsSnapshot,
    close: suspend (String) -> Boolean,
    closeAll: suspend () -> Boolean,
    sessionRevision: Long?,
    connecting: Boolean = false,
) {
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var departing by remember { mutableStateOf<ForegroundTraffic?>(null) }
    if (showHistory) {
        TrafficEvidenceScreen(archive, { departing?.finish() }) { departing = null; showHistory = false }
        return
    }
    val sampling = remember(archive, sessionRevision) { ForegroundTraffic(archive) }
    ConnectionsScreen(onDismiss, read, close, closeAll, sessionRevision, connecting, sampling) {
        TextButton(onClick = { departing = sampling; showHistory = true }, modifier = Modifier.testTag("open-traffic-history")) {
            Text(stringResource(R.string.local_traffic_short), translate = false)
        }
    }
}

@Composable
internal fun ConnectionsScreen(
    onDismiss: () -> Unit,
    read: suspend () -> CoreConnectionsSnapshot,
    close: suspend (String) -> Boolean,
    closeAll: suspend () -> Boolean,
    sessionRevision: Long? = 0L,
    connecting: Boolean = false,
    sampling: ForegroundTraffic? = null,
    evidenceAction: @Composable () -> Unit = {},
) {
    if (sessionRevision == null) {
        WeaveToolScreen(title = "实时连接", onDismiss = onDismiss, secure = true, actions = { evidenceAction() }) {
            WeaveStateBlock(title = if (connecting) "正在连接" else "未连接", loading = connecting)
        }
        return
    }
    key(sessionRevision) { ConnectedSessionScreen(onDismiss, read, close, closeAll, sampling, evidenceAction) }
}

@Composable
private fun ConnectedSessionScreen(
    onDismiss: () -> Unit,
    read: suspend () -> CoreConnectionsSnapshot,
    close: suspend (String) -> Boolean,
    closeAll: suspend () -> Boolean,
    sampling: ForegroundTraffic?,
    evidenceAction: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var connections by remember { mutableStateOf<List<CoreConnection>>(emptyList()) }
    var totals by remember { mutableStateOf<Pair<Long?, Long?>?>(null) }
    var error by remember { mutableStateOf(false) }
    var paused by rememberSaveable { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var confirmCloseAll by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var closeFailed by remember { mutableStateOf(false) }
    var readRevision by remember { mutableLongStateOf(0L) }
    val keyboard = LocalSoftwareKeyboardController.current
    // Until the first core answer arrives the list is unknown, not empty.
    var loaded by remember { mutableStateOf(false) }
    var labels by remember { mutableStateOf<Map<Int, String>>(emptyMap()) }
    var uninspected by remember { mutableIntStateOf(0) }
    val displayReads = remember { ConnectionDisplayReads() }
    val rateHistory = remember { ConnectionRateHistory() }
    var rate by remember { mutableStateOf<ConnectionRateDisplay?>(null) }
    val listState = rememberLazyListState()
    val reading = !paused && !listState.isScrollInProgress && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    fun refresh() {
        paused = false
        readRevision++
    }
    fun closeConnections(id: String? = null) {
        if (closing) return
        closing = true
        closeFailed = false
        scope.launch {
            try {
                val succeeded = if (id == null) closeAll() else close(id)
                closeFailed = !succeeded
                displayReads.disconnected(succeeded) {
                    if (id == null) uninspected = 0
                    connections = if (id == null) emptyList() else connections.filterNot { it.id == id }
                    loaded = true
                    error = false
                }
            } finally {
                closing = false
            }
        }
    }
    LaunchedEffect(reading, readRevision, sampling) {
        // A paused or scrolled-away interval is not a measurement window.
        rateHistory.reset()
        rate = null
        if (reading && loaded) delay(180)
        var gap = false
        try {
            while (reading) {
                displayReads.read(
                    load = read,
                    publishSnapshot = { result ->
                        result.onSuccess { snapshot ->
                            connections = snapshot.connections
                            uninspected = snapshot.uninspected
                            totals = snapshot.uploadTotal to snapshot.downloadTotal
                            error = false
                            rate = rateHistory.record(
                                snapshot.uploadTotal, snapshot.downloadTotal, SystemClock.elapsedRealtime(),
                            )
                        }.onFailure {
                            error = true
                            gap = true
                            rateHistory.reset()
                            rate = null
                        }
                    },
                    resolveLabels = { snapshot ->
                        if (sampling != null) withContext(Dispatchers.IO) {
                            try {
                                if (gap) sampling.finish()
                                sampling.accept(snapshot)
                            } catch (_: java.io.IOException) {
                                // Storage failure cannot break the existing live list.
                            }
                        }
                        gap = false
                        resolveConnectionAppLabels(snapshot.connections, labels.keys) { uid ->
                            appLabel(context, uid)
                        }
                    },
                    publishLabels = { added ->
                        labels = mergeConnectionLabels(labels, added, connections)
                    },
                    markLoaded = { loaded = true },
                )
                delay(2_000)
            }
        } finally {
            if (sampling != null) withContext(NonCancellable + Dispatchers.IO) {
                try { sampling.finish() } catch (_: java.io.IOException) { }
            }
        }
    }
    val term = query.trim()
    val filtered = if (term.isEmpty()) connections else {
        val owner = remember(connections, labels, term) { Any() }
        val project = remember(owner) { { check: () -> Unit -> filterConnectionRows(connections, term, labels, check) } }
        rememberNodeProjection(connections.size, owner, project, asyncAbove = 128)
    }
    val visible = filtered.orEmpty()
    val subtitle = remember(totals, connections.size, uninspected, filtered == null, visible.size) {
        totals?.let { (upload, download) ->
            val count = connectionCountText(connections.size, uninspected, filtered?.size)
            "↑ ${upload?.let(TrafficFormat::bytes) ?: "—"} · ↓ ${download?.let(TrafficFormat::bytes) ?: "—"} · $count"
        }
    }
    WeaveToolScreen(
        title = "实时连接",
        subtitle = subtitle,
        onDismiss = onDismiss,
        secure = true,
        actions = {
            evidenceAction()
            IconButton(onClick = { paused = !paused }) {
                Icon(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause, localizedContentDescription(if (paused) "继续" else "暂停"))
            }
            IconButton(onClick = { confirmCloseAll = true }, enabled = connections.isNotEmpty() && !error && !closing) {
                Icon(Icons.Rounded.DeleteOutline, localizedContentDescription("断开全部"))
            }
        },
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it.take(100) },
            label = { Text("按应用、域名或规则筛选") },
            trailingIcon = {
                if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                    Icon(Icons.Rounded.Close, localizedContentDescription("清除"))
                }
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { keyboard?.hide() }),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
        )
        if (closeFailed) {
            WeaveNotice(Icons.Rounded.Warning, "断开连接失败", WeaveStatusTone.CRITICAL,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
        }
        if (paused && loaded) {
            Text("连接列表已暂停",
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (error && connections.isNotEmpty()) {
            WeaveStateBlock(title = "无法读取内核连接；请确认 VPN 已连接。", icon = Icons.Rounded.Warning,
                tone = WeaveStatusTone.CRITICAL, actionLabel = "重试", onAction = ::refresh)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().weaveScrollRefreshRate(listState),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (loaded && term.isEmpty() && connections.isNotEmpty()) {
                item(key = "overview", contentType = "overview") {
                    val liveRate = rate.takeIf { reading }
                    ConnectionsOverview(connections, labels, liveRate?.samples.orEmpty(), liveRate?.current)
                }
            }
            if (visible.isEmpty()) {
                item(key = "state", contentType = "state") {
                    when {
                        error && connections.isEmpty() -> WeaveStateBlock(
                            title = "无法读取内核连接；请确认 VPN 已连接。",
                            icon = Icons.Rounded.Warning,
                            tone = WeaveStatusTone.CRITICAL,
                            actionLabel = "重试",
                            onAction = ::refresh,
                        )
                        // Never claim "no connections" before the core has answered once.
                        !loaded -> WeaveStateBlock(
                            title = if (paused) "连接列表已暂停" else "正在读取内核连接…",
                            loading = reading,
                            actionLabel = "继续".takeIf { paused },
                            onAction = ::refresh,
                        )
                        filtered == null -> WeaveStateBlock(title = "正在读取内核连接…", loading = true)
                        connections.isNotEmpty() -> WeaveStateBlock(
                            title = if (uninspected > 0) stringResource(R.string.connections_partial_no_match) else "没有匹配的连接",
                            icon = Icons.Rounded.FilterList,
                            actionLabel = "清除",
                            onAction = { query = "" },
                        )
                        uninspected > 0 -> WeaveStateBlock(title = stringResource(R.string.connections_partial_empty), icon = Icons.Rounded.Info,
                            actionLabel = "重试", onAction = ::refresh)
                        else -> WeaveStateBlock(title = "当前没有活动连接", icon = Icons.Rounded.SyncAlt)
                    }
                }
            }
            items(visible, key = { it.id }, contentType = { "connection" }) { connection ->
                ConnectionRow(
                    connection = connection,
                    appName = connectionAppLabel(connection, labels[connection.uid]),
                    closeEnabled = !closing && !error,
                    onClose = { closeConnections(connection.id) },
                )
            }
        }
    }
    if (confirmCloseAll) {
        WeaveDialog(
            onDismissRequest = { confirmCloseAll = false },
            title = { Text("断开全部连接？") },
            text = { Text("活动连接会立即断开。") },
            confirmButton = { TextButton(enabled = !error && connections.isNotEmpty() && !closing, onClick = {
                confirmCloseAll = false
                closeConnections()
            }) { Text("断开全部") } },
            dismissButton = { TextButton(onClick = { confirmCloseAll = false }) { Text("取消") } },
        )
    }
}


/** Live throughput, the route split and the heaviest apps of the inspected connections. */
@Composable
private fun ConnectionsOverview(
    connections: List<CoreConnection>,
    labels: Map<Int, String>,
    rateSamples: List<Long>,
    currentRate: Pair<Long, Long>?,
) {
    val direct = weaveToneColor(WeaveStatusTone.POSITIVE)
    val reject = weaveToneColor(WeaveStatusTone.CRITICAL)
    val unknown = MaterialTheme.colorScheme.outline
    val shares = remember(connections, direct, reject, unknown) {
        connectionRouteCounts(connections).map { (kind, count) ->
            WeaveShare(
                label = kind.label,
                value = count.toLong(),
                valueText = count.toString(),
                color = when (kind) {
                    ConnectionRouteKind.DIRECT -> direct
                    ConnectionRouteKind.REJECT -> reject
                    ConnectionRouteKind.UNKNOWN -> unknown
                },
            )
        }
    }
    val leaders = remember(connections, labels) {
        connectionTrafficLeaders(connections, { connectionAppLabel(it, labels[it.uid]) }).map {
            WeaveRank(it.key, it.label, it.bytes, TrafficFormat.bytes(it.bytes))
        }
    }
    WeaveToolSection(modifier = Modifier.testTag("connections-overview")) {
        if (currentRate != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        "↓ ${TrafficFormat.rate(currentRate.second)}",
                        fontWeight = FontWeight.SemiBold,
                        fontSize = 18.sp,
                        lineHeight = 22.sp,
                        style = MaterialTheme.typography.titleMedium.merge(TabularNumbers).copy(textDirection = TextDirection.Ltr),
                        translate = false,
                    )
                    Text(
                        "↑ ${TrafficFormat.rate(currentRate.first)}",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        style = MaterialTheme.typography.labelMedium.merge(TabularNumbers).copy(textDirection = TextDirection.Ltr),
                        translate = false,
                    )
                }
                Spacer(Modifier.width(14.dp))
                WeaveAreaSparkline(
                    samples = rateSamples,
                    modifier = Modifier.weight(1f).height(44.dp),
                )
            }
        }
        WeaveShareBar(shares)
        if (leaders.isNotEmpty()) {
            WeaveInsetDivider()
            WeaveRankBars(leaders)
        }
    }
}

/** The controller may return more rows than we inspect. Never call a filtered prefix the whole list. */
internal fun connectionCountText(inspected: Int, uninspected: Int, matches: Int?): String {
    val population = inspected.toLong() + uninspected
    return when {
        matches == null -> "…/$population"
        uninspected == 0 && matches == inspected -> "$inspected"
        else -> "$matches/$population"
    }
}

@Composable
internal fun ConnectionRow(
    connection: CoreConnection, appName: String, closeEnabled: Boolean = true, onClose: () -> Unit,
) {
    LiquidGlassPanel(shape = RoundedCornerShape(18.dp), modifier = Modifier.fillMaxWidth()) {
        BoxWithConstraints(
            Modifier.fillMaxWidth().padding(start = 14.dp, top = 12.dp, bottom = 12.dp, end = 4.dp),
        ) {
            val closeSize = 48.dp
            val titleStyle = LocalTextStyle.current.copy(
                fontWeight = FontWeight.SemiBold,
                textDirection = TextDirection.Ltr,
            )
            val measurer = rememberTextMeasurer()
            val destination = connection.destination.ifBlank { localizedContentDescription("未知") }
            val titleWidth = remember(measurer, destination, titleStyle) {
                measurer.measure(destination, style = titleStyle, softWrap = false, maxLines = 1).size.width
            }
            val closeWidth = with(LocalDensity.current) { closeSize.roundToPx() }
            val fit = ConnectionEndpointFit.choose(titleWidth, constraints.maxWidth, closeWidth)
            val title: @Composable () -> Unit = {
                // Keep IP punctuation and ports together and leave the literal value available to semantics.
                val content: @Composable (Modifier) -> Unit = { modifier ->
                    androidx.compose.material3.Text(
                        destination, modifier = modifier, style = titleStyle,
                        softWrap = false, maxLines = 1,
                    )
                }
                if (fit == ConnectionEndpointFit.SCROLL) {
                    // Start at the address prefix even when the surrounding screen is RTL.
                    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                        content(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()))
                    }
                } else {
                    content(Modifier)
                }
            }
            val close: @Composable () -> Unit = {
                IconButton(onClick = onClose, enabled = closeEnabled, modifier = Modifier.size(closeSize)) {
                    Icon(Icons.Rounded.Close, localizedContentDescription("断开连接"))
                }
            }

            if (fit == ConnectionEndpointFit.INLINE) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        title()
                        ConnectionRowDetails(connection, appName)
                    }
                    close()
                }
            } else {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    title()
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            ConnectionRowDetails(connection, appName)
                        }
                        close()
                    }
                }
            }
        }
    }
}

@Composable
private fun ConnectionRowDetails(connection: CoreConnection, appName: String) {
    Text(
        if (connection.network.isBlank()) appName else "$appName · ${connection.network.uppercase()}",
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 12.sp,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        translate = false,
    )
    Text(
        remember(connection.rule, connection.chain) { ConnectionRowLabel.format(connection.rule, connection.chain) },
        color = MaterialTheme.colorScheme.secondary,
        fontSize = 11.sp,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        translate = false,
    )
    Text(
        remember(connection.hasMeasuredUpload, connection.hasMeasuredDownload, connection.uploadBytes, connection.downloadBytes) {
            ConnectionTrafficLabel.format(
                if (connection.hasMeasuredUpload) TrafficFormat.bytes(connection.uploadBytes) else "—",
                if (connection.hasMeasuredDownload) TrafficFormat.bytes(connection.downloadBytes) else "—",
            )
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        fontSize = 11.sp,
        style = MaterialTheme.typography.bodySmall.merge(TabularNumbers).copy(textDirection = TextDirection.Ltr),
        translate = false,
    )
}

// Cache a failed lookup as blank; the row can still show the process supplied by the core.
private fun appLabel(context: Context, uid: Int): String = runCatching {
    val manager = context.packageManager
    val packageName = manager.getPackagesForUid(uid)?.singleOrNull() ?: return@runCatching ""
    manager.getApplicationLabel(manager.getApplicationInfo(packageName, 0)).toString()
}.getOrDefault("")

/**
 * Temporary core log viewer. Nothing is written to disk; copying always uses the redacted form.
 */
@Composable
internal fun LogsScreen(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val api = remember { CoreApi(context.applicationContext) }
    LogsScreen(onDismiss, api::streamLogs)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun LogsScreen(
    onDismiss: () -> Unit,
    streamLogs: suspend (String, (CoreLogLine) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val lines = remember { mutableStateListOf<VisibleLogLine>() }
    val scope = rememberCoroutineScope()
    val language = LocalWeaveLanguage.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var nextLineId by remember { mutableLongStateOf(0L) }
    var level by rememberSaveable { mutableStateOf("info") }
    var copyJob by remember { mutableStateOf<kotlinx.coroutines.Job?>(null) }
    var followsTail by remember { mutableStateOf(true) }
    var userPaused by rememberSaveable { mutableStateOf(false) }
    var redacted by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    val running = !userPaused && !error
    var collectionEpoch by remember { mutableLongStateOf(0L) }
    val listState = rememberLazyListState()
    val dragged by listState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragged) { if (dragged) followsTail = false }
    val collectionLevel = level
    val requestedEpoch = collectionEpoch
    val shouldCollect = running && lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    LaunchedEffect(collectionLevel, shouldCollect, requestedEpoch) {
        val stillCurrent = { !userPaused && !error && collectionEpoch == requestedEpoch }
        if (!shouldCollect || !stillCurrent()) return@LaunchedEffect
        watchCoreLogCollection(
            collect = {
                // The socket callback runs on IO. Keep the buffer bounded and apply rows on Main.
                channelFlow {
                    streamLogs(collectionLevel) { line ->
                        if (trySendBlocking(line).isClosed) {
                            throw kotlinx.coroutines.CancellationException("Log collection ended")
                        }
                    }
                }.buffer(64).collectCurrentLogBatches(stillCurrent) { batch ->
                    Snapshot.withMutableSnapshot {
                        // A singleton already has its row; don't allocate a mapped batch for it.
                        if (batch.size == 1) lines.add(VisibleLogLine(nextLineId++, batch[0]))
                        else lines.addAll(batch.map { VisibleLogLine(nextLineId++, it) })
                        if (lines.size > MAX_LOG_LINES) lines.removeRange(0, lines.size - MAX_LOG_LINES)
                    }
                }
            },
            stillCurrent = stillCurrent,
            onStopped = { error = true },
        )
    }
    // Sequence keys keep repeated messages distinct when the bounded window rotates.
    // The index is read here, with the rows this composition shows: a batch that lands before the
    // list recomposes must not send the scroll past the items the list knows about.
    val lastIndex = lines.lastIndex
    LaunchedEffect(lines.lastOrNull()?.id, followsTail) {
        if (followsTail && lastIndex >= 0) listState.scrollToItem(lastIndex)
    }
    WeaveToolScreen(
        title = "内核日志",
        subtitle = "只在内存中保留最近 $MAX_LOG_LINES 行；关闭后清除",
        onDismiss = onDismiss,
        secure = true,
        actions = {
            IconButton(onClick = {
                collectionEpoch++
                if (error) error = false else userPaused = !userPaused
            }) {
                Icon(if (running) Icons.Rounded.Pause else Icons.Rounded.PlayArrow, localizedContentDescription(if (running) "暂停" else "继续"))
            }
            IconButton(onClick = {
                if (copyJob != null) return@IconButton
                val retained = lines.toList()
                val job = scope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
                    try {
                        val text = withContext(Dispatchers.Default) {
                            val owner = coroutineContext
                            retained.joinToString("\n") { row ->
                                owner.ensureActive()
                                "[${row.line.level}] ${LogRedactor.redact(row.line.message)}"
                            }
                        }
                        val status = if (copyRedacted(context, text)) "已复制脱敏日志" else "无法写入剪贴板，请重试"
                        Toast.makeText(context, localizeWeaveText(status, language), Toast.LENGTH_SHORT).show()
                    } finally {
                        if (copyJob === coroutineContext[kotlinx.coroutines.Job]) copyJob = null
                    }
                }
                copyJob = job
                job.start()
            }, enabled = lines.isNotEmpty() && copyJob == null) {
                Icon(Icons.Rounded.ContentCopy, localizedContentDescription("复制脱敏日志"))
            }
            IconButton(onClick = {
                collectionEpoch++
                copyJob?.cancel()
                copyJob = null
                lines.clear()
                followsTail = true
            }, enabled = lines.isNotEmpty()) {
                Icon(Icons.Rounded.DeleteOutline, localizedContentDescription("清除"))
            }
        },
    ) {
        // Level chips wrap instead of overflowing at narrow widths or large font scales.
        androidx.compose.foundation.layout.FlowRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 20.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            CoreApi.LEVELS.forEach { option ->
                FilterChip(
                    selected = level == option,
                    onClick = {
                        if (level != option) {
                            collectionEpoch++
                            copyJob?.cancel()
                            copyJob = null
                            lines.clear()
                            followsTail = true
                            level = option
                            error = false
                        }
                    },
                    label = { Text(option, translate = false) },
                )
            }
        }
        Row(
            Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget)
                .toggleable(redacted, role = Role.Switch, onValueChange = { redacted = it })
                .padding(horizontal = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("隐藏 IP 地址", modifier = Modifier.weight(1f), fontSize = 13.sp)
            WeaveSwitch(checked = redacted, onCheckedChange = null)
        }
        LogLevelOverview(lines, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
        if (!followsTail && lines.isNotEmpty()) {
            TextButton(onClick = { followsTail = true }, modifier = Modifier.padding(horizontal = 20.dp)) {
                Text("跳到最新日志")
            }
        }
        if (error) {
            WeaveNotice(
                icon = Icons.Rounded.Warning,
                message = "无法读取内核日志；请确认 VPN 已连接。",
                tone = WeaveStatusTone.CRITICAL,
                actionLabel = "重试",
                onAction = { collectionEpoch++; error = false },
                modifier = Modifier.padding(horizontal = 20.dp),
            )
        } else if (!running && lines.isNotEmpty()) {
            Text("日志已暂停",
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else if (lines.isEmpty()) {
            WeaveStateBlock(
                title = if (running) "正在等待内核日志…" else "日志已暂停",
                icon = Icons.Rounded.Info,
                loading = shouldCollect,
            )
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().weaveScrollRefreshRate(listState),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
        ) {
            items(lines, key = { it.id }, contentType = { "log-line" }) { row ->
                val line = row.line
                val label = remember(line, redacted) {
                    "${line.level.uppercase().take(4)}  ${if (redacted) LogRedactor.redact(line.message) else line.message}"
                }
                val marker = logLevelColor(line.level)
                Text(
                    label,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    color = when (line.level) {
                        "error" -> MaterialTheme.colorScheme.error
                        "warning" -> MaterialTheme.colorScheme.tertiary
                        else -> MaterialTheme.colorScheme.onSurface
                    },
                    translate = false,
                    modifier = Modifier
                        .padding(vertical = 1.dp)
                        .drawBehind {
                            val width = 2.5.dp.toPx()
                            val x = if (layoutDirection == LayoutDirection.Rtl) size.width - width else 0f
                            drawRoundRect(
                                color = marker,
                                topLeft = Offset(x, 1.dp.toPx()),
                                size = Size(width, (size.height - 2.dp.toPx()).coerceAtLeast(0f)),
                                cornerRadius = CornerRadius(width / 2f, width / 2f),
                            )
                        }
                        .padding(start = 9.dp, top = 1.dp, bottom = 1.dp),
                )
            }
        }
    }
}

private data class VisibleLogLine(val id: Long, val line: CoreLogLine)

@Composable
private fun logLevelColor(level: String): Color = when (level) {
    "error" -> MaterialTheme.colorScheme.error
    "warning" -> MaterialTheme.colorScheme.tertiary
    "info" -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.outline
}

/** How the retained window splits across levels; recomputed only when the window changes. */
@Composable
private fun LogLevelOverview(lines: List<VisibleLogLine>, modifier: Modifier = Modifier) {
    val counts by remember(lines) {
        derivedStateOf { logLevelCounts(lines, CoreApi.LEVELS) { it.line.level } }
    }
    if (counts.isEmpty()) return
    val error = logLevelColor("error")
    val warning = logLevelColor("warning")
    val info = logLevelColor("info")
    val debug = logLevelColor("debug")
    // Most severe first, so a single error is never hidden behind a long info run.
    val shares = counts.sortedByDescending { CoreApi.LEVELS.indexOf(it.first) }.map { (level, count) ->
        WeaveShare(
            label = level.uppercase(),
            value = count.toLong(),
            valueText = count.toString(),
            color = when (level) {
                "error" -> error
                "warning" -> warning
                "info" -> info
                else -> debug
            },
            translateLabel = false,
        )
    }
    WeaveShareBar(shares, modifier = modifier, height = 6.dp)
}

private const val MAX_LOG_LINES = 500

private fun copyRedacted(context: Context, text: String): Boolean {
    val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
    val clip = ClipData.newPlainText("Weave", text)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        clip.description.extras = PersistableBundle().apply { putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true) }
    }
    return runCatching { clipboard.setPrimaryClip(clip) }.isSuccess
}
