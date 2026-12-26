package io.weave.client.ui

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.weave.client.apps.InstalledApp
import io.weave.client.core.control.*
import io.weave.client.core.diagnostics.*
import io.weave.client.core.engine.NodeHealthSnapshot
import io.weave.client.core.quality.NodeReport
import io.weave.client.domain.*
import io.weave.client.routing.*
import io.weave.client.ui.theme.WeaveTheme
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

internal class Shot(val name: String, val act: ComposeContentTestRule.() -> Unit = {}, val content: @Composable () -> Unit) {
    override fun toString() = name
}

/** Temporary: full-screen pictures of the production screens with made-up data. */
@RunWith(Parameterized::class)
class UiShotsTest(private val index: Int, private val name: String) {
    @get:Rule val compose = createComposeRule()

    @Test fun shoot() {
        val shot = ShotList.all[index]
        val args = InstrumentationRegistry.getArguments()
        val only = args.getString("only").orEmpty().split('+').filter(String::isNotBlank)
        if (only.isNotEmpty() && only.none { shot.name.startsWith(it) }) return
        val palette = WeavePalette.valueOf(args.getString("palette", "MINIMAL_LIGHT"))
        val rtl = args.getString("locale") == "ar"
        val target = InstrumentationRegistry.getInstrumentation().targetContext
        val released = if (rtl) checkNotNull(PackagedAppLocale.readChoice(target, PackagedLocaleChoice("ar-EG", "العربية"))).copy else null
        compose.setContent {
            CompositionLocalProvider(
                LocalWeaveLanguage provides if (rtl) WeaveLanguage.ENGLISH else WeaveLanguage.SIMPLIFIED_CHINESE,
                LocalReleasedAppCopy provides released,
                LocalLayoutDirection provides if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr,
            ) {
                WeaveTheme(palette = palette, darkTheme = palette.forceDark) {
                    Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) { shot.content() }
                }
            }
        }
        compose.waitForIdle()
        try { shot.act(compose) } finally {
            compose.waitForIdle()
            compose.mainClock.advanceTimeBy(900)
            compose.waitForIdle()
            Thread.sleep(1200)
            val out = File(target.getExternalFilesDir(null), "shots/${args.getString("tag", "x")}").apply { mkdirs() }
            val bitmap = checkNotNull(InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot())
            @Suppress("DEPRECATION")
            File(out, "${shot.name}.webp").outputStream().use { bitmap.compress(Bitmap.CompressFormat.WEBP, 88, it) }
            bitmap.recycle()
        }
    }

    companion object {
        @JvmStatic @Parameterized.Parameters(name = "{1}") fun shots(): List<Array<Any>> =
            ShotList.all.mapIndexed { index, shot -> arrayOf<Any>(index, shot.name) }
    }
}

internal object ShotList {
    private fun context() = InstrumentationRegistry.getInstrumentation().targetContext

    private val names = listOf("🇯🇵 东京 03 | IEPL", "🇭🇰 香港 01 | 高速", "🇸🇬 新加坡 02", "🇺🇸 洛杉矶 05 | 0.5x", "🇹🇼 台北 01",
        "🇰🇷 首尔 04", "🇬🇧 伦敦 01", "🇩🇪 法兰克福 02", "🇯🇵 大阪 01", "🇭🇰 香港 07 | IPLC 专线")
    private val delays = listOf(48, 36, 72, 168, 57, 95, 236, 254, 61, 612)
    private val protocols = listOf("Hysteria2", "VLESS", "Trojan", "Shadowsocks", "VLESS", "TUIC", "Trojan", "VMess", "Hysteria2", "AnyTLS")
    private val nodes = names.mapIndexed { i, name -> ProxyNode("n$i", name, "", "a", protocols[i], delays[i]) } +
        listOf("🇺🇸 西雅图 01", "🇯🇵 东京 备用").mapIndexed { i, name -> ProxyNode("m$i", name, "", "b", "Trojan", null) }
    private val now = System.currentTimeMillis()
    private const val DAY = 86_400_000L
    private const val GB = 1L shl 30
    private val subs = listOf(
        Subscription("a", "云帆网络", 42, SubscriptionQuota(128 * GB, 300 * GB, now + 18 * DAY), now - 26 * 60_000, true),
        Subscription("b", "Nimbus Pro", 18, SubscriptionQuota(91 * GB, 100 * GB, now + 3 * DAY), now - 5 * 3_600_000, true),
        Subscription("c", "家里的服务器", 2, null, now - 9 * DAY, false),
        Subscription("d", "备用机场", 26, SubscriptionQuota(12 * GB, 50 * GB, now - 2 * DAY), now - 30 * DAY, true),
    )
    private val snapshots = nodes.take(10).mapIndexed { i, n ->
        NodeHealthSnapshot(n.name, n.protocol, if (i == 7) null else n.latencyMs, 3, if (i == 7) 0 else 3, 4 + i)
    }
    private val health = SubscriptionHealthState("a", nodes = snapshots, checkedAtMillis = now - 60_000)
    private val exit = RouteTarget(RouteKind.FIXED, names[0], "a", "n0")
    private val direct = RouteTarget(RouteKind.DIRECT, "直连")
    private val block = RouteTarget(RouteKind.BLOCK, "阻止联网")
    private val groups = listOf(CustomProxyGroup("g1", "流媒体", members = listOf(NodeRef("a", "n1"), NodeRef("a", "n2"))))

    /** Real icons of whatever the image carries. */
    private val apps: List<InstalledApp> by lazy {
        val pm = context().packageManager
        pm.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0)
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }.distinctBy { it.first }
            .filter { "weave" !in it.first }.map { InstalledApp(it.first, it.second, it.second.take(1), 0xFF4C6A61) }
    }
    private val routes: List<AppRoute> by lazy {
        apps.take(11).mapIndexed { i, app ->
            AppRoute(app.packageName, app.label, app.monogram, when (i) { in 0..4 -> exit; in 5..8 -> direct; else -> block }, 0xFF4C6A61)
        }
    }

    private fun dashboard(state: ConnectionState): DashboardState {
        val on = state == ConnectionState.CONNECTED
        return DashboardState(
            connectionState = state, coreAvailable = true, defaultRouteTarget = exit, hasUsableSubscription = true,
            activeNode = if (on) nodes[0] else null,
            networkPathStatus = when (state) {
                ConnectionState.CONNECTED -> NetworkPathStatus.VERIFIED
                ConnectionState.CONNECTING -> NetworkPathStatus.STARTING
                else -> NetworkPathStatus.INACTIVE
            },
            downloadBytesPerSecond = if (on) 2_480_000L else 0L,
            uploadBytesPerSecond = if (on) 186_000L else 0L,
            sessionTraffic = if (on) SessionTraffic(84L shl 20, 1_260L shl 20) else null,
            connectedSince = if (on) now - 5_025_000 else 0L,
        )
    }
    private val history = List(48) { i ->
        (900_000 + 800_000 * kotlin.math.sin(i / 4.0) + 600_000 * kotlin.math.sin(i / 1.7)).toLong().coerceAtLeast(20_000L)
    }

    /** The same layers the app shell puts around a tab. */
    @Composable private fun Shell(page: Destination, content: @Composable (PaddingValues) -> Unit) {
        Box(Modifier.fillMaxSize()) {
            MonetAtmosphere(Modifier.fillMaxSize())
            androidx.compose.material3.Scaffold(
                containerColor = androidx.compose.ui.graphics.Color.Transparent,
                contentColor = MaterialTheme.colorScheme.onBackground,
                contentWindowInsets = WindowInsets(0),
                bottomBar = {
                    WeaveNavigationDock(Destination.entries.toList(), page, page.ordinal, { page.ordinal.toFloat() }, {}, {}, {})
                },
            ) { padding ->
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
                    content(padding)
                }
            }
        }
    }

    @Composable private fun Home(state: DashboardState, check: LinkCheck? = null) = Shell(Destination.HOME) {
        HomeScreen(onScrolling = {}, state = state,
            trafficHistory = if (state.connectionState == ConnectionState.CONNECTED) history else emptyList(),
            onConnect = {}, onModeSelected = {}, onDefaultRouteClick = {}, onMoreClick = {}, onIpQuality = {}, contentPadding = it,
            nodes = nodes, linkCheck = check)
    }

    @Composable private fun Routes(rows: List<AppRoute>, mode: RoutingMode = RoutingMode.RULE) = Shell(Destination.ROUTES) {
        RoutesScreen({}, rows, {}, {}, {}, it, routingMode = mode, defaultTarget = exit, defaultExitNodes = nodes,
            onDefaultTarget = {}, onOpenPlans = {})
    }

    @Composable private fun Subs(rows: List<Subscription>) = Shell(Destination.SUBSCRIPTIONS) {
        SubscriptionsScreen(rows, emptyList(), {}, {}, {}, SubscriptionRefreshState(), {}, {}, it,
            onRefreshSubscription = {}, onTools = {}, onCreateManual = {}, onRefreshMatching = {})
    }

    @Composable private fun Settings() = Shell(Destination.SETTINGS) {
        SettingsScreen(NetworkPreferences(domesticDirect = true, reconnectAfterBoot = true, subscriptionAutoUpdateHours = 12, lanSharing = true),
            WeaveLanguage.SIMPLIFIED_CHINESE, DnsProbeState(), it,
            onOpenVpnSettings = {}, onAutomaticStrategySelected = {}, onStrategyScopeSelected = {},
            onDnsTransportSelected = {}, onDnsProfileSelected = {}, onDnsRoutingModeSelected = {},
            onCustomDnsEndpointSaved = { _, done -> done(null) }, onProbeDnsProviders = {}, onIpv6ModeSelected = {},
            onBlockUdpStunChanged = {}, onDomesticDirectChanged = {}, onPaletteSelected = {},
            onLanguageSelected = {}, onShowVpnDisclosure = {}, onOpenPrivacyObservatory = {},
            onOpenRecoveryCenter = {}, onOpenPolicyPacks = {}, onOpenLocalRouteRules = {},
            quotaSources = { subs }, languageFollowsSystem = true,
            diagnosticsGlance = { DiagnosticsGlance(true, 23, true, 48, "4/5") }, onCheckPath = {
                val ok = DiagnosisStep(DiagnosisStep.State.OK, 48)
                ConnectionDiagnosis(true, ok, "Match", listOf(names[0]), ConnectionDiagnosis.Exit.PROXY, ok, DiagnosisStep(DiagnosisStep.State.OK, 126), false)
            }, ruleCounts = { RuleCounts(6, 2, 1, 1) })
    }

    private fun ComposeContentTestRule.waitTag(tag: String) =
        waitUntil(15_000) { onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
    private fun ComposeContentTestRule.waitText(text: String) =
        waitUntil(15_000) { onAllNodesWithText(text, substring = true).fetchSemanticsNodes().isNotEmpty() }
    private fun ComposeContentTestRule.tap(tag: String) {
        waitTag(tag)
        runCatching { onNodeWithTag(tag).performScrollTo() }
        onNodeWithTag(tag).performClick()
        waitForIdle()
    }
    private fun ComposeContentTestRule.tapText(text: String) {
        waitText(text)
        val node = onAllNodesWithText(text, substring = true).onFirst()
        runCatching { node.performScrollTo() }
        node.performClick()
        waitForIdle()
    }
    private fun ComposeContentTestRule.swipeUpOnce() {
        onAllNodes(isRoot()).onLast().performTouchInput { swipeUp(startY = height * 0.75f, endY = height * 0.25f, durationMillis = 400) }
        waitForIdle()
    }
    private fun settingsTab(key: String, scroll: Boolean = false): ComposeContentTestRule.() -> Unit = {
        tap("settings-jump-$key"); if (scroll) swipeUpOnce()
    }

    private class Lines : MeasureSource {
        private var seen = 0
        override suspend fun load(lines: List<MeasureLine>) = Unit
        override suspend fun latency(line: MeasureLine, target: DiagnosisTarget, samples: Int): LatencyReport {
            val base = when (seen++) { 0 -> 126L; 1 -> 34L; else -> 212L }
            return LatencyReport(listOf(line.node), List(samples) { LatencySample(60, base + it * 7 % 23, null) })
        }
        override suspend fun speed(line: MeasureLine, url: String, upload: Boolean, bytes: Long) =
            SpeedReport(listOf(names[0], "自动选择"), if (upload) 36.2 else 184.6, bytes, 4_800)
        override suspend fun entry(line: MeasureLine, service: String): Long? = 120L
        override suspend fun udp(line: MeasureLine, stun: List<String>, quic: String) = UdpReport(listOf(names[0]), true,
            DiagnosisStep(DiagnosisStep.State.OK, 52), DiagnosisStep(DiagnosisStep.State.OK, 88), "203.0.113.24:40112", UdpReport.Nat.PORT)
        override suspend fun tls(line: MeasureLine, target: DiagnosisTarget) = TlsReport(listOf(names[0]), "TLS 1.3", "TLS_AES_128_GCM_SHA256", "h2", 96,
            emptyList(), "ISRG Root X1", listOf(
                CertificateInfo("www.example.com", "R11", now - 30 * DAY, now + 60 * DAY, listOf("www.example.com"), 3, "ECDSA P-256", "SHA256-RSA", "ab".repeat(32)),
                CertificateInfo("R11", "ISRG Root X1", now - 300 * DAY, now + 700 * DAY, emptyList(), 3, "RSA 2048", "SHA256-RSA", "cd".repeat(32))))
        override suspend fun trace(node: MeasureLine?, host: String) = TraceReport("203.0.113.9", true, listOf(
            TraceHop(1, "192.168.1.1", listOf(2.1, 2.4), 3), TraceHop(2, "100.64.0.1", listOf(8.2, 9.0, 8.8), 3), TraceHop(3, "", emptyList(), 3),
            TraceHop(4, "202.97.12.33", listOf(31.0, 29.8, 33.1), 3), TraceHop(5, "203.0.113.9", listOf(48.0, 47.2, 49.9), 3)))
        override suspend fun mtu(node: MeasureLine?, host: String) = MtuReport("203.0.113.9", 1500, 1420, false)
    }
    @Composable private fun Measure() = MeasureScreen(Lines(), nodes, true, 1L) {}

    private class Records : NetworkRecordSource {
        private val hosts = listOf("www.google.com", "i.ytimg.com", "api.openai.com", "gateway.icloud.com", "mtalk.google.com", "cdn.jsdelivr.net", "ads.doubleclick.net")
        override suspend fun record() = NetworkRecord(true, List(26) { i ->
            val outcome = when { i % 9 == 4 -> RecordedRequest.Outcome.FAILED; i % 7 == 6 -> RecordedRequest.Outcome.REJECTED; else -> RecordedRequest.Outcome.CLOSED }
            RecordedRequest(100L - i, now - i * 23_000L, 420L + i * 37, 40L + i * 9, "tcp", hosts[i % 7], 443, 0, "", if (i % 3 == 0) "GeoSite · google" else "Match",
                if (i % 3 == 1) listOf("DIRECT") else listOf(names[0]), 1_800L * i, 42_000L * i, outcome,
                when (outcome) { RecordedRequest.Outcome.FAILED -> FailureReason.TIMEOUT; RecordedRequest.Outcome.REJECTED -> FailureReason.REJECTED; else -> null })
        }, List(14) { i ->
            RecordedQuery(200L - i, now - i * 31_000L, 12L + i * 5, hosts[i % 7], if (i % 2 == 0) "A" else "AAAA",
                if (i % 3 == 0) RecordedQuery.Source.CACHE else RecordedQuery.Source.UPSTREAM, "dns.alidns.com:853", "DoT", listOf("203.0.113.$i"),
                if (i % 5 == 3) RecordedQuery.Outcome.EMPTY else RecordedQuery.Outcome.ANSWERED, null)
        })
        override suspend fun start() = true
        override suspend fun stop() = true
        override suspend fun rules() = RuleUsage(42, 6,
            listOf("Match" to 1203L, "GeoSite · google" to 684L, "GeoIP · cn" to 402L, "DomainSuffix · openai.com" to 97L, "GeoSite · ads" to 31L, "Domain · icloud.com" to 8L)
                .mapIndexed { i, (label, hits) -> RuleUse(i, label, if (i == 2) "DIRECT" else if (i == 4) "REJECT" else names[0], hits, now - i * 60_000, true) },
            List(4) { RuleUse(10 + it, "DomainSuffix · unused$it.example.com", "DIRECT", 0, 0, true) })
        override suspend fun diagnose(target: DiagnosisTarget, app: InstalledApp?): ConnectionDiagnosis {
            val ok = DiagnosisStep(DiagnosisStep.State.OK, 48)
            return ConnectionDiagnosis(true, ok, "Match", listOf(names[0]), ConnectionDiagnosis.Exit.PROXY, ok,
                DiagnosisStep(DiagnosisStep.State.FAILED, 6_000, FailureReason.TIMEOUT), false)
        }
    }
    @Composable private fun RecordsPage(diagnose: Boolean = false) =
        NetworkRecordsScreen(Records(), apps, diagnose, true, 1L, onDismiss = {})

    private fun connections(): CoreConnectionsSnapshot {
        val pm = context().packageManager
        val uids = apps.map { pm.getApplicationInfo(it.packageName, 0).uid }.distinct()
        val hosts = listOf("i.ytimg.com:443", "www.google.com:443", "api.openai.com:443", "mtalk.google.com:5228", "gateway.icloud.com:443", "cdn.jsdelivr.net:443")
        return CoreConnectionsSnapshot(List(12) { i ->
            val line = if (i % 4 == 1) "DIRECT" else names[0]
            CoreConnection("c$i", uids[i % 5], "", if (i % 4 == 3) "udp" else "tcp", hosts[i % 6], if (i % 3 == 0) "GeoSite · google" else "Match", listOf(line),
                12_000L * (i + 1), 2_600_000L / (i + 1), java.time.Instant.ofEpochMilli(now - i * 4_000L).toString(), true, line, bytesPerSecond = 240_000L / (i + 1))
        }, 48L shl 20, 920L shl 20)
    }

    private class Controls : AppControlSource {
        override fun usageAccess() = true
        override suspend fun book() = AppControlBook(listOf(
            AppControl(apps[0].packageName, background = true, metered = true, limitBytes = 2 * GB),
            AppControl(apps[1].packageName, offScreen = true, limitBytes = 500L shl 20, period = LimitPeriod.DAY),
            AppControl(apps[2].packageName, metered = true)), true)
        override suspend fun put(control: AppControl) = Unit
        override suspend fun remove(packageName: String) = Unit
        override suspend fun reset() = Unit
        override suspend fun setNodeAlerts(on: Boolean) = Unit
        override suspend fun live(changed: Boolean): LiveControls? = LiveControls(mapOf(apps[0].packageName to LiveControl(GB + (GB shr 2), false, 0),
            apps[1].packageName to LiveControl(500L shl 20, true, 12)), 0, true)
        override suspend fun mates(packageName: String): UidMates? = emptyList()
    }
    @Composable private fun Control() = AppControlScreen(Controls(), apps, InstalledAppsStatus.READY, true) {}

    private class Reports : NodeReportSource {
        override suspend fun report(days: Int, nodes: List<ProxyNode>): NodeReport? = NodeReport(days, days, days, nodes.take(7).mapIndexed { i, node ->
            val cells = List<Double?>(days) { d -> when { i == 5 && d < 3 -> null; i == 3 && d % 3 == 1 -> 0.6; i == 6 && d % 2 == 0 -> 0.2; else -> 1.0 } }
            NodeReport.Row(node, 6, 60L - i * 6, 60L, 48 + i * 40, 6 + i * 3, days, if (i > 4) 2 else 0, 0.95, 60 + i * 30, cells)
        })
        override suspend fun keepMonth() = Unit
        override suspend fun alerts() = true
        override suspend fun setAlerts(on: Boolean) = Unit
    }

    @Composable private fun Privacy() {
        val fine = io.weave.client.core.ipquality.IpQualityState.VERIFIED
        NetworkPrivacyCenterDialog(
            report = PrivacyObservationReport(now, listOf(
                PrivacyObservation("tunnel", "隧道", ObservatoryState.VERIFIED, "本地运行状态确认 TUN 已建立"),
                PrivacyObservation("dns-leak-guard", "DNS 防泄漏", ObservatoryState.CONFIGURED, "应用自发的 53、853 和已知公共 DoH 已拦截"),
                PrivacyObservation("webrtc", "WebRTC", ObservatoryState.ATTENTION, "STUN 未阻止"),
            )),
            ipQualityState = IpQualityProbeState(report = io.weave.client.core.ipquality.IpQualityReport(now, "203.0.113.24", null,
                io.weave.client.core.ipquality.IpQualityMetadata("203.0.113.24", "Japan", "Tokyo", "Tokyo", "AS2516", "KDDI CORPORATION", "KDDI", false, true, false, true, false, "NRT", "JP"),
                listOf(io.weave.client.core.ipquality.IpQualityLatency("Cloudflare", 48, fine, "", 5, 5, 62, 6),
                    io.weave.client.core.ipquality.IpQualityLatency("Google", 55, fine, "", 5, 5, 71, 8)),
                emptyList(), 14, 14, 3_200)),
            endpointState = CommonEndpointProbeState(report = CommonEndpointReport(now, CommonEndpointProbe.COMMON_ENDPOINTS.mapIndexed { i, e ->
                if (i == 6) CommonEndpointResult(e, CommonEndpointState.ATTENTION, null, null, "连接超时", EndpointFailure.TIMEOUT)
                else CommonEndpointResult(e, CommonEndpointState.VERIFIED, 80 + i * 47, 200, "", region = if (i in 4..5) "JP" else null)
            }, 4_100)),
            browserResult = BrowserPrivacyResult("Mozilla/5.0 (Linux; Android 16; Pixel 8)", "Linux armv81", "zh-CN", "Asia/Tokyo", "412 × 915", "8 cores", "Android 16", "", "a1b2c3", "Mali-G715", true,
                listOf(BrowserIceCandidate("srflx", "udp", "203.0.113.24")), null, true),
            browserProbeRequest = null, browserError = null, onRunFullCheck = {}, onRunBrowserCheck = {},
            canCreateBrowserProbe = { false }, browserCheckEnabled = true, onBrowserResult = {}, onBrowserError = {}, onOpenVpnSettings = {},
            downloadState = DownloadProbeState(), onDownloadProbe = {}, onDismiss = {}, systemAlwaysOn = true, onRunDnsCheck = {},
            leaks = LeakProbeState(report = LeakReport(now, listOf(LeakResult(LeakFinding.TUNNEL_ALL), LeakResult(LeakFinding.ADDRESS_HIDDEN, "203.0.113.24"), LeakResult(LeakFinding.DNS_CAPTURED),
                LeakResult(LeakFinding.RESOLVER_BLIND), LeakResult(LeakFinding.DOT_BLOCKED), LeakResult(LeakFinding.STUN_OTHER, "203.0.113.80"), LeakResult(LeakFinding.CERTIFICATES_CLEAN)))),
            onRunLeakCheck = {}, onRunExitCheck = {}, onRunSitesCheck = {}, blockUdpStunEnabled = false, onEnableBlockUdpStun = {},
        )
    }
    private fun privacyTab(tab: String): ComposeContentTestRule.() -> Unit = {
        onNodeWithTag("diagnostic-tabs").performScrollToNode(hasTestTag("diagnostic-$tab"))
        onNodeWithTag("diagnostic-$tab").performClick()
    }

    private val rules = listOf(LocalRouteRule("1", LocalRuleType.DOMAIN_SUFFIX, "openai.com", LocalRuleAction.DEFAULT),
        LocalRouteRule("2", LocalRuleType.DOMAIN_SUFFIX, "bilibili.com", LocalRuleAction.DIRECT),
        LocalRouteRule("3", LocalRuleType.DOMAIN_KEYWORD, "adservice", LocalRuleAction.REJECT),
        LocalRouteRule("4", LocalRuleType.IP_CIDR, "10.0.0.0/8", LocalRuleAction.DIRECT, enabled = false),
        LocalRouteRule("5", LocalRuleType.DOMAIN, "www.icloud.com", LocalRuleAction.DIRECT))

    @Composable private fun Picker() = ExitPickerPage(pickerKey = "k", favorites = setOf("a/n1", "n1"), onFavorite = {}, onSubscriptionSelected = {},
        title = "默认出口", selectedTarget = exit, subscriptions = subs, nodes = nodes, health = health, vpnConnected = true, onCheckHealth = {},
        allowBlock = true, onDismiss = {}, onSelect = {}, customGroups = groups)
    @Composable private fun SubDetail() = SubscriptionManagerDialog(subs[0], nodes.take(10),
        SubscriptionEditorState("a", editor = EditableSubscription("a", subs[0].name, SubscriptionSourceKind.REMOTE, "https://example.com/sub")), health, true,
        {}, {}, {}, { _, _ -> }, { _, _ -> }, 5, true, {})

    val all: List<Shot> = listOf(
        Shot("01-home-off") { Home(dashboard(ConnectionState.DISCONNECTED)) },
        Shot("02-home-connecting") { Home(dashboard(ConnectionState.CONNECTING)) },
        Shot("03-home-on") { Home(dashboard(ConnectionState.CONNECTED)) },
        Shot("04-home-dead") { Home(dashboard(ConnectionState.CONNECTED), LinkCheck(false)) },
        Shot("05-home-error") { Home(dashboard(ConnectionState.ERROR).copy(connectionFailure = "配置不可用：节点参数缺失")) },
        Shot("06-home-new") { Home(DashboardState(coreAvailable = true, hasUsableSubscription = false)) },
        Shot("10-routes") { Routes(routes) },
        Shot("11-routes-empty") { Routes(emptyList()) },
        Shot("12-routes-global") { Routes(routes, RoutingMode.GLOBAL) },
        Shot("13-routes-scrolled", { swipeUpOnce() }) { Routes(routes) },
        Shot("20-subs") { Subs(subs) },
        Shot("21-subs-empty") { Subs(emptyList()) },
        Shot("22-subs-scrolled", { swipeUpOnce() }) { Subs(subs) },
        Shot("23-sub-detail") { SubDetail() },
        Shot("24-sub-detail-scrolled", { swipeUpOnce() }) { SubDetail() },
        Shot("25-node-detail") {
            NodeDetailPage(node = nodes[0], title = "东京 03", owner = null, health = snapshots[0], checks = health, canProbe = true,
                onProbe = {}, onHistory = {}, onCopy = {}, onEdit = null, close = {})
        },
        Shot("26-exit-picker") { Picker() },
        Shot("27-exit-picker-scrolled", { swipeUpOnce() }) { Picker() },
        Shot("28-import") { ImportSubscriptionDialog(SubscriptionImportState(), {}, { _, _ -> }, { _, _ -> }, { _, _ -> }, { _, _ -> }) },
        Shot("30-set-connection") { Settings() },
        Shot("31-set-routing", settingsTab("routing")) { Settings() },
        Shot("32-set-protection", settingsTab("protection")) { Settings() },
        Shot("33-set-diagnostics", settingsTab("diagnostics")) { Settings() },
        Shot("34-set-diagnostics-2", settingsTab("diagnostics", true)) { Settings() },
        Shot("35-set-appearance", { tap("settings-jump-appearance"); mainClock.advanceTimeBy(1500); waitForIdle(); Thread.sleep(5000) }) { Settings() },
        Shot("36-set-data", settingsTab("data")) { Settings() },
        Shot("37-set-help", settingsTab("help")) { Settings() },
        Shot("38-set-connection-2", { swipeUpOnce() }) { Settings() },
        Shot("39-set-path", { tap("settings-jump-diagnostics"); tap("path-node") }) { Settings() },
        Shot("40-connections", { waitText("google") }) { ConnectionsScreen({}, { connections() }, { true }, { true }) },
        Shot("41-records", { waitTag("record-chart") }) { RecordsPage() },
        Shot("42-records-detail", { tapText("api.openai.com") }) { RecordsPage() },
        Shot("43-records-dns", { tap("record-tab-dns") }) { RecordsPage() },
        Shot("44-records-rules", { tap("record-tab-rules"); tap("rules-used") }) { RecordsPage() },
        Shot("45-diagnosis", { onNodeWithTag("diagnosis-input").performTextInput("www.google.com"); tap("diagnosis-run") }) { RecordsPage(true) },
        Shot("50-measure") { Measure() },
        Shot("51-measure-compare", { tap("measure-compare"); tap("measure-run") }) { Measure() },
        Shot("52-measure-speed", { tap("measure-speed"); tap("measure-run") }) { Measure() },
        Shot("53-measure-tls", { tap("measure-tls"); onNodeWithTag("measure-target").performTextReplacement("www.example.com"); tap("measure-run") }) { Measure() },
        Shot("54-measure-path", { tap("measure-path"); onNodeWithTag("measure-target").performTextReplacement("www.example.com"); tap("measure-run") }) { Measure() },
        Shot("55-measure-udp", { tap("measure-udp"); tap("measure-run") }) { Measure() },
        Shot("56-measure-entries", { tap("measure-entries") }) { Measure() },
        Shot("60-privacy") { Privacy() },
        Shot("61-privacy-exit", privacyTab("EXIT")) { Privacy() },
        Shot("62-privacy-sites", privacyTab("SITES")) { Privacy() },
        Shot("63-privacy-browser", privacyTab("BROWSER")) { Privacy() },
        Shot("64-privacy-dns", privacyTab("DNS")) { Privacy() },
        Shot("65-privacy-local", privacyTab("LOCAL")) { Privacy() },
        Shot("70-app-control", { waitTag("control-add") }) { Control() },
        Shot("71-app-control-edit", { tap("control-" + apps[0].packageName) }) { Control() },
        Shot("72-node-report", { waitTag("report-node-n0") }) { NodeReportScreen(Reports(), nodes) {} },
        Shot("73-logs", { waitText("mihomo") }) {
            LogsScreen(onDismiss = {}, connected = true) { _, emit ->
                listOf("info" to "Start initial configuration in progress", "warning" to "[TCP] dial 香港 07 failed: i/o timeout",
                    "info" to "[TCP] 127.0.0.1 --> www.google.com:443 match GeoSite(google) using 东京 03",
                    "error" to "[DNS] resolve ads.example.com: no such host", "info" to "mihomo ready")
                    .forEach { (level, message) -> emit(CoreLogLine(level, message, java.time.LocalTime.of(9, 41, 3))) }
                kotlinx.coroutines.awaitCancellation()
            }
        },
        Shot("74-share") { WeaveShareScreen(true, "weave" to "secret", {}, {}, onDismiss = {}) },
        Shot("75-dns") { DnsSettingsDialog(NetworkPreferences(), DnsProbeState(), {}, {}, {}, { _, done -> done(null) }, {}, {}) },
        Shot("76-local-rules") { LocalRouteRulesDialog(LocalRouteRuleState(rules), { _, _, _, done -> done(true) }, { _, _ -> }, {}, {}) },
        Shot("77-lens", { onNodeWithTag("route-lens-domain").performTextReplacement("api.openai.com"); tap("route-lens-run") }) {
            RouteLensDialog(routes, RoutingMode.RULE, exit, NetworkPreferences(), rules, {})
        },
        Shot("78-backup") { BackupScreen(BackupState(), { _, _ -> }, { _, _ -> }, {}, onDismiss = {}) },
        Shot("79-priority") { RoutePriorityScreen("配置覆写", {}, {}) },
        Shot("80-security") { SecurityFlowPage({}, {}) },
        Shot("81-guide") { UsageGuideDialog({}, {}, {}, {}, {}, {}, {}) },
        Shot("82-quickstart") {
            QuickStartDialog(step = QuickStartStep.IMPORT, hasNodes = false, hasProxyTarget = false, connected = false, connecting = false,
                reducedMotion = true, connectionError = false, onReducedMotionChange = {}, onPrimaryAction = {}, onNext = {}, onBack = {}, onDismiss = {})
        },
        Shot("83-app-picker") { AppPickerDialog(apps, {}, {}, onBatch = {}) },
        Shot("84-connection-actions") { ConnectionActionsDialog(ConnectionState.CONNECTED, {}, {}, {}) },
        Shot("85-recovery") { RecoveryCenterDialog(RecoveryCenterState.Unavailable, {}, {}, {}) },
        Shot("86-profiles") { NetworkProfilesScreen(NetworkPreferences()) {} },
    )
}
