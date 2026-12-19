package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PieChart
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.domain.Subscription
import io.weave.client.domain.TrafficFormat

@Composable
internal fun PlanDashboard(rows: List<Subscription>, onOpen: (String) -> Unit) {
    val plans = remember(rows) { rows.filter { it.remainingBytes != null } }
    if (plans.isEmpty()) return
    var open by remember { mutableStateOf(false) }
    val label = stringResource(R.string.library_plans)
    IconButton(onClick = { open = true }, modifier = Modifier.testTag("plan-usage")) {
        Icon(Icons.Rounded.PieChart, label)
    }
    if (!open) return
    WeaveDialog(
        onDismissRequest = { open = false },
        title = { Text("$label · ${plans.size} / ${rows.size}", translate = false) },
        text = {
            LazyColumn(Modifier.heightIn(max = 360.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                items(plans, key = { it.id }) { row ->
                    val quota = requireNotNull(row.quota)
                    val left = TrafficFormat.bytes(requireNotNull(row.remainingBytes))
                    Column {
                        TextButton(onClick = { open = false; onOpen(row.id) }) { Text(row.name, translate = false) }
                        LinearProgressIndicator(progress = { quota.usedFraction }, modifier = Modifier.fillMaxWidth())
                        Spacer(Modifier.height(6.dp))
                        Text(
                            stringResource(R.string.library_balance, left, TrafficFormat.bytes(quota.totalBytes)),
                            color = if (PlanState.LOW.matches(row, 0)) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                            translate = false,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { open = false }) { Text(stringResource(android.R.string.ok), translate = false) }
        },
    )
}

@Composable
internal fun RefreshMatching(rows: List<Subscription>, refresh: (Set<String>) -> Unit) {
    val ids = remember(rows) { rows.refreshableIds() }
    if (ids.isEmpty()) return
    var confirm by remember(ids) { mutableStateOf(false) }
    val label = stringResource(R.string.library_refresh, ids.size)
    IconButton(onClick = { confirm = true }, modifier = Modifier.testTag("plan-refresh")) {
        Icon(Icons.Rounded.Refresh, label)
    }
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
