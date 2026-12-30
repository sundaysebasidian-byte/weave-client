package io.weave.client.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.R
import io.weave.client.core.diagnostics.ForegroundLinkHistory
import io.weave.client.core.diagnostics.LinkHistoryView
import io.weave.client.core.diagnostics.linkObservedChanges
import io.weave.client.core.diagnostics.LinkTimeline.Transport
import io.weave.client.core.diagnostics.LinkTimeline.Validation
import java.text.DateFormat
import java.util.Date

@Composable
internal fun LinkHistoryPanel() {
    val journal = ForegroundLinkHistory.from(LocalContext.current)
    val state by journal.view.collectAsStateWithLifecycle()
    LaunchedEffect(journal) { journal.refresh() }
    LinkHistoryContent(state, journal::setEnabled, journal::clear, journal::retry)
}

@Composable
internal fun LinkHistoryContent(state: LinkHistoryView, enable: (Boolean) -> Unit, clear: () -> Unit, retry: () -> Unit) {
    val label = stringResource(R.string.link_history_switch)
    Column(Modifier.fillMaxWidth().testTag("link-history"), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.link_history_scope), style = MaterialTheme.typography.bodySmall)
        if (!state.loaded) {
            WeaveStateBlock(stringResource(R.string.local_link_reading), loading = true, translate = false)
            return@Column
        }
        if (state.loadError) {
            Text(stringResource(R.string.link_history_read_error), color = MaterialTheme.colorScheme.error)
            TextButton(onClick = retry) { Text(stringResource(R.string.local_link_refresh)) }
            TextButton(onClick = { enable(false) }) { Text(stringResource(R.string.link_history_disable_clear)) }
            return@Column
        }
        Row(
            Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(label, modifier = Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
            WeaveSwitch(checked = state.enabled, onCheckedChange = enable, modifier = Modifier.testTag("link-history-toggle")
                .semantics { contentDescription = label })
        }
        Text(stringResource(R.string.link_history_boundary), style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (!state.enabled) return@Column
        if (state.unavailable) {
            Text(stringResource(R.string.link_history_unavailable), color = MaterialTheme.colorScheme.onSurfaceVariant)
            TextButton(onClick = retry) { Text(stringResource(R.string.local_link_refresh)) }
        }
        val rows = state.entries
        if (rows.isEmpty()) {
            WeaveStateBlock(stringResource(R.string.link_history_empty), translate = false)
            return@Column
        }
        val counts = remember(rows) { rows.groupingBy { it.transport }.eachCount().entries.sortedByDescending { it.value } }
        Text(stringResource(R.string.link_history_counts), style = MaterialTheme.typography.titleSmall)
        for ((kind, count) in counts) {
            val name = stringResource(linkName(kind))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(stringResource(R.string.link_history_count, name, count), Modifier.testTag("link-history-count-" + kind.name),
                    style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers))
                WeaveMeterBar(count.toFloat() / rows.size, Modifier.fillMaxWidth(), height = 6.dp)
            }
        }
        val changes = remember(rows) { linkObservedChanges(rows) }
        if (rows.size >= 2) {
            Text(stringResource(R.string.link_history_adjacent_title), style = MaterialTheme.typography.titleSmall)
            for ((direction, count) in listOf(
                (Transport.WIFI to Transport.CELLULAR) to changes.wifiToMobile,
                (Transport.CELLULAR to Transport.WIFI) to changes.mobileToWifi,
            )) {
                val label = stringResource(linkName(direction.first)) + " → " + stringResource(linkName(direction.second))
                Text(stringResource(R.string.link_history_adjacent_count, label, count.total, count.validated, count.unvalidated, count.unknown),
                    Modifier.testTag(if (direction.first == Transport.WIFI) "link-wifi-mobile" else "link-mobile-wifi"),
                    style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), translate = false)
            }
            Text(stringResource(R.string.link_history_adjacent_scope), style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, translate = false)
        }
        Text(stringResource(R.string.link_history_timeline), style = MaterialTheme.typography.titleSmall)
        val locale = LocalResources.current.configuration.locales[0]
        val format = remember(locale) { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT, locale) }
        var page by remember { mutableIntStateOf(0) }
        val pages = rows.lastIndex / LINK_HISTORY_PAGE_SIZE + 1
        val index = page.coerceIn(0, pages - 1)
        // Expiry can remove an entire page. Do not jump back to that page when new entries arrive.
        LaunchedEffect(pages) { page = page.coerceIn(0, pages - 1) }
        newestLinkHistoryPage(rows, index).forEach {
            Text(stringResource(R.string.link_history_entry, format.format(Date(it.minute * 60_000)),
                stringResource(linkName(it.transport)), stringResource(when (it.validation) {
                    Validation.YES -> R.string.link_history_yes
                    Validation.NO -> R.string.link_history_no
                    else -> R.string.link_history_unknown
                })), style = MaterialTheme.typography.bodySmall)
        }
        if (pages > 1) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { page = index - 1 }, enabled = index > 0) { Text(stringResource(R.string.link_history_newer)) }
            TextButton(onClick = { page = index + 1 }, enabled = index + 1 < pages) { Text(stringResource(R.string.link_history_older)) }
        }
        TextButton(onClick = clear, modifier = Modifier.testTag("link-history-clear")) { Text(stringResource(R.string.probe_history_clear)) }
    }
}

private fun linkName(kind: Transport) = when (kind) {
    Transport.WIFI -> R.string.link_history_wifi
    Transport.CELLULAR -> R.string.link_history_cell
    Transport.ETHERNET -> R.string.link_history_ethernet
    Transport.MULTIPLE -> R.string.link_history_multiple
    Transport.VPN_ONLY -> R.string.link_history_vpn_only
    Transport.OTHER -> R.string.link_history_other
    Transport.NO_DEFAULT -> R.string.link_history_no_default
}
