package io.weave.client.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.DateFormat
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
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
import io.weave.client.domain.TrafficFormat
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
    var query by rememberSaveable { mutableStateOf("") }
    var failuresOnly by rememberSaveable { mutableStateOf(false) }
    var showUsed by rememberSaveable { mutableStateOf(false) }
    var record by remember { mutableStateOf<NetworkRecord?>(null) }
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
    var report by remember { mutableStateOf<String?>(null) }
    val listState = key(tab) { rememberLazyListState() }
    val visible = lifecycle.isAtLeast(Lifecycle.State.RESUMED)

    val polling = connected && visible && !listState.isScrollInProgress
    LaunchedEffect(polling, tab, reload) {
        while (polling) {
            val result = runCatching {
                if (tab == RecordTab.RULES) {
                    usage = source.rules()
                    measuredAt = android.os.SystemClock.elapsedRealtime()
                } else record = source.record()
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
                        ConnectionLabel(owner?.app?.label ?: "UID $uid", owner?.let { Instant.ofEpochMilli(it.installedAt) })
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
                if (!unreadable) record = NetworkRecord(enabled = on)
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
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize().weaveScrollRefreshRate(listState).testTag("record-list"),
            contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            if (unreadable) item("error") {
                WeaveStateBlock(title = stringResource(R.string.rec_unreadable), icon = Icons.Rounded.Warning,
                    tone = WeaveStatusTone.CRITICAL, actionLabel = "重试", onAction = { reload++ }, translate = false)
            }
            if (tab == RecordTab.RULES) {
                usage?.let { rules(it, showUsed, rulesViewModel, stats, local, revision, measuredAt) { used -> showUsed = used } }
                return@LazyColumn
            }
            val current = record ?: return@LazyColumn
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
            if (!recording) return@LazyColumn
            item("filter") {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    OutlinedTextField(
                        value = query, onValueChange = { query = boundedSearchInput(it, 100) },
                        label = { Text("按应用、域名或规则筛选") }, singleLine = true,
                        trailingIcon = {
                            if (query.isNotEmpty()) IconButton(onClick = { query = "" }) {
                                Icon(Icons.Rounded.Close, localizedContentDescription("清除"))
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                        FilterChip(selected = failuresOnly, onClick = { failuresOnly = !failuresOnly },
                            label = { Text("失败") }, modifier = Modifier.testTag("record-failures"))
                        TextButton(onClick = { switchRecording(false) }, enabled = !busy, modifier = Modifier.testTag("record-stop")) {
                            Text(stringResource(R.string.rec_stop), translate = false)
                        }
                    }
                }
            }
            if (tab == RecordTab.REQUESTS) {
                val rows = current.requests.filter { row ->
                    (!failuresOnly || row.outcome == RecordedRequest.Outcome.FAILED || row.unanswered) &&
                        matches(term, row.destination, row.rule, requestApp(row, labels), row.process)
                }
                if (rows.isEmpty()) item("empty") { EmptyRecords(current.requests.isNotEmpty()) }
                items(rows, key = { it.seq }, contentType = { "request" }) { row ->
                    val create = LocalConnectionRule.current
                    RequestRow(row, requestApp(row, labels), create) {
                        showDiagnosis = true
                        diagnosing = DiagnosisRequest(row.destination, apps.find { it.packageName == row.process })
                    }
                }
            } else {
                val rows = current.queries.filter { row ->
                    (!failuresOnly || row.outcome != RecordedQuery.Outcome.ANSWERED) &&
                        matches(term, row.name, row.server, queryApps(row, current, labels))
                }
                if (rows.isEmpty()) item("empty") { EmptyRecords(current.queries.isNotEmpty()) }
                items(rows, key = { it.seq }, contentType = { "query" }) { row -> QueryRow(row, queryApps(row, current, labels)) }
            }
        }
        if (showDiagnosis) {
            DiagnosisScreen(diagnosing ?: DiagnosisRequest(), apps, appsStatus, record, { target, app ->
                source.diagnose(target, app).also { diagnosis = it }
            }) {
                showDiagnosis = false
                diagnosing = null
            }
        }
        report?.let { text -> ReportDialog(text) { report = null } }
    }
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
    if (filtered) WeaveStateBlock(title = "没有匹配的连接", icon = Icons.Rounded.SyncAlt)
    else WeaveStateBlock(title = stringResource(R.string.rec_empty), icon = Icons.Rounded.SyncAlt, translate = false)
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

@Composable
private fun clock(at: Long): String {
    val context = LocalContext.current
    return remember(at, context) { DateFormat.getTimeFormat(context).format(Date(at)) }
}

/** The shared row shape: a literal left-to-right title with its state, then supporting lines. */
@Composable
private fun RecordRow(title: String, state: String, tone: WeaveStatusTone, lines: List<String>, onClick: (() -> Unit)? = null, clickLabel: String? = null,
    diagnose: (() -> Unit)? = null,
) {
    val tap = if (onClick != null) Modifier.clickable(onClickLabel = clickLabel, onClick = onClick) else Modifier
    LiquidGlassPanel(shape = RoundedCornerShape(WeaveUiTokens.radiusMedium), modifier = Modifier.fillMaxWidth().then(tap)) {
        Column(
            Modifier.fillMaxWidth().padding(14.dp).semantics(mergeDescendants = true) {},
            verticalArrangement = Arrangement.spacedBy(3.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(title, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Ltr),
                    modifier = Modifier.weight(1f), translate = false)
                Text(state, color = if (tone == WeaveStatusTone.NEUTRAL) MaterialTheme.colorScheme.onSurfaceVariant else weaveToneColor(tone),
                    fontSize = 12.sp, fontWeight = FontWeight.Medium, translate = false)
                if (diagnose != null) IconButton(diagnose) {
                    Icon(Icons.Rounded.TravelExplore, stringResource(R.string.diag_title))
                }
            }
            lines.filter(String::isNotBlank).forEach { line ->
                Text(line, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), translate = false)
            }
        }
    }
}

private fun joined(vararg parts: String) = parts.filter(String::isNotBlank).joinToString(" · ")

@Composable
private fun RequestRow(row: RecordedRequest, app: String, create: ((ConnectionSeed) -> Unit)?, onClick: () -> Unit) {
    val tone = when {
        row.outcome == RecordedRequest.Outcome.FAILED -> WeaveStatusTone.CRITICAL
        row.unanswered -> WeaveStatusTone.CAUTION
        else -> WeaveStatusTone.NEUTRAL
    }
    val state = when {
        row.outcome == RecordedRequest.Outcome.FAILED -> reasonText(row.reason ?: FailureReason.OTHER)
        row.outcome == RecordedRequest.Outcome.REJECTED ->
            stringResource(if (row.reason == FailureReason.CONTROL) R.string.rec_control else R.string.rec_rejected)
        row.unanswered -> stringResource(R.string.rec_unanswered)
        else -> stringResource(R.string.rec_closed)
    }
    val closed = row.outcome == RecordedRequest.Outcome.CLOSED
    RecordRow(
        title = row.destination, state = state, tone = tone,
        lines = listOf(
            joined(app, row.network.uppercase(), clock(row.at)),
            exitPath(row.rule, row.chain),
            joined(
                stringResource(R.string.rec_duration, elapsedText(row.durationMs)),
                if (closed && row.dialMs > 0) stringResource(R.string.rec_dial, elapsedText(row.dialMs)) else "",
                if (closed) "↓ ${TrafficFormat.bytes(row.download)}  ↑ ${TrafficFormat.bytes(row.upload)}" else "",
            ),
        ),
        onClick = if (create == null) onClick else ({
            create(ConnectionSeed(row.destination, row.network, row.uid, row.at, row.chain))
        }),
        clickLabel = stringResource(if (create == null) R.string.diag_title else R.string.power_new_rule),
        diagnose = if (create == null) null else onClick,
    )
}

@Composable
private fun QueryRow(row: RecordedQuery, apps: String) {
    val create = LocalConnectionRule.current
    val source = when (row.source) {
        RecordedQuery.Source.UPSTREAM -> joined(row.server, row.transport.let { if (it == "udp" || it == "tcp") it.uppercase() else it }, elapsedText(row.elapsedMs))
        RecordedQuery.Source.CACHE -> stringResource(R.string.rec_cache)
        RecordedQuery.Source.FAKE_IP -> "Fake-IP"
        RecordedQuery.Source.HOSTS -> "Hosts"
    }
    RecordRow(
        title = row.name,
        onClick = create?.let { add -> { add(ConnectionSeed(row.name.trimEnd('.'), "", 0, row.at, emptyList())) } },
        clickLabel = stringResource(R.string.power_new_rule),
        state = when (row.outcome) {
            RecordedQuery.Outcome.ANSWERED -> row.type
            RecordedQuery.Outcome.EMPTY -> row.reason?.let { reasonText(it) } ?: stringResource(R.string.rec_no_answer)
            RecordedQuery.Outcome.FAILED -> reasonText(row.reason ?: FailureReason.OTHER)
        },
        tone = when (row.outcome) {
            RecordedQuery.Outcome.FAILED -> WeaveStatusTone.CRITICAL
            RecordedQuery.Outcome.EMPTY -> if (row.reason != null) WeaveStatusTone.CAUTION else WeaveStatusTone.NEUTRAL
            RecordedQuery.Outcome.ANSWERED -> WeaveStatusTone.NEUTRAL
        },
        lines = listOf(
            joined(source, if (row.outcome == RecordedQuery.Outcome.ANSWERED) "" else row.type, clock(row.at)),
            row.answers.joinToString("  "),
            if (apps.isEmpty()) "" else stringResource(R.string.rec_apps, apps),
        ),
    )
}

private fun LazyListScope.rules(
    usage: RuleUsage, showUsed: Boolean, viewModel: RoutingRulesViewModel?, stats: InstalledRuleStats?,
    local: List<LocalRouteRule>, revision: String, measuredAt: Long, select: (Boolean) -> Unit,
) {
    val rows = if (showUsed) usage.used else usage.unused
    val total = if (showUsed) usage.usedTotal else usage.total - usage.usedTotal
    item("rule-filter") {
        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = !showUsed, onClick = { select(false) }, modifier = Modifier.testTag("rules-unused"),
                    label = { Text("${stringResource(R.string.rec_unused)}  ${usage.total - usage.usedTotal}", translate = false) })
                FilterChip(selected = showUsed, onClick = { select(true) }, modifier = Modifier.testTag("rules-used"),
                    label = { Text("${stringResource(R.string.rec_used)}  ${usage.usedTotal}", translate = false) })
            }
            Text(stringResource(R.string.rec_scope), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, translate = false)
        }
    }
    items(rows, key = { "rule:${it.index}" }, contentType = { "rule" }) { row ->
        RuleRow(row)
        if (!showUsed && viewModel != null) {
            unusedRule(row, stats, measuredAt, local, revision)?.let { rule ->
                PowerButton(R.string.rule_disable, "disable-unused-${row.index}") { viewModel.changeUnusedRule(rule, row) }
            }
        }
    }
    if (total > rows.size) item("rule-more") {
        Text(stringResource(R.string.rec_more, (total - rows.size).toString()), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
    }
}

@Composable
private fun RuleRow(row: RuleUse) {
    RecordRow(
        title = row.label, state = "#${row.index + 1}", tone = WeaveStatusTone.NEUTRAL,
        lines = listOf(
            exitText(row.exit),
            when {
                row.hits > 0 -> joined(stringResource(R.string.rec_hits, row.hits.toString()),
                    if (row.hitAt > 0) stringResource(R.string.rec_last, clock(row.hitAt)) else "")
                row.checked -> ""
                else -> stringResource(R.string.rec_unreached)
            },
        ),
    )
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
