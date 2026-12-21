package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R

@Composable
internal fun <T> LibraryTools(
    tag: String,
    current: T,
    initial: T,
    apply: (T) -> Unit,
    controls: @Composable (T, (T) -> Unit) -> Unit,
) {
    var open by remember { mutableStateOf(false) }
    val title = stringResource(R.string.library_filter)
    val changed = current != initial
    IconToggleButton(changed, { open = true }, Modifier.testTag(tag)) {
        Icon(
            WeaveIcons.Filter, contentDescription = title, modifier = Modifier.size(WeaveUiTokens.iconSize),
            tint = if (changed) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
    if (!open) return
    var draft by remember(current) { mutableStateOf(current) }
    WeaveDialog(
        onDismissRequest = { open = false },
        title = { Text(title, translate = false) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                controls(draft) { draft = it }
            }
        },
        dismissButton = {
            TextButton(onClick = { draft = initial }) { Text(stringResource(R.string.library_reset), translate = false) }
        },
        confirmButton = {
            TextButton(onClick = { apply(draft); open = false }, modifier = Modifier.testTag("library-apply")) {
                Text(stringResource(android.R.string.ok), translate = false)
            }
        },
    )
}

@Composable
internal fun <T> ToolChoices(title: Int, choices: List<T>, current: T, label: (T) -> Int, select: (T) -> Unit) {
    Text(stringResource(title), style = MaterialTheme.typography.labelLarge, translate = false)
    ChoiceChips(choices, current, { stringResource(label(it)) }, select = select)
}

@Composable
internal fun ToolMenu(title: Int, values: List<String>, selected: String?, select: (String?) -> Unit) {
    if (values.isEmpty() && selected == null) return
    var expanded by remember { mutableStateOf(false) }
    val all = stringResource(R.string.library_all)
    val name = stringResource(title)
    OutlinedButton(onClick = { expanded = true }, modifier = Modifier.fillMaxWidth()) {
        Text("$name · ${selected ?: all}", maxLines = 2, translate = false)
    }
    if (expanded) {
        WeaveDialog(
            onDismissRequest = { expanded = false },
            title = { Text(name, translate = false) },
            text = {
                androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max = 340.dp)) {
                    items(values.size + 1) { index ->
                        val value = values.getOrNull(index - 1)
                        TextButton(onClick = { select(value); expanded = false }, modifier = Modifier.fillMaxWidth()) {
                            Text(value ?: all, translate = false)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { expanded = false }) { Text(stringResource(android.R.string.cancel), translate = false) }
            },
        )
    }
}
