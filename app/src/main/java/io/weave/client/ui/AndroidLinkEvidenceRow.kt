package io.weave.client.ui

import android.net.ConnectivityManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.res.stringResource
import io.weave.client.R
import io.weave.client.core.diagnostics.AndroidLinkEvidence
import io.weave.client.core.diagnostics.readAndroidLinkEvidence
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Queried on opening/refresh, not on a timer. Nothing leaves the device. */
@Composable
internal fun AndroidLinkEvidenceRow(
    localSnapshotAt: Long,
    probeAt: Long?,
    read: (ConnectivityManager?) -> AndroidLinkEvidence = ::readAndroidLinkEvidence,
) {
    var refresh by remember { mutableIntStateOf(0) }
    key(localSnapshotAt, probeAt, refresh) {
        val context = LocalContext.current
        val snapshot by produceState<AndroidLinkEvidence?>(null, context, read) {
            value = withContext(Dispatchers.IO) {
                read(context.getSystemService(ConnectivityManager::class.java))
            }
        }
        val link = snapshot as? AndroidLinkEvidence.Available
        val yes = stringResource(R.string.net_seen)
        val no = stringResource(R.string.net_not_seen)
        fun label(value: Boolean?) = when (value) { true -> yes; false -> no; null -> "—" }
        Column {
            Text(stringResource(R.string.net_link_snapshot), style = MaterialTheme.typography.titleSmall)
            val labelId = when (snapshot) {
                null -> R.string.local_link_reading
                AndroidLinkEvidence.NoDefault -> R.string.local_link_no_default
                AndroidLinkEvidence.Unavailable -> R.string.local_link_unknown
                is AndroidLinkEvidence.Available -> when (link?.validatedByAndroid) {
                    true -> R.string.local_link_validated
                    false -> R.string.local_link_not_validated
                    null -> R.string.local_link_unknown
                }
            }
            Text(stringResource(labelId), translate = false)
            if (link != null) {
                Text("VPN: ${label(link.vpnTransport)}  ·  IPv4: ${label(link.ipv4Address)}  ·  IPv6: ${label(link.ipv6Address)}", translate = false)
                Text(stringResource(R.string.net_dns_count, link.dnsServerCount?.toString() ?: "—"), translate = false)
                AndroidLinkSignal(
                    R.string.diag_android_portal,
                    when (link.captivePortal) {
                        true -> R.string.diag_android_portal_present
                        false -> R.string.diag_android_not_reported
                        null -> R.string.diag_android_unknown
                    },
                )
                AndroidLinkSignal(
                    R.string.diag_android_private_dns,
                    when (link.privateDnsActive) {
                        true -> R.string.diag_android_active
                        false -> R.string.diag_android_inactive
                        null -> R.string.diag_android_unknown
                    },
                )
            }
            Text(stringResource(R.string.local_link_scope), style = MaterialTheme.typography.bodySmall, translate = false)
            TextButton(enabled = snapshot != null, onClick = { refresh++ }) {
                Text(stringResource(R.string.local_link_refresh), translate = false)
            }
        }
    }
}

/** Labeled separately from probe results; Android is the evidence source, not a leak test. */
@Composable
private fun AndroidLinkSignal(label: Int, value: Int) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(stringResource(label), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, translate = false)
        Text(stringResource(value), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall, translate = false)
    }
}
