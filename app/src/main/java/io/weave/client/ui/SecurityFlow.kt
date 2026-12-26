package io.weave.client.ui

import io.weave.client.domain.DistributionProfile
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import io.weave.client.R

private enum class FlowStop { PHONE, WEAVE, NODE, TELEMETRY }

/** Where data goes: encrypted here, through Weave to the chosen node, and never to telemetry. */
@Composable
internal fun SecurityFlowPage(onDisclosure: () -> Unit, onDismiss: () -> Unit) {
    val sections = listOf(
        "本机存储" to "订阅地址和正文使用 Android Keystore AES-256-GCM 加密；敏感文件不参与系统备份。",
        "运行时" to "配置只在应用私有目录中短期解密，断开或失败后清理。应用不启用外部控制端口。",
        "网络" to "订阅只接受 HTTPS 或你主动选择的本地文件；DNS 使用 DoH/DoT，应用自发的 53、853 和已知公共 DoH 旁路会被拒绝。",
        "系统断网保护" to stringResource(R.string.settings_vpn_lock),
        "遥测" to "当前版本没有广告、统计或第三方崩溃上报 SDK，也不上传访问域名、节点地址和应用规则。",
        "本地发行边界" to DistributionProfile.disclosure,
        "责任边界" to "你选择的订阅提供方和代理节点仍可能看到来源 IP、连接时间与部分流量元数据。",
    )
    var full by rememberSaveable { mutableStateOf(false) }
    if (full) {
        InformationDialog(title = "安全与隐私", sections = sections) { full = false }
        return
    }
    var stop by rememberSaveable { mutableStateOf(FlowStop.PHONE) }
    val copy = rememberAppOwnedCopy()
    val scheme = MaterialTheme.colorScheme
    val flow = scheme.primary
    val off = scheme.outline
    WeavePage(
        title = "安全与隐私", onDismiss = onDismiss,
        actions = {
            HeaderActionButton(WeaveIcons.Document, stringResource(R.string.more_actions), { full = true }, Modifier.testTag("security-full"))
        },
    ) {
        WeaveToolSection {
            Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                PathRow {
                    PathStop(WeaveIcons.Lock, copy("本机存储"), Modifier.testTag("flow-phone"), stop == FlowStop.PHONE, flow) { stop = FlowStop.PHONE }
                    PathLine(flow, Modifier.weight(1f))
                    PathStop(WeaveIcons.Shield, "Weave", Modifier.testTag("flow-weave"), stop == FlowStop.WEAVE, flow) { stop = FlowStop.WEAVE }
                    PathLine(flow, Modifier.weight(1f))
                    PathStop(WeaveIcons.Servers, copy("节点"), Modifier.testTag("flow-node"), stop == FlowStop.NODE, flow) { stop = FlowStop.NODE }
                }
                Canvas(Modifier.width(24.dp).height(46.dp)) {
                    val x = size.width / 2f
                    val pen = 1.8.dp.toPx()
                    val dash = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 5.dp.toPx()))
                    drawLine(off, Offset(x, 0f), Offset(x, size.height), pen, StrokeCap.Round, dash)
                    val arm = 6.dp.toPx()
                    val y = size.height / 2f
                    drawLine(scheme.error, Offset(x - arm, y - arm), Offset(x + arm, y + arm), pen * 1.2f, StrokeCap.Round)
                    drawLine(scheme.error, Offset(x - arm, y + arm), Offset(x + arm, y - arm), pen * 1.2f, StrokeCap.Round)
                }
                PathStop(WeaveIcons.Report, copy("遥测"), Modifier.testTag("flow-telemetry"), stop == FlowStop.TELEMETRY, off) { stop = FlowStop.TELEMETRY }
            }
        }
        val shown = remember(stop) {
            when (stop) {
                FlowStop.PHONE -> 0
                FlowStop.WEAVE -> 1
                FlowStop.NODE -> 6
                FlowStop.TELEMETRY -> 4
            }
        }
        WeaveToolSection(Modifier.testTag("flow-detail").semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(sections[shown].second, style = MaterialTheme.typography.bodyMedium)
        }
        WeaveLinkCard(localizedContentDescription("VPN 数据路径说明"), onDisclosure, icon = WeaveIcons.Policy)
    }
}
