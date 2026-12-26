package io.weave.client.ui

import androidx.compose.foundation.layout.offset
import io.weave.client.R
import androidx.compose.ui.unit.sp
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Icon
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.Icons
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.core.diagnostics.CoreApi
import io.weave.client.core.vpn.VpnRuntimeState
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.NetworkPreferences
import kotlinx.coroutines.CancellationException

@Composable
internal fun DnsRuntimePath(preferences: NetworkPreferences) {
    val app = LocalContext.current.applicationContext
    val api = remember(app) { CoreApi(app) }
    val runtime by VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
    val copy = rememberAppOwnedCopy()
    var measuring by remember(preferences, runtime.revision) { mutableStateOf(false) }
    var result by remember(preferences, runtime.revision) { mutableStateOf<CoreApi.DnsPath?>(null) }
    var failed by remember(preferences, runtime.revision) { mutableStateOf(false) }
    LaunchedEffect(measuring, runtime.revision, preferences) {
        if (!measuring || runtime.state != ConnectionState.CONNECTED) return@LaunchedEffect
        failed = false
        result = try {
            api.probeActiveDns(!preferences.ipv6Mode.ipv4Enabled)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failed = true
            null
        }
        measuring = false
    }
    val connected = runtime.state == ConnectionState.CONNECTED
    val scheme = MaterialTheme.colorScheme
    val answered = result?.answered
    val ink by androidx.compose.animation.animateColorAsState(
        when {
            measuring -> scheme.primary.copy(alpha = 0.35f)
            failed || answered == false -> scheme.error
            answered == true -> weaveToneColor(WeaveStatusTone.POSITIVE)
            else -> scheme.primary
        },
        WeaveMotion.standard(), label = "dns-path",
    )
    val split = preferences.dnsRoutingMode == io.weave.client.domain.DnsRoutingMode.SMART
    val provider = copy(preferences.dnsProfile.label)
    val ends = if (split) listOf(stringResource(R.string.dns_domestic), stringResource(R.string.dns_overseas)) else listOf(provider)
    val reading = result?.let { "${it.elapsedMs} ms" }
    val readingColor = result?.takeIf { it.answered && !measuring }?.let { weaveToneColor(latencyTone(it.elapsedMs)) } ?: ink
    val label = localizedContentDescription("检测当前解析")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        // App, how the question travels, and who answers it. Tapping sends one test question.
        Column(
            Modifier.fillMaxWidth().weaveCard(false)
                .clickable(enabled = connected && !measuring, role = Role.Button, onClickLabel = label) { measuring = true }
                .testTag("dns-path")
                .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }
                .padding(horizontal = 18.dp, vertical = 18.dp),
        ) {
            Row(Modifier.fillMaxWidth().height(if (split) 96.dp else 64.dp), verticalAlignment = Alignment.CenterVertically) {
                PathStation(WeaveIcons.Apps, if (preferences.usesFakeIp) "Fake-IP" else null, scheme.primary)
                Column(Modifier.weight(1f).fillMaxHeight(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = if (split) Alignment.BottomStart else Alignment.BottomCenter) {
                        Text(preferences.dnsTransportLabel, translate = false, fontSize = 12.sp, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, color = scheme.onSurfaceVariant,
                            // The fork leaves room above its stem, so the label drops down to it.
                            modifier = Modifier.offset(y = if (split) 18.dp else 0.dp).padding(start = 10.dp, end = 6.dp, bottom = 6.dp))
                    }
                    Canvas(Modifier.fillMaxWidth().height(if (split) 48.dp else 2.dp)) {
                        val rtl = layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl
                        fun x(value: Float) = if (rtl) size.width - value else value
                        val pen = Stroke(1.6.dp.toPx(), cap = StrokeCap.Round)
                        val middle = size.height / 2f
                        if (!split) drawLine(ink, Offset(x(6.dp.toPx()), middle), Offset(x(size.width - 6.dp.toPx()), middle), pen.width, StrokeCap.Round)
                        else for (end in listOf(0f, size.height)) drawPath(
                            Path().apply {
                                moveTo(x(6.dp.toPx()), middle)
                                cubicTo(x(size.width * 0.6f), middle, x(size.width * 0.5f), end, x(size.width - 6.dp.toPx()), end)
                            },
                            ink, style = pen,
                        )
                    }
                    Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
                        if (reading != null) Text(reading, translate = false, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = readingColor,
                            modifier = Modifier.padding(top = 5.dp, end = if (split) 34.dp else 0.dp))
                    }
                }
                Column(Modifier.widthIn(max = 124.dp), verticalArrangement = Arrangement.spacedBy(if (split) 22.dp else 0.dp)) {
                    ends.forEach { end ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(WeaveIcons.Servers, null, Modifier.size(20.dp), tint = ink)
                            Spacer(Modifier.width(8.dp))
                            Text(end, translate = false, fontSize = 15.sp, lineHeight = 18.sp, fontWeight = FontWeight.Medium, maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
        if (failed) WeaveNotice(icon = Icons.Rounded.Warning, message = "请求失败", tone = WeaveStatusTone.CRITICAL)
        result?.let { Column(Modifier.padding(horizontal = 6.dp)) { DnsPathReading(it, showEndpoint = true) } }
    }
}

@Composable
private fun PathStation(icon: androidx.compose.ui.graphics.vector.ImageVector, note: String?, tint: Color) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Icon(icon, null, Modifier.size(24.dp), tint = tint)
        if (note != null) Text(note, translate = false, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
internal fun DnsPathReading(path: CoreApi.DnsPath, showEndpoint: Boolean = false) {
    val copy = rememberAppOwnedCopy()
    val summary = if (path.answered) copy("DNS 应答已验证") else copy("DNS 未返回有效地址")
    Text("example.com · ${path.elapsedMs} ms · $summary", translate = false)
    path.attempts.forEach { attempt ->
        val endpoint = listOfNotNull(attempt.transport, attempt.endpoint.takeIf { showEndpoint }).filter(String::isNotBlank).joinToString(" · ")
        val status = when (attempt.outcome) {
            "answered" -> copy("DNS 应答已验证")
            "failed" -> copy("不可达")
            "pending" -> copy("尚未检测")
            else -> copy("DNS 未返回有效地址")
        }
        val marker = if (attempt.selected) "✓ " else ""
        val latency = attempt.elapsedMs?.let { " · $it ms" }.orEmpty()
        Text("$marker$endpoint$latency · $status", translate = false)
    }
}
