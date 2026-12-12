package io.weave.client.ui

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.window.DialogProperties
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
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
    var endpoint by rememberSaveable { mutableStateOf(preferences.customDnsEndpoint) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val endpointTooLong = endpoint.length > MihomoFeatureCompiler.MAX_CUSTOM_DNS_INPUT
    val showingChildPanel = editingCustom || choosingTransport || choosingRouting || showingProbe
    val returnToOverview = {
        editingCustom = false
        choosingTransport = false
        choosingRouting = false
        showingProbe = false
        error = null
    }

    WeaveDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        properties = DialogProperties(
            securePolicy = androidx.compose.ui.window.SecureFlagPolicy.SecureOn,
            dismissOnBackPress = !showingChildPanel,
            dismissOnClickOutside = !saving && !showingChildPanel,
        ),
        title = {
            Text(
                when {
                    editingCustom -> "自定义 DNS"
                    choosingTransport -> "解析协议"
                    choosingRouting -> "解析策略"
                    showingProbe -> "DNS 端点检测"
                    else -> "DNS"
                },
                fontWeight = FontWeight.Bold,
            )
        },
        text = {
            // Register inside the dialog window. Android can handle the IME before this
            // callback, and outside taps still use the dialog's own onDismissRequest.
            BackHandler(enabled = showingChildPanel) { if (!saving) returnToOverview() }
            when {
                showingProbe -> DnsProbePanel(
                    state = probeState,
                    activeProfile = preferences.dnsProfile,
                    onProbe = onProbeProviders,
                    onCancelProbe = onCancelProbe,
                    onSelectProfile = { profile ->
                        onProfileSelected(profile)
                        onDismiss()
                    },
                )
                choosingTransport -> Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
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
                choosingRouting -> Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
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
                editingCustom -> Column {
                    Text(
                        "每行一个加密 DNS 地址，最多 6 个。支持 DoH、DoT 和 DoQ。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    Spacer(Modifier.height(12.dp))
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
                        supportingText = (if (endpointTooLong) "自定义 DNS 地址格式无效" else error)
                            ?.let { message -> { Text(message) } },
                    )
                }
                else -> Column(
                    modifier = Modifier
                        .heightIn(max = 520.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    DnsRuntimePath(preferences)
                    PrivateHostsPreview(preferences.usesFakeIp)
                    WeaveDivider()
                    val fakeIpEnabled = preferences.ipv6Mode.ipv4Enabled
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = WeaveUiTokens.minTouchTarget)
                            .toggleable(
                                value = preferences.usesFakeIp,
                                enabled = fakeIpEnabled,
                                role = Role.Switch,
                                onValueChange = onFakeIpChanged,
                            )
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("Fake-IP", translate = false)
                            if (!fakeIpEnabled) {
                                Text(
                                    stringResource(R.string.dns_fake_ip_requires_ipv4),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontSize = 12.sp,
                                    translate = false,
                                )
                            }
                        }
                        WeaveSwitch(
                            checked = preferences.usesFakeIp,
                            enabled = fakeIpEnabled,
                            onCheckedChange = null,
                        )
                    }
                    DnsProfile.entries.forEach { profile ->
                        WeaveChoiceRow(
                            title = profile.label,
                            supporting = profile.description,
                            selected = profile == preferences.dnsProfile,
                            onClick = {
                                if (profile == DnsProfile.CUSTOM) {
                                    editingCustom = true
                                } else {
                                    onProfileSelected(profile)
                                    onDismiss()
                                }
                            },
                            modifier = Modifier.padding(vertical = 1.dp),
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    val customProfile = preferences.dnsProfile == DnsProfile.CUSTOM
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = WeaveUiTokens.minTouchTarget)
                            .then(
                                if (customProfile) Modifier.alpha(0.62f)
                                else Modifier.clickable { choosingTransport = true },
                            )
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("解析协议", fontWeight = FontWeight.SemiBold)
                            Text(
                                "当前：${preferences.dnsTransportLabel}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                            if (customProfile) {
                                Text(
                                    stringResource(R.string.dns_transport_custom_note),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    translate = false,
                                )
                            }
                        }
                        if (!customProfile) {
                            Icon(Icons.Rounded.ChevronRight, modifier = Modifier.mirrorInRtl(), contentDescription = localizedContentDescription("选择协议"))
                        }
                    }
                    WeaveDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { choosingRouting = true }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("解析策略", fontWeight = FontWeight.SemiBold)
                            Text(
                                "当前：${preferences.dnsRoutingMode.label}",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                        }
                        Icon(Icons.Rounded.ChevronRight, modifier = Modifier.mirrorInRtl(), contentDescription = localizedContentDescription("选择解析策略"))
                    }
                    WeaveDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { showingProbe = true }
                            .padding(vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("测速与可用性", fontWeight = FontWeight.SemiBold)
                            Text(
                                "检测使用当前物理网络，只向受测 DNS 发送 example.com",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 12.sp,
                            )
                        }
                        Icon(Icons.Rounded.Speed, contentDescription = localizedContentDescription("检测 DNS"))
                    }
                }
            }
        },
        confirmButton = {
            if (editingCustom) {
                TextButton(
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
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = {
                if (showingChildPanel) returnToOverview() else onDismiss()
            }) {
                Text(if (showingChildPanel) "返回" else "取消")
            }
        },
    )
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
            .heightIn(max = 520.dp)
            .verticalScroll(rememberScrollState()),
    ) {
        Text(
            "耗时包括加密连接和 DNS 回包。只有收到有效地址才算通过。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            fontSize = 12.sp,
            lineHeight = 17.sp,
        )
        Spacer(Modifier.height(12.dp))
        Button(
            onClick = onProbe,
            enabled = !state.running,
            modifier = Modifier.fillMaxWidth(),
        ) {
            if (state.running) {
                CircularProgressIndicator(
                    modifier = Modifier.size(16.dp),
                    strokeWidth = 2.dp,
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
                                color = if (it.available) {
                                    MaterialTheme.colorScheme.primary
                                } else if (it.measured) {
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
                            modifier = Modifier.fillMaxWidth(),
                            height = 3.dp,
                        )
                    }
                }
            }
    }
}
