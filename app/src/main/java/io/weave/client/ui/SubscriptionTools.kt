package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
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

@Composable
internal fun SubscriptionTools(vm: AppViewModel, close: () -> Unit) {
    var page by remember { mutableIntStateOf(0) }
    when (page) {
        R.string.net_refresh_usage -> {
            val subs by vm.subscriptions.collectAsStateWithLifecycle()
            val epoch = remember { vm.groupProfileEpoch.value }
            UsageBatch(subs, close) { id -> vm.refreshQuotaForBatch(id, requireNotNull(epoch)) }
        }
        R.string.power_groups -> GroupTools(vm, close)
        R.string.power_links -> {
            val epoch = remember { vm.groupProfileEpoch.value }
            if (epoch == null) PowerSheet(page, close, error = true) {}
            else LinkBatch(close) { links, progress -> vm.importLinks(epoch, links, progress) }
        }
        else -> PowerSheet(R.string.power_tools, close) {
            item { PowerButton(R.string.power_groups, "groups") { page = R.string.power_groups } }
            item { PowerButton(R.string.net_refresh_usage, "balances") { page = R.string.net_refresh_usage } }
            item { PowerButton(R.string.power_links, "links") { page = R.string.power_links } }
        }
    }
}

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
    var raw by remember { mutableStateOf("") }
    var running by remember { mutableStateOf(false) }
    var results by remember(raw) { mutableStateOf(emptyMap<Int, Boolean>()) }
    val lines = remember(raw) { runCatching { parseLinks(raw) }.getOrNull() }
    var skipped by remember(raw) { mutableStateOf(emptySet<Int>()) }
    val pending = lines.orEmpty().filter { it.number !in skipped && results[it.number] != true }
    PowerSheet(R.string.power_links, close, running, lines == null,
        action = R.string.power_import, apply = if (pending.isEmpty()) null else ({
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
    var results by remember { mutableStateOf(emptyMap<String, Boolean>()) }
    var selected by remember { mutableStateOf(emptySet<String>()) }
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
