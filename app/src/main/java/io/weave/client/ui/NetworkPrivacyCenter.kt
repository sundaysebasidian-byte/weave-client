package io.weave.client.ui

import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import io.weave.client.R
import android.content.Intent
import android.webkit.WebView
import androidx.core.net.toUri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.weave.client.core.diagnostics.LeakFinding
import io.weave.client.core.diagnostics.LeakResult
import io.weave.client.core.diagnostics.LeakVerdict
import io.weave.client.core.diagnostics.ObservatoryState
import io.weave.client.core.diagnostics.CommonEndpointResult
import io.weave.client.core.diagnostics.CommonEndpointState
import io.weave.client.core.diagnostics.CommonEndpointKind
import io.weave.client.core.diagnostics.DiagnosticSafeSummary
import io.weave.client.BuildConfig
import io.weave.client.core.diagnostics.PrivacyObservation
import io.weave.client.core.diagnostics.PrivacyObservationReport
import io.weave.client.core.ipquality.IpQualityCheck
import io.weave.client.core.ipquality.IpQualityLatency
import io.weave.client.core.ipquality.IpQualityReport
import io.weave.client.core.ipquality.IpQualityState

@Composable
private fun DiagnosticMeasurementTime(epochMillis: Long) {
    val language = LocalWeaveLanguage.current
    val packaged = LocalReleasedAppCopy.current
    val time = remember(epochMillis, language, packaged) {
        val tag = packaged?.renderer?.languageTag ?: language.localeTag
        ReleaseMeasurementText.timestamp(epochMillis, java.util.Locale.forLanguageTag(tag))
    }
    Text(
        resolveAppOwnedCopy("检测时间", language, staged = null, released = packaged) + " · " + time,
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/** Visible measurement only; exports keep the original machine-readable summary. */
@Composable
internal fun DiagnosticDownloadReading(megabitsPerSecond: Double, kibibytes: Long, elapsedMillis: Long) {
    val packaged = LocalReleasedAppCopy.current
    val rtl = LocalLayoutDirection.current == androidx.compose.ui.unit.LayoutDirection.Rtl
    val symbols = remember(packaged) {
        packaged?.let { java.text.DecimalFormatSymbols.getInstance(java.util.Locale.forLanguageTag(it.renderer.languageTag)) }
    }
    val display = remember(megabitsPerSecond, kibibytes, elapsedMillis, symbols, rtl) {
        ReleaseMeasurementText.reading(
            ReleaseMeasurementText.canonicalDownload(megabitsPerSecond, kibibytes, elapsedMillis), symbols, rtl,
        )
    }
    Text(display)
}

/**
 * The single diagnostics surface exposed by the app. It intentionally keeps local evidence,
 * network measurements and browser observations in separate sections so a successful HTTPS
 * probe can never be mistaken for proof that DNS or WebRTC is leak-free.
 */
internal enum class PrivacyDnsFailure { NO_TUNNEL, QUERY_FAILED }

internal data class PrivacyDnsState(
    val running: Boolean = false,
    val path: io.weave.client.core.diagnostics.CoreApi.DnsPath? = null,
    val failure: PrivacyDnsFailure? = null,
    val stale: Boolean = false,
) {
    fun stopped(): PrivacyDnsState = copy(running = false, stale = stale || (running && path != null))
}

private enum class DiagnosticSection(val label: String?) {
    OVERVIEW(null), HISTORY(null), LOCAL(null), EXIT("IP 出口"), SITES("站点"), BROWSER("浏览器"), DNS("DNS")
}

@Composable
internal fun NetworkPrivacyCenterDialog(
    report: PrivacyObservationReport,
    ipQualityState: IpQualityProbeState,
    endpointState: CommonEndpointProbeState,
    browserResult: BrowserPrivacyResult?,
    browserProbeRequest: BrowserProbeRequest?,
    browserError: String?,
    onRunFullCheck: () -> Unit,
    onRunBrowserCheck: () -> Unit,
    canCreateBrowserProbe: () -> Boolean,
    browserCheckEnabled: Boolean,
    onBrowserResult: (BrowserPrivacyResult) -> Unit,
    onBrowserError: (String) -> Unit,
    onOpenVpnSettings: () -> Unit,
    downloadState: DownloadProbeState,
    onDownloadProbe: () -> Unit,
    dns: PrivacyDnsState = PrivacyDnsState(),
    onCancel: () -> Unit = {},
    onDismiss: () -> Unit,
    systemAlwaysOn: Boolean? = null,
    onRunDnsCheck: (() -> Unit)? = null,
    leaks: LeakProbeState = LeakProbeState(),
    onRunLeakCheck: (() -> Unit)? = null,
    onRunExitCheck: (() -> Unit)? = null,
    onRunSitesCheck: (() -> Unit)? = null,
    blockUdpStunEnabled: Boolean = true,
    onEnableBlockUdpStun: (() -> Unit)? = null,
    ipv4OnlyEnabled: Boolean = true,
    onSwitchIpv4Only: (() -> Unit)? = null,
    renderBrowserProbe: @Composable (
        () -> Boolean, (WebView) -> Unit, (BrowserPrivacyResult) -> Unit, (String) -> Unit,
    ) -> Unit = { canStart, onCreated, onResult, onError ->
        PrivacyProbeWebView(canStart, onCreated, onResult, onError)
    },
) {
    val context = LocalContext.current
    var downloadLimit by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(context) {
        downloadLimit = withContext(Dispatchers.IO) {
            try { io.weave.client.data.NetworkProfileStore(context).read().profiles.sampleMiB }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (_: Exception) { -1 }
        }
    }
    val language = LocalWeaveLanguage.current
    val packaged = LocalReleasedAppCopy.current
    fun measurementCopy(source: String): String =
        resolveAppOwnedCopy(source, language, staged = null, released = packaged)
    fun openExternal(url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri())) }
    }
    // Give even a retiring callback its own state delegate, never the new request's view.
    var webView by remember(browserProbeRequest) { mutableStateOf<WebView?>(null) }
    var summaryPreview by remember { mutableStateOf<String?>(null) }
    var summaryCopied by remember(report, ipQualityState.report, endpointState.report, browserResult,
        ipQualityState.stale, endpointState.stale, dns, leaks) { mutableStateOf(false) }
    val browserRunning = browserProbeRequest != null && browserResult == null && browserError == null
    var section by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(DiagnosticSection.OVERVIEW) }
    val tabsState = rememberLazyListState()
    LaunchedEffect(section) {
        tabsState.animateScrollToItem(section.ordinal)
    }
    val running = leaks.running || dns.running || ipQualityState.running || endpointState.running || browserRunning || downloadState.running
    val webRtc = webRtcCrossCheck(
        result = browserResult?.takeIf { browserError == null },
        browserRunning = browserRunning,
        exitAddresses = ipQualityState.webRtcExitAddresses(),
        exitRunning = ipQualityState.running,
    ).let { if (browserError != null && !browserRunning) WebRtcCrossCheck(WebRtcVerdict.UNAVAILABLE) else it }
    var showScope by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }

    fun l(source: String): String = resolveAppOwnedCopy(source, language, staged = null, released = packaged)
    DisposableEffect(webView) {
        val ownedWebView = webView
        onDispose {
            releasePrivacyProbeWebView(ownedWebView)
        }
    }

    summaryPreview?.let { snapshot ->
        val summaryNotice = rememberDialogNotice()
        WeaveDialog(
            onDismissRequest = { summaryPreview = null },
            title = { Text(l("脱敏检测摘要")) },
            text = {
                DialogNoticeHost(summaryNotice) {
                    LazyColumn(modifier = Modifier.heightIn(max = 420.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        item { Text(l("仅包含检测状态与耗时，不含 IP、订阅或节点信息。复制后，其他应用可能读取剪贴板。")) }
                        item { Text(snapshot, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            },
            confirmButton = { TextButton(onClick = {
                summaryCopied = copySensitiveText(context, "Weave diagnostics", snapshot, expireAfterCopy = false)
                if (summaryCopied) {
                    summaryPreview = null
                } else {
                    summaryNotice.show(l("无法写入剪贴板，请重试"))
                }
            }) { Text(l("复制")) } },
            dismissButton = { TextButton(onClick = { summaryPreview = null }) { Text(l("取消")) } },
        )
    }

    WeaveDialog(
        onDismissRequest = onDismiss,
        icon = { Icon(WeaveIcons.Shield, contentDescription = null) },
        title = {
            Text(l("网络与隐私检测"), fontWeight = FontWeight.Bold)
        },
        text = {
            Column {
                // Keep the probe owned by the dialog, outside LazyColumn's recycling lifecycle.
                if (browserRunning) {
                    key(browserProbeRequest) {
                        renderBrowserProbe(
                            canCreateBrowserProbe,
                            { webView = it },
                            {
                                releasePrivacyProbeWebView(webView)
                                webView = null
                                onBrowserResult(it)
                            },
                            {
                                releasePrivacyProbeWebView(webView)
                                webView = null
                                onBrowserError(it)
                            },
                        )
                    }
                }
                androidx.compose.foundation.lazy.LazyRow(
                    state = tabsState,
                    modifier = Modifier.testTag("diagnostic-tabs"),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    items(DiagnosticSection.entries, key = { it.name }) { tab ->
                        androidx.compose.material3.FilterChip(
                            selected = section == tab, onClick = { section = tab },
                            label = { Text(tab.label?.let(::l) ?: stringResource(when (tab) {
                                DiagnosticSection.HISTORY -> R.string.link_history_title
                                DiagnosticSection.LOCAL -> R.string.leak_title
                                else -> R.string.diag_overview
                            })) },
                            modifier = Modifier.testTag("diagnostic-" + tab.name),
                        )
                    }
                }
                val endpointsById = remember(endpointState.running, endpointState.progress, endpointState.report) {
                    val visibleResults = if (endpointState.running) endpointState.progress else endpointState.report?.results.orEmpty()
                    visibleResults.associateBy { it.endpoint.id }
                }
                LazyColumn(
                    state = key(section) { androidx.compose.foundation.lazy.rememberLazyListState() },
                    modifier = Modifier.heightIn(max = 650.dp).testTag("network-privacy-list"),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (section == DiagnosticSection.HISTORY) item { LinkHistoryPanel() }
                    if (section == DiagnosticSection.OVERVIEW) item {
                        Button(
                            onClick = onRunFullCheck,
                            enabled = !running,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            if (running) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                            } else {
                                Icon(Icons.Rounded.Speed, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                            }
                            Text(if (running) l("检测中…") else l("运行完整检测"))
                        }
                    }
                    if (section == DiagnosticSection.OVERVIEW) item {
                        DiagnosticsSummary(
                            report = report,
                            ipState = ipQualityState,
                            endpointState = endpointState,
                            browserRunning = browserRunning,
                            downloadRunning = downloadState.running,
                            dns = dns,
                            leaks = leaks,
                            webRtc = webRtc.verdict,
                            onSection = { section = it },
                        )
                    }
                    if (section == DiagnosticSection.OVERVIEW) item {
                        TextButton(onClick = {
                            summaryPreview = DiagnosticSafeSummary.build(
                                BuildConfig.VERSION_NAME,
                                report,
                                ipQualityState.report,
                                endpointState.report,
                                ipQualityState.stale || endpointState.stale || dns.stale || leaks.stale || ipQualityState.error != null || endpointState.error != null || dns.failure != null,
                                browserResult != null,
                                browserResult?.candidates?.size ?: 0,
                                dns.path?.answered,
                                dns.path?.elapsedMs,
                                leaks = leaks.report,
                                webrtcVerdict = webRtc.verdict.name.takeIf { browserResult != null || browserError != null },
                            )
                        }, enabled = !running, modifier = Modifier.fillMaxWidth()) {
                            Text(l(if (summaryCopied) "已复制脱敏摘要" else "预览脱敏摘要"))
                        }
                    }
                    if (section == DiagnosticSection.BROWSER && !running && browserResult != null) {
                        item {
                            TextButton(
                                onClick = onRunBrowserCheck,
                                enabled = browserCheckEnabled,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Icon(WeaveIcons.Eye, contentDescription = null)
                                Spacer(Modifier.width(7.dp))
                                Text(l("仅重新检测浏览器表面"))
                            }
                        }
                    }
                    if ((ipQualityState.stale || endpointState.stale || dns.stale || leaks.stale) &&
                        section in setOf(DiagnosticSection.OVERVIEW, DiagnosticSection.LOCAL, DiagnosticSection.EXIT, DiagnosticSection.SITES, DiagnosticSection.DNS)
                    ) {
                        item { Text(l("历史结果：节点、网络或配置已变化，请重新检测。"),
                            color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                    }
                    if (section == DiagnosticSection.BROWSER && browserRunning) {
                        item {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(17.dp),
                                    strokeWidth = 2.dp,
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(l("正在收集本机浏览器表面与 ICE 候选…"), fontSize = 12.sp)
                            }
                        }
                    }
                    if (section == DiagnosticSection.BROWSER) browserError?.let { error ->
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(l(error), color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                                TextButton(
                                    onClick = onRunBrowserCheck,
                                    enabled = browserCheckEnabled && !running,
                                    modifier = Modifier.testTag("diagnostic-retry-browser"),
                                ) {
                                    Text(l("重新检测"))
                                }
                            }
                        }
                    }

                    if (section == DiagnosticSection.LOCAL) {
                        item { DiagnosticsSectionTitle(stringResource(R.string.leak_title), WeaveIcons.Shield) }
                        if (leaks.running) item { DiagnosticProgress(l("检测中…")) }
                        if (leaks.unavailable) item { Text(l("网络尚未就绪，请连接并等待恢复后重试")) }
                        leaks.report?.let { measured ->
                            item { DiagnosticMeasurementTime(measured.generatedAtEpochMillis) }
                            items(measured.results, key = { "leak:${it.finding.name}" }, contentType = { "leak" }) { LeakResultRow(it) }
                            if (measured.results.any { it.finding == LeakFinding.CERTIFICATES_ADDED }) item {
                                OutlinedButton(modifier = Modifier.fillMaxWidth(), onClick = {
                                    runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_SECURITY_SETTINGS)) }
                                }) { Text(stringResource(R.string.leak_open_certificates), translate = false) }
                            }
                        }
                        item {
                            DiagnosticSectionRunButton(
                                hasResult = leaks.report != null,
                                running = running,
                                onRun = onRunLeakCheck ?: onRunFullCheck,
                                sectionOnly = onRunLeakCheck != null,
                            )
                        }
                        item { DiagnosticsSectionTitle(stringResource(R.string.leak_config), WeaveIcons.Lock) }
                        item { AndroidLinkEvidenceRow(report.generatedAtEpochMillis, ipQualityState.report?.generatedAtEpochMillis) }
                        items(
                            // A measured result says more than the setting behind it.
                            items = if (leaks.report == null || leaks.stale) report.observations
                                else report.observations.filterNot { it.id in MEASURED_SETTINGS },
                            // Prefix section keys: PrivacyObservatory and IpQualityProbe both use
                            // stable ids such as "dns", "ipv6" and "webrtc". LazyColumn keys are
                            // global across the dialog, so unprefixed ids can crash when a full report
                            // is displayed.
                            key = { "local:${it.id}" },
                            contentType = { "local-observation" },
                        ) { observation ->
                            NetworkObservationRow(observation)
                        }

                        if (onEnableBlockUdpStun != null && !blockUdpStunEnabled) {
                            item {
                                OutlinedButton(onClick = onEnableBlockUdpStun, modifier = Modifier.fillMaxWidth()) {
                                    Text(stringResource(R.string.privacy_fix_block_stun), translate = false)
                                }
                            }
                        }
                        item {
                            TextButton(onClick = onOpenVpnSettings, modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    if (systemAlwaysOn == true) stringResource(R.string.diag_system_always_on) +
                                        " · " + l("系统 VPN 设置") else l("系统 VPN 设置"),
                                )
                            }
                        }
                    }
                    if (section == DiagnosticSection.EXIT) {
                        item { DiagnosticsSectionTitle(l("IP 出口质量"), Icons.Rounded.Language) }
                        item {
                            Text(stringResource(R.string.privacy_route_retest),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        if (ipQualityState.running) {
                            item {
                                DiagnosticProgress(
                                    label = stringResource(R.string.net_reading_exit),
                                )
                            }
                        }
                        ipQualityState.error?.let { error ->
                            item { Text(l(error), color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        }
                        if (ipQualityState.report != null) {
                            val ipReport = requireNotNull(ipQualityState.report)
                            item { DiagnosticMeasurementTime(ipReport.generatedAtEpochMillis) }
                            item { NetworkIpIdentityCard(ipReport) }
                            if (ipReport.crossFamilyRegionMismatch) {
                                item {
                                    Text(
                                        stringResource(R.string.privacy_ip_cross_family_mismatch),
                                        color = MaterialTheme.colorScheme.error,
                                        fontSize = 12.sp,
                                        lineHeight = 17.sp,
                                        translate = false,
                                    )
                                }
                            }
                            if (onSwitchIpv4Only != null && !ipv4OnlyEnabled &&
                                (ipReport.crossFamilyRegionMismatch ||
                                    ipReport.checks.any { it.id == "ipv6" && it.state == IpQualityState.ATTENTION })
                            ) {
                                item {
                                    OutlinedButton(onClick = onSwitchIpv4Only, modifier = Modifier.fillMaxWidth()) {
                                        Text(stringResource(R.string.privacy_fix_ipv4_only), translate = false)
                                    }
                                }
                            }
                            if (ipReport.latency.isNotEmpty()) {
                                item { NetworkLatencySummary(ipReport) }
                            }
                            items(
                                items = ipReport.checks.filterNot { it.id == "dns" || it.id == "webrtc" },
                                key = { "ip:${it.id}" },
                                contentType = { "ip-check" },
                            ) { check -> NetworkIpCheckRow(check) }
                            item {
                                Text(
                                    l("完成 ${ipReport.completedProbes}/${ipReport.totalProbes} 项 · ${ipReport.elapsedMillis} ms"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        } else if (!ipQualityState.running) {
                            item {
                                Text(
                                    stringResource(R.string.net_run_exit),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 17.sp,
                                )
                            }
                        }
                        item {
                            DiagnosticSectionRunButton(
                                hasResult = ipQualityState.report != null,
                                running = running,
                                onRun = onRunExitCheck ?: onRunFullCheck,
                                sectionOnly = onRunExitCheck != null,
                            )
                        }
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                TextButton(onClick = onDownloadProbe, enabled = !running && (downloadLimit ?: 0) > 0, modifier = Modifier.fillMaxWidth()) {
                                    val caption = when (downloadLimit) {
                                        null -> stringResource(R.string.net_loading)
                                        -1 -> stringResource(R.string.net_error)
                                        0 -> stringResource(R.string.net_speed_off)
                                        1 -> measurementCopy("下载测速（最多 1 MiB）")
                                        else -> stringResource(R.string.net_speed_label) + " · $downloadLimit MiB"
                                    }
                                    Text(caption, translate = false)
                                }
                                Text(stringResource(R.string.net_download_scope),
                                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                if (downloadState.running) {
                                    DiagnosticProgress(stringResource(R.string.privacy_download_running))
                                }
                                downloadState.measurement?.takeUnless { downloadState.running }?.let { measured ->
                                    measured.bodyMegabitsPerSecond?.let { rate ->
                                        DiagnosticDownloadReading(rate, measured.bytes / 1024, measured.bodyMillis)
                                    }
                                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(
                                            stringResource(R.string.net_download_phases, measured.headersMillis, measured.bodyMillis),
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                        observedHeadersShare(measured.elapsedNanos, measured.headersNanos)?.let {
                                            DiagnosticMeasureBar(it, split = true)
                                        }
                                        DiagnosticMeasurementTime(measured.measuredAt)
                                    }
                                }
                                downloadState.error?.let { Text(measurementCopy(it), color = MaterialTheme.colorScheme.error, translate = false) }
                            }
                        }
                        item {
                            ExternalPrivacyLinks(
                                links = listOf(stringResource(R.string.privacy_link_ip_test) to "https://browserleaks.com/ip"),
                                onOpen = ::openExternal,
                            )
                        }
                    }
                    if (section == DiagnosticSection.SITES) {
                        item { DiagnosticsSectionTitle(l("常用站点与解锁入口"), Icons.Rounded.Language) }
                        item {
                            Text(
                                stringResource(R.string.net_route_scope),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                                lineHeight = 17.sp,
                            )
                        }
                        if (endpointState.running) {
                            item { DiagnosticProgress(label = l("正在测试常用站点…") + " ${endpointState.progress.size} / ${io.weave.client.core.diagnostics.CommonEndpointProbe.COMMON_ENDPOINTS.size}") }
                        }
                        endpointState.error?.let { error ->
                            item { Text(l(error), color = MaterialTheme.colorScheme.error, fontSize = 12.sp) }
                        }
                        endpointState.report?.takeIf { !endpointState.running && it.results.isNotEmpty() }?.let { done ->
                            item(key = "sites-split") {
                                WeaveShareBar(
                                    // A non-verified result may still contain a valid HTTP response.
                                    listOf(
                                        WeaveShare(stringResource(R.string.privacy_sites_verified), done.availableCount.toLong(),
                                            done.availableCount.toString(), MaterialTheme.colorScheme.primary, translateLabel = false),
                                        WeaveShare(stringResource(R.string.privacy_sites_unverified),
                                            (done.results.size - done.availableCount).toLong(),
                                            (done.results.size - done.availableCount).toString(),
                                            MaterialTheme.colorScheme.onSurfaceVariant, translateLabel = false),
                                    ),
                                    height = 10.dp,
                                )
                            }
                        }
                        if (endpointState.running || endpointState.report != null) {
                            // Fixed keyed slots prevent faster requests from moving cards under the finger.
                            items(io.weave.client.core.diagnostics.CommonEndpointProbe.COMMON_ENDPOINTS,
                                key = { "endpoint:${it.id}" }, contentType = { "common-endpoint" }) { endpoint ->
                                CommonEndpointRow(endpointsById[endpoint.id], endpoint)
                            }
                        }
                        if (endpointState.report != null && !endpointState.running) {
                            val endpointReport = requireNotNull(endpointState.report)
                            item { DiagnosticMeasurementTime(endpointReport.generatedAtEpochMillis) }
                            item {
                                Text(
                                    l("可达 ${endpointReport.availableCount}/${endpointReport.results.size} 项 · ${endpointReport.elapsedMillis} ms"),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                            if (endpointReport.unlockResults.isNotEmpty()) {
                                item {
                                    Text(
                                        l("解锁入口 ${endpointReport.unlockEntryCount}/${endpointReport.unlockResults.size}"),
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        } else if (!endpointState.running) {
                            item {
                                Text(
                                    stringResource(R.string.privacy_site_prompt),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    style = MaterialTheme.typography.bodySmall,
                                    lineHeight = 17.sp,
                                )
                            }
                        }
                        item {
                            DiagnosticSectionRunButton(
                                hasResult = endpointState.report != null,
                                running = running,
                                onRun = onRunSitesCheck ?: onRunFullCheck,
                                sectionOnly = onRunSitesCheck != null,
                            )
                        }
                    }
                    if (section == DiagnosticSection.BROWSER) {
                        item {
                            Text(stringResource(R.string.privacy_local_probe), style = MaterialTheme.typography.bodySmall)
                        }
                        browserResult?.let { browser ->
                            item { DiagnosticsSectionTitle(l("浏览器隐私表面"), WeaveIcons.Eye) }
                            item {
                                val (status, tone) = webRtcMetric(webRtc.verdict, l("未知"), l("检测中…"), l("未检测"))
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    DiagnosticStatusStrip(stringResource(R.string.privacy_view_scope), status, tone)
                                    DiagnosticMeasurementTime(browser.generatedAtEpochMillis)
                                }
                            }
                            item { BrowserIdentitySummary(browser, language) }
                            item { WebRtcExitCrossCheck(browser, ipQualityState, language) }
                            if (onEnableBlockUdpStun != null && !blockUdpStunEnabled &&
                                (webRtc.verdict.leak || webRtc.unmatchedHosts.isNotEmpty())
                            ) {
                                item {
                                    OutlinedButton(onClick = onEnableBlockUdpStun, modifier = Modifier.fillMaxWidth()) {
                                        Text(stringResource(R.string.privacy_fix_block_stun), translate = false)
                                    }
                                }
                            }
                            item { BrowserCandidatesSummary(browser, language) }
                        }

                        if (!browserRunning && browserResult == null && browserError == null) item {
                            Button(onClick = onRunBrowserCheck, enabled = browserCheckEnabled && !running,
                                modifier = Modifier.fillMaxWidth().testTag("diagnostic-run-browser")) {
                                Icon(WeaveIcons.Eye, contentDescription = null)
                                Spacer(Modifier.width(8.dp))
                                Text(stringResource(R.string.privacy_run_browser), translate = false)
                            }
                        }
                        item {
                            ExternalPrivacyLinks(
                                description = stringResource(R.string.privacy_external_browser),
                                links = listOf(
                                    l("WebRTC 泄漏测试") to "https://browserleaks.com/webrtc",
                                    l("浏览器身份表面") to "https://browserleaks.com/javascript",
                                ),
                                onOpen = ::openExternal,
                            )
                        }
                    }
                    if (section == DiagnosticSection.DNS) item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            DiagnosticsSectionTitle(l("解析路径"), WeaveIcons.Shield)
                            Text(stringResource(R.string.guide_dns), style = MaterialTheme.typography.bodySmall)
                            when {
                                dns.running -> DiagnosticProgress(l("检测中…"))
                                dns.failure == PrivacyDnsFailure.NO_TUNNEL -> Text(l("网络尚未就绪，请连接并等待恢复后重试"))
                                dns.failure == PrivacyDnsFailure.QUERY_FAILED -> Text(l("请求失败"))
                                dns.path != null -> DnsPathReading(dns.path)
                                else -> Text(l("尚未检测"))
                            }
                            if (dns.running && dns.path != null) {
                                DnsPathReading(dns.path)
                            }
                            DiagnosticSectionRunButton(
                                hasResult = dns.path != null || dns.failure != null,
                                running = running,
                                onRun = onRunDnsCheck ?: onRunFullCheck,
                                sectionOnly = onRunDnsCheck != null,
                            )
                            ExternalPrivacyLinks(
                                description = stringResource(R.string.privacy_dns_external),
                                links = listOf(l("DNS 泄漏测试") to "https://www.dnsleaktest.com/"),
                                onOpen = ::openExternal,
                            )
                        }
                    }
                    if (section == DiagnosticSection.OVERVIEW) item {
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            TextButton(onClick = { showScope = !showScope }, modifier = Modifier.fillMaxWidth()) {
                                Icon(WeaveIcons.Info, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(stringResource(R.string.privacy_about_check), translate = false)
                            }
                            if (showScope) {
                                Text(stringResource(R.string.net_active_disclosure),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(stringResource(R.string.privacy_report_storage),
                                    style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            // While a run is active the button stops it and keeps the dialog and earlier results open.
            TextButton(
                onClick = if (running) onCancel else onDismiss,
                modifier = Modifier.testTag("diagnostic-dismiss-or-cancel"),
            ) { Text(l(if (running) "取消检测" else "完成")) }
        },
    )
}

@Composable
private fun DiagnosticsSummary(
    report: PrivacyObservationReport,
    ipState: IpQualityProbeState,
    endpointState: CommonEndpointProbeState,
    browserRunning: Boolean,
    downloadRunning: Boolean,
    dns: PrivacyDnsState,
    leaks: LeakProbeState,
    webRtc: WebRtcVerdict,
    onSection: (DiagnosticSection) -> Unit,
) {
    val language = LocalWeaveLanguage.current
    val packaged = LocalReleasedAppCopy.current
    fun copy(source: String): String = resolveAppOwnedCopy(source, language, staged = null, released = packaged)
    val checking = ipState.running || endpointState.running || browserRunning || dns.running || downloadRunning || leaks.running
    val changed = ipState.stale || endpointState.stale || dns.stale || leaks.stale
    val explicitFailure = ipState.error != null || endpointState.error != null || dns.failure != null
    val localWarning = report.attentionCount > 0
    val ip = ipState.report
    val endpoints = endpointState.report
    val ipAttention = ip != null && (
        ip.crossFamilyRegionMismatch ||
            ip.checks.any { it.state == IpQualityState.ATTENTION && it.id != "proxy" }
        )
    val sitesAttention = endpoints != null && endpoints.results.isNotEmpty() && endpoints.availableCount == 0
    val dnsAttention = dns.path?.answered == false
    val found = leaks.report?.takeUnless { leaks.stale }
    val hasAttention = (found?.leaks ?: 0) > 0 || localWarning || webRtc.leak || ipAttention || sitesAttention || dnsAttention
    val webRtcErrorOrUnknown = webRtc in setOf(WebRtcVerdict.UNAVAILABLE, WebRtcVerdict.EXIT_UNKNOWN)
    val untested = copy("未检测")
    val unknown = copy("未知")
    val testing = copy("检测中…")
    val retest = copy("重新检测")

    val overall = when {
        checking -> testing to EvidenceTone.RUNNING
        changed -> retest to EvidenceTone.ATTENTION
        hasAttention -> copy("注意") to EvidenceTone.ATTENTION
        explicitFailure || webRtcErrorOrUnknown ->
            unknown to EvidenceTone.UNKNOWN
        ip != null || endpoints != null || dns.path != null || webRtc.clear || webRtc == WebRtcVerdict.NO_PUBLIC_CANDIDATE ->
            null to EvidenceTone.QUIET
        else -> untested to EvidenceTone.QUIET
    }
    val ipMetric = when {
        ipState.running -> testing to EvidenceTone.RUNNING
        ipState.stale -> retest to EvidenceTone.ATTENTION
        ipState.error != null -> unknown to EvidenceTone.UNKNOWN
        ip == null -> untested to EvidenceTone.QUIET
        ip.crossFamilyRegionMismatch -> copy("注意") to EvidenceTone.ATTENTION
        else -> when {
            ip.ipv4 != null && ip.ipv6 != null -> "IPv4 · IPv6" to if (ipAttention) EvidenceTone.ATTENTION else EvidenceTone.OBSERVED
            ip.ipv4 != null -> "IPv4" to if (ipAttention) EvidenceTone.ATTENTION else EvidenceTone.OBSERVED
            ip.ipv6 != null -> "IPv6" to if (ipAttention) EvidenceTone.ATTENTION else EvidenceTone.OBSERVED
            else -> unknown to EvidenceTone.UNKNOWN
        }
    }
    val browserMetric = webRtcMetric(webRtc, unknown, testing, untested)
    val siteMetric = when {
        endpointState.running ->
            "${endpointState.progress.size}/${io.weave.client.core.diagnostics.CommonEndpointProbe.COMMON_ENDPOINTS.size}" to EvidenceTone.RUNNING
        endpointState.stale -> retest to EvidenceTone.ATTENTION
        endpointState.error != null -> unknown to EvidenceTone.UNKNOWN
        endpoints == null -> untested to EvidenceTone.QUIET
        endpoints.results.isEmpty() -> unknown to EvidenceTone.UNKNOWN
        else -> "${endpoints.availableCount}/${endpoints.results.size}" to
            if (endpoints.availableCount == 0) EvidenceTone.ATTENTION else EvidenceTone.OBSERVED
    }
    val dnsMetric = when {
        dns.running -> testing to EvidenceTone.RUNNING
        dns.stale -> retest to EvidenceTone.ATTENTION
        dns.failure != null -> unknown to EvidenceTone.UNKNOWN
        dns.path == null -> untested to EvidenceTone.QUIET
        dns.path.answered -> "${dns.path.elapsedMs} ms" to EvidenceTone.OBSERVED
        else -> copy("DNS 未返回有效地址") to EvidenceTone.ATTENTION
    }
    // Most local rows can only be "configured", so a verified/total ratio read like a failing score.
    val localMetric = when {
        leaks.running -> testing to EvidenceTone.RUNNING
        leaks.stale -> retest to EvidenceTone.ATTENTION
        found != null && found.leaks > 0 -> stringResource(R.string.leak_count, found.leaks) to EvidenceTone.ATTENTION
        found != null && found.confirmed == 0 -> unknown to EvidenceTone.UNKNOWN
        found != null && found.notices > 0 -> stringResource(R.string.leak_notice, found.notices) to EvidenceTone.ATTENTION
        found != null -> stringResource(R.string.leak_none) to EvidenceTone.OBSERVED
        report.observations.isEmpty() -> untested to EvidenceTone.QUIET
        localWarning -> stringResource(R.string.privacy_local_attention, report.attentionCount) to EvidenceTone.ATTENTION
        report.configurationUnknown -> unknown to EvidenceTone.UNKNOWN
        else -> stringResource(R.string.privacy_local_ok) to EvidenceTone.OBSERVED
    }
    LiquidGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(WeaveUiTokens.compactPanelRadius),
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val covered = privacyEvidenceCoverage(
                local = found != null,
                exit = ip != null && ip.completedProbes > 0 && !ipState.stale && ipState.error == null && !ipState.running,
                sites = endpoints != null && !endpointState.stale && endpointState.error == null && !endpointState.running,
                browser = webRtc !in setOf(WebRtcVerdict.NOT_TESTED, WebRtcVerdict.RUNNING, WebRtcVerdict.UNAVAILABLE),
                dns = dns.path != null && !dns.stale && !dns.running,
            )
            val coverageLabel = stringResource(R.string.privacy_coverage, covered, PRIVACY_EVIDENCE_AREAS)
            Row(verticalAlignment = Alignment.CenterVertically) {
                WeaveRing(
                    fraction = covered / PRIVACY_EVIDENCE_AREAS.toFloat(),
                    size = 56.dp,
                    stroke = 5.dp,
                    color = if (hasAttention || changed) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.semantics { contentDescription = coverageLabel },
                ) {
                    Text(
                        "$covered/$PRIVACY_EVIDENCE_AREAS",
                        style = MaterialTheme.typography.labelLarge.merge(TabularNumbers),
                        fontWeight = FontWeight.SemiBold,
                        translate = false,
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    DiagnosticStatusStrip(copy("证据状态"), overall.first, overall.second)
                }
            }
            val tiles = listOf(
                Triple(DiagnosticSection.LOCAL, stringResource(R.string.leak_title), localMetric),
                Triple(DiagnosticSection.EXIT, copy("IP 出口"), ipMetric),
                Triple(DiagnosticSection.BROWSER, copy("浏览器"), browserMetric),
                Triple(DiagnosticSection.SITES, copy("站点"), siteMetric),
                Triple(DiagnosticSection.DNS, "DNS", dnsMetric),
            )
            BoxWithConstraints {
                val columns = if (maxWidth < 270.dp || LocalDensity.current.fontScale > 1.25f) 1 else 2
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    tiles.chunked(columns).forEach { row ->
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            row.forEach { (target, label, metric) ->
                                DiagnosticEvidenceTile(Modifier.weight(1f), label, metric.first, metric.second) {
                                    onSection(target)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Short tile/strip reading of the WebRTC verdict; long explanations stay on the browser tab. */
@Composable
private fun webRtcMetric(verdict: WebRtcVerdict, unknown: String, testing: String, untested: String): Pair<String, EvidenceTone> =
    when (verdict) {
        WebRtcVerdict.NOT_TESTED -> untested to EvidenceTone.QUIET
        WebRtcVerdict.RUNNING -> testing to EvidenceTone.RUNNING
        WebRtcVerdict.HOST_EXPOSED, WebRtcVerdict.MISMATCH -> stringResource(R.string.privacy_webrtc_leak) to EvidenceTone.ATTENTION
        WebRtcVerdict.MATCHES_EXIT -> stringResource(R.string.privacy_webrtc_ok) to EvidenceTone.OBSERVED
        WebRtcVerdict.HIDDEN -> stringResource(R.string.privacy_webrtc_hidden) to EvidenceTone.OBSERVED
        WebRtcVerdict.UNAVAILABLE, WebRtcVerdict.EXIT_UNKNOWN, WebRtcVerdict.NO_PUBLIC_CANDIDATE -> unknown to EvidenceTone.UNKNOWN
    }

/** The five evidence areas of the overview tiles: local policy, exit, sites, browser and DNS. */
internal const val PRIVACY_EVIDENCE_AREAS = 5

/** How many evidence areas hold a current result; stale or failed runs do not count. */
internal fun privacyEvidenceCoverage(local: Boolean, exit: Boolean, sites: Boolean, browser: Boolean, dns: Boolean): Int =
    listOf(local, exit, sites, browser, dns).count { it }

/** Runs the section or full check from inside a tab, avoiding a trip back to Overview. */
@Composable
private fun DiagnosticSectionRunButton(
    hasResult: Boolean,
    running: Boolean,
    onRun: () -> Unit,
    sectionOnly: Boolean = false,
) {
    val language = LocalWeaveLanguage.current
    val packaged = LocalReleasedAppCopy.current
    val label = if (sectionOnly) {
        stringResource(if (hasResult) R.string.privacy_recheck_section else R.string.privacy_run_section)
    } else {
        resolveAppOwnedCopy(if (hasResult) "重新检测" else "运行完整检测", language, staged = null, released = packaged)
    }
    if (hasResult) {
        TextButton(onClick = onRun, enabled = !running, modifier = Modifier.fillMaxWidth()) {
            Text(label, translate = false)
        }
    } else {
        Button(onClick = onRun, enabled = !running, modifier = Modifier.fillMaxWidth()) {
            Icon(Icons.Rounded.Speed, contentDescription = null)
            Spacer(Modifier.width(8.dp))
            Text(label, translate = false)
        }
    }
}

@Composable
private fun ExternalPrivacyLinks(
    links: List<Pair<String, String>>,
    onOpen: (String) -> Unit,
    description: String? = null,
) {
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        DiagnosticsSectionTitle(stringResource(R.string.privacy_external_title), Icons.Rounded.Language)
        if (description != null) {
            Text(
                description,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                lineHeight = 16.sp,
                translate = false,
            )
        }
        Text(
            stringResource(R.string.privacy_external_route_scope),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            translate = false,
        )
        links.forEach { (label, url) ->
            TextButton(onClick = { onOpen(url) }, modifier = Modifier.fillMaxWidth()) {
                Text(label, modifier = Modifier.weight(1f), translate = false)
                Icon(Icons.Rounded.ChevronRight, modifier = Modifier.mirrorInRtl(), contentDescription = null)
            }
        }
    }
}

@Composable
private fun DiagnosticsSectionTitle(title: String, icon: androidx.compose.ui.graphics.vector.ImageVector) {
    Row(
        modifier = Modifier.padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(7.dp))
        Text(title, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun DiagnosticProgress(label: String) {
    // The primary button already communicates that a run is active. Keep section placeholders
    // static so the evidence card does not repeatedly allocate/animate progress indicators.
    Text(label, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
}

/** Observations about settings that the leak test puts to the proof. */
private val MEASURED_SETTINGS = setOf("dns-leak-guard", "ipv6", "webrtc")

@Composable
private fun LeakResultRow(result: LeakResult) {
    val scheme = MaterialTheme.colorScheme
    val language = LocalWeaveLanguage.current
    val packaged = LocalReleasedAppCopy.current
    fun l(source: String) = resolveAppOwnedCopy(source, language, staged = null, released = packaged)
    val (icon, color, label) = when (result.finding.verdict) {
        LeakVerdict.SAFE -> Triple(Icons.Rounded.CheckCircle, scheme.secondary, l("已确认"))
        LeakVerdict.LEAK -> Triple(Icons.Rounded.Warning, scheme.error, stringResource(R.string.leak_state))
        LeakVerdict.NOTICE -> Triple(Icons.Rounded.Warning, scheme.tertiary, l("注意"))
        LeakVerdict.UNKNOWN -> Triple(WeaveIcons.Info, scheme.tertiary, l("未知"))
    }
    Column {
        WeaveEvidenceRow(icon, color, label, stringResource(leakTitle(result.finding)), stringResource(leakText(result.finding)), titleSize = 13.sp)
        if (result.evidence.isNotEmpty()) Text(
            result.evidence, Modifier.padding(start = 27.dp), color = scheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall.merge(TabularNumbers), translate = false,
        )
    }
}

internal fun leakTitle(finding: LeakFinding): Int = when (finding.name.substringBefore('_')) {
    "TUNNEL" -> R.string.leak_item_tunnel
    "ADDRESS" -> R.string.leak_item_address
    "DNS" -> R.string.leak_item_dns
    "RESOLVER" -> R.string.leak_item_resolver
    "DOT" -> R.string.leak_item_dot
    "STUN" -> R.string.leak_item_stun
    else -> R.string.leak_item_certificates
}

internal fun leakText(finding: LeakFinding): Int = when (finding) {
    LeakFinding.TUNNEL_ALL -> R.string.leak_tunnel_all
    LeakFinding.TUNNEL_ONE_FAMILY -> R.string.leak_tunnel_one_family
    LeakFinding.TUNNEL_BYPASSED -> R.string.leak_tunnel_bypassed
    LeakFinding.ADDRESS_HIDDEN -> R.string.leak_address_hidden
    LeakFinding.ADDRESS_VISIBLE -> R.string.leak_address_visible
    LeakFinding.ADDRESS_UNKNOWN -> R.string.leak_address_unknown
    LeakFinding.DNS_CAPTURED -> R.string.leak_dns_captured
    LeakFinding.DNS_SILENT -> R.string.leak_dns_silent
    LeakFinding.RESOLVER_BLIND -> R.string.leak_resolver_blind
    LeakFinding.RESOLVER_SEES_ADDRESS -> R.string.leak_resolver_sees_address
    LeakFinding.RESOLVER_UNKNOWN -> R.string.leak_resolver_unknown
    LeakFinding.DOT_BLOCKED -> R.string.leak_dot_blocked
    LeakFinding.DOT_OPEN -> R.string.leak_dot_open
    LeakFinding.DOT_UNKNOWN -> R.string.leak_dot_unknown
    LeakFinding.STUN_SILENT -> R.string.leak_stun_silent
    LeakFinding.STUN_EXIT -> R.string.leak_stun_exit
    LeakFinding.STUN_REAL -> R.string.leak_stun_real
    LeakFinding.STUN_OTHER -> R.string.leak_stun_other
    LeakFinding.STUN_UNKNOWN -> R.string.leak_stun_unknown
    LeakFinding.CERTIFICATES_CLEAN -> R.string.leak_certificates_clean
    LeakFinding.CERTIFICATES_ADDED -> R.string.leak_certificates_added
}

@Composable
private fun NetworkObservationRow(observation: PrivacyObservation) {
    val (icon, color, label) = when (observation.state) {
        ObservatoryState.VERIFIED -> Triple(Icons.Rounded.CheckCircle, MaterialTheme.colorScheme.secondary, "已确认")
        ObservatoryState.CONFIGURED -> Triple(WeaveIcons.Info, MaterialTheme.colorScheme.onSurfaceVariant, "已配置")
        ObservatoryState.ATTENTION -> Triple(Icons.Rounded.Warning, MaterialTheme.colorScheme.error, "注意")
        ObservatoryState.UNKNOWN -> Triple(WeaveIcons.Info, MaterialTheme.colorScheme.tertiary, "未知")
        ObservatoryState.NOT_TESTED -> Triple(WeaveIcons.Info, MaterialTheme.colorScheme.onSurfaceVariant, "未测试")
    }
    WeaveEvidenceRow(
        icon = icon,
        color = color,
        stateLabel = label,
        title = observation.title,
        detail = observation.detail,
        titleSize = 12.sp,
    )
}

@Composable
private fun NetworkIpIdentityCard(report: IpQualityReport) {
    val language = LocalWeaveLanguage.current
    val metadata = report.metadata
    LiquidGlassPanel(
        modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(
                "${metadata?.country ?: localizeWeaveText("未知地区", language)}${metadata?.region?.let { " · $it" } ?: ""}${metadata?.city?.let { " · $it" } ?: ""}",
                fontWeight = FontWeight.Bold,
            )
            Text("IPv4  ${report.ipv4 ?: "—"}", fontSize = 12.sp, translate = false)
            Text("IPv6  ${report.ipv6 ?: "—"}", fontSize = 12.sp, translate = false)
            Text(
                "ASN  ${metadata?.asn ?: "—"} · ${metadata?.organization ?: metadata?.isp ?: localizeWeaveText("未知运营商", language)}",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                translate = false,
            )
            metadata?.edgeLocation?.let {
                Text("${localizeWeaveText("边缘节点  $it", language)}", color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun NetworkLatencySummary(report: IpQualityReport) {
    val language = LocalWeaveLanguage.current
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(
            localizeWeaveText("HTTPS 延迟", language),
            fontWeight = FontWeight.SemiBold,
            fontSize = 13.sp,
        )
        val latencyScale = remember(report.latency) {
            report.latency.asSequence()
                .filter { it.successfulSamples > 0 }
                .mapNotNull { it.latencyMs }
                .filter { it >= 0 }
                .maxOrNull()
        }
        report.latency.forEach { latency -> NetworkLatencyRow(latency, latencyScale) }
        Text(
            probeResultText(
                report.latencyAttempts,
                report.latencySuccesses,
                language,
                staged = LocalStagedWeaveLocale.current,
                released = LocalReleasedAppCopy.current,
            ),
            fontSize = 12.sp,
        )
        Text(
            stringResource(R.string.net_latency_scope),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
private fun NetworkLatencyRow(latency: IpQualityLatency, scaleMillis: Int?) {
    val language = LocalWeaveLanguage.current
    Row(modifier = Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(latency.provider, modifier = Modifier.weight(1f), fontSize = 12.sp, translate = false)
        Text(
            latency.latencyMs?.let { "P50 $it ms" } ?: localizeWeaveText("失败", language),
            color = if (latency.latencyMs != null) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall,
            translate = false,
        )
    }
    observedLatencyFraction(latency.latencyMs, latency.successfulSamples, scaleMillis)?.let {
        DiagnosticMeasureBar(it)
    }
    Text(
        "P95 ${latency.p95Ms?.let { "$it ms" } ?: "—"} · ${localizeWeaveText("抖动", language)} ${latency.jitterMs?.let { "$it ms" } ?: "—"}",
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall, translate = false,
    )
    Text(
        probeResultText(
            latency.attemptedSamples,
            latency.successfulSamples,
            language,
            staged = LocalStagedWeaveLocale.current,
            released = LocalReleasedAppCopy.current,
        ),
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
    )
}

@Composable
private fun NetworkIpCheckRow(check: IpQualityCheck) {
    val (icon, color, label) = when (check.state) {
        IpQualityState.VERIFIED -> Triple(Icons.Rounded.CheckCircle, MaterialTheme.colorScheme.secondary, "已确认")
        IpQualityState.ATTENTION -> Triple(Icons.Rounded.Warning, MaterialTheme.colorScheme.error, "注意")
        IpQualityState.UNKNOWN -> Triple(WeaveIcons.Info, MaterialTheme.colorScheme.tertiary, "未知")
        IpQualityState.NOT_TESTED -> Triple(WeaveIcons.Info, MaterialTheme.colorScheme.onSurfaceVariant, "未测试")
    }
    WeaveEvidenceRow(
        icon = icon,
        color = color,
        stateLabel = label,
        title = check.title,
        detail = check.detail,
        titleSize = 12.sp,
    )
}

@Composable
private fun CommonEndpointRow(result: CommonEndpointResult?, endpoint: io.weave.client.core.diagnostics.CommonEndpoint) {
    val language = LocalWeaveLanguage.current
    val (icon, color, label) = when {
        result == null -> Triple(WeaveIcons.Info, MaterialTheme.colorScheme.onSurfaceVariant, "尚未检测")
        result.failure != null -> Triple(Icons.Rounded.Warning, MaterialTheme.colorScheme.error, "未响应")
        result.statusCode?.let { it in 300..399 } == true -> Triple(WeaveIcons.Info, MaterialTheme.colorScheme.tertiary, "需复核")
        result.state == CommonEndpointState.VERIFIED -> Triple(
            Icons.Rounded.CheckCircle,
            MaterialTheme.colorScheme.secondary,
            if (endpoint.kind == CommonEndpointKind.UNLOCK_ENTRY) "入口可用" else "可达",
        )
        result.state == CommonEndpointState.ATTENTION -> Triple(
            Icons.Rounded.Warning,
            MaterialTheme.colorScheme.error,
            if (endpoint.kind == CommonEndpointKind.UNLOCK_ENTRY) "可能受限" else "受限",
        )
        else -> Triple(WeaveIcons.Info, MaterialTheme.colorScheme.tertiary, "未知")
    }
    LiquidGlassPanel(modifier = Modifier.fillMaxWidth(),
        shape = androidx.compose.foundation.shape.RoundedCornerShape(16.dp), elevation = 0.dp) {
    Column(modifier = Modifier.heightIn(min = 92.dp).padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = localizeWeaveText(label, language), tint = color, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(endpoint.label, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, translate = false)
            Text(result?.region?.let { "${endpoint.host} · $it" } ?: endpoint.host, color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall, translate = false)
        }
        Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Surface(color = color.copy(alpha = 0.08f), shape = androidx.compose.foundation.shape.RoundedCornerShape(6.dp)) {
                Text(localizeWeaveText(label, language), color = color, style = MaterialTheme.typography.labelMedium,
                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp), translate = false)
            }
            Text(
                buildString {
                    result?.latencyMs?.let { append(it).append(" ms") }
                    result?.statusCode?.let {
                        if (isNotEmpty()) append(" · ")
                        append("HTTP ").append(it)
                    }
                    if (isEmpty()) append(if (result == null) "—" else localizeWeaveText("未响应", language))
                },
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                translate = false,
            )
        }
    }
    if (result?.regionBlocked == true) {
        Text(stringResource(R.string.site_region_blocked), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall, translate = false)
    } else if (result != null && result.state != CommonEndpointState.VERIFIED &&
        result.detail.isNotBlank() && result.statusCode?.let { it in 300..399 } != true
    ) {
        Text(localizeWeaveText(result.detail, language), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall, lineHeight = 16.sp, translate = false)
    }
    if (result?.statusCode?.let { it in 300..399 } == true) {
        Text(stringResource(R.string.privacy_redirect), color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall, lineHeight = 16.sp)
    }
    }
    }
}

@Composable
private fun BrowserCandidatesSummary(result: BrowserPrivacyResult, language: io.weave.client.domain.WeaveLanguage) {
    val l: (String) -> String = { localizeWeaveText(it, language) }
    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(l("WebRTC 候选"), style = MaterialTheme.typography.titleSmall)
        when {
            !result.webrtcSupported -> Text(l("当前 WebView 不支持 RTCPeerConnection，结果未知。"), fontSize = 12.sp)
            result.candidates.isEmpty() -> Text(
                stringResource(R.string.privacy_no_candidates),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
                lineHeight = 17.sp,
            )
            else -> {
                result.candidates.take(8).forEach { candidate ->
                    Text(
                        "${candidate.type.ifBlank { "unknown" }} · ${candidate.protocol.ifBlank { "—" }} · ${candidate.address.ifBlank { "mDNS / hidden" }}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (result.candidates.size > 8) {
                    Text(l("仅展示前 8 个候选；完整结果只在本机内存中使用。"), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        result.error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
    }
}
