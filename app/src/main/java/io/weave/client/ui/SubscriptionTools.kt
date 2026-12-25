package io.weave.client.ui

import androidx.compose.runtime.saveable.rememberSaveable

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Checklist
import androidx.compose.material.icons.rounded.JoinInner
import androidx.compose.material.icons.rounded.DragHandle
import androidx.compose.material3.*
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.domain.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import io.weave.client.subscription.SubscriptionUrlPolicy
import io.weave.client.subscription.SubscriptionSecretStore

@Composable
internal fun SubscriptionTools(vm: AppViewModel, onManageManual: () -> Unit, close: () -> Unit) {
    var page by rememberSaveable { mutableIntStateOf(0) }
    val liveEpoch by vm.groupProfileEpoch.collectAsStateWithLifecycle()
    when (page) {
        R.string.source_alert_title, R.string.net_refresh_usage, R.string.power_groups, R.string.power_links -> {
            if (liveEpoch == null) {
                PowerSheet(page, close, error = true) {}
                return
            }
            // A restored tool must wait for its profile and never write into a replacement.
            val epoch = rememberSaveable { requireNotNull(liveEpoch) }
            if (epoch != liveEpoch) {
                PowerSheet(page, close, error = true) {}
                return
            }
            when (page) {
                R.string.source_alert_title -> AlertCenter(vm.displaySubscriptions(), epoch, close)
                R.string.net_refresh_usage -> UsageBatch(vm.displaySubscriptions(), close) { id ->
                    vm.refreshQuotaForBatch(id, epoch)
                }
                R.string.power_groups -> GroupTools(vm, close)
                R.string.power_links -> LinkBatch(close) { links, progress -> vm.importLinks(epoch, links, progress) }
            }
        }
        SAME_NODES -> ExactNodeReviewDialog(close)
        ORDER -> SubscriptionOrderSheet(vm.displaySubscriptions(), liveEpoch, close, vm::saveOrder)
        else -> {
            val subs = vm.displaySubscriptions()
            WeaveSheet(close, Modifier.testTag("subscription-tools")) {
                Column(
                    Modifier.padding(horizontal = 6.dp, vertical = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    TOOLS.chunked(2).forEach { line ->
                        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            line.forEach { (label, icon, tag) ->
                                WeaveTile(stringResource(label), icon(), Modifier.weight(1f).fillMaxHeight().testTag(tag)) { page = label }
                            }
                        }
                    }
                }
                if (subs.size > 1) WeaveActionRow(Icons.Rounded.DragHandle, "订阅排序",
                    { page = ORDER }, Modifier.testTag("subscription-order-open"), enabled = liveEpoch != null)
                if (subs.size > 1) WeaveActionRow(Icons.Rounded.JoinInner, "相同节点", { page = SAME_NODES })
                if (subs.any { it.manualNode }) WeaveActionRow(Icons.Rounded.Checklist, "整理手动节点", { close(); onManageManual() })
            }
        }
    }
}

private const val SAME_NODES = -1
private const val ORDER = -2

private val TOOLS = listOf<Triple<Int, () -> androidx.compose.ui.graphics.vector.ImageVector, String>>(
    Triple(R.string.power_groups, { WeaveIcons.Branches }, "groups"),
    Triple(R.string.source_alert_title, { WeaveIcons.Bell }, "alerts"),
    Triple(R.string.net_refresh_usage, { WeaveIcons.Pie }, "balances"),
    Triple(R.string.power_links, { WeaveIcons.Layers }, "links"),
)

internal class ImportLine(val number: Int, val title: String, val url: String)

internal fun parseLinks(raw: String): List<ImportLine> {
    val policy = SubscriptionUrlPolicy()
    val seen = hashSetOf<java.net.URI>()
    return buildList {
        raw.lineSequence().forEachIndexed { index, row ->
            val url = row.trim()
            if (url.isEmpty()) return@forEachIndexed
            val uri = policy.validate(url)
            if (seen.add(uri)) add(ImportLine(index + 1, "${uri.host.take(45)} · ${index + 1}", url))
            require(size <= 8)
        }
    }
}

@Composable
internal fun LinkBatch(close: () -> Unit, load: suspend (List<ImportLine>, (Int, Boolean) -> Unit) -> Unit) {
    val scope = rememberCoroutineScope()
    var raw by rememberToolDraft { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var results by rememberToolDraft(raw) { mutableStateOf(emptyMap<Int, Boolean>()) }
    val lines = remember(raw) { runCatching { parseLinks(raw) }.getOrNull() }
    var skipped by rememberToolDraft(raw) { mutableStateOf(emptySet<Int>()) }
    val pending = lines.orEmpty().filter { it.number !in skipped && results[it.number] != true }
    PowerSheet(R.string.power_links, close, running, lines == null,
        action = R.string.shortcut_import_short, apply = if (pending.isEmpty()) null else ({
            running = true
            scope.launch {
                try { load(pending) { i, ok -> results = results + (i to ok) } }
                finally { running = false }
            }
        })) {
        if (!running && results.isEmpty()) item { DocumentInput(raw, "https://…\nhttps://…") { raw = it } }
        item { Text("HTTPS · ${pending.size} / 8") }
        lines.orEmpty().forEach { line ->
            item {
                val state = results[line.number]
                if (state == true) Text("✓ ${line.title}", translate = false)
                else PickRow(line.title, if (state == false) stringResource(R.string.power_failed) else "HTTPS",
                    line.number !in skipped) { yes ->
                    if (!running) skipped = if (yes) skipped - line.number else skipped + line.number
                }
            }
        }
    }
}

private fun usage(plan: Subscription?) = plan?.quota?.let {
    TrafficFormat.bytes(it.usedBytes) + " / " + (if (it.totalBytes > 0) TrafficFormat.bytes(it.totalBytes) else "—")
} ?: "—"

@Composable
internal fun UsageBatch(current: List<Subscription>, close: () -> Unit, refresh: suspend (String) -> Unit) {
    val initial = remember { current.filter { it.enabled && it.remote } }
    val live = current.associateBy { it.id }
    var results by rememberToolDraft { mutableStateOf(emptyMap<String, Boolean>()) }
    var selected by rememberToolDraft { mutableStateOf(emptySet<String>()) }
    val scope = rememberCoroutineScope()
    var running by remember { mutableStateOf(false) }
    PowerSheet(R.string.net_refresh_usage, close, running, action = R.string.net_refresh_usage,
        apply = if (selected.isEmpty()) null else ({
            val queue = selected
            running = true
            scope.launch {
                try {
                    for (id in queue) {
                        val ok = try { refresh(id); true }
                        catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                        catch (_: Exception) { false }
                        results = results + (id to ok)
                        if (ok) selected = selected - id
                    }
                } finally { running = false }
            }
        })) {
        item {
            Row {
                PowerButton(R.string.library_all, "all-plans", !running) { selected = initial.mapTo(hashSetOf()) { it.id } }
                PowerButton(R.string.library_reset, "reset-plans", !running) { selected = emptySet() }
            }
            Text("${selected.size} / ${initial.size}")
        }
        items(initial.size) { i ->
            val plan = initial[i]
            val id = plan.id
            val detail = when (results[id]) {
                true -> "✓ ${usage(plan)} → ${usage(live[id])}"
                false -> "× ${usage(plan)} · " + stringResource(R.string.net_no_usage)
                null -> usage(plan)
            }
            PickRow(plan.name, detail, id in selected) {
                if (!running) selected = if (it) selected + id else selected - id
            }
        }
    }
}

internal fun warningLabels(plan: Subscription, now: Long): List<Int> = buildList {
    val quota = plan.quota ?: return@buildList
    if (quota.totalBytes > 0 && quota.usedBytes >= quota.totalBytes) add(R.string.source_quota_empty)
    else if (PlanState.LOW.matches(plan, now)) add(R.string.source_quota_low)
    if (PlanState.EXPIRED.matches(plan, now)) add(R.string.source_expired)
    else if (PlanState.SOON.matches(plan, now)) add(R.string.library_soon)
}

@Composable
private fun AlertCenter(sources: List<Subscription>, epoch: String?, close: () -> Unit) {
    val context = LocalContext.current.applicationContext
    // Opening the store reads and decrypts, so leave that to the first background access.
    val store by remember { lazy { SubscriptionSecretStore(context) } }
    val plans = remember(sources) { sources.filter { it.remote && it.enabled } }
    var before by rememberToolDraft(epoch) { mutableStateOf<Map<String, SubscriptionSecretStore.SourceAlerts>?>(null) }
    var chosen by rememberToolDraft(epoch) { mutableStateOf(emptySet<String>()) }
    var failed by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val now = remember { System.currentTimeMillis() }
    val labels = remember(plans) { plans.associate { it.id to warningLabels(it, now) } }
    val sorted = remember(plans) { plans.sortedByDescending { labels.getValue(it.id).size } }
    LaunchedEffect(plans.map { it.id }) {
        if (before?.keys == plans.mapTo(hashSetOf()) { it.id }) return@LaunchedEffect
        before = null
        failed = false
        withContext(Dispatchers.IO) {
            runCatching {
                plans.associate { it.id to store.readAlerts(it.id).also { alert -> check(alert.epoch == epoch) } }
            }
        }.onFailure { failed = true }.onSuccess { saved ->
            before = saved
            chosen = saved.filterValues { it.enabled }.keys
        }
    }
    val original = before
    PowerSheet(R.string.source_alert_title, close, saving, failed,
        apply = if (original == null || chosen == original.filterValues { it.enabled }.keys) null else ({
            val next = chosen
            saving = true
            scope.launch {
                val saved = withContext(Dispatchers.IO) { runCatching { store.saveAlerts(original, next) } }
                saving = false
                if (saved.isSuccess) close() else failed = true
            }
        })) {
        item {
            Text("自动更新时提醒流量和到期")
            Text(stringResource(R.string.source_expiring) + " · " + stringResource(R.string.source_quota_low), translate = false)
            Row {
                PowerButton(R.string.library_all, "enable-alerts", original != null && !saving) { chosen = labels.keys }
                PowerButton(R.string.library_reset, "disable-alerts", original != null && !saving) { chosen = emptySet() }
            }
        }
        if (original != null) items(sorted.size) { i ->
            val plan = sorted[i]
            val detail = labels.getValue(plan.id).map { stringResource(it) } + usage(plan)
            PickRow(plan.name, detail.joinToString(" · "), plan.id in chosen) {
                if (!saving) chosen = if (it) chosen + plan.id else chosen - plan.id
            }
        }
    }
}
