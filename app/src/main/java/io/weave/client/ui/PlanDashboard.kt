package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.domain.Subscription

@Composable
internal fun RefreshMatching(rows: List<Subscription>, refresh: (Set<String>) -> Unit) {
    val ids = remember(rows) { rows.refreshableIds() }
    if (ids.isEmpty()) return
    var confirm by remember(ids) { mutableStateOf(false) }
    val label = stringResource(R.string.library_refresh, ids.size)
    HeaderActionButton(Icons.Rounded.Refresh, label, { confirm = true }, Modifier.testTag("plan-refresh"))
    if (!confirm) return
    WeaveDialog(
        onDismissRequest = { confirm = false },
        text = { Text(label, translate = false) },
        confirmButton = {
            TextButton(onClick = { confirm = false; refresh(ids) }, modifier = Modifier.testTag("plan-confirm")) {
                Text(stringResource(android.R.string.ok), translate = false)
            }
        },
        dismissButton = {
            TextButton(onClick = { confirm = false }) { Text(stringResource(android.R.string.cancel), translate = false) }
        },
    )
}
