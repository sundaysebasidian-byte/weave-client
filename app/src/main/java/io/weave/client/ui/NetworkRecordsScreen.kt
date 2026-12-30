package io.weave.client.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.imePadding
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.BuildConfig
import io.weave.client.R
import io.weave.client.apps.InstalledApp
import io.weave.client.apps.InstalledAppRepository
import io.weave.client.core.diagnostics.ConnectionDiagnosis
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.diagnostics.DiagnosisTarget
import io.weave.client.core.diagnostics.FailureReason
import io.weave.client.core.diagnostics.NetworkRecord
import io.weave.client.core.diagnostics.NetworkReport
import io.weave.client.core.diagnostics.RecordedQuery
import io.weave.client.core.diagnostics.RecordedRequest
import io.weave.client.core.diagnostics.RuleUsage
import io.weave.client.core.diagnostics.RuleUse
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.core.vpn.InstalledRuleStats
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRuleCompiler
import io.weave.client.domain.ConnectionState
import java.time.Instant
import java.util.Date
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Everything the record screens need from the core, so tests can supply rows. */
internal interface NetworkRecordSource {
    suspend fun record(): NetworkRecord
    suspend fun start(): Boolean
    suspend fun stop(): Boolean
    suspend fun rules(): RuleUsage
    suspend fun diagnose(target: DiagnosisTarget, app: InstalledApp?): ConnectionDiagnosis
}

private class CoreRecordSource(private val context: android.content.Context) : NetworkRecordSource {
    private val api = CoreApi(context)
    override suspend fun record() = api.networkRecord()
    override suspend fun start() = api.startRecording()
    override suspend fun stop() = api.stopRecording()
    override suspend fun rules() = api.ruleUsage()
    override suspend fun diagnose(target: DiagnosisTarget, app: InstalledApp?): ConnectionDiagnosis {
        val uid = app?.let {
            withContext(Dispatchers.IO) { runCatching { context.packageManager.getPackageUid(it.packageName, 0) }.getOrNull() }
        }
        return api.diagnose(target, uid ?: 0, app?.packageName.orEmpty())
    }
}

internal enum class RecordTab { REQUESTS, DNS, RULES }

@Composable
internal fun NetworkRecordsScreen(
    apps: List<InstalledApp>, appsStatus: InstalledAppsStatus, startWithDiagnosis: Boolean, onDismiss: () -> Unit,
) {
    val app = LocalContext.current.applicationContext
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    val source = remember(app) { CoreRecordSource(app) }
    NetworkRecordsScreen(source, apps, startWithDiagnosis, runtime.state == ConnectionState.CONNECTED,
        runtime.revision, appsStatus, onDismiss)
}

@Composable
internal fun NetworkRecordsScreen(
    source: NetworkRecordSource, apps: List<InstalledApp>, startWithDiagnosis: Boolean,
    connected: Boolean, session: Long, appsStatus: InstalledAppsStatus = InstalledAppsStatus.READY, onDismiss: () -> Unit,
) {
    // Rows and results from one connection never carry over into the next.
    key(connected, session) { RecordsContent(source, apps, appsStatus, startWithDiagnosis, connected, onDismiss) }
}

@Composable
private fun RecordsContent(
    source: NetworkRecordSource, apps: List<InstalledApp>, appsStatus: InstalledAppsStatus, startWithDiagnosis: Boolean,
    connected: Boolean, onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateFlow.collectAsStateWithLifecycle()
    var tab by rememberSaveable { mutableStateOf(RecordTab.REQUESTS) }
    var query by rememberToolDraft { mutableStateOf("") }
    var searchOpen by rememberSaveable { mutableStateOf(false) }
    var request by rememberToolDraft { mutableStateOf<RecordedRequest?>(null) }
    var dns by rememberToolDraft { mutableStateOf<RecordedQuery?>(null) }
    var ruleDetail by rememberToolDraft { mutableStateOf<RuleUse?>(null) }
    var failuresOnly by rememberSaveable { mutableStateOf(false) }
    var dnsSourceFilter by rememberSaveable { mutableStateOf(DnsRecordSourceFilter.ALL) }
    var showUsed by rememberSaveable { mutableStateOf(false) }
    var record by remember { mutableStateOf<NetworkRecord?>(null) }
    val exitColors = rememberExitColors()
    val rulesViewModel: RoutingRulesViewModel? = if (source is CoreRecordSource) androidx.lifecycle.viewmodel.compose.viewModel() else null
    var usage by remember { mutableStateOf<RuleUsage?>(null) }
    var measuredAt by remember { androidx.compose.runtime.mutableLongStateOf(0) }
    var unreadable by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var reload by remember { mutableIntStateOf(0) }
    var labels by remember { mutableStateOf<Map<Int, ConnectionLabel>>(emptyMap()) }
    var diagnosing by rememberToolDraft { mutableStateOf<DiagnosisRequest?>(null) }
    var showDiagnosis by rememberSaveable { mutableStateOf(startWithDiagnosis) }
    var diagnosis by remember { mutableStateOf<ConnectionDiagnosis?>(null) }
    var report by rememberToolDraft { mutableStateOf<String?>(null) }
    val listState = key(tab) { rememberLazyListState() }
    val visible = lifecycle.isAtLeast(Lifecycle.State.RESUMED)

    val polling = connected && visible && !busy && !listState.isScrollInProgress
    LaunchedEffect(polling, tab, reload) {
        while (polling) {
            val result = runCatching {
                if (tab == RecordTab.RULES) {
                    usage = source.rules()
                    measuredAt = android.os.SystemClock.elapsedRealtime()
                } else {
                    val latest = source.record()
                    ensureActive()
                    if (latest.enabled) exitColors.slots.observe(latest.requests.map { FlowExit.of(it.chain.firstOrNull()) })
                    record = latest
                    if (!latest.enabled) {
                        request = null
                        dns = null
                        labels = emptyMap()
                    }
                }
            }
            ensureActive()
            unreadable = result.isFailure
            val rows = record?.requests.orEmpty()
            val missing = rows.mapNotNullTo(linkedSetOf()) { row -> row.uid.takeIf { it > 0 && it !in labels } }
            if (missing.isNotEmpty()) {
                val owners = InstalledAppRepository(context.applicationContext)
                labels = labels + withContext(Dispatchers.IO) {
                    missing.associateWith { uid ->
                        val owner = owners.connectionOwner(uid)
                        ConnectionLabel(owner?.app?.label ?: "UID $uid", owner?.let { Instant.ofEpochMilli(it.installedAt) },
                            owner?.app?.packageName)
                    }
                }
            }
            // Without a recording there is nothing to follow; the rule counters still move.
            if (tab != RecordTab.RULES && record?.enabled == false) break
            delay(2_000)
        }
    }
    fun switchRecording(on: Boolean) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                unreadable = !(if (on) source.start() else source.stop())
                if (!unreadable) {
                    record = NetworkRecord(enabled = on)
                    request = null
                    dns = null
                    labels = emptyMap()
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                unreadable = true
            } finally {
                busy = false
                reload++
            }
        }
    }

    WeaveToolScreen(
        title = stringResource(R.string.rec_title),
        onDismiss = onDismiss,
        secure = true,
        actions = {
            HeaderActionButton(Icons.Rounded.TravelExplore, stringResource(R.string.diag_title),
                { showDiagnosis = true }, enabled = connected, modifier = Modifier.testTag("record-diagnose"))
            HeaderActionButton(Icons.Rounded.Share, stringResource(R.string.rep_title), {
                if (!busy) {
                    busy = true
                    scope.launch {
                        try {
                            val current = if (connected) runCatching { source.record() }.getOrNull() else null
                            val rules = if (connected) runCatching { source.rules() }.getOrNull() else null
                            report = NetworkReport.build(BuildConfig.VERSION_NAME, BuildConfig.BUNDLED_MIHOMO_COMMIT,
                                android.os.Build.VERSION.SDK_INT, connected, current ?: NetworkRecord(), rules, diagnosis)
                        } finally { busy = false }
                    }
                }
            }, modifier = Modifier.testTag("record-report"))
        },
    ) {
        report?.let { text -> ReportDialog(text) { report = null } }
        if (!connected) {
            NeedsConnection()
            return@WeaveToolScreen
        }
        LocalRulePanel.current()
        if (rulesViewModel != null) {
            val undo by rulesViewModel.undoDisabledRule.collectAsStateWithLifecycle()
            undo?.let { rule ->
                TextButton({ rulesViewModel.changeUnusedRule(rule) }, Modifier.testTag("undo-unused").heightIn(min = 48.dp)) {
                    Text(stringResource(R.string.power_undo) + " · " + rule.value, translate = false, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        WeaveSegmentedTabs(
            options = listOf(stringResource(R.string.rec_requests), "DNS", stringResource(R.string.rec_rules)),
            selectedIndex = tab.ordinal, onSelect = { tab = RecordTab.entries[it] },
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
            testTags = RecordTab.entries.map { "record-tab-${it.name.lowercase()}" },
        )
        val suggest = tab == RecordTab.RULES && !showUsed && !unreadable && rulesViewModel != null
        val local = if (suggest) rulesViewModel.localRouteRuleState.collectAsStateWithLifecycle().value.rules
            else emptyList()
        val revision = remember(local) { LocalRuleCompiler.revision(local) }
        val stats = if (suggest) VpnRuntimeState.snapshot.collectAsStateWithLifecycle().value.ruleStats else null
        val recording = record?.enabled == true
        val term = query.trim()
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val focus = androidx.compose.ui.platform.LocalFocusManager.current
        BoxWithConstraints(Modifier.fillMaxSize().imePadding()) {
            val plotWidth = maxWidth - (WeaveUiTokens.screenHorizontal + RecordChartInset) * 2
            val columns = (plotWidth / 11.dp).toInt().coerceIn(24, 30)
            val current = record
            val requests = remember(current, tab, failuresOnly, term, labels, columns, rtl) {
                if (tab == RecordTab.REQUESTS && current != null) {
                    val rows = current.requests.filter { row ->
                        (!failuresOnly || row.failed) && matches(term, row.destination, row.rule, requestApp(row, labels), row.process)
                    }
                    recordRequestPlot(rows, columns, rtl)
                } else null
            }
            val queries = remember(current, tab, failuresOnly, dnsSourceFilter, term, labels, columns, rtl) {
                if (tab == RecordTab.DNS && current != null) {
                    val rows = current.queries.filter { row ->
                        dnsSourceFilter.accepts(row.source) && (!failuresOnly || row.inFailureFilter) &&
                            matches(term, row.name, row.server, queryApps(row, current, labels))
                    }
                    recordQueryPlot(rows, columns, rtl)
                } else null
            }
            val dnsScale = remember(queries) {
                queries?.minutes?.maxOfOrNull { minute ->
                    minute.rows.maxOf { it.timedMs ?: 0L }
                } ?: 0L
            }
            val jump: (Int) -> Unit = { index ->
                // Filter controls and histogram precede the first minute, plus an optional read error.
                focus.clearFocus()
                listState.requestScrollToItem(index + if (unreadable) 3 else 2)
            }
            RecordList(tab, listState) {
                if (unreadable) item("error") {
                    WeaveStateBlock(title = stringResource(R.string.rec_unreadable), icon = Icons.Rounded.Warning,
                        tone = WeaveStatusTone.CRITICAL, actionLabel = "重试", onAction = { reload++ }, translate = false)
                }
                if (tab == RecordTab.RULES) {
                    usage?.let {
                        rules(it, showUsed, rulesViewModel, stats, local, revision, measuredAt,
                            open = { row -> ruleDetail = row }, select = { used -> showUsed = used })
                    }
                    return@RecordList
                }
                if (current == null) return@RecordList
                if (!recording) item("start") {
                    WeaveToolSection {
                        Text(stringResource(R.string.rec_note), color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 13.sp, lineHeight = 19.sp, translate = false)
                        Button(onClick = { switchRecording(true) }, enabled = !busy,
                            modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget).testTag("record-start")) {
                            Text(stringResource(R.string.rec_start), translate = false)
                        }
                    }
                }
                if (!recording) return@RecordList
                item("filter") {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                            HeaderActionButton(Icons.Rounded.Search, localizedContentDescription("按应用、域名或规则筛选"),
                                { searchOpen = !searchOpen }, modifier = Modifier.size(48.dp).testTag("record-search"))
                            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                                FilterChip(selected = failuresOnly, onClick = { failuresOnly = !failuresOnly },
                                    label = { Text("失败", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("record-failures"))
                            }
                            Box(Modifier.weight(1.6f), contentAlignment = Alignment.CenterEnd) {
                                TextButton(onClick = { switchRecording(false) }, enabled = !busy,
                                    modifier = Modifier.heightIn(min = 48.dp).testTag("record-stop")) {
                                    Text(stringResource(R.string.rec_stop), translate = false)
                                }
                            }
                        }
                        if (tab == RecordTab.DNS) {
                            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), Arrangement.spacedBy(6.dp)) {
                                DnsRecordSourceFilter.entries.forEach { option ->
                                    val label = when (option) {
                                        DnsRecordSourceFilter.ALL -> R.string.rec_source_all
                                        DnsRecordSourceFilter.UPSTREAM -> R.string.rec_source_upstream
                                        DnsRecordSourceFilter.LOCAL -> R.string.rec_source_local
                                        DnsRecordSourceFilter.UNKNOWN -> R.string.rec_source_unknown
                                    }
                                    FilterChip(selected = dnsSourceFilter == option,
                                        onClick = { dnsSourceFilter = option },
                                        modifier = Modifier.heightIn(min = 48.dp).testTag("dns-source-${option.name.lowercase()}"),
                                        label = { Text(stringResource(label), translate = false) })
                                }
                            }
                        }
                        if (searchOpen || query.isNotEmpty()) PrivateInput {
                            LibrarySearchField("按应用、域名或规则筛选", "record-query", query,
                                { query = boundedSearchInput(it, 100) }, { focus.clearFocus() }, horizontalPadding = 0.dp, autoFocus = true)
                        }
                    }
                }
                if (requests != null) {
                    records(requests, current.requests.isNotEmpty(), jump, { it.seq }) { row ->
                        val label = labels[row.uid]
                        val pkg = label?.takeIf { it.installedAt != null && Instant.ofEpochMilli(row.at) >= it.installedAt }?.packageName
                        RequestRow(row, requestApp(row, labels), pkg, rtl, exitColors) { request = row }
                    }
                } else if (queries != null) {
                    records(queries, current.queries.isNotEmpty(), jump, { it.seq }) { row ->
                        QueryRow(row, dnsScale, rtl) { dns = row }
                    }
                }
            }
        }
        if (recording) {
            request?.let { row ->
                RequestDetails(row, requestApp(row, labels), { request = null }) {
                    showDiagnosis = true
                    diagnosing = DiagnosisRequest(row.destination, apps.find { it.packageName == row.process })
                }
            }
            dns?.let { row ->
                QueryDetails(row, queryApps(row, checkNotNull(record), labels), { dns = null }) {
                    showDiagnosis = true
                    diagnosing = DiagnosisRequest(row.name.trimEnd('.'), null)
                }
            }
        }
        ruleDetail?.let { RuleDetails(it) { ruleDetail = null } }
        if (showDiagnosis) {
            DiagnosisScreen(diagnosing ?: DiagnosisRequest(), apps, appsStatus, record, { target, app ->
                source.diagnose(target, app).also { diagnosis = it }
            }) {
                showDiagnosis = false
                diagnosing = null
            }
        }
    }
}

@Composable
private fun RecordList(tab: RecordTab, state: LazyListState, content: LazyListScope.() -> Unit) {
    val modifier = Modifier.fillMaxWidth().weaveScrollRefreshRate(state).testTag("record-list")
    val padding = PaddingValues(horizontal = WeaveUiTokens.screenHorizontal, vertical = 8.dp)
    LazyColumn(modifier.fillMaxSize(), state, contentPadding = padding,
        // Rules are many and short: their rows join into one card.
        verticalArrangement = Arrangement.spacedBy(if (tab == RecordTab.RULES) 0.dp else WeaveUiTokens.listGap), content = content)
}

private fun matches(term: String, vararg fields: String): Boolean =
    term.isEmpty() || fields.any { it.contains(term, ignoreCase = true) }

private fun requestApp(row: RecordedRequest, labels: Map<Int, ConnectionLabel>): String {
    val label = labels[row.uid]
    // A UID can be handed to another app after an uninstall, so an older row keeps its number.
    if (label?.installedAt != null && Instant.ofEpochMilli(row.at) >= label.installedAt) return label.text
    return row.process.ifBlank { if (row.uid > 0) "UID ${row.uid}" else "" }
}

private fun queryApps(row: RecordedQuery, record: NetworkRecord, labels: Map<Int, ConnectionLabel>): String =
    record.uidsByHost[row.name.lowercase()].orEmpty().take(3).joinToString(" · ") { labels[it]?.text ?: "UID $it" }

@Composable
private fun EmptyRecords(filtered: Boolean) {
    if (filtered) WeaveStateBlock(title = "没有匹配的连接", singleStroke = true)
    else WeaveStateBlock(title = stringResource(R.string.rec_empty), translate = false, singleStroke = true)
}

@Composable
internal fun reasonText(reason: FailureReason): String = when (reason) {
    FailureReason.TIMEOUT -> stringResource(R.string.rec_timeout)
    FailureReason.REFUSED -> stringResource(R.string.rec_refused)
    FailureReason.DNS -> stringResource(R.string.rec_dns)
    FailureReason.UNREACHABLE -> stringResource(R.string.rec_unreachable)
    FailureReason.RESET -> stringResource(R.string.rec_reset)
    FailureReason.CERTIFICATE -> stringResource(R.string.rec_certificate)
    FailureReason.TLS -> stringResource(R.string.rec_tls)
    FailureReason.NXDOMAIN -> "NXDOMAIN"
    FailureReason.SERVFAIL -> "SERVFAIL"
    FailureReason.STATUS -> stringResource(R.string.mt_status)
    FailureReason.LINE -> stringResource(R.string.mt_line_missing)
    FailureReason.REJECTED -> stringResource(R.string.diag_v_rule)
    FailureReason.CONTROL -> stringResource(R.string.rec_control)
    FailureReason.UNSUPPORTED -> stringResource(R.string.mt_unsupported)
    FailureReason.OTHER -> stringResource(R.string.rec_other)
}

internal fun elapsedText(millis: Long): String = when {
    millis < 1_000 -> "$millis ms"
    millis < 60_000 -> String.format(java.util.Locale.ROOT, "%.1f s", millis / 1000.0)
    millis < 3_600_000 -> "${millis / 60_000} min ${millis % 60_000 / 1000} s"
    else -> "${millis / 3_600_000} h ${millis % 3_600_000 / 60_000} min"
}

internal fun recordDuration(millis: Long) = elapsedText(millis).replace(".0 s", " s")

@Composable
private fun clock(at: Long): String {
    val context = LocalContext.current
    return remember(at, context) { DateFormat.getTimeFormat(context).format(Date(at)) }
}

@Composable
internal fun recordClock(at: Long): String {
    val locale = LocalConfiguration.current.locales[0]
    return remember(at, locale) { java.text.SimpleDateFormat("HH:mm:ss", locale).format(Date(at)) }
}

private fun <T> LazyListScope.records(
    plot: RecordPlot<T>, filtered: Boolean, jump: (Int) -> Unit, sequence: (T) -> Long,
    show: @Composable (T) -> Unit,
) {
    if (plot.minutes.isEmpty()) {
        item("empty") { EmptyRecords(filtered) }
        return
    }
    item("chart") { RecordHistogram(plot.bins, jump) }
    for (minute in plot.minutes) {
        item("minute-${minute.minute}", contentType = "minute") {
            Text(clock(minute.at), Modifier.padding(start = 4.dp, top = 8.dp).semantics { heading() }.testTag("minute-${minute.minute}"),
                style = MaterialTheme.typography.labelLarge.merge(TabularNumbers),
                color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
        }
        items(minute.rows, key = { sequence(it) }, contentType = { "record" }) { show(it) }
    }
}

private fun joined(vararg parts: String) = parts.filter(String::isNotBlank).joinToString(" · ")

@Composable
private fun RecordedRequest.status(): String = when {
    outcome == RecordedRequest.Outcome.FAILED -> reasonText(reason ?: FailureReason.OTHER)
    outcome == RecordedRequest.Outcome.REJECTED ->
        stringResource(if (reason == FailureReason.CONTROL) R.string.rec_control else R.string.rec_rejected)
    unanswered -> stringResource(R.string.rec_unanswered)
    else -> stringResource(R.string.rec_closed)
}

@Composable
private fun RecordedRequest.timing(): String = joined(
    stringResource(R.string.rec_duration, recordDuration(durationMs)),
    if (dialMs > 0) stringResource(R.string.rec_dial, recordDuration(dialMs)) else "",
)

@Composable
private fun RequestRow(row: RecordedRequest, app: String, pkg: String?, rtl: Boolean, exitColors: ExitColors, open: () -> Unit) {
    val exit = FlowExit.of(row.chain.firstOrNull())
    val status = row.status()
    val description = stringResource(R.string.plot_timeline, joined(app, row.destination), recordClock(row.at),
        row.timing(), joined(exit.label(), status))
    val rejected = row.outcome == RecordedRequest.Outcome.REJECTED
    val value = when {
        rejected -> stringResource(R.string.rec_rejected)
        row.failed -> status
        else -> recordDuration(row.durationMs)
    }
    DiagnosticRow(row.host, value, description, open,
        packageName = pkg, unknown = app.isEmpty(), failed = row.failed, blocked = rejected) {
        val ink = if (rejected) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f) else exit.ink(exitColors)
        RecordTimeline(timeline(row.at, row.durationMs, row.dialMs, rtl), ink, row.failed, rejected)
    }
}

@Composable
private fun RequestDetails(row: RecordedRequest, app: String, dismiss: () -> Unit, diagnose: () -> Unit) {
    val seed = ConnectionSeed(row.destination, row.network, row.uid, row.at, row.chain)
    DiagnosticSheet(row.destination, dismiss, seed, diagnose) {
        Text(joined(app, row.network.uppercase(), recordClock(row.at), row.status()), translate = false)
        ConnectionMetrics(
            row.upload, row.download, row.outcome == RecordedRequest.Outcome.CLOSED, row.durationMs,
            established = row.dialMs.takeIf { it > 0 }?.let { WeaveMetric(stringResource(R.string.rec_setup), recordDuration(it)) },
        )
        ConnectionPath(row.host, row.rule, row.chain)
    }
}

@Composable
private fun RecordedQuery.status() = when (outcome) {
    RecordedQuery.Outcome.ANSWERED -> type
    RecordedQuery.Outcome.EMPTY -> reason?.let { reasonText(it) } ?: stringResource(R.string.rec_no_answer)
    RecordedQuery.Outcome.FAILED -> reasonText(reason ?: FailureReason.OTHER)
}

@Composable
private fun RecordedQuery.origin(includeDuration: Boolean = true) = when (source) {
    RecordedQuery.Source.UPSTREAM -> joined(server, transport.let { if (it == "udp" || it == "tcp") it.uppercase() else it },
        if (includeDuration) recordDuration(elapsedMs) else "")
    RecordedQuery.Source.CACHE -> stringResource(R.string.rec_cache)
    RecordedQuery.Source.FAKE_IP -> "Fake-IP"
    RecordedQuery.Source.HOSTS -> "Hosts"
    RecordedQuery.Source.UNKNOWN -> stringResource(R.string.library_unknown)
}

@Composable
private fun QueryRow(row: RecordedQuery, scale: Long, rtl: Boolean, open: () -> Unit) {
    val elapsed = row.timedMs
    val value = when {
        row.outcome != RecordedQuery.Outcome.ANSWERED -> row.status()
        elapsed != null -> recordDuration(elapsed)
        row.source == RecordedQuery.Source.UPSTREAM -> row.type
        else -> row.origin()
    }
    val description = stringResource(R.string.plot_timeline, row.name, recordClock(row.at), row.origin(), row.status())
    DiagnosticRow(row.name, value, description, open, dns = true, failed = row.failed, inlineDot = elapsed == null) {
        val ink = if (row.outcome == RecordedQuery.Outcome.EMPTY) MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f)
            else MaterialTheme.colorScheme.primary
        RecordTimeline(timeline(row.at, elapsed, 0, rtl, scale), ink, row.failed)
    }
}

@Composable
private fun QueryDetails(row: RecordedQuery, apps: String, dismiss: () -> Unit, diagnose: () -> Unit) {
    val seed = ConnectionSeed(row.name.trimEnd('.'), "", 0, row.at, emptyList())
    DiagnosticSheet(row.name, dismiss, seed, diagnose) {
        Text(joined(row.status(), if (row.outcome == RecordedQuery.Outcome.ANSWERED) "" else row.type,
            row.origin(includeDuration = false)), translate = false)
        WeaveMetricGrid(listOfNotNull(
            WeaveMetric(stringResource(R.string.rec_query_time), recordClock(row.at)),
            row.timedMs?.let { WeaveMetric(stringResource(R.string.rec_elapsed), recordDuration(it)) },
        ), columns = 2)
        if (row.answers.isNotEmpty()) Text(row.answers.joinToString("  "), translate = false)
        if (apps.isNotEmpty()) Text(stringResource(R.string.rec_apps, apps), translate = false)
    }
}

private fun LazyListScope.rules(
    usage: RuleUsage, showUsed: Boolean, viewModel: RoutingRulesViewModel?, stats: InstalledRuleStats?,
    local: List<LocalRouteRule>, revision: String, measuredAt: Long, open: (RuleUse) -> Unit, select: (Boolean) -> Unit,
) {
    val rows = if (showUsed) usage.used else usage.unused
    val total = if (showUsed) usage.usedTotal else usage.total - usage.usedTotal
    val peak = rows.maxOfOrNull { it.hits }?.coerceAtLeast(1) ?: 1L
    item("rule-filter") {
        Column(Modifier.padding(bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !showUsed, onClick = { select(false) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("rules-unused"),
                    label = { Text(joined(stringResource(R.string.rec_unused), (usage.total - usage.usedTotal).takeIf { it > 0 }?.toString().orEmpty()), translate = false) })
                FilterChip(selected = showUsed, onClick = { select(true) }, modifier = Modifier.weight(1f).heightIn(min = 48.dp).testTag("rules-used"),
                    label = { Text(joined(stringResource(R.string.rec_used), usage.usedTotal.takeIf { it > 0 }?.toString().orEmpty()), translate = false) })
            }
            Text(stringResource(R.string.rec_scope), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, translate = false)
        }
    }
    itemsIndexed(rows, key = { _, it -> "rule:${it.index}" }, contentType = { _, _ -> "rule" }) { index, row ->
        Column(Modifier.fillMaxWidth().listPiece(index == 0, index == rows.lastIndex)) {
            RuleRow(row, peak) { open(row) }
            if (!showUsed && viewModel != null) {
                unusedRule(row, stats, measuredAt, local, revision)?.let { rule ->
                    PowerButton(R.string.rule_disable, "disable-unused-${row.index}") { viewModel.changeUnusedRule(rule, row) }
                }
            }
        }
    }
    if (total > rows.size) item("rule-more") {
        Text(stringResource(R.string.rec_more, (total - rows.size).toString()), Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
    }
}

@Composable
private fun RuleRow(row: RuleUse, peak: Long, open: () -> Unit) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val hits = if (row.hits == 0L) stringResource(R.string.rec_unused) else stringResource(R.string.rec_hits, row.hits.toString())
    val description = joined(row.label, exitText(row.exit), hits)
    Column(
        Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget)
            .clickable(onClick = open).semantics(mergeDescendants = true) { contentDescription = description }
            .alpha(if (row.hits > 0) 1f else 0.65f).padding(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(row.label, Modifier.weight(1f), fontWeight = FontWeight.Medium, maxLines = 1,
                overflow = TextOverflow.Ellipsis, translate = false, style = MaterialTheme.typography.titleSmall)
            if (row.hits > 0) Text(row.hits.toString(), translate = false, style = MaterialTheme.typography.labelLarge)
        }
        if (row.hits > 0) WeaveMeterBar(row.hits.toFloat() / peak, Modifier.fillMaxWidth().scale(if (rtl) -1f else 1f, 1f))
    }
}

@Composable
private fun RuleDetails(row: RuleUse, dismiss: () -> Unit) {
    DiagnosticSheet("#${row.index + 1}  ${row.label}", dismiss) {
        Text(exitText(row.exit), translate = false)
        if (row.hits > 0) {
            WeaveMetricGrid(listOfNotNull(
                WeaveMetric(stringResource(R.string.rec_hit_count), row.hits.toString()),
                row.hitAt.takeIf { it > 0 }?.let { WeaveMetric(stringResource(R.string.rec_last), clock(it)) },
            ), columns = 2)
        } else Text(stringResource(if (row.checked) R.string.rec_unused else R.string.rec_unreached), translate = false)
    }
}

@Composable
private fun ReportDialog(text: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val notice = LocalDialogNotice.current
    val language = LocalWeaveLanguage.current
    val shareTitle = stringResource(R.string.rep_title)
    WeavePage(title = shareTitle, translateTitle = false, onDismiss = onDismiss) {
        SelectionContainer {
            Text(text, fontFamily = FontFamily.Monospace, fontSize = 12.sp, lineHeight = 17.sp, translate = false,
                style = MaterialTheme.typography.bodySmall.copy(textDirection = TextDirection.Ltr),
                modifier = Modifier.testTag("report-text"))
        }
        Row {
            TextButton(onClick = {
                if (copySensitiveText(context, "Weave diagnostics", text, expireAfterCopy = false)) onDismiss()
                else notice.show(localizeWeaveText("无法写入剪贴板，请重试", language))
            }) { Text("复制") }
            TextButton(onClick = {
                val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                try {
                    context.startActivity(Intent.createChooser(send, shareTitle))
                } catch (_: ActivityNotFoundException) {
                    // Copy stays available on devices without a share target.
                }
            }, modifier = Modifier.testTag("report-share")) { Text(stringResource(R.string.rep_share), translate = false) }
        }
    }
}
