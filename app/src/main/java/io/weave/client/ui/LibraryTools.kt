package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Tune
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
    IconToggleButton(current != initial, { open = true }, Modifier.testTag(tag)) {
        Icon(Icons.Rounded.Tune, contentDescription = title)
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
    ChoiceChips(choices, current, { stringResource(label(it)) }, select)
}
