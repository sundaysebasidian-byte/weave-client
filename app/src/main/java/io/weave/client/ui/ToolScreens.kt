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
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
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
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.text.input.ImeAction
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
    var connections by remember { mutableStateOf<List<CoreConnection>>(emptyList()) }
    var totals by remember { mutableStateOf<Pair<Long, Long>?>(null) }
    var error by remember { mutableStateOf(false) }
    // A live filter can contain private hostnames. Keep it in memory with the session.
    var paused by rememberSaveable { mutableStateOf(false) }
    var query by rememberToolDraft { mutableStateOf("") }
    var criteria by rememberSaveable(stateSaver = androidx.compose.runtime.saveable.listSaver(
        save = { listOf(it.order.name, it.transport.name, it.route?.name.orEmpty()) },
        restore = { SocketOptions(SocketOrder.valueOf(it[0]), transport = Transport.valueOf(it[1]),
            route = it[2].takeIf(String::isNotEmpty)?.let(ConnectionRouteKind::valueOf)) },
    )) { mutableStateOf(SocketOptions()) }
    var selectedUid by rememberSaveable { mutableStateOf<Int?>(null) }
    var byApp by rememberSaveable { mutableStateOf(false) }
    val grouped = byApp && selectedUid == null
    // Keep the poller alive across edits, but prepare the next snapshot for the current filters.
    val unknownApp = stringResource(R.string.library_unknown)
    val options by androidx.compose.runtime.rememberUpdatedState(criteria.copy(
        uid = selectedUid, matchUnknown = query.isNotBlank() && unknownApp.contains(query.trim(), ignoreCase = true),
    ))
    var confirmCloseAll by remember { mutableStateOf(false) }
    var closing by remember { mutableStateOf(false) }
    var closeFailed by remember { mutableStateOf(false) }
    var readRevision by remember { mutableLongStateOf(0L) }
    val keyboard = LocalSoftwareKeyboardController.current
    // Until the first core answer arrives the list is unknown, not empty.
    var loaded by remember { mutableStateOf(false) }
    var labels by remember { mutableStateOf<Map<Int, ConnectionLabel>>(emptyMap()) }
    var prepared by remember { mutableStateOf<ConnectionMatches?>(null) }
    var uninspected by remember { mutableIntStateOf(0) }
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
    fun closeConnections(id: String? = null) {
        if (!canClose()) return
        closing = true
        closeFailed = false
        scope.launch {
            try {
                val succeeded = if (id == null) closeAll() else close(id)
                closeFailed = !succeeded
                displayReads.disconnected(succeeded) {
                    prepared = null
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
                    connections = connections.filterNot { it.id in removed }
                    prepared = null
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
                var mergedLabels: Map<Int, ConnectionLabel>? = null
                displayReads.read(
                    load = {
                        val raw = read()
                        val snapshot = withContext(Dispatchers.Default) {
                            raw.copy(connections = speeds.sample(raw.connections, SystemClock.elapsedRealtime()))
                        }
                        val term = query.trim()
                        pending = when {
                            term.isEmpty() && options == SocketOptions() -> null
                            connections == snapshot.connections -> prepared
                            else -> ConnectionMatches.prepare(snapshot.connections, term, labels, options)
                        }
                        snapshot
                    },
                    publishSnapshot = { result ->
                        result.onSuccess { snapshot ->
                            connections = snapshot.connections
                            prepared = pending?.takeIf { it.forDisplay(connections, query.trim(), labels, options) != null }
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
        val scope = remember(options, term, labels) { Any() }
        rememberNodeProjection(visible.size, scope, project, asyncAbove = LIVE_SEARCH_ASYNC_THRESHOLD)
    } else null
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val subtitle = remember(totals, connections.size, uninspected, filtered == null, visible.size, rtl) {
        connectionSummaryLabel(totals, connections.size, uninspected, filtered?.size, rtl)
    }
    // Beside the actions there is no room for the totals once the text is enlarged.
    val ownLine = LocalDensity.current.fontScale > 1.15f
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
            PrivateInput {
                OutlinedTextField(
                    value = query,
                    onValueChange = { query = boundedSearchInput(it, 100) },
                    label = { Text("按应用、域名或规则筛选") },
                    leadingIcon = { SocketTools(criteria) { criteria = it } },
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
            }
            val grouping = stringResource(R.string.auto_group_apps)
            FilterChip(
                selected = byApp,
                onClick = { if (selectedUid != null) selectedUid = null else byApp = !byApp },
                modifier = Modifier.padding(horizontal = 20.dp).testTag("socket-apps")
                    .semantics { if (selectedUid == null) contentDescription = grouping },
                label = {
                    val apps = stringResource(R.string.net_apps)
                    Text(selectedUid?.let { "$apps  /  UID $it  ×" } ?: apps, translate = false)
                },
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
                WeaveStateBlock(title = stringResource(R.string.rec_unreadable), translate = false, icon = Icons.Rounded.Warning,
                    tone = WeaveStatusTone.CRITICAL, actionLabel = "重试", onAction = ::refresh)
            }
        }
        val overview = !grouped && loaded && term.isEmpty() && options == SocketOptions() && connections.isNotEmpty()
        if (visible.isNotEmpty() && (!grouped || groups != null)) {
            KeepConnectionPosition(listState, visible, groups, overview)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().weaveScrollRefreshRate(listState),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (overview) {
                item(key = ConnectionListSlot.OVERVIEW, contentType = "overview") {
                    val liveRate = rate.takeIf { reading }
                    ConnectionsOverview(connections, labels, liveRate?.samples.orEmpty(), liveRate?.current, memoryBytes)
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
                            title = "没有匹配的连接",
                            icon = Icons.Rounded.FilterList,
                            actionLabel = "清除",
                            onAction = { query = ""; criteria = SocketOptions(); selectedUid = null },
                        )
                        else -> WeaveStateBlock(title = "当前没有活动连接", icon = Icons.Rounded.SyncAlt)
                    }
                }
            }
            if (grouped && visible.isNotEmpty()) {
                if (groups == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                else items(groups, key = { "app:${it.uid}" }) { group ->
                    val uid = group.uid
                    val closeGroup: (() -> Unit)? = if (uid != null && group.label != null && canClose()) {
                        { closeApp(uid) }
                    } else null
                    SocketGroupRow(group, allBytes, closeGroup) { selectedUid = it }
                }
            } else items(visible, key = { it.id }, contentType = { "connection" }) { connection ->
                ConnectionRow(
                    connection = connection,
                    appName = connectionAppLabel(connection, labels[connection.uid], unknownApp),
                    closeEnabled = canClose(),
                    onClose = { closeConnections(connection.id) },
                )
            }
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
    return rememberNodeProjection(rows.size, owner, project, asyncAbove = LIVE_SEARCH_ASYNC_THRESHOLD)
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
            color = MaterialTheme.colorScheme.onSurfaceVariant, softWrap = false,
        )
    }
}

/** Live throughput, the route split and the heaviest apps of the inspected connections. */
@Composable
private fun ConnectionsOverview(
    connections: List<CoreConnection>,
    labels: Map<Int, ConnectionLabel>,
    rateSamples: List<Long>,
    currentRate: Pair<Long, Long>?,
    memoryBytes: Long?,
) {
    val direct = weaveToneColor(WeaveStatusTone.POSITIVE)
    val reject = weaveToneColor(WeaveStatusTone.CRITICAL)
    val unknown = MaterialTheme.colorScheme.outline
    val proxy = MaterialTheme.colorScheme.tertiary
    val proxyLabel = stringResource(R.string.net_proxy)
    val shares = remember(connections, direct, reject, unknown, proxy, proxyLabel) {
        connectionRouteCounts(connections).map { (kind, count) ->
            WeaveShare(
                label = if (kind == ConnectionRouteKind.PROXY) proxyLabel else kind.label,
                value = count.toLong(),
                valueText = count.toString(),
                color = when (kind) {
                    ConnectionRouteKind.PROXY -> proxy
                    ConnectionRouteKind.DIRECT -> direct
                    ConnectionRouteKind.REJECT -> reject
                    ConnectionRouteKind.UNKNOWN -> unknown
                },
            )
        }
    }
    val unknownApp = stringResource(R.string.library_unknown)
    val leaders = remember(connections, labels, unknownApp) {
        connectionTrafficLeaders(connections, { connectionLeaderLabel(it, connections, labels, unknownApp) }).map {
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
                        fontSize = 21.sp,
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
        if (memoryBytes != null) {
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) { }.testTag("core-memory")) {
                Text(stringResource(R.string.core_memory), Modifier.weight(1f), translate = false,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
                Text(TrafficFormat.bytes(memoryBytes), translate = false,
                    style = MaterialTheme.typography.labelMedium.merge(TabularNumbers).copy(textDirection = TextDirection.Ltr))
            }
        }
        if (leaders.isNotEmpty()) {
            WeaveInsetDivider()
            WeaveRankBars(leaders)
        }
    }
}

@Composable
internal fun ConnectionRow(
    connection: CoreConnection, appName: String, closeEnabled: Boolean = true, onClose: () -> Unit,
) {
    val create = LocalConnectionRule.current
    val add = androidx.compose.ui.res.stringResource(io.weave.client.R.string.power_new_rule)
    val tap = if (create != null && connection.destination.isNotBlank()) {
        Modifier.clickable(onClickLabel = add) {
            create(ConnectionSeed(connection.destination, connection.network, connection.uid,
                connection.startedAtInstant?.toEpochMilli() ?: 0, connection.chain.ifEmpty { listOfNotNull(connection.observedTerminal) }))
        }
    } else Modifier
    LiquidGlassPanel(shape = RoundedCornerShape(WeaveUiTokens.radiusMedium), modifier = Modifier.fillMaxWidth().then(tap)) {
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
        exitPath(connection.rule, connection.chain),
        color = MaterialTheme.colorScheme.secondary,
        style = MaterialTheme.typography.bodySmall,
        maxLines = 2,
        overflow = TextOverflow.Ellipsis,
        translate = false,
    )
    Text(
        remember(connection.uploadBytes, connection.downloadBytes, connection.bytesPerSecond) {
            ConnectionTrafficLabel.format(
                TrafficFormat.bytes(connection.uploadBytes), TrafficFormat.bytes(connection.downloadBytes),
            ) + connection.bytesPerSecond?.let { " · ${TrafficFormat.rate(it)}" }.orEmpty()
        },
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.bodySmall.merge(TabularNumbers).copy(textDirection = TextDirection.Ltr),
        translate = false,
    )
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
