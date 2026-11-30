package io.weave.client.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.core.dns.PrivateHostsDraft
import java.io.IOException
import kotlinx.coroutines.launch

/** Intentionally accepts no write or networking callback. The draft is never saveable state. */
@Composable internal fun PrivateHostsPreview(fakeIp: Boolean) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }, modifier = Modifier.testTag("hosts-preview-toggle")) {
        Text(stringResource(R.string.local_hosts_title), translate = false)
    }
    if (!open) return
    CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
        var draft by remember { mutableStateOf("") }
        var checked by remember(draft, fakeIp) { mutableStateOf(false) }
        val result = remember(draft, fakeIp, checked) {
            if (!checked) null else try { Result.success(PrivateHostsDraft.parse(draft)) }
            catch (failure: PrivateHostsDraft.Invalid) { Result.failure(failure) }
        }
        Column {
            Text(stringResource(R.string.local_hosts_scope), style = MaterialTheme.typography.bodySmall, translate = false)
            OutlinedTextField(
                value = draft, onValueChange = { draft = it.take(PrivateHostsDraft.MAX_LENGTH + 1) },
                label = { Text(stringResource(R.string.local_hosts_input), translate = false) },
                minLines = 2, maxLines = 5, keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth().testTag("hosts-preview-input"),
            )
            TextButton(onClick = { checked = true }, modifier = Modifier.testTag("hosts-preview-check")) {
                Text(stringResource(R.string.local_hosts_check), translate = false)
            }
            result?.onSuccess {
                Text(stringResource(R.string.local_hosts_result, it.staticCount, it.resolverCount, if (fakeIp) it.count else 0),
                    modifier = Modifier.testTag("hosts-preview-summary"), translate = false)
            }?.onFailure {
                val line = (it as PrivateHostsDraft.Invalid).line
                val message = if (line > 0) stringResource(R.string.local_hosts_invalid, line) else stringResource(R.string.local_hosts_limit)
                Text(message, color = MaterialTheme.colorScheme.error, translate = false)
            }
        }
    }
}

@Composable internal fun ResolverHistoryPanel(state: DnsProbeState) {
    var open by remember { mutableStateOf(false) }
    TextButton(onClick = { open = !open }, modifier = Modifier.testTag("resolver-history-toggle")) {
        Text(stringResource(R.string.local_dns_title), translate = false)
    }
    if (!open) return
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val copy = rememberAppOwnedCopy()
    var rows by remember { mutableStateOf(emptyList<ResolverTally>()) }
    var busy by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    suspend fun read(append: List<ResolverTally> = emptyList(), clear: Boolean = false) {
        try {
            rows = ResolverJournal.update(context, append, clear)
            error = false
        } catch (_: IOException) {
            rows = emptyList()
            error = true
        } finally { busy = false }
    }
    LaunchedEffect(context) { read() }
    val measured = remember(state) { ResolverJournal.from(state) }
    val available = ResolverJournal.retained(measured, System.currentTimeMillis())
    val already = available.firstOrNull()?.let { current -> rows.any { it.at == current.at } } == true
    Column {
        Text(stringResource(R.string.local_dns_scope), style = MaterialTheme.typography.bodySmall, translate = false)
        Row {
            TextButton(enabled = !busy && !error && !already && available.isNotEmpty(),
                onClick = { busy = true; scope.launch { read(available) } }, modifier = Modifier.testTag("resolver-history-save")) {
                Text(stringResource(if (already) R.string.local_dns_saved else R.string.local_dns_save), translate = false)
            }
            TextButton(enabled = !busy && (rows.isNotEmpty() || error),
                onClick = { busy = true; scope.launch { read(clear = true) } }, modifier = Modifier.testTag("resolver-history-clear")) {
                Text(stringResource(R.string.local_evidence_clear), translate = false)
            }
        }
        if (error) Text(stringResource(R.string.local_evidence_error), color = MaterialTheme.colorScheme.error, translate = false)
        else if (!busy && rows.isEmpty()) Text(stringResource(R.string.local_evidence_empty), translate = false)
        else rows.groupBy { it.preset to it.transport }.forEach { (key, group) ->
            Text("${copy(key.first.label)} · ${key.second.label}   ${group.sumOf { it.answers }}/${group.sumOf { it.tries }}",
                style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), translate = false)
        }
    }
}
