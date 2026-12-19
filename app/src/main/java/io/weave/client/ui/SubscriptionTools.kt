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
        R.string.power_groups -> GroupTools(vm, close)
        R.string.power_links -> {
            val epoch = remember { vm.groupProfileEpoch.value }
            if (epoch == null) PowerSheet(page, close, error = true) {}
            else LinkBatch(close) { links, progress -> vm.importLinks(epoch, links, progress) }
        }
        else -> PowerSheet(R.string.power_tools, close) {
            item { PowerButton(R.string.power_groups, "groups") { page = R.string.power_groups } }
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
