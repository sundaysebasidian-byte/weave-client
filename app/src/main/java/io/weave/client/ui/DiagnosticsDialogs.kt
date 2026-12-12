package io.weave.client.ui

import io.weave.client.R

import androidx.compose.ui.res.stringResource

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreHoriz
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.core.ipquality.IpQualityCheck
import io.weave.client.core.ipquality.IpQualityReport
import io.weave.client.core.ipquality.IpQualityState

internal enum class VpnDisclosureMode { INFORMATION, CONNECT }

@Composable
internal fun VpnDisclosureDialog(
    accepted: Boolean,
    mode: VpnDisclosureMode,
    onDismiss: () -> Unit,
    onAcceptAndContinue: () -> Unit,
) {
    val connecting = mode == VpnDisclosureMode.CONNECT && !accepted
    val compact = useCompactDialogChrome()
    val confirm: @Composable () -> Unit = {
        TextButton(onClick = if (connecting) onAcceptAndContinue else onDismiss) {
            Text(if (connecting) "理解并继续" else "关闭")
        }
    }
    val cancel: @Composable () -> Unit = {
        TextButton(onClick = onDismiss) { Text("暂不连接") }
    }
    WeaveDialog(
        onDismissRequest = onDismiss,
        icon = if (compact) null else { { Icon(Icons.Rounded.Security, contentDescription = null) } },
        title = if (compact) null else { { Text("VPN 数据路径说明") } },
        text = {
            Column(
                Modifier.testTag("vpn-disclosure-body").verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (compact) {
                    Text(
                        "VPN 数据路径说明",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.semantics { heading() },
                    )
                }
                Text(
                    "Weave 会建立本地 VPN 接口，以便把设备流量交给你选择的规则和代理节点。",
                    lineHeight = 20.sp,
                )
                DisclosurePoint(
                    "服务边界",
                    "Weave 只提供本地客户端，不提供节点、线路、账号、托管 VPN 或集中式控制服务。",
                )
                DisclosurePoint("本机访问", "为执行按应用分流，Weave 会在设备内读取连接所属应用、DNS 请求和路由元数据。")
                DisclosurePoint("不会上传", "当前版本不把访问域名、应用规则、节点凭据或流量记录发送到 Weave 服务器。")
                DisclosurePoint("第三方可见性", "你选择的订阅提供方、代理节点和目标网站仍可能看到连接所必需的元数据。")
                if (accepted || connecting) {
                    Text(
                        if (accepted) "你已经确认当前版本的说明。" else "继续表示你理解上述数据路径；这不会替代 Android 随后显示的系统 VPN 授权。",
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                    )
                }
                if (compact) {
                    // One scroll container owns the whole disclosure, including the decisions.
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                        if (connecting) cancel()
                        confirm()
                    }
                }
            }
        },
        confirmButton = { if (!compact) confirm() },
        dismissButton = if (!connecting || compact) null else cancel,
    )
}

@Composable
private fun DisclosurePoint(title: String, body: String) {
    Row(verticalAlignment = Alignment.Top) {
        Box(
            modifier = Modifier
                .padding(top = 7.dp)
                .size(7.dp)
                .clip(CircleShape)
                .background(MaterialTheme.colorScheme.secondary),
        )
        Spacer(Modifier.width(10.dp))
        Column {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(
                body,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        }
    }
}

@Composable
private fun IpQualityDialog(
    state: IpQualityProbeState,
    onRun: () -> Unit,
    onDismiss: () -> Unit,
) {
    val report = state.report
    WeaveDialog(
        onDismissRequest = { if (!state.running) onDismiss() },
        title = {
            Column {
                Text("IP 质量检测", fontWeight = FontWeight.Bold)
                Text(
                    "仅在你点击检测时请求公开 HTTPS 端点；Weave 不保存或上传结果",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 12.sp,
                )
            }
        },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 580.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                item {
                    Button(
                        onClick = onRun,
                        enabled = !state.running,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        if (state.running) {
                            CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(8.dp))
                        } else {
                            Icon(Icons.Rounded.Speed, contentDescription = null)
                            Spacer(Modifier.width(7.dp))
                        }
                        Text(if (state.running) "检测中…" else "重新检测")
                    }
                }
                item {
                    Text(
                        stringResource(R.string.privacy_asn_estimate),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                        lineHeight = 16.sp,
                    )
                }
                state.error?.let { error ->
                    item { Text(error, color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                }
                if (report != null) {
                    item { IpQualityIdentityCard(report) }
                    item { ExternalIpTestLinks() }
                    item {
                        Text(
                            "HTTPS 延迟",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                        )
                    }
                    items(
                        items = report.latency,
                        key = { it.provider },
                        contentType = { "ip-latency" },
                    ) { latency ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(latency.provider, modifier = Modifier.weight(1f), fontSize = 13.sp)
                            Text(
                                latency.latencyMs?.let { "$it ms" } ?: "失败",
                                color = if (latency.latencyMs != null) MaterialTheme.colorScheme.secondary
                                else MaterialTheme.colorScheme.error,
                                fontSize = 12.sp,
                            )
                        }
                        Text(
                            latency.detail,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                    item {
                        Text(
                            "隐私与出口检查",
                            fontWeight = FontWeight.Bold,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 3.dp),
                        )
                    }
                    items(
                        items = report.checks,
                        key = { it.id },
                        contentType = { "ip-check" },
                    ) { check -> IpQualityCheckRow(check) }
                    item {
                        Text(
                            "完成 ${report.completedProbes}/${report.totalProbes} 项 · ${report.elapsedMillis} ms",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                } else if (!state.running) {
                    item {
                        Text(
                            "连接 VPN 后点击“检测”，开始读取当前代理出口。",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss, enabled = !state.running) { Text("完成") }
        },
    )
}

@Composable
private fun ExternalIpTestLinks() {
    val context = LocalContext.current
    val tests = listOf(
        "DNS 泄漏测试" to "https://www.dnsleaktest.com/",
        "IPv6 / WebRTC 测试" to "https://browserleaks.com/webrtc",
        "综合 IP 质量" to "https://browserleaks.com/ip",
    )
    Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Text(
            "浏览器外部复核",
            fontWeight = FontWeight.Bold,
            fontSize = 13.sp,
        )
        Text(
            "应用内探测无法替代浏览器 DNS、IPv6 或 WebRTC 测试；点击后交给系统浏览器打开公开测试站。",
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            lineHeight = 16.sp,
        )
        Text(
            androidx.compose.ui.res.stringResource(io.weave.client.R.string.privacy_external_route_scope),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            translate = false,
        )
        tests.forEach { (label, url) ->
            TextButton(
                onClick = {
                    runCatching {
                        context.startActivity(
                            Intent(Intent.ACTION_VIEW, Uri.parse(url)),
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth(),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 3.dp),
            ) {
                Text(label, modifier = Modifier.weight(1f), textAlign = androidx.compose.ui.text.style.TextAlign.Start)
                Icon(Icons.Rounded.ChevronRight, modifier = Modifier.mirrorInRtl(), contentDescription = null)
            }
        }
    }
}

@Composable
private fun IpQualityIdentityCard(report: IpQualityReport) {
    val metadata = report.metadata
    LiquidGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                "${metadata?.country ?: "未知地区"}${metadata?.region?.let { " · $it" } ?: ""}${metadata?.city?.let { " · $it" } ?: ""}",
                fontWeight = FontWeight.Bold,
            )
            Text("IPv4  ${report.ipv4 ?: "—"}", fontSize = 12.sp)
            Text("IPv6  ${report.ipv6 ?: "—"}", fontSize = 12.sp)
            Text(
                buildString {
                    append("ASN  ")
                    append(metadata?.asn ?: "—")
                    append(" · ")
                    append(metadata?.organization ?: metadata?.isp ?: "未知运营商")
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            metadata?.edgeLocation?.let {
                Text("边缘节点  $it", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun IpQualityCheckRow(check: IpQualityCheck) {
    val (icon, color, label) = when (check.state) {
        IpQualityState.VERIFIED -> Triple(Icons.Rounded.CheckCircle, MaterialTheme.colorScheme.secondary, "已确认")
        IpQualityState.ATTENTION -> Triple(Icons.Rounded.Warning, MaterialTheme.colorScheme.error, "注意")
        IpQualityState.UNKNOWN -> Triple(Icons.Rounded.Info, MaterialTheme.colorScheme.tertiary, "未知")
        IpQualityState.NOT_TESTED -> Triple(Icons.Rounded.MoreHoriz, MaterialTheme.colorScheme.onSurfaceVariant, "未测试")
    }
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Icon(icon, contentDescription = label, tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(check.title, fontWeight = FontWeight.SemiBold, fontSize = 12.sp)
                Spacer(Modifier.width(6.dp))
                Text(label, color = color, style = MaterialTheme.typography.labelMedium)
            }
            Text(check.detail, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, lineHeight = 16.sp)
        }
    }
}
