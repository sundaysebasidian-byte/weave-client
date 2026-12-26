package io.weave.client.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.VerifiedUser
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.DiagnosisTarget
import io.weave.client.core.diagnostics.FailureReason
import io.weave.client.core.diagnostics.LatencyReport
import io.weave.client.core.diagnostics.MeasureFailure
import io.weave.client.core.diagnostics.MeasureLine
import io.weave.client.core.diagnostics.MtuReport
import io.weave.client.core.diagnostics.SpeedReport
import io.weave.client.core.diagnostics.TlsReport
import io.weave.client.core.diagnostics.TraceReport
import io.weave.client.core.diagnostics.UdpReport
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.WeaveVpnService
import io.weave.client.core.vpn.isCurrentTun
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.NodeDisplayName
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.Subscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Everything the measurement screens need from the core, so tests can supply results. */
internal interface MeasureSource {
    /** Makes the chosen nodes measurable. This may reconnect the VPN once. */
    suspend fun load(lines: List<MeasureLine>)
    suspend fun latency(line: MeasureLine, target: DiagnosisTarget, samples: Int): LatencyReport
    suspend fun speed(line: MeasureLine, url: String, upload: Boolean, bytes: Long): SpeedReport
    suspend fun entry(line: MeasureLine, service: String): Long?
    suspend fun udp(line: MeasureLine, stun: List<String>, quic: String): UdpReport
    suspend fun tls(line: MeasureLine, target: DiagnosisTarget): TlsReport
    suspend fun trace(node: MeasureLine?, host: String): TraceReport
    suspend fun mtu(node: MeasureLine?, host: String): MtuReport
}

internal class CoreMeasureSource(private val context: android.content.Context) : MeasureSource {
    private val api = CoreApi(context)
    val session = MeasureSession()
    private val unavailable = mutableSetOf<MeasureLine>()

    override suspend fun load(lines: List<MeasureLine>) {
        val nodes = lines.filter { it.kind == MeasureLine.Kind.NODE }
        if (nodes.all { it in unavailable || api.nodeLoaded(it) }) return
        session.keep({ VpnRuntimeState.snapshot.value }) {
            val before = VpnRuntimeState.snapshot.value.revision
            WeaveVpnService.reload(context, nodes.mapTo(linkedSetOf()) { it.subscriptionId })
            val settled = withTimeoutOrNull(LOAD_TIMEOUT_MS) {
                VpnRuntimeState.snapshot.first {
                    it.revision > before && (it.isCurrentTun(it.revision) ||
                        it.state == ConnectionState.ERROR || it.state == ConnectionState.DISCONNECTED)
                }
            }
            // A node the core refuses stays missing; reconnecting again for it would not help.
            if (settled?.state == ConnectionState.CONNECTED) nodes.filterNotTo(unavailable) { api.nodeLoaded(it) }
        }
    }

    override suspend fun latency(line: MeasureLine, target: DiagnosisTarget, samples: Int) = api.measureLatency(line, target, samples)
    override suspend fun speed(line: MeasureLine, url: String, upload: Boolean, bytes: Long) = api.measureSpeed(line, url, upload, bytes)
    override suspend fun entry(line: MeasureLine, service: String): Long? {
        require(line.kind == MeasureLine.Kind.NODE)
        return api.checkScenario(io.weave.client.core.engine.mihomoProviderName(line.subscriptionId),
            io.weave.client.core.engine.mihomoNodePrefix(line.subscriptionId) + line.node, service)?.roundTripMs
    }
    override suspend fun udp(line: MeasureLine, stun: List<String>, quic: String) = api.measureUdp(line, stun, quic)
    override suspend fun tls(line: MeasureLine, target: DiagnosisTarget) = api.inspectTls(line, target)
    override suspend fun trace(node: MeasureLine?, host: String) = api.traceRoute(node, host)
    override suspend fun mtu(node: MeasureLine?, host: String) = api.pathMtu(node, host)
}

private const val LOAD_TIMEOUT_MS = 30_000L

/** An open tool outlives the reconnect it asked for itself, and no other. */
@Stable
internal class MeasureSession {
    private var held by mutableStateOf(false)
    private var origin by mutableStateOf(0L)
    // The collected snapshot can trail the one that ended the reconnect.
    private var kept by mutableStateOf(LongRange.EMPTY)

    fun of(runtime: VpnRuntimeSnapshot): Long = if (held || runtime.revision in kept) origin else runtime.revision

    fun connected(runtime: VpnRuntimeSnapshot): Boolean =
        held || runtime.state == ConnectionState.CONNECTED || runtime.revision in kept && runtime.revision < kept.last

    suspend fun keep(current: () -> VpnRuntimeSnapshot, reconnect: suspend () -> Unit) {
        val first = current()
        origin = of(first)
        held = true
        try {
            reconnect()
            val last = current()
            kept = if (last.state == ConnectionState.CONNECTED) first.revision..last.revision else LongRange.EMPTY
        } finally {
            held = false
        }
    }
}

internal enum class MeasureTool(val title: Int) {
    COMPARE(R.string.mt_compare), SPEED(R.string.mt_speed), UDP(R.string.mt_udp), TLS(R.string.mt_tls), PATH(R.string.mt_path),
    BATCH(R.string.node_batch), ENTRIES(R.string.node_entries),
}

@Composable
internal fun MeasureScreen(subscriptions: List<Subscription>, nodes: List<ProxyNode>, onDismiss: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    val source = remember(app) { CoreMeasureSource(app) }
    val usable = remember(subscriptions, nodes) {
        val loaded = subscriptions.filter { it.enabled && it.hasRuntimePayload }.mapTo(hashSetOf()) { it.id }
        nodes.filter { !it.hidden && it.subscriptionId in loaded }
    }
    MeasureScreen(source, usable, source.session.connected(runtime), source.session.of(runtime), onDismiss)
}

@Composable
internal fun MeasureScreen(source: MeasureSource, nodes: List<ProxyNode>, connected: Boolean, session: Long, onDismiss: () -> Unit) {
    var tool by rememberSaveable { mutableStateOf<MeasureTool?>(null) }
    WeaveToolScreen(title = stringResource(R.string.mt_title), onDismiss = onDismiss) {
        if (!connected) {
            NeedsConnection()
            return@WeaveToolScreen
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp)) {
            WeaveToolSection(contentPadding = androidx.compose.foundation.layout.PaddingValues(6.dp)) {
                Column {
                    MeasureTool.entries.forEach { entry ->
                        WeaveActionRow(
                            icon = when (entry) {
                                MeasureTool.COMPARE -> Icons.Rounded.SyncAlt
                                MeasureTool.ENTRIES -> Icons.Rounded.Public
                                MeasureTool.BATCH, MeasureTool.SPEED -> Icons.Rounded.Speed
                                MeasureTool.UDP -> Icons.Rounded.Public
                                MeasureTool.TLS -> Icons.Rounded.VerifiedUser
                                MeasureTool.PATH -> Icons.Rounded.Route
                            },
                            title = stringResource(entry.title), onClick = { tool = entry },
                            modifier = Modifier.testTag("measure-${entry.name.lowercase()}"),
                        )
                    }
                }
            }
        }
    }
    // Results from one connection never carry over into the next.
    if (connected) key(session) {
        val close = { tool = null }
        when (tool) {
            MeasureTool.COMPARE -> CompareScreen(source, nodes, close)
            MeasureTool.BATCH, MeasureTool.ENTRIES -> NodeBatchScreen(source, nodes, tool == MeasureTool.BATCH, close)
            MeasureTool.SPEED -> SpeedScreen(source, nodes, close)
            MeasureTool.UDP -> UdpScreen(source, nodes, close)
            MeasureTool.TLS -> TlsScreen(source, nodes, close)
            MeasureTool.PATH -> PathScreen(source, nodes, close)
            null -> Unit
        }
    }
}

/** One measurement at a time. Closing the screen cancels it, which also stops the core. */
@Stable
internal class MeasureRun(private val scope: CoroutineScope) {
    var running by mutableStateOf(false)
        private set
    var failure by mutableStateOf<FailureReason?>(null)
        private set
    private var job: Job? = null

    fun start(block: suspend CoroutineScope.() -> Unit) {
        if (running) return
        running = true
        failure = null
        job = scope.launch {
            try {
                // Lines measured side by side are part of the run; it ends with the last one.
                coroutineScope { block() }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                failure = error.measureReason()
            } finally {
                running = false
            }
        }
    }

    fun cancel() { job?.cancel() }
    fun clear() { failure = null }
}

internal fun Exception.measureReason(): FailureReason = (this as? MeasureFailure)?.reason ?: FailureReason.OTHER

@Composable
internal fun rememberMeasureRun(): MeasureRun {
    val scope = rememberCoroutineScope()
    return remember(scope) { MeasureRun(scope) }
}

/** The shared frame: inputs, one button, who is contacted, then results. */
@Composable
internal fun MeasureToolScreen(
    title: Int, run: MeasureRun, ready: Boolean, note: String = "", onStart: () -> Unit, onDismiss: () -> Unit,
    inlineAction: Boolean = false,
    inputs: @Composable ColumnScope.(go: () -> Unit) -> Unit, results: @Composable ColumnScope.() -> Unit,
) {
    WeaveToolScreen(title = stringResource(title), onDismiss = onDismiss, secure = true) {
        // Read inside the dialog: the page underneath has its own focus and keyboard.
        val focus = LocalFocusManager.current
        val go = {
            if (ready && !run.running) {
                focus.clearFocus()
                onStart()
            }
        }
        Column(
            Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            inputs(go)
            if (!inlineAction) {
                val button = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget).testTag("measure-run")
                if (run.running) OutlinedButton(onClick = run::cancel, modifier = button) { Text("取消") }
                else Button(onClick = go, enabled = ready, modifier = button) { Text(stringResource(R.string.mt_start), translate = false) }
            }
            if (note.isNotEmpty()) Text(note, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, translate = false)
            if (run.running) LinearProgressIndicator(Modifier.fillMaxWidth())
            run.failure?.let {
                WeaveNotice(Icons.Rounded.Warning, reasonText(it), WeaveStatusTone.CRITICAL, translateMessage = false,
                    modifier = Modifier.testTag("measure-failure"))
            }
            results()
        }
    }
}

@Composable
internal fun MeasureField(
    value: String, onChange: (String) -> Unit, label: String, valid: Boolean, enabled: Boolean, tag: String, onGo: () -> Unit,
) {
    PrivateInput {
        OutlinedTextField(
            value = value, onValueChange = { onChange(it.take(1024)) }, label = { Text(label, translate = false) },
            enabled = enabled, singleLine = true, isError = value.isNotBlank() && !valid,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Go),
            keyboardActions = KeyboardActions(onGo = { onGo() }),
            modifier = Modifier.fillMaxWidth().testTag(tag),
        )
    }
}

/** Chooses one exit. [rules] offers the exit the running rules would pick. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LineChips(line: MeasureLine, onChange: (MeasureLine) -> Unit, nodes: List<ProxyNode>, enabled: Boolean, rules: Boolean = true) {
    var picking by rememberSaveable { mutableStateOf(false) }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (rules) FilterChip(line.kind == MeasureLine.Kind.RULES, { onChange(MeasureLine.RULES) }, enabled = enabled,
            label = { Text(stringResource(R.string.mt_rules), translate = false) }, modifier = Modifier.testTag("line-rules"))
        FilterChip(line.kind == MeasureLine.Kind.DIRECT, { onChange(MeasureLine.DIRECT) }, enabled = enabled,
            label = { Text("直连") }, modifier = Modifier.testTag("line-direct"))
        NodeChip(line.takeIf { it.kind == MeasureLine.Kind.NODE }, enabled && nodes.isNotEmpty()) { picking = true }
    }
    if (picking) NodePickerDialog(nodes, setOfNotNull(line.takeIf { it.kind == MeasureLine.Kind.NODE }), 1,
        onDismiss = { picking = false }) { picked ->
        picking = false
        picked.firstOrNull()?.let(onChange)
    }
}

@Composable
internal fun NodeChip(line: MeasureLine?, enabled: Boolean, onClick: () -> Unit) {
    FilterChip(line != null, onClick, enabled = enabled, modifier = Modifier.testTag("line-node"),
        label = {
            Text(line?.let { NodeDisplayName.core(it.node) } ?: stringResource(R.string.mt_pick_node), translate = false,
                maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
        })
}

internal fun ProxyNode.measureLine() = MeasureLine(MeasureLine.Kind.NODE, subscriptionId, name)

/** With a limit of one, a tap answers at once; otherwise choices are confirmed together. */
@Composable
internal fun NodePickerDialog(
    nodes: List<ProxyNode>, selected: Set<MeasureLine>, limit: Int, onDismiss: () -> Unit, onDone: (Set<MeasureLine>) -> Unit,
) {
    var query by rememberSaveable { mutableStateOf("") }
    var picks by rememberToolDraft { mutableStateOf(selected) }
    val term = query.trim()
    val scope = remember(nodes, term) { Any() }
    val filter = remember(scope) { { check: () -> Unit -> filterNamedPickerRows(nodes, term, checkActive = check) } }
    val rows = rememberNodeProjection(nodes.size, scope, filter, debounceMillis = if (term.isEmpty()) 0 else 90)
    WeaveFormSheet(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.mt_pick_node), translate = false) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                LibrarySearchField(
                    "搜索节点", "measure-node-search", query, { query = boundedSearchInput(it, 100) }, onSearch = {}, horizontalPadding = 0.dp,
                )
                if (rows == null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else LazyColumn(Modifier.heightIn(max = 380.dp).testTag("measure-nodes")) {
                    items(rows, key = { "${it.subscriptionId}/${it.id}" }) { node ->
                        val line = remember(node) { node.measureLine() }
                        val checked = line in picks
                        WeaveChoiceRow(
                            title = node.displayName, selected = checked,
                            onClick = {
                                if (limit == 1) onDone(setOf(line)) else picks = if (checked) picks - line else picks + line
                            },
                            enabled = checked || limit == 1 || picks.size < limit,
                            translateTitle = false, role = if (limit == 1) Role.RadioButton else Role.Checkbox,
                        )
                    }
                }
            }
        },
        confirmButton = {
            if (limit > 1) Button(onClick = { onDone(picks) }, modifier = Modifier.testTag("measure-nodes-done")) { Text("完成") }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
internal fun MeasureLine.label(): String = when (kind) {
    MeasureLine.Kind.RULES -> stringResource(R.string.mt_rules)
    MeasureLine.Kind.DIRECT -> localizeWeaveText("直连", LocalWeaveLanguage.current)
    MeasureLine.Kind.NODE -> NodeDisplayName.core(node)
}

@Composable
internal fun rememberLineLabels(lines: List<MeasureLine>, nodes: List<ProxyNode>): Map<MeasureLine, String> {
    val project = remember(nodes, lines) {
        { check: () -> Unit ->
            val labels = mutableMapOf<MeasureLine, String>()
            for (line in lines) {
                if (line.kind != MeasureLine.Kind.NODE) continue
                for ((index, node) in nodes.withIndex()) {
                    if (index % 128 == 0) check()
                    if (!node.hidden && line.subscriptionId == node.subscriptionId && line.node == node.name) {
                        labels[line] = node.displayName
                        break
                    }
                }
            }
            labels
        }
    }
    return rememberNodeProjection(nodes.size, project, project).orEmpty()
}

/** A chip for each chosen node plus one that adds more. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun CompareChips(lines: List<MeasureLine>, onChange: (List<MeasureLine>) -> Unit, nodes: List<ProxyNode>, enabled: Boolean,
    nodesOnly: Boolean = false, labels: Map<MeasureLine, String> = rememberLineLabels(lines, nodes)) {
    var picking by rememberSaveable { mutableStateOf(false) }
    val direct = !nodesOnly && MeasureLine.DIRECT in lines
    val chosen = lines.filter { it.kind == MeasureLine.Kind.NODE }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (!nodesOnly) FilterChip(direct, { onChange(if (direct) chosen else listOf(MeasureLine.DIRECT) + chosen) }, enabled = enabled,
            label = { Text("直连") }, modifier = Modifier.testTag("line-direct"))
        chosen.forEach { line ->
            FilterChip(true, { onChange(lines - line) }, enabled = enabled,
                label = { Text(labels[line] ?: line.label(),
                    translate = false, maxLines = 1, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis) },
                trailingIcon = { Icon(Icons.Rounded.Close, localizedContentDescription("清除")) })
        }
        FilterChip(false, { picking = true }, enabled = enabled && nodes.isNotEmpty(), modifier = Modifier.testTag("line-add"),
            label = { Text(stringResource(R.string.mt_pick_node), translate = false) },
            leadingIcon = { Icon(Icons.Rounded.Add, contentDescription = null) })
    }
    if (picking) NodePickerDialog(nodes, chosen.toSet(), MAX_COMPARED_NODES, onDismiss = { picking = false }) { picked ->
        picking = false
        onChange((if (direct) listOf(MeasureLine.DIRECT) else emptyList()) + picked)
    }
}

internal const val MAX_COMPARED_NODES = 5
