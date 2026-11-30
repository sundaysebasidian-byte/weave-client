package io.weave.client.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import io.weave.client.R
import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.core.vpn.appliedTunIpMode
import io.weave.client.domain.Ipv6Mode

private fun Ipv6Mode.display(): String = when (this) {
    Ipv6Mode.DUAL_STACK -> "IPv4 + IPv6"
    Ipv6Mode.IPV4_ONLY -> "IPv4"
    Ipv6Mode.IPV6_ONLY -> "IPv6"
}

@Composable
internal fun TunIpModeEvidence(saved: Ipv6Mode, runtime: VpnRuntimeSnapshot) {
    val installed = runtime.appliedTunIpMode()
    Column(Modifier.padding(bottom = 8.dp)) {
        Text(stringResource(R.string.tun_ip_saved, saved.display()), translate = false)
        Text(
            if (installed != null) stringResource(R.string.tun_ip_installed, installed.display())
            else stringResource(R.string.tun_ip_unavailable),
            translate = false,
        )
        if (installed != null && installed != saved) {
            Text(stringResource(R.string.tun_ip_differs), translate = false,
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
