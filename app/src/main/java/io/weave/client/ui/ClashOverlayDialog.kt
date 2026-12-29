package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.routing.ClashOverlayStore
import io.weave.client.routing.ClashRouteOverlay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun ClashOverlayDialog(owner: AppViewModel, close: () -> Unit) {
    val scope = rememberCoroutineScope()
    val scroll = rememberLazyListState()
    var busy by remember { mutableStateOf(false) }
    var text by rememberToolDraft { mutableStateOf("") }
    var error by remember { mutableStateOf(false) }
    var reviewed by remember { mutableStateOf<ClashOverlayStore.Review?>(null) }
    var selected by remember { mutableStateOf(ClashRouteOverlay.Selection()) }
    var undo by remember { mutableStateOf<ClashOverlayStore.Undo?>(null) }
    var reverted by remember { mutableStateOf(false) }

    fun launch(block: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = false
        scope.launch {
            try {
                block()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                error = true
            } finally { busy = false }
            scroll.scrollToItem(0)
        }
    }
    val plan = reviewed
    val receipt = undo
    val delta = remember(plan, selected) { plan?.additions?.selected(selected) }
    val names = remember(plan) { plan?.additions?.groups?.associate { it.id to it.name }.orEmpty() }
    val changed = delta != null && (delta.groups.isNotEmpty() || delta.rules.isNotEmpty() || delta.dns.isNotEmpty())
    WeaveToolScreen(stringResource(R.string.overlay_title), onDismiss = { if (!busy) close() }, secure = true, actions = {
        when {
            receipt != null -> TextButton(modifier = Modifier.monetActionPaper(), enabled = !busy, onClick = {
                launch { owner.undoOverlay(receipt); reverted = true; undo = null }
            }) { Text(stringResource(R.string.overlay_undo), translate = false) }
            reverted -> TextButton(modifier = Modifier.monetActionPaper(), onClick = close) { Text(stringResource(R.string.overlay_close), translate = false) }
            plan == null -> TextButton(modifier = Modifier.monetActionPaper(), enabled = !busy && text.isNotBlank(), onClick = {
                launch { reviewed = owner.reviewOverlay(text) }
            }) { Text(stringResource(R.string.overlay_preview), translate = false) }
            else -> TextButton(modifier = Modifier.monetActionPaper(), enabled = !busy && changed, onClick = {
                launch { undo = owner.applyOverlay(plan, selected); reviewed = null; text = "" }
            }) { Text(stringResource(R.string.overlay_apply), translate = false) }
        }
    }) {
        LazyColumn(state = scroll, contentPadding = PaddingValues(20.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (error) item { Text(stringResource(R.string.overlay_error), translate = false, color = MaterialTheme.colorScheme.error) }
            if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            if (receipt != null || reverted) {
                item { Text(stringResource(if (reverted) R.string.overlay_undone else R.string.overlay_done), translate = false) }
            } else if (plan == null || delta == null) {
                item { Text(stringResource(R.string.overlay_instructions), translate = false) }
                item {
                    PrivateInput {
                        OutlinedTextField(text, { input ->
                            error = input.length > ClashRouteOverlay.LIMIT
                            text = if (error) "" else input
                        }, Modifier.fillMaxWidth(), enabled = !busy, minLines = 12, maxLines = 22,
                            label = { Text("YAML", translate = false) },
                            textStyle = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false))
                    }
                }
            } else {
                val all = plan.additions
                item {
                    TextButton(enabled = !busy, onClick = { reviewed = null; error = false }) {
                        Text(stringResource(R.string.overlay_edit), translate = false)
                    }
                    if (all.omitted > 0) Text(stringResource(R.string.overlay_omitted, all.omitted), translate = false)
                    if (all.groups.isNotEmpty()) ControlSwitch(stringResource(R.string.overlay_groups) + " · " + delta.groups.size,
                        selected.groups) { if (!busy) selected = selected.copy(groups = it) }
                    if (all.rules.isNotEmpty()) ControlSwitch(stringResource(R.string.overlay_rules) + " · " + delta.rules.size,
                        selected.rules) { if (!busy) selected = selected.copy(rules = it) }
                    if (all.dns.isNotEmpty()) ControlSwitch("DNS · ${delta.dns.size}", selected.dns) {
                        if (!busy) selected = selected.copy(dns = it)
                    }
                }
                items(delta.groups) { group -> NetworkRow(group.name, "${group.strategy.mihomoType} · ${group.members.size}") }
                items(delta.rules) { rule -> NetworkRow(rule.value, "${rule.type} → ${names[rule.groupId] ?: rule.action.name}") }
                items(delta.dns) { policy -> NetworkRow(policy.domain,
                    listOfNotNull(policy.resolver?.name, "IP".takeIf { policy.realAddress }).joinToString(" · ")) }
            }
        }
    }
}
