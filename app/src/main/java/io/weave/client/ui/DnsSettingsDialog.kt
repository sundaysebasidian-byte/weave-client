package io.weave.client.ui

import androidx.compose.material.icons.rounded.Route
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.R
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsRoutingMode
import io.weave.client.domain.DnsTransport
import io.weave.client.core.engine.MihomoFeatureCompiler
import io.weave.client.domain.NetworkPreferences

@Composable
internal fun DnsSettingsDialog(
    preferences: NetworkPreferences,
    probeState: DnsProbeState,
    onDismiss: () -> Unit,
    onProfileSelected: (DnsProfile) -> Unit,
    onRoutingModeSelected: (DnsRoutingMode) -> Unit,
    onCustomEndpointSaved: (String, (String?) -> Unit) -> Unit,
    onTransportSelected: (DnsTransport) -> Unit,
    onProbeProviders: () -> Unit,
    onFakeIpChanged: (Boolean) -> Unit = {},
    onCancelProbe: (() -> Unit)? = null,
) {
    var editingCustom by rememberSaveable { mutableStateOf(false) }
    var choosingTransport by rememberSaveable { mutableStateOf(false) }
    var choosingRouting by rememberSaveable { mutableStateOf(false) }
    var showingProbe by rememberSaveable { mutableStateOf(false) }
    var endpoint by rememberToolDraft { mutableStateOf(preferences.customDnsEndpoint) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val endpointTooLong = endpoint.length > MihomoFeatureCompiler.MAX_CUSTOM_DNS_INPUT
    WeaveToolScreen(
        title = "DNS",
        onDismiss = { if (!saving) onDismiss() },
        secure = true,
        translateTitle = false,
        actions = {
            HeaderActionButton(
                Icons.Rounded.Speed, localizedContentDescription("测速与可用性"), { showingProbe = true }, Modifier.testTag("dns-probe-open"),
            )
        },
    ) {
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState())
                .padding(start = WeaveUiTokens.screenHorizontal, end = WeaveUiTokens.screenHorizontal, top = 8.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DnsRuntimePath(preferences)
            Spacer(Modifier.height(4.dp))
            DnsProfile.entries.forEach { profile ->
                WeaveChoiceRow(
                    card = true,
                    title = profile.label,
                    supporting = profile.description.takeIf { profile == preferences.dnsProfile && profile != DnsProfile.CUSTOM },
                    selected = profile == preferences.dnsProfile,
                    onClick = {
                        if (profile == DnsProfile.CUSTOM) {
                            editingCustom = true
                        } else {
                            onProfileSelected(profile)
                            onDismiss()
                        }
                    },
                )
            }
            Spacer(Modifier.height(4.dp))
            val customProfile = preferences.dnsProfile == DnsProfile.CUSTOM
            Column(verticalArrangement = Arrangement.spacedBy(WeaveUiTokens.listGap)) {
                LiquidGlassPanel(Modifier.fillMaxWidth()) {
                    LinkSetting(
                        WeaveIcons.Lock, "解析协议", preferences.dnsTransportLabel,
                        onClick = if (customProfile) null else ({ choosingTransport = true }),
                    )
                }
                LiquidGlassPanel(Modifier.fillMaxWidth()) {
                    LinkSetting(Icons.Rounded.Route, "解析策略", preferences.dnsRoutingMode.label, onClick = { choosingRouting = true })
                }
                LiquidGlassPanel(Modifier.fillMaxWidth()) {
                    val ipv4 = preferences.ipv6Mode.ipv4Enabled
                    if (ipv4) ToggleSetting(WeaveIcons.Bolt, "Fake-IP", null, preferences.usesFakeIp, onFakeIpChanged)
                    else LinkSetting(WeaveIcons.Bolt, "Fake-IP", stringResource(R.string.dns_fake_ip_requires_ipv4), translateSubtitle = false)
                }
            }
            PrivateHostsPreview(preferences.usesFakeIp)
        }
    }
    if (choosingTransport) WeaveSheet({ choosingTransport = false }, title = "解析协议") {
        DnsTransport.presets.forEach { transport ->
            WeaveChoiceRow(
                title = transport.label,
                supporting = transport.description,
                selected = transport == preferences.dnsTransport,
                onClick = {
                    onTransportSelected(transport)
                    choosingTransport = false
                },
            )
        }
    }
    if (choosingRouting) WeaveSheet({ choosingRouting = false }, title = "解析策略") {
        DnsRoutingMode.entries.forEach { mode ->
            WeaveChoiceRow(
                title = mode.label,
                supporting = mode.description,
                selected = mode == preferences.dnsRoutingMode,
                onClick = {
                    onRoutingModeSelected(mode)
                    choosingRouting = false
                },
            )
        }
    }
    if (showingProbe) WeaveToolScreen(title = "DNS 端点检测", onDismiss = { showingProbe = false }, secure = true) {
        Box(Modifier.weight(1f).padding(horizontal = WeaveUiTokens.screenHorizontal)) {
            DnsProbePanel(
                state = probeState,
                activeProfile = preferences.dnsProfile,
                onProbe = onProbeProviders,
                onCancelProbe = onCancelProbe,
                onSelectProfile = { profile ->
                    onProfileSelected(profile)
                    onDismiss()
                },
            )
        }
    }
    if (editingCustom) {
        val leave = {
            editingCustom = false
            error = null
        }
        WeaveFormSheet(locked = saving, 
            onDismissRequest = { if (!saving) leave() },
            properties = DialogProperties(
                securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn, dismissOnClickOutside = !saving,
            ),
            title = { Text("自定义 DNS") },
            text = {
                PrivateInput {
                    OutlinedTextField(
                        value = endpoint,
                        onValueChange = {
                            endpoint = capCustomDnsDraft(it)
                            error = null
                        },
                        modifier = Modifier.fillMaxWidth(),
                        label = { Text("DoH / DoT / DoQ", translate = false) },
                        placeholder = { Text("https://dns.example/dns-query") },
                        minLines = 2,
                        maxLines = 6,
                        enabled = !saving,
                        isError = endpointTooLong || error != null,
                        supportingText = { Text((if (endpointTooLong) "自定义 DNS 地址格式无效" else error) ?: "每行一个加密 DNS 地址，最多 6 个。支持 DoH、DoT 和 DoQ。") },
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = !saving && !endpointTooLong,
                    onClick = {
                        saving = true
                        error = null
                        onCustomEndpointSaved(endpoint) { failure ->
                            saving = false
                            if (failure == null) onDismiss() else error = failure
                        }
                    },
                ) { Text("保存") }
            },
            dismissButton = { TextButton(enabled = !saving, onClick = leave) { Text("取消") } },
        )
    }
}

@Composable
private fun DnsProbePanel(
    state: DnsProbeState,
    activeProfile: DnsProfile,
    onProbe: () -> Unit,
    onCancelProbe: (() -> Unit)?,
    onSelectProfile: (DnsProfile) -> Unit,
) {
    val copy = rememberAppOwnedCopy()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(bottom = 24.dp),
    ) {
        Spacer(Modifier.height(8.dp))
        Button(
            onClick = onProbe,
            enabled = !state.running,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (state.running) {
                WeaveBusy(
                    modifier = Modifier.size(16.dp),
                    color = MaterialTheme.colorScheme.onPrimary,
                )
                Spacer(Modifier.width(8.dp))
            }
            Text(if (state.running) "检测中…" else "检测全部 DNS")
        }
        if (state.running && onCancelProbe != null) {
            TextButton(onClick = onCancelProbe, modifier = Modifier.fillMaxWidth()) {
                Text("取消检测")
            }
        }
        state.error?.let {
            Spacer(Modifier.height(8.dp))
            Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
        }
        // Bars compare only endpoints measured in this same run; the exact RTT stays as text.
        val (ordered, slowestMs) = remember(state.results, state.running) {
            dnsProbePanelRows(state.running, state.results)
        }
        if (!state.running && state.results.values.any { it.available }) {
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.dns_probe_tap_apply),
                color = MaterialTheme.colorScheme.primary,
                fontSize = 12.sp,
                translate = false,
            )
        }
        ResolverHistoryPanel(state)
        ordered.forEach { profile ->
                val result = state.results[profile]
                val selectable = !state.running && result?.available == true
                WeaveDivider()
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (selectable) Modifier.clickable(role = Role.Button) { onSelectProfile(profile) }
                            else Modifier,
                        )
                        .padding(vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Column(modifier = Modifier.weight(1f)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                Text(profile.label, fontWeight = FontWeight.SemiBold)
                                if (profile == activeProfile) {
                                    Icon(
                                        Icons.Rounded.Check,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.size(16.dp),
                                    )
                                }
                            }
                            Text(
                                result?.detail ?: "尚未检测",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                        }
                        result?.let {
                            Spacer(Modifier.width(8.dp))
                            Text(
                                when {
                                    it.available -> "${it.latencyMs ?: "—"} ms"
                                    !it.measured -> "尚未检测"
                                    else -> "不可达"
                                },
                                color = if (it.available && it.latencyMs != null) {
                                    weaveToneColor(latencyTone(it.latencyMs.toLong()))
                                } else if (it.measured && !it.available) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                fontWeight = FontWeight.SemiBold,
                                style = MaterialTheme.typography.bodyMedium.merge(TabularNumbers),
                            )
                        }
                    }
                    if (result != null && result.attempts > 0) {
                        val jitter = result.jitterMs?.let { " · ${copy("抖动")} $it ms" }.orEmpty()
                        Text("${copy("成功")} ${result.answered}/${result.attempts}$jitter", translate = false, fontSize = 12.sp)
                    }
                    val latency = result?.takeIf { it.available }?.latencyMs
                    if (latency != null && slowestMs != null && slowestMs > 0) {
                        WeaveMeterBar(
                            fraction = latency.toFloat() / slowestMs,
                            color = weaveToneColor(latencyTone(latency.toLong())),
                            modifier = Modifier.fillMaxWidth(),
                            height = 3.dp,
                        )
                    }
                }
            }
    }
}
