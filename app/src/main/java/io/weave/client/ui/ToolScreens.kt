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
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PersistableBundle
import android.os.SystemClock
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.ContentCopy
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.key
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
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.apps.InstalledAppRepository
import io.weave.client.core.ipc.CoreClient
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.CoreConnection
import io.weave.client.core.diagnostics.CoreConnectionsSnapshot
import io.weave.client.core.diagnostics.CoreLogLine
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.TrafficFormat
import io.weave.client.subscription.LocalSubscriptionNameLimit
import io.weave.client.subscription.ExternalImport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableIntStateOf
import kotlinx.coroutines.channels.trySendBlocking
import kotlinx.coroutines.flow.buffer
import kotlinx.coroutines.flow.channelFlow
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
    var name by rememberToolDraft(value) { mutableStateOf(LocalSubscriptionNameLimit.truncate(suggested)) }
    WeaveFormSheet(
        locked = running,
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
                    LiquidGlassPanel(shape = RoundedCornerShape(WeaveUiTokens.radiusSmall), modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(12.dp)) {
                            Text("来源", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(value.host, fontWeight = FontWeight.SemiBold, translate = false)
                        }
                    }
                }
                PrivateInput {
                    OutlinedTextField(
                        value = name,
                        onValueChange = { name = LocalSubscriptionNameLimit.truncate(it) },
                        label = { Text("名称（可选）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                error?.let { Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
            }
        },
        confirmButton = {
            Button(onClick = { onConfirm(name) }, enabled = !running && !blockedByOtherImport) {
                if (running) {
                    WeaveBusy(modifier = Modifier.size(16.dp))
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
    WeaveFormSheet(
        onDismissRequest = onDismiss,
        title = { Text("自动更新订阅", fontWeight = FontWeight.Bold) },
        text = {
            androidx.compose.runtime.CompositionLocalProvider(androidx.compose.ui.platform.LocalDensity provides density) {
                Column(
                    Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Column {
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
                                WeaveChoiceMark(selected)
                                Text(
                                    if (option == 0) "关闭" else "$option 小时",
                                    modifier = Modifier.weight(1f),
                                    maxLines = 1,
                                    lineHeight = 24.sp,
                                )
                            }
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
                        }
                        WeaveSwitch(checked = unmetered, onCheckedChange = null, enabled = selectedHours > 0)
                    }
                }
            }
        },
        confirmButton = { Button(onClick = { onSave(selectedHours, unmetered) }) { Text("保存") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

/** Leave room for the list even when the keyboard, long notices or large fonts shrink the window. */
@Composable
internal fun DiagnosticControls(reserveRows: Boolean, content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val limit = if (reserveRows) maxHeight * 0.6f else maxHeight
        Column(Modifier.fillMaxWidth().heightIn(max = limit).verticalScroll(rememberScrollState())) {
            content()
        }
    }
}

/** Live view of the core's connection table; destinations stay on screen only. */
@Composable
internal fun ConnectionsScreen(nodes: List<io.weave.client.domain.ProxyNode> = emptyList(), onDismiss: () -> Unit) {
    val context = LocalContext.current
    val api = remember(context.applicationContext) { CoreApi(context.applicationContext) }
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    val archive = remember(context.applicationContext) { TrafficArchive.of(context) }
    ConnectionsWithEvidence(
        archive, onDismiss, { api.connections(latestFirst = true) }, api::close, api::closeAll,
        sessionRevision = runtime.revision.takeIf { runtime.state == ConnectionState.CONNECTED },
        connecting = runtime.state == ConnectionState.CONNECTING,
        memory = api::streamMemory, nodes = nodes, readApp = api::appConnections, liveApi = api,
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
    memory: suspend ((Long) -> Unit) -> Unit = {},
    nodes: List<io.weave.client.domain.ProxyNode> = emptyList(),
    readApp: suspend (Int) -> CoreConnectionsSnapshot = { read() },
    liveApi: CoreApi? = null,
) {
    val catalog by androidx.compose.runtime.produceState<io.weave.client.core.diagnostics.TrafficNodes?>(null, nodes) {
        value = withContext(Dispatchers.Default) { io.weave.client.core.diagnostics.TrafficNodes(nodes) }
    }
    var showHistory by rememberSaveable { mutableStateOf(false) }
    var departing by remember { mutableStateOf<ForegroundTraffic?>(null) }
    if (showHistory) {
        TrafficEvidenceScreen(archive, { departing?.finish() }, { departing = null; showHistory = false }, catalog)
        return
    }
    val sampling = remember(archive, sessionRevision, catalog) { ForegroundTraffic(archive, catalog) }
    ConnectionsScreen(onDismiss, read, close, closeAll, sessionRevision, connecting, sampling, memory, readApp, liveApi) {
        HeaderActionButton(WeaveIcons.Pulse, stringResource(R.string.local_traffic_short),
            { departing = sampling; showHistory = true }, modifier = Modifier.testTag("open-traffic-history"))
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
    memory: suspend ((Long) -> Unit) -> Unit = {},
    readApp: suspend (Int) -> CoreConnectionsSnapshot = { read() },
    liveApi: CoreApi? = null,
    evidenceAction: @Composable () -> Unit = {},
) {
    if (sessionRevision == null) {
        WeaveToolScreen(title = "实时连接", onDismiss = onDismiss, secure = true, actions = { evidenceAction() }) {
            if (connecting) WeaveStateBlock(title = "正在连接", loading = true) else NeedsConnection()
        }
        return
    }
    key(sessionRevision) {
        ConnectedSessionScreen(
            onDismiss, read, close, closeAll, sampling, memory, readApp, evidenceAction, liveApi, sessionRevision,
        )
    }
}

@Composable
private fun ObserveLiveOwners(api: CoreApi, revision: Long, measuring: Boolean) {
    // A paused list still supports an explicit close. Keep its identities, but stop observing
    // new sockets in the VPN process until the user resumes the list.
    DisposableEffect(api, revision) {
        api.observeOwners(revision)
        onDispose { api.observeOwners(null) }
    }
    val ready by CoreClient.connectionReady.collectAsState()
    if (measuring && ready) DisposableEffect(revision) {
        CoreClient.observeConnectionOwners(revision)
        onDispose { CoreClient.observeConnectionOwners(null) }
    }
}

@Composable
private fun ConnectedSessionScreen(
    onDismiss: () -> Unit,
    read: suspend () -> CoreConnectionsSnapshot,
    close: suspend (String) -> Boolean,
    closeAll: suspend () -> Boolean,
    sampling: ForegroundTraffic?,
    memory: suspend ((Long) -> Unit) -> Unit,
    readApp: suspend (Int) -> CoreConnectionsSnapshot,
    evidenceAction: @Composable () -> Unit,
    liveApi: CoreApi?,
    revision: Long,
) {
    val context = LocalContext.current.applicationContext
    val apps = remember(context) { InstalledAppRepository(context) }
    val scope = rememberCoroutineScope()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var connections by rememberToolDraft(revision) { mutableStateOf<List<CoreConnection>>(emptyList()) }
    var totals by rememberToolDraft(revision) { mutableStateOf<Pair<Long, Long>?>(null) }
    var error by rememberToolDraft(revision) { mutableStateOf(false) }
    // A live filter can contain private hostnames. Keep it in memory with the session.
    var paused by rememberSaveable { mutableStateOf(false) }
    var query by rememberToolDraft { mutableStateOf("") }
    var criteria by rememberSaveable(stateSaver = androidx.compose.runtime.saveable.listSaver(
        save = { listOf(it.order.name, it.transport.name, it.route?.name.orEmpty()) },
        restore = { SocketOptions(SocketOrder.valueOf(it[0]), transport = Transport.valueOf(it[1]),
            route = it[2].takeIf(String::isNotEmpty)?.let(ConnectionRouteKind::valueOf)) },
    )) { mutableStateOf(SocketOptions()) }
    var selectedUid by rememberSaveable { mutableStateOf<Int?>(null) }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var flow by rememberToolDraft(revision) { mutableStateOf(trafficFlow(emptyList())) }
    val exitColors = rememberExitColors()
    var selectedFlow by rememberToolDraft(revision) { mutableStateOf<FlowSelection?>(null) }
    var detail by rememberToolDraft(revision) { mutableStateOf<CoreConnection?>(null) }
    var byApp by rememberSaveable { mutableStateOf(false) }
    val grouped = byApp && selectedUid == null
    // Keep the poller alive across edits, but prepare the next snapshot for the current filters.
    val unknownApp = stringResource(R.string.library_unknown)
    val options by androidx.compose.runtime.rememberUpdatedState(criteria.copy(
        flow = flow.filter(selectedFlow), uid = selectedUid,
        matchUnknown = query.isNotBlank() && unknownApp.contains(query.trim(), ignoreCase = true),
    ))
    var confirmCloseAll by rememberSaveable { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var closeFailed by remember { mutableStateOf(false) }
    var readRevision by remember { mutableLongStateOf(0L) }
    val keyboard = LocalSoftwareKeyboardController.current
    // Until the first core answer arrives the list is unknown, not empty.
    var loaded by rememberToolDraft(revision) { mutableStateOf(false) }
    var labels by rememberToolDraft(revision) { mutableStateOf<Map<Int, ConnectionLabel>>(emptyMap()) }
    var prepared by remember { mutableStateOf<ConnectionMatches?>(null) }
    var uninspected by rememberToolDraft(revision) { mutableIntStateOf(0) }
    val displayReads = remember { ConnectionDisplayReads() }
    DisposableEffect(context) {
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addDataScheme("package")
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                // Invalidate even during a lookup, including cached unknown or shared owners.
                displayReads.packagesChanged()
                if (selectedUid != null) selectedUid = null
                if (selectedFlow?.app != null) selectedFlow = null
                val uid = intent.getIntExtra(Intent.EXTRA_UID, -1)
                if (uid >= 0 && uid !in labels) return
                labels = if (uid < 0) emptyMap() else labels - uid
                prepared = null
            }
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    val rateHistory = remember { ConnectionRateHistory() }
    var rate by remember { mutableStateOf<ConnectionRateDisplay?>(null) }
    val flatState = rememberLazyListState()
    val groupState = rememberLazyListState()
    val listState = when {
        grouped -> groupState
        selectedUid != null -> androidx.compose.runtime.key(selectedUid) { rememberLazyListState() }
        else -> flatState
    }
    val resumed = lifecycle.isAtLeast(Lifecycle.State.RESUMED)
    val measuring = !paused && resumed
    val reading = measuring && !listState.isScrollInProgress
    if (liveApi != null && resumed && Build.VERSION.SDK_INT >= 29) ObserveLiveOwners(liveApi, revision, measuring)
    var memoryBytes by remember { mutableStateOf<Long?>(null) }
    LaunchedEffect(measuring, readRevision) {
        memoryBytes = null
        if (measuring) try {
            memory { memoryBytes = it }
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // The list itself reports that the core cannot be reached.
        }
        memoryBytes = null
    }
    fun refresh() {
        paused = false
        readRevision++
    }
    fun canClose() = connections.isNotEmpty() && !closing && !error
    fun publishFlow(next: TrafficFlow) {
        exitColors.slots.observe(next.observedExits)
        flow = next
        if (next.filter(selectedFlow) == null) selectedFlow = null
    }
    fun removeClosed(keep: (CoreConnection) -> Boolean) {
        val remaining = connections.filter(keep)
        connections = remaining
        prepared = null
        scope.launch {
            val next = withContext(Dispatchers.Default) { trafficFlow(remaining) }
            if (connections == remaining) publishFlow(next)
        }
    }
    fun closeConnections(id: String? = null) {
        if (!canClose()) return
        closing = true
        closeFailed = false
        scope.launch {
            try {
                val succeeded = if (id == null) closeAll() else close(id)
                closeFailed = !succeeded
                displayReads.disconnected(succeeded) {
                    if (id == null) uninspected = 0
                    removeClosed { id != null && it.id != id }
                    loaded = true
                    error = false
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                closeFailed = true
            } finally {
                closing = false
            }
        }
    }
    fun closeApp(uid: Int) {
        val expected = labels[uid] ?: return
        if (!canClose() || expected.installedAt == null) return
        closing = true
        scope.launch {
            try {
                val snapshot = readApp(uid)
                val installed = withContext(Dispatchers.IO) { apps.connectionOwner(uid) }
                check(lifecycle.isAtLeast(Lifecycle.State.RESUMED) && labels[uid] === expected &&
                    expected.sameInstallation(installed?.app?.packageName, installed?.installedAt))
                val ids = ownedConnectionIds(snapshot.connections, uid, expected)
                val closed = io.weave.client.core.diagnostics.closeSharedConnections(ids) { id ->
                    lifecycle.isAtLeast(Lifecycle.State.RESUMED) && labels[uid] === expected && close(id)
                }
                closeFailed = !closed || snapshot.uninspected != 0 || ids.size != snapshot.connections.count { it.uid == uid }
                displayReads.disconnected(closed) {
                    val removed = ids.toHashSet()
                    removeClosed { it.id !in removed }
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                closeFailed = true
            } finally {
                closing = false
                readRevision++
            }
        }
    }
    LaunchedEffect(reading, readRevision, sampling) {
        var speeds = ConnectionSpeeds()
        // A paused or scrolled-away interval is not a measurement window.
        rateHistory.reset()
        rate = null
        if (reading && loaded) delay(180)
        var gap = false
        try {
            while (reading) {
                var pending: ConnectionMatches? = null
                var pendingFlow = flow
                var mergedLabels: Map<Int, ConnectionLabel>? = null
                displayReads.read(
                    load = {
                        val raw = read()
                        val snapshot = withContext(Dispatchers.Default) {
                            val rows = speeds.sample(raw.connections, SystemClock.elapsedRealtime())
                            pendingFlow = trafficFlow(rows)
                            raw.copy(connections = rows)
                        }
                        val term = query.trim()
                        val nextOptions = options.copy(flow = pendingFlow.filter(selectedFlow))
                        pending = when {
                            term.isEmpty() && nextOptions == SocketOptions() -> null
                            connections == snapshot.connections -> prepared
                            else -> ConnectionMatches.prepare(snapshot.connections, term, labels, nextOptions)
                        }
                        snapshot
                    },
                    publishSnapshot = { result ->
                        result.onSuccess { snapshot ->
                            connections = snapshot.connections
                            publishFlow(pendingFlow)
                            prepared = pending
                            uninspected = snapshot.uninspected
                            totals = snapshot.uploadTotal to snapshot.downloadTotal
                            error = false
                            rate = rateHistory.record(
                                snapshot.uploadTotal, snapshot.downloadTotal, SystemClock.elapsedRealtime(),
                            )
                        }.onFailure {
                            error = true
                            gap = true
                            speeds = ConnectionSpeeds()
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
                        val added = resolveConnectionAppLabels(snapshot.connections, labels.keys) { uid ->
                            val owner = apps.connectionOwner(uid)
                            val installed = owner?.installedAt?.takeIf { it > 0 }?.let(java.time.Instant::ofEpochMilli)
                            ConnectionLabel(owner?.app?.label.orEmpty(), installed, owner?.app?.packageName)
                        }
                        if (added.isNotEmpty()) {
                            val merged = mergeConnectionLabels(labels, added, connections)
                            mergedLabels = merged
                            pending = ConnectionMatches.prepare(connections, query.trim(), merged, options)
                        }
                        added
                    },
                    publishLabels = {
                        mergedLabels?.let { merged ->
                            labels = merged
                            prepared = pending
                        }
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
    val filtered = rememberFilteredConnections(connections, term, labels, prepared, options)
    val visible = filtered.orEmpty()
    val allBytes = if (grouped) remember(connections) { measuredTraffic(connections) } else 0.0
    val groups = if (grouped && filtered != null) {
        val order = options.order
        val project = remember(visible, labels, order) {
            { check: () -> Unit -> groupSockets(visible, labels, order, check) }
        }
        // Keep the current group anchors while a refresh resolves newly seen UIDs.
        val groupScope = remember(options, term) { Any() }
        rememberNodeProjection(visible.size, groupScope, project, asyncAbove = 0)
    } else null
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val subtitle = remember(totals, connections.size, uninspected, filtered == null, visible.size, rtl) {
        connectionSummaryLabel(totals, connections.size, uninspected, filtered?.size, rtl)
    }
    // Beside the actions there is no room for the totals once the text is enlarged.
    val window = androidx.compose.ui.platform.LocalWindowInfo.current
    val ownLine = with(LocalDensity.current) { fontScale > 1.15f || window.containerSize.width.toDp() < 400.dp }
    WeaveToolScreen(
        title = "实时连接",
        subtitle = subtitle.takeUnless { ownLine },
        fullWidthSubtitle = if (subtitle == null || !ownLine) null else ({ ConnectionSummary(subtitle) }),
        onDismiss = { if (selectedUid != null) selectedUid = null else onDismiss() },
        secure = true,
        actions = {
            evidenceAction()
            HeaderActionButton(if (paused) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                localizedContentDescription(if (paused) "继续" else "暂停"), { paused = !paused })
            HeaderActionButton(Icons.Rounded.DeleteOutline, localizedContentDescription("断开全部"),
                { confirmCloseAll = true }, enabled = canClose())
        },
    ) {
        LocalRulePanel.current()
        DiagnosticControls(reserveRows = true) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                val grouping = stringResource(R.string.auto_group_apps)
                FilterChip(
                    selected = byApp,
                    onClick = {
                        selectedFlow = null
                        if (selectedUid != null) selectedUid = null else byApp = !byApp
                    },
                    modifier = Modifier.weight(1f, fill = false).minimumInteractiveComponentSize().testTag("socket-apps")
                        .semantics { if (selectedUid == null) contentDescription = grouping },
                    label = {
                        val apps = stringResource(R.string.net_apps)
                        Text(selectedUid?.let { "$apps  /  UID $it  ×" } ?: apps, translate = false,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    },
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    SocketTools(criteria) { criteria = it }
                    IconButton({
                        if (query.isEmpty()) searchOpen = !searchOpen else keyboard?.hide()
                    }, Modifier.size(48.dp).testTag("socket-search")) {
                        Icon(WeaveIcons.Search, localizedContentDescription("按应用、域名或规则筛选"),
                            Modifier.size(WeaveUiTokens.iconSize),
                            tint = if (searchOpen || query.isNotEmpty()) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            if (searchOpen || query.isNotEmpty()) PrivateInput {
                LibrarySearchField("按应用、域名或规则筛选", "socket-query", query,
                    { query = boundedSearchInput(it, 100) }, { keyboard?.hide() }, autoFocus = true)
            }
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
                WeaveStateBlock(title = stringResource(R.string.rec_unreadable), translate = false, icon = Icons.Rounded.Warning,
                    tone = WeaveStatusTone.CRITICAL, actionLabel = "重试", onAction = ::refresh)
            }
        }
        val overview = !grouped && selectedUid == null && loaded && connections.isNotEmpty() &&
            (term.isEmpty() || selectedFlow != null) && (flow.bands.isNotEmpty() || rate != null || memoryBytes != null)
        if (visible.isNotEmpty() && (!grouped || groups != null)) {
            KeepConnectionPosition(listState, visible, groups, overview)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().weaveScrollRefreshRate(listState),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(if (grouped) 8.dp else 0.dp),
        ) {
            if (overview) {
                item(key = ConnectionListSlot.OVERVIEW, contentType = "overview") {
                    val liveRate = rate.takeIf { reading }
                    ConnectionsOverview(flow, labels, selectedFlow, liveRate, memoryBytes, exitColors) { selectedFlow = it }
                }
            }
            if (visible.isEmpty()) {
                item(key = ConnectionListSlot.STATE, contentType = "state") {
                    when {
                        error && connections.isEmpty() -> WeaveStateBlock(
                            title = stringResource(R.string.rec_unreadable), translate = false,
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
                            title = "没有匹配的连接", singleStroke = true,
                            actionLabel = "清除",
                            onAction = { query = ""; criteria = SocketOptions(); selectedUid = null; selectedFlow = null },
                        )
                        else -> WeaveStateBlock(title = "当前没有活动连接", singleStroke = true)
                    }
                }
            }
            if (grouped && visible.isNotEmpty()) {
                if (groups == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else items(groups, key = { "app:${it.uid}" }) { group ->
                    val uid = group.uid
                    val identified = group.label != null && group.label == labels[uid]?.text
                    val closeGroup: (() -> Unit)? = if (uid != null && identified && canClose()) {
                        { closeApp(uid) }
                    } else null
                    SocketGroupRow(group, allBytes, closeGroup) { selectedUid = it }
                }
            } else itemsIndexed(visible, key = { _, connection -> connection.id }, contentType = { _, _ -> "connection" }) { index, connection ->
                val exit = connection.flowExit
                val bytes = connection.trafficBytes
                val value = when {
                    !connection.hasMeasuredCounters -> "—"
                    connection.bytesPerSecond != null && reading -> TrafficFormat.rate(connection.bytesPerSecond).replace(".0 ", " ")
                    else -> TrafficFormat.bytes(bytes).replace(".0 ", " ")
                }
                val label = labels[connection.uid]
                val app = connectionAppLabel(connection, label, unknownApp)
                DiagnosticRow(
                    connectionHost(connection.destination).ifBlank { unknownApp }, value,
                    stringResource(R.string.plot_connection, app, connection.destination, exit.label(),
                        if (connection.hasMeasuredCounters) TrafficFormat.bytes(bytes).replace(".0 ", " ") else "—") +
                        if (connection.bytesPerSecond != null && reading && connection.hasMeasuredCounters) " $value" else "",
                    { detail = connection }, packageName = label?.takeIf { it.appliesTo(connection) }?.packageName,
                    unknown = connection.uid <= 0, blocked = exit.kind == ConnectionRouteKind.REJECT, live = true,
                    first = index == 0, last = index == visible.lastIndex,
                )
            }
        }
        detail?.let { original ->
            val current = connections.find { it.id == original.id && it.startedAt == original.startedAt }
            val row = current ?: original
            ConnectionDetails(row, connectionAppLabel(row, labels[row.uid], unknownApp), canClose() && current != null,
                { detail = null }, { closeConnections(row.id) })
        }
        if (confirmCloseAll) {
            WeaveDialog(
                onDismissRequest = { confirmCloseAll = false },
                title = { Text("断开全部连接？") },
                text = { Text("活动连接会立即断开。") },
                confirmButton = { TextButton(enabled = canClose(), onClick = {
                    confirmCloseAll = false
                    closeConnections()
                }) { Text("断开全部") } },
                dismissButton = { TextButton(onClick = { confirmCloseAll = false }) { Text("取消") } },
            )
        }
    }
}

@Composable
internal fun rememberFilteredConnections(
    rows: List<CoreConnection>, term: String, labels: Map<Int, ConnectionLabel>, prepared: ConnectionMatches?,
    options: SocketOptions = SocketOptions(),
): List<CoreConnection>? {
    if (term.isEmpty() && options == SocketOptions()) return rows
    // Counter updates and new sockets arrive together with their matches, without a loading frame.
    prepared?.forDisplay(rows, term, labels, options)?.let { return it }
    val owner = remember(rows, labels, term, options) { Any() }
    val project = remember(owner) { { check: () -> Unit -> options.project(rows, term, labels, check) } }
    val threshold = if (options.order == SocketOrder.DEFAULT) LIVE_SEARCH_ASYNC_THRESHOLD else 0
    return rememberNodeProjection(rows.size, owner, project, asyncAbove = threshold)
}

@Composable
internal fun ConnectionSummary(label: String) {
    BoxWithConstraints(
        Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal).padding(bottom = 8.dp),
    ) {
        val style = MaterialTheme.typography.bodySmall.merge(TabularNumbers).copy(
            fontSize = 12.sp, lineHeight = 16.sp,
            textDirection = if (LocalLayoutDirection.current == LayoutDirection.Rtl) TextDirection.Rtl else TextDirection.Ltr,
        )
        val measurer = rememberTextMeasurer()
        // Keep the count with the download, even when both byte totals fit without it.
        val text = remember(label, style, measurer, constraints.maxWidth) {
            val width = measurer.measure(label, style = style, softWrap = false).size.width
            if (width <= constraints.maxWidth) label else label.replaceFirst(" · ", "\n")
        }
        androidx.compose.material3.Text(
            text, Modifier.fillMaxWidth().testTag("connection-summary"), style = style,
            color = LocalMonetPainting.current?.ink ?: MaterialTheme.colorScheme.onSurfaceVariant, softWrap = false,
        )
    }
}

@Composable
private fun ConnectionsOverview(
    flow: TrafficFlow, labels: Map<Int, ConnectionLabel>, selection: FlowSelection?,
    rate: ConnectionRateDisplay?, memoryBytes: Long?, exitColors: ExitColors, select: (FlowSelection?) -> Unit,
) {
    var details by rememberSaveable { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth().padding(bottom = 12.dp).testTag("connections-overview"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        rate?.current?.let { current ->
            val total = saturatedSum(current.first, current.second)
            ToolNumber(TrafficFormat.rate(total).replace(".0 ", " "),
                Modifier.testTag("total-rate").clickable(role = Role.Button,
                    onClickLabel = stringResource(R.string.more_actions)) { details = !details })
        }
        if (flow.bands.isNotEmpty()) TrafficFlowChart(flow, labels, selection, exitColors, select)
        selection?.exit?.let { exit -> ToolCaption(exit.label()) }
        if (details) rate?.current?.let { current ->
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(ConnectionTrafficLabel.format(TrafficFormat.rate(current.first), TrafficFormat.rate(current.second)),
                    Modifier.weight(3f), translate = false, style = MaterialTheme.typography.labelSmall.merge(TabularNumbers))
                WeaveAreaSparkline(rate.samples, Modifier.weight(1f).height(26.dp))
            }
        }
        if (memoryBytes != null) {
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.testTag("core-memory")) {
                Text(stringResource(R.string.core_memory), Modifier.weight(1f), translate = false,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelSmall)
                Text(TrafficFormat.bytes(memoryBytes), translate = false,
                    style = MaterialTheme.typography.labelSmall.merge(TabularNumbers).copy(textDirection = TextDirection.Ltr))
            }
        }
    }
}

@Composable
private fun ConnectionDetails(
    row: CoreConnection, app: String, enabled: Boolean, dismiss: () -> Unit, close: () -> Unit,
) {
    val chain = row.chain.ifEmpty { listOfNotNull(row.observedTerminal) }
    val started = row.startedAtInstant?.takeIf { it >= java.time.Instant.EPOCH && it <= java.time.Instant.now() }?.toEpochMilli()
    val seed = ConnectionSeed(row.destination, row.network, row.uid, started ?: 0L, chain)
    DiagnosticSheet(row.destination.ifBlank { stringResource(R.string.library_unknown) }, dismiss, seed,
        close = close, closeEnabled = enabled) {
        val speed = row.bytesPerSecond?.takeIf { row.hasMeasuredCounters }?.let { TrafficFormat.rate(it).replace(".0 ", " ") }
        Text(listOfNotNull(app, row.network.uppercase(), speed?.let(::leftToRight)).filter(String::isNotBlank).joinToString(" · "), translate = false)
        ConnectionMetrics(
            row.uploadBytes, row.downloadBytes, row.hasMeasuredCounters,
            durationMs = started?.let { (System.currentTimeMillis() - it).coerceAtLeast(0) },
            established = started?.let { WeaveMetric(stringResource(R.string.rec_started), recordClock(it)) },
        )
        ConnectionPath(connectionHost(row.destination), row.rule, chain)
    }
}

/**
 * Temporary core log viewer. Nothing is written to disk; copying always uses the redacted form.
 */
@Composable
internal fun LogsScreen(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val api = remember { CoreApi(context.applicationContext) }
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    LogsScreen(onDismiss, runtime.state == ConnectionState.CONNECTED, api::streamLogs)
}

@OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)
@Composable
internal fun LogsScreen(
    onDismiss: () -> Unit,
    connected: Boolean = true,
    streamLogs: suspend (String, (CoreLogLine) -> Unit) -> Unit,
) {
    val context = LocalContext.current
    val lines = remember { mutableStateListOf<VisibleLogLine>() }
    val scope = rememberCoroutineScope()
    val language = LocalWeaveLanguage.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsState()
    var nextLineId by remember { mutableLongStateOf(0L) }
    var level by rememberSaveable { mutableStateOf("info") }
    var copying by remember { mutableStateOf(false) }
    val copy = remember(scope) { PendingLogCopy(scope) { copying = it } }
    var followsTail by remember { mutableStateOf(true) }
    var userPaused by rememberSaveable { mutableStateOf(false) }
    var redacted by remember { mutableStateOf(true) }
    var view by rememberToolDraft { mutableStateOf(LogView()) }
    var error by remember { mutableStateOf(false) }
    var collectionEpoch by remember { mutableLongStateOf(0L) }
    val listState = rememberLazyListState()
    // A short swipe can begin and end inside one frame. Observe the actual start event.
    LaunchedEffect(listState) {
        listState.interactionSource.interactions.collect { if (it is DragInteraction.Start) followsTail = false }
    }
    fun clearRows() {
        collectionEpoch++
        copy.cancel()
        lines.clear()
        followsTail = true
    }
    val running = connected && !userPaused && !error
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
                        val firstId = nextLineId
                        if (batch.size == 1) lines.add(VisibleLogLine(firstId, batch[0]))
                        else lines.addAll(batch.mapIndexed { index, row -> VisibleLogLine(firstId + index, row) })
                        nextLineId = firstId + batch.size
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
    val retained = lines.toList()
    val matches = remember(retained, view, redacted) { view.project(retained, redacted) }
    val repeats = remember(matches, view.fold) { view.repetitions(matches) }
    val shown = remember(matches, repeats) {
        if (repeats.isEmpty()) matches else matches.filter { repeats[it.id] != 0 }
    }
    if (followsTail && shown.isNotEmpty()) {
        val lastIndex = shown.lastIndex
        LaunchedEffect(shown[lastIndex].id, lastIndex) {
            if (followsTail) listState.scrollToItem(lastIndex)
        }
    }
    WeaveToolScreen(
        title = "内核日志",
        onDismiss = onDismiss,
        secure = true,
        actions = {
            if (!connected && lines.isEmpty()) return@WeaveToolScreen
            val notice = LocalDialogNotice.current
            HeaderActionButton(if (running) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                localizedContentDescription(if (running) "暂停" else "继续"), onClick = {
                collectionEpoch++
                if (error) error = false else userPaused = !userPaused
            })
            HeaderActionButton(Icons.Rounded.ContentCopy, localizedContentDescription("复制脱敏日志"), onClick = {
                if (shown.isEmpty()) return@HeaderActionButton
                copy.start(redact = { redactedResults(shown, repeats) { ensureActive() } }) { text ->
                    val status = if (copyRedacted(context, text)) "已复制脱敏日志" else "无法写入剪贴板，请重试"
                    notice.show(localizeWeaveText(status, language))
                }
            }, enabled = shown.isNotEmpty() && !copying)
            HeaderActionButton(Icons.Rounded.DeleteOutline, localizedContentDescription("清除"), ::clearRows,
                enabled = lines.isNotEmpty())
        },
    ) {
        if (!connected && lines.isEmpty()) {
            NeedsConnection()
            return@WeaveToolScreen
        }
        DiagnosticControls(reserveRows = lines.isNotEmpty()) {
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
                                clearRows()
                                level = option
                                error = false
                            }
                        },
                        label = { Text(stringResource(logLevelLabel(option)), translate = false) },
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget)
                    .toggleable(redacted, role = Role.Switch, onValueChange = { copy.cancel(); redacted = it })
                    .padding(horizontal = 20.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (shown.isNotEmpty()) DiagnosticExportButton(R.string.auto_logs, "weave-log.txt", "text/plain", icon = true) {
                    io.weave.client.core.diagnostics.diagnosticLog(matches.map { it.line })
                }
                LogTools(view) { copy.cancel(); view = it; followsTail = true }
                Text("隐藏 IP 地址", modifier = Modifier.weight(1f), fontSize = 13.sp)
                WeaveSwitch(checked = redacted, onCheckedChange = null)
            }
            LogLevelOverview(lines, modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp))
            if (view != LogView()) {
                TextButton(onClick = { copy.cancel(); view = LogView(); followsTail = true }, modifier = Modifier.padding(horizontal = 20.dp)) {
                    Text(stringResource(R.string.library_results, shown.size, retained.size), translate = false)
                }
            }
            if (!followsTail && shown.isNotEmpty()) {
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
                    icon = WeaveIcons.Info,
                    loading = shouldCollect,
                )
            }
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().weaveScrollRefreshRate(listState),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 10.dp),
        ) {
            items(shown, key = { it.id }, contentType = { "log-line" }) { row ->
                val line = row.line
                val count = repeats[row.id]
                val label = remember(row, redacted, count) {
                    val prefix = if (count == null) "" else "×$count  "
                    "$prefix${line.level.uppercase().take(4)}  ${row.message(redacted)}"
                }
                val marker = logLevelColor(line.level)
                Text(
                    label,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall,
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


@Composable
private fun logLevelColor(level: String): Color = when (level) {
    "error" -> MaterialTheme.colorScheme.error
    "warning" -> MaterialTheme.colorScheme.tertiary
    "info" -> MaterialTheme.colorScheme.primary
    else -> MaterialTheme.colorScheme.outline
}

@Composable
private fun LogLevelOverview(lines: List<VisibleLogLine>, modifier: Modifier = Modifier) {
    val window = remember { LogLevelWindow(CoreApi.LEVELS, MAX_LOG_LINES) }
    val firstId = lines.firstOrNull()?.id ?: 0L
    val counts = remember(firstId, lines.size) { window.read(firstId, lines.size) { lines[it].line.level } }
    val error = logLevelColor("error")
    val warning = logLevelColor("warning")
    val info = logLevelColor("info")
    val debug = logLevelColor("debug")
    val shares = remember(counts, error, warning, info, debug) {
        buildList {
            // Draw the most severe level first, the reverse of the level chips.
            for (i in counts.indices.reversed()) {
                val count = counts[i]
                if (count == 0) continue
                val level = CoreApi.LEVELS[i]
                add(WeaveShare(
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
                ))
            }
        }
    }
    if (shares.isNotEmpty()) WeaveShareBar(shares, modifier = modifier, height = 6.dp)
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

private fun logLevelLabel(level: String): Int = when (level) {
    "error" -> R.string.log_error
    "warning" -> R.string.log_warning
    "debug" -> R.string.log_debug
    else -> R.string.log_info
}
