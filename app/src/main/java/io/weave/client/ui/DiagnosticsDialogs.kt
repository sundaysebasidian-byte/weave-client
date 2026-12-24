package io.weave.client.ui



import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.material.icons.rounded.Public
import androidx.compose.material.icons.rounded.PhoneAndroid
import androidx.compose.material.icons.Icons
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal enum class VpnDisclosureMode { INFORMATION, CONNECT }

@Composable
internal fun VpnDisclosureDialog(
    accepted: Boolean,
    mode: VpnDisclosureMode,
    onDismiss: () -> Unit,
    onAcceptAndContinue: () -> Unit,
) {
    if (mode != VpnDisclosureMode.CONNECT || accepted) {
        WeavePage(title = "VPN 数据路径说明", onDismiss = onDismiss, modifier = Modifier.testTag("vpn-disclosure-body")) {
            DisclosureSummary()
            DisclosureDetails()
        }
        return
    }
    var expanded by rememberSaveable { mutableStateOf(false) }
    val compact = useCompactDialogChrome()
    val confirm: @Composable () -> Unit = { TextButton(onClick = onAcceptAndContinue) { Text("理解并继续") } }
    val cancel: @Composable () -> Unit = { TextButton(onClick = onDismiss) { Text("暂不连接") } }
    WeaveDialog(
        onDismissRequest = onDismiss,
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
                DisclosureSummary()
                if (expanded) DisclosureDetails()
                else TextButton(onClick = { expanded = true }, modifier = Modifier.testTag("vpn-disclosure-more")) { Text("展开") }
                if (compact) {
                    // One scroll container owns the whole disclosure, including the decisions.
                    Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.End) {
                        cancel()
                        confirm()
                    }
                }
            }
        },
        confirmButton = { if (!compact) confirm() },
        dismissButton = if (compact) null else cancel,
    )
}

/** This phone, Weave, the chosen node and the open web, on one line. */
@Composable
private fun DisclosureSummary() {
    val scheme = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().padding(vertical = 10.dp).clearAndSetSemantics {}, verticalAlignment = Alignment.CenterVertically) {
        val stations = listOf(Icons.Rounded.PhoneAndroid, WeaveIcons.Shield, WeaveIcons.Servers, Icons.Rounded.Public)
        stations.forEachIndexed { index, icon ->
            if (index > 0) Box(Modifier.weight(1f).padding(horizontal = 8.dp).height(1.5.dp).background(scheme.primary.copy(alpha = 0.45f), CircleShape))
            Icon(icon, null, Modifier.size(if (index == 1) 30.dp else 24.dp), tint = if (index == 1) scheme.primary else scheme.onSurfaceVariant)
        }
    }
    Text("Weave 会建立本地 VPN 接口，以便把设备流量交给你选择的规则和代理节点。", lineHeight = 22.sp)
}

@Composable
private fun DisclosureDetails() {
    DisclosurePoint(
        "服务边界",
        "Weave 只提供本地客户端，不提供节点、线路、账号、托管 VPN 或集中式控制服务。",
    )
    DisclosurePoint("本机访问", "为执行按应用分流，Weave 会在设备内读取连接所属应用、DNS 请求和路由元数据。")
    DisclosurePoint("不会上传", "当前版本不把访问域名、应用规则、节点凭据或流量记录发送到 Weave 服务器。")
    DisclosurePoint("第三方可见性", "你选择的订阅提供方、代理节点和目标网站仍可能看到连接所必需的元数据。")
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
