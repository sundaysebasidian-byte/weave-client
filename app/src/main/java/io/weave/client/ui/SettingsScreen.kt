package io.weave.client.ui

import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.testTag
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.Layout
import androidx.compose.animation.animateColorAsState
import android.view.WindowManager.LayoutParams
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import io.weave.client.R

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.horizontalScroll
import androidx.compose.animation.animateContentSize
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.gestures.stopScroll
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.unit.Dp
import androidx.compose.runtime.snapshotFlow
import kotlin.math.roundToInt
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.runtime.derivedStateOf
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.TravelExplore
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.FilterNone
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.weave.client.BuildConfig
import io.weave.client.domain.AutomaticStrategy
import io.weave.client.domain.BootstrapDns
import io.weave.client.domain.DistributionProfile
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsRoutingMode
import io.weave.client.domain.DnsTransport
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.StrategyScope
import io.weave.client.domain.ProxyNode
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.domain.WeavePalette
import io.weave.client.domain.WeaveLanguage
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.BackHandler
import androidx.compose.ui.platform.LocalDensity

@Composable
internal fun SettingsScreen(
    preferences: NetworkPreferences,
    language: WeaveLanguage,
    dnsProbeState: DnsProbeState,
    contentPadding: PaddingValues,
    onOpenVpnSettings: () -> Unit,
    onAutomaticStrategySelected: (AutomaticStrategy) -> Unit,
    onStrategyScopeSelected: (StrategyScope) -> Unit,
    onDnsTransportSelected: (DnsTransport) -> Unit,
    onDnsProfileSelected: (DnsProfile) -> Unit,
    onDnsRoutingModeSelected: (DnsRoutingMode) -> Unit,
    onCustomDnsEndpointSaved: (String, (String?) -> Unit) -> Unit,
    onProbeDnsProviders: () -> Unit,
    onIpv6ModeSelected: (Ipv6Mode) -> Unit,
    onBlockUdpStunChanged: (Boolean) -> Unit,
    onDomesticDirectChanged: (Boolean) -> Unit,
    onPaletteSelected: (WeavePalette) -> Unit,
    onLanguageSelected: (WeaveLanguage?) -> Unit,
    onShowVpnDisclosure: () -> Unit,
    onOpenPrivacyObservatory: () -> Unit,
    onOpenRecoveryCenter: () -> Unit,
    onOpenPolicyPacks: () -> Unit,
    onOpenLocalRouteRules: () -> Unit,
    languageFollowsSystem: Boolean = false,
    lanCredentials: Pair<String, String>? = null,
    lanNodes: List<io.weave.client.domain.ProxyNode> = emptyList(),
    lanGroups: List<CustomProxyGroup> = emptyList(),
    onSubscriptionAutoUpdateChanged: (hours: Int, unmeteredOnly: Boolean) -> Unit = { _, _ -> },
    onBypassDirectAppsChanged: (Boolean) -> Unit = {},
    onBootstrapDnsSelected: (BootstrapDns) -> Unit = {},
    onSystemHttpProxyChanged: (Boolean) -> Unit = {},
    onLanSharingChanged: (Boolean) -> Unit = {},
    onRevealLanCredentials: () -> Unit = {},
    onHideLanCredentials: () -> Unit = {},
    onReconnectAfterBootChanged: (Boolean) -> Unit = {},
    onOpenConnections: () -> Unit = {},
    onOpenRecords: (diagnose: Boolean) -> Unit = {},
    onOpenMeasure: () -> Unit = {},
    onOpenControl: (ControlTool) -> Unit = {},
    onOpenRoutingTool: (RoutingTool) -> Unit = {},
    onOpenLogs: () -> Unit = {},
    onOpenRuleSets: () -> Unit = {},
    onOpenCustomGroups: () -> Unit = {},
    onFakeIpChanged: (Boolean) -> Unit = {},
    onOpenBackup: () -> Unit = {},
    onOpenLanTransfer: () -> Unit = {},
    notificationsEnabled: Boolean = true,
    onRequestNotifications: () -> Unit = {},
    onCancelDnsProbe: () -> Unit = {},
    onOpenQuickStart: () -> Unit = {},
    quickStartReducedMotion: Boolean = false,
    onQuickStartMotionChanged: (Boolean) -> Unit = {},
    onOpenAppUpdates: () -> Unit = {},
    onOpenRoutingPresets: () -> Unit = {},
    onGuideConnect: () -> Unit = {},
    onGuideRoutes: () -> Unit = {},
    reselectRevision: Int = 0,
    dnsProbeStateProvider: (@Composable () -> DnsProbeState)? = null,
    lanCredentialsProvider: (@Composable () -> Pair<String, String>?)? = null,
    lanNodesProvider: (@Composable () -> List<ProxyNode>)? = null,
    lanGroupsProvider: (@Composable () -> List<CustomProxyGroup>)? = null,
    quotaSources: @Composable () -> List<io.weave.client.domain.Subscription> = { emptyList() },
    refreshQuota: suspend (String) -> Unit = {},
    /** The argument is whether the diagnostics page is in view, so nothing is read behind the others. */
    diagnosticsGlance: @Composable (Boolean) -> DiagnosticsGlance = { DiagnosticsGlance() },
    onConnect: (() -> Unit)? = null,
    onCheckPath: (suspend () -> io.weave.client.core.diagnostics.ConnectionDiagnosis)? = null,
    ruleCounts: @Composable () -> RuleCounts = { RuleCounts() },
) {
    var diagnosticsInView by remember { mutableStateOf(false) }
    val glance = diagnosticsGlance(diagnosticsInView)
    val counts = ruleCounts()

    var quotaBoard by rememberSaveable { mutableStateOf(false) }
    var showLookExchange by rememberSaveable { mutableStateOf(false) }
    var showTaskerStatus by rememberSaveable { mutableStateOf(false) }
    var showLanguage by rememberSaveable { mutableStateOf(false) }
    val packagedLanguages = LocalPackagedLanguagePicker.current
    val copy = rememberAppOwnedCopy(language)
    val routingPresetLabel = rememberLaneACopy()("路由方案")
    var showAutomaticStrategy by rememberSaveable { mutableStateOf(false) }
    var showStrategyScope by rememberSaveable { mutableStateOf(false) }
    var showDnsSettings by rememberSaveable { mutableStateOf(false) }
    var showIpv6Mode by rememberSaveable { mutableStateOf(false) }
    var showSecurityDetails by rememberSaveable { mutableStateOf(false) }
    var showOpenSourceDetails by rememberSaveable { mutableStateOf(false) }
    var showGuide by rememberSaveable { mutableStateOf(false) }
    var showRoutingDetails by rememberSaveable { mutableStateOf(false) }
    var showAutoUpdate by rememberSaveable { mutableStateOf(false) }
    var showBootstrapDns by rememberSaveable { mutableStateOf(false) }
    var showLanProxy by rememberSaveable { mutableStateOf(false) }
    var showAlwaysOn by rememberSaveable { mutableStateOf(false) }
    val mainListState = rememberSmoothLazyListState()
    var query by rememberSaveable { mutableStateOf("") }
    val uriHandler = LocalUriHandler.current
    val linkNotice = LocalDialogNotice.current
    val focusManager = LocalFocusManager.current
    val systemDark = isSystemInDarkTheme()
    val lookExchangeLabel = stringResource(R.string.look_exchange)
    val catConnectionSummary = stringResource(R.string.settings_cat_connection)
    val catRoutingSummary = stringResource(R.string.settings_cat_routing)
    val catDiagnosticsSummary = stringResource(R.string.settings_cat_diagnostics)
    val taskerStatusLabel = "Tasker"
    val lockLabel = stringResource(R.string.auto_lock)
    val shortcutLabel = stringResource(R.string.auto_shortcuts)
    var showShortcuts by rememberSaveable { mutableStateOf(false) }
    var showLock by rememberSaveable { mutableStateOf(false) }
    val usageGuideLabel = stringResource(R.string.usage_guide)
    val helpLabel = stringResource(R.string.settings_help_category)
    val updateHomeLabel = stringResource(R.string.settings_update_home)
    val cannotOpenUpdateHome = stringResource(R.string.settings_update_home_unavailable)
    val cannotOpenLink = stringResource(R.string.about_github_unavailable)
    val packagedActive = packagedLanguages?.active
    // Each group is remembered on just the values it shows, so flipping one switch rebuilds and
    // recomposes that group alone instead of every row and tile on the page.
    val appearanceSection = remember(
        preferences.weavePalette, language, languageFollowsSystem, packagedActive, copy, lookExchangeLabel, shortcutLabel, onPaletteSelected, systemDark,
    ) {
        SettingsSection(
            key = "appearance",
            title = "外观与语言",
            icon = SettingsCategoryIcons.appearance,
            entries = listOfNotNull(
                ThemeEntry(
                    title = "外观",
                    subtitle = copy(preferences.weavePalette.resolve(systemDark).label),
                ),
                LinkEntry(WeaveIcons.Swatches, lookExchangeLabel, null, keywords = listOf("theme", "palette", "share")) { showLookExchange = true },
                LinkEntry(
                    Icons.Rounded.Language,
                    "语言",
                    when (packagedActive) {
                        null -> if (languageFollowsSystem) "${copy("跟随系统")} · ${language.nativeLabel}" else language.nativeLabel
                        else -> if (packagedActive.followsSystem) "${copy("跟随系统")} · ${packagedActive.nativeLabel}" else packagedActive.nativeLabel
                    },
                    translateSubtitle = false,
                    keywords = listOf("locale", "language"),
                ) { showLanguage = true },
                LinkEntry(WeaveIcons.Bolt, shortcutLabel, null, keywords = listOf("shortcut")) { showShortcuts = true },
                // Keep the default appearance reachable after choosing a neutral palette. It is
                // intentionally absent from the gallery so the visual choice stays focused.
                if (preferences.weavePalette.resolve(systemDark) in neutralPalettes &&
                    preferences.weavePalette != WeavePalette.MINIMAL_SYSTEM
                ) {
                    ToggleEntry(
                        WeaveIcons.Sparkle, WeavePalette.MINIMAL_SYSTEM.label, null,
                        checked = false,
                        onCheckedChange = { onPaletteSelected(WeavePalette.MINIMAL_SYSTEM) },
                    )
                } else null,
            ),
        )
    }
    // The four settings people change most, first on the page, each showing its current value.
    val dnsSection = remember(preferences.dnsProfile, preferences.automaticStrategy, preferences.lanSharing, preferences.subscriptionAutoUpdateHours) {
        SettingsSection(
            key = "dns-connection",
            title = "DNS 与连接",
            matchGroupTitle = false,
            entries = listOf(
                LinkEntry(
                    WeaveIcons.Servers,
                    "DNS",
                    preferences.dnsProfile.label,
                    tile = SettingsIllustration.DNS,
                    keywords = listOf("DoH", "DoT", "DoQ", "Fake-IP", "Cloudflare", "AdGuard", "Quad9", "Google", "Ali", "Tencent", "resolver"),
                ) { showDnsSettings = true },
                LinkEntry(
                    Icons.Rounded.Speed,
                    "自动节点策略",
                    preferences.automaticStrategy.label,
                    tile = SettingsIllustration.STRATEGY,
                    keywords = listOf("url-test", "fallback", "load-balance", "auto", "latency"),
                ) {
                    showAutomaticStrategy = true
                },
                LinkEntry(
                    Icons.Rounded.Wifi,
                    "Weave Share",
                    if (preferences.lanSharing) "已开启" else "未开启",
                    tile = SettingsIllustration.SHARE,
                    keywords = listOf("LAN", "Wi-Fi", "hotspot", "SOCKS5", "HTTP", "share", "proxy"),
                ) { showLanProxy = true },
                LinkEntry(
                    Icons.Rounded.Sync,
                    "自动更新订阅",
                    when (preferences.subscriptionAutoUpdateHours) {
                        0 -> "未开启"
                        else -> "每 ${preferences.subscriptionAutoUpdateHours} 小时"
                    },
                    tile = SettingsIllustration.UPDATE,
                    keywords = listOf("subscription", "refresh", "schedule", "Wi-Fi"),
                ) { showAutoUpdate = true },
            ),
        )
    }
    val guardTitle = stringResource(R.string.guard_title)
    val guardBackground = stringResource(R.string.guard_bg)
    val guardBattery = stringResource(R.string.guard_battery)
    val guardVpn = stringResource(R.string.guard_always)
    val controlLabels = ControlTool.entries.map { it to stringResource(it.title) }
    val protectionSection = remember(
        controlLabels, onOpenControl,
        guardTitle, guardBackground, guardBattery, guardVpn, lockLabel,
        preferences.reconnectAfterBoot, preferences.blockUdpStun, onBlockUdpStunChanged,
    ) {
        SettingsSection(
            key = "protection",
            title = "安全保护",
            icon = SettingsCategoryIcons.protection,
            activeTitles = listOfNotNull(
                "重启解锁后尝试重连".takeIf { preferences.reconnectAfterBoot },
                "阻止 UDP STUN".takeIf { preferences.blockUdpStun },
            ),
            entries = listOf(
                LinkEntry(
                    WeaveIcons.Bolt,
                    guardTitle,
                    if (preferences.reconnectAfterBoot) "重启解锁后尝试重连" else null,
                    keywords = listOf(
                        "Always-on 与断网保护", guardBackground, guardBattery, guardVpn,
                        "Always-on", "kill-switch", "boot", "reconnect", "lockdown", "battery", "background",
                    ),
                ) { showAlwaysOn = true },
                LinkEntry(WeaveIcons.Lock, lockLabel, null, keywords = listOf("biometric")) { showLock = true },
                controlLabels.first { it.first == ControlTool.APPS }.let { (tool, label) ->
                    LinkEntry(tool.icon, label, null, keywords = tool.keywords) { onOpenControl(tool) }
                },
                // The caveat shows only while the switch is on, when it actually applies.
                ToggleEntry(
                    Icons.Rounded.Block,
                    "阻止 UDP STUN",
                    "降低 WebRTC 暴露风险；可能影响音视频通话",
                    preferences.blockUdpStun,
                    onBlockUdpStunChanged,
                    keywords = listOf("WebRTC", "STUN", "UDP", "leak", "3478"),
                ),
                LinkEntry(
                    WeaveIcons.Shield,
                    "安全与隐私",
                    null,
                    keywords = listOf("VPN 数据路径说明", "Keystore", "AES", "telemetry", "privacy", "security", "VPN", "disclosure"),
                ) { showSecurityDetails = true },
            ),
        )
    }
    val quotaTitle = stringResource(R.string.net_quotas)
    val quotaTerms = stringResource(R.string.net_quota_terms)
    val dataSection = remember(onOpenBackup, onOpenLanTransfer, quotaTitle, quotaTerms, taskerStatusLabel) {
        SettingsSection(
            key = "data",
            title = "数据管理",
            icon = SettingsCategoryIcons.data,
            entries = listOfNotNull(
                LinkEntry(WeaveIcons.Pie, quotaTitle, null, keywords = listOf("quota", quotaTerms)) { quotaBoard = true },
                LinkEntry(WeaveIcons.Archive, "备份与恢复", null, keywords = listOf("backup", "restore", "export", "import"), onClick = onOpenBackup),
                LinkEntry(Icons.Rounded.SyncAlt, "订阅互传", null, keywords = listOf("LAN", "transfer", "QR", "sync"), onClick = onOpenLanTransfer),
                LinkEntry(WeaveIcons.Plug, taskerStatusLabel, null, keywords = listOf("Tasker", "automation", "URI")) { showTaskerStatus = true },
            ),
        )
    }
    val routingTools = RoutingTool.entries.associateWith { stringResource(it.title) }
    // Less common settings live on their own category pages. Each tile states what is inside
    // and which of its switches are on, so nothing important is hidden behind the tile.
    val connectionSection = remember(
        preferences.ipv6Mode, preferences.strategyScope, preferences.bootstrapDns, preferences.bypassDirectApps,
        preferences.systemHttpProxy, catConnectionSummary, onBypassDirectAppsChanged, onSystemHttpProxyChanged, routingTools,
    ) {
        SettingsSection(
            key = "connection-advanced",
            title = "连接进阶",
            icon = SettingsCategoryIcons.connection,
            summary = catConnectionSummary,
            activeTitles = listOfNotNull(
                "直连应用绕过 VPN".takeIf { preferences.bypassDirectApps },
                "系统 HTTP 代理".takeIf { preferences.systemHttpProxy },
            ),
            entries = listOf(
                LinkEntry(Icons.Rounded.Language, "IPv4 / IPv6", preferences.ipv6Mode.label, keywords = listOf("IPv4", "IPv6", "dual-stack", "TUN")) { showIpv6Mode = true },
                LinkEntry(WeaveIcons.Filter, "策略组范围", preferences.strategyScope.label, keywords = listOf("strategy", "group", "scope", routingTools.getValue(RoutingTool.DUPLICATES)) + RoutingTool.DUPLICATES.keywords) { showStrategyScope = true },
                LinkEntry(WeaveIcons.Servers, "引导 DNS", preferences.bootstrapDns.label, keywords = listOf("bootstrap", "DNS", "DoH", "DoT")) {
                    showBootstrapDns = true
                },
                ToggleEntry(
                    WeaveIcons.Apps, "直连应用绕过 VPN", "选为直连的应用不进入隧道；Always-on 阻断时可能无法联网",
                    preferences.bypassDirectApps, onBypassDirectAppsChanged,
                    keywords = listOf("bypass", "split", "direct", "VPN"),
                ),
                // Port text mirrors MihomoConfigAssembler.MIXED_PORT.
                ToggleEntry(
                    Icons.Rounded.Language, "系统 HTTP 代理", "127.0.0.1:7890，本机其他应用也能访问",
                    preferences.systemHttpProxy, onSystemHttpProxyChanged,
                    keywords = listOf("HTTP", "proxy", "7890", "localhost", "127.0.0.1"),
                ),
            ),
        )
    }
    var showNetworkProfiles by rememberSaveable { mutableStateOf(false) }
    val sceneTitle = stringResource(R.string.network_profiles)
    val sceneTerms = stringResource(R.string.net_scene_terms)
    val routingSection = remember(counts, sceneTitle, sceneTerms, routingTools, onOpenRoutingTool,
        preferences.domesticDirect, routingPresetLabel, catRoutingSummary, onOpenRoutingPresets, onDomesticDirectChanged,
        onOpenLocalRouteRules, onOpenRuleSets, onOpenCustomGroups, onOpenPolicyPacks,
    ) {
        SettingsSection(
            key = "routing",
            title = "路由与规则",
            icon = SettingsCategoryIcons.routing,
            summary = catRoutingSummary,
            activeTitles = listOfNotNull("国内智能直连".takeIf { preferences.domesticDirect }),
            entries = listOf(
                ToggleEntry(
                    Icons.Rounded.Language, "国内智能直连", null,
                    preferences.domesticDirect, onDomesticDirectChanged,
                    keywords = listOf("GeoIP", "GeoSite", "CN", "China", "direct"),
                ),
                LinkEntry(WeaveIcons.Shapes, routingTools.getValue(RoutingTool.SERVICES), null, keywords = RoutingTool.SERVICES.keywords) { onOpenRoutingTool(RoutingTool.SERVICES) },
                LinkEntry(WeaveIcons.Rules, "本地域名 / IP 规则", counts.rules.shown(), translateSubtitle = false, keywords = listOf("domain", "CIDR", "IP", "rule"), onClick = onOpenLocalRouteRules),
                LinkEntry(WeaveIcons.CloudDown, "远程规则集", counts.sets.shown(), translateSubtitle = false, keywords = listOf("rule-set", "HTTPS", "classical"), onClick = onOpenRuleSets),
                LinkEntry(Icons.Rounded.Route, "Weave Chain", counts.groups.shown(), translateSubtitle = false, keywords = listOf("chain", "relay", "group", "dialer", "自定义策略组与链式代理"), onClick = onOpenCustomGroups),
                LinkEntry(Icons.Rounded.Wifi, sceneTitle, null,
                    keywords = listOf("network scenes", "Wi-Fi", sceneTerms, "DNS")) { showNetworkProfiles = true },
                LinkEntry(WeaveIcons.Document, routingPresetLabel, null, keywords = listOf("YAML", "preset", "profile"), onClick = onOpenRoutingPresets),
                LinkEntry(WeaveIcons.Policy, "离线策略包", counts.packs.shown(), translateSubtitle = false, keywords = listOf("policy", "JSON", "offline"), onClick = onOpenPolicyPacks),
                LinkEntry(WeaveIcons.Layers, "路由优先级", null, keywords = listOf("priority", "order", "routing", routingTools.getValue(RoutingTool.OVERRIDE)) + RoutingTool.OVERRIDE.keywords) { showRoutingDetails = true },
            ),
        )
    }
    val recordsLabel = stringResource(R.string.rec_title)
    val diagnoseLabel = stringResource(R.string.diag_title)
    val measureLabel = stringResource(R.string.mt_title)
    val measureKeywords = MeasureTool.entries.map { stringResource(it.title) }
    val diagnosticsSection = remember(
        glance, catDiagnosticsSummary, onOpenPrivacyObservatory, recordsLabel, diagnoseLabel, measureLabel, measureKeywords, controlLabels, onOpenRecords, onOpenMeasure, onOpenControl,
        onOpenConnections, onOpenLogs, onOpenRecoveryCenter,
    ) {
        SettingsSection(
            key = "diagnostics",
            title = "诊断",
            icon = SettingsCategoryIcons.diagnostics,
            summary = catDiagnosticsSummary,
            entries = listOf(
                LinkEntry(WeaveIcons.Pulse, "实时连接", glance.connections?.toString(), translateSubtitle = false, tile = SettingsIllustration.LIVE,
                    keywords = listOf("connections", "traffic", "active", "活跃连接"), onClick = onOpenConnections),
                LinkEntry(Icons.Rounded.TravelExplore, diagnoseLabel, null,
                    keywords = listOf("diagnose", "troubleshoot", "test")) { onOpenRecords(true) },
                LinkEntry(Icons.Rounded.Speed, measureLabel, glance.latencyMs?.let { "$it ms" }, translateSubtitle = false, tile = SettingsIllustration.MEASURE,
                    keywords = measureKeywords + listOf("speed", "latency", "traceroute"), onClick = onOpenMeasure),
                LinkEntry(WeaveIcons.Eye, "网络与隐私检测", glance.privacy ?: "未检测", tile = SettingsIllustration.PRIVACY,
                    keywords = listOf("WebRTC", "IP", "DNS", "leak", "speed", "privacy", "browser"), onClick = onOpenPrivacyObservatory),
                LinkEntry(Icons.Rounded.History, recordsLabel, glance.recording?.let { if (it) "已开启" else "未开启" },
                    tile = SettingsIllustration.RECORDS, keywords = listOf("requests", "DNS", "rules", "history", "report")) { onOpenRecords(false) },
            ) + controlLabels.filter { it.first != ControlTool.APPS }.map { (tool, label) ->
                LinkEntry(tool.icon, label, null, keywords = tool.keywords) { onOpenControl(tool) }
            } + listOf(
                LinkEntry(WeaveIcons.Console, "内核日志", null, keywords = listOf("logs", "Mihomo", "debug"), onClick = onOpenLogs),
                LinkEntry(WeaveIcons.Buoy, "恢复中心", null, keywords = listOf("recovery", "safe-mode", "rollback"), onClick = onOpenRecoveryCenter),
            ),
        )
    }
    val helpSection = remember(
        quickStartReducedMotion, usageGuideLabel, helpLabel, updateHomeLabel, cannotOpenUpdateHome,
        onOpenQuickStart, onQuickStartMotionChanged, uriHandler, linkNotice,
    ) {
        SettingsSection(
            key = "help",
            title = helpLabel,
            icon = SettingsCategoryIcons.help,
            activeTitles = listOfNotNull("减弱引导动画".takeIf { quickStartReducedMotion }),
            entries = listOf(
                LinkEntry(WeaveIcons.Sparkle, "新手引导", null, keywords = listOf("quick-start", "onboarding"), onClick = onOpenQuickStart),
                // Sits beside the guide it changes rather than on the main page.
                ToggleEntry(WeaveIcons.Motion, "减弱引导动画", null, quickStartReducedMotion, onQuickStartMotionChanged, keywords = listOf("motion", "animation")),
                LinkEntry(WeaveIcons.Book, usageGuideLabel, null, keywords = listOf("guide", "help")) { showGuide = true },
                LinkEntry(
                    Icons.Rounded.Language, updateHomeLabel, null,
                    keywords = listOf("official update website", "homepage", "更新主页", "更新主頁", "官网", "官網"),
                    allowImeOpen = false,
                ) {
                    try {
                        uriHandler.openUri("https://sundaysebasidian-byte.github.io/weave-client/")
                    } catch (_: IllegalArgumentException) {
                        linkNotice.show(cannotOpenUpdateHome)
                    }
                },
            ),
        )
    }
    val aboutSection = remember(cannotOpenLink, onOpenAppUpdates, uriHandler, linkNotice) {
        SettingsSection(
            key = "about",
            title = "关于",
            entries = listOf(
                LinkEntry(WeaveIcons.Update, "应用更新", null, keywords = listOf("update", "release", "APK"), onClick = onOpenAppUpdates),
                LinkEntry(
                    WeaveIcons.Policy,
                    "开源许可与第三方组件",
                    "Weave ${BuildConfig.VERSION_NAME}",
                    translateSubtitle = false,
                    keywords = openSourceDetailsSearchAliases,
                ) { showOpenSourceDetails = true },
                LinkEntry(
                    Icons.Rounded.Code, "GitHub", null,
                    keywords = listOf("GitHub", "source", "repo"), allowImeOpen = false,
                ) {
                    try {
                        uriHandler.openUri("https://github.com/sundaysebasidian-byte/weave-client")
                    } catch (_: IllegalArgumentException) {
                        linkNotice.show(cannotOpenLink)
                    }
                },
            ),
        )
    }
    val sections = remember(
        appearanceSection, dnsSection, protectionSection, dataSection,
        connectionSection, routingSection, diagnosticsSection, helpSection, aboutSection,
    ) {
        listOf(
            appearanceSection, dnsSection, protectionSection, dataSection,
            connectionSection, routingSection, diagnosticsSection, helpSection, aboutSection,
        )
    }
    val releasedCopy = LocalReleasedAppCopy.current
    val stagedCopy = LocalStagedWeaveLocale.current
    val searchTerm = query.trim()
    val searchWords = remember(searchTerm) { WeaveSearchTerms(searchTerm) }
    val searching = !searchWords.empty
    // Every searchable word of every row, localized once per language and only once a search
    // starts. Each keystroke then only scans prepared strings instead of re-running localization
    // (and its pattern fallbacks) for every title and subtitle.
    val searchIndex = remember(sections, language, releasedCopy, stagedCopy) {
        lazy(LazyThreadSafetyMode.NONE) { sections.map { SettingsSearchIndex.of(it, language, releasedCopy, stagedCopy) } }
    }
    // Search across all categories and show matching actions directly.
    val shown = remember(searchWords, searchIndex) {
        if (!searching) emptyList() else searchIndex.value.mapNotNull { it.filter(searchWords) }
    }
    val categories = listOf(
        connectionSection, routingSection, protectionSection, diagnosticsSection,
        appearanceSection, dataSection, helpSection,
    )
    val pager = rememberPagerState { categories.size }
    val diagnosticsPage = categories.indexOf(diagnosticsSection)
    LaunchedEffect(pager, diagnosticsPage) { snapshotFlow { pager.targetPage == diagnosticsPage }.collect { diagnosticsInView = it } }
    val scope = rememberCoroutineScope()
    val navigation = remember { TabNavigationJob() }
    val motion = remember { TabJumpMotion() }
    val pageScrollReset = remember(pager) { SettingsPageScrollResetPolicy() }
    val clearSearchFocus = remember(focusManager) { { focusManager.clearFocus() } }
    fun selectCategory(index: Int, animate: Boolean = true) {
        focusManager.clearFocus()
        query = ""
        val owner = pageScrollReset.requested(index, pager.settledPage == index && !pager.isScrollInProgress)
        mainListState.requestScrollToItem(0)
        navigation.cancel()
        if (animate && !searching) {
            navigation.replace(scope.launch {
                try {
                    pager.navigateToPage(index, motion)
                } finally {
                    pageScrollReset.finished(owner, pager.settledPage)
                }
            })
        } else {
            // Search temporarily takes the pager out of the layout.
            pager.requestScrollToPage(index)
        }
    }
    val openAppearance = { selectCategory(categories.indexOf(appearanceSection)) }
    // Only a single in-app destination may open from the keyboard search action.
    val onlyMatch = if (searching) shown.singleOrNull()?.entries?.singleOrNull() else null
    val submitSearch = {
        focusManager.clearFocus()
        when (onlyMatch) {
            is LinkEntry -> if (onlyMatch.allowImeOpen) onlyMatch.onClick() else Unit
            is ThemeEntry -> openAppearance()
            // A switch changes something, so it still needs a deliberate tap.
            is ToggleEntry, null -> Unit
        }
    }
    BackHandler(enabled = searching || pager.currentPage != 0) {
        if (searching) {
            query = ""
            focusManager.clearFocus()
        } else {
            selectCategory(0)
        }
    }
    var handledReselect by remember { mutableIntStateOf(reselectRevision) }
    LaunchedEffect(reselectRevision) {
        if (reselectRevision != handledReselect) {
            handledReselect = reselectRevision
            selectCategory(0, animate = false)
        }
    }
    LaunchedEffect(pager, pageScrollReset) {
        // A real drag owns any subsequent settlement (as distinct from an explicit tab jump).
        pager.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) pageScrollReset.userNavigationStarted()
        }
    }
    LaunchedEffect(pager, pageScrollReset) {
        // The initial emission describes the page we just restored, not a new selection.
        snapshotFlow { pager.settledPage }.drop(1).collect { page ->
            if (pageScrollReset.shouldResetOnSettled(page, pager.settledPage) &&
                (mainListState.firstVisibleItemIndex != 0 || mainListState.firstVisibleItemScrollOffset != 0)
            ) {
                mainListState.requestScrollToItem(0)
            }
        }
    }
    val searchListState = if (searching) rememberSmoothLazyListState() else null
    val hubListState = searchListState ?: mainListState
    val dragging by hubListState.interactionSource.collectIsDraggedAsState()
    LaunchedEffect(dragging, searching) {
        if (searching && dragging) focusManager.clearFocus()
    }
    val statusInset = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val imeInset = WindowInsets.ime.asPaddingValues().calculateBottomPadding()
    val compactSearch = searching || imeInset > 0.dp
    BindMonetHeader(if (compactSearch) null else hubListState)
    val configuration = LocalConfiguration.current
    val shortLandscape = configuration.screenHeightDp < 460 &&
        configuration.screenWidthDp > configuration.screenHeightDp
    val shortSearch = imeInset > 0.dp && configuration.screenHeightDp < 460
    // In 568 × 320 landscape, the status bar and IME leave just 82dp. Keep the field in
    // its original composition while lifting the first matching row alongside it.
    val splitSearch = shortSearch && shortLandscape && configuration.screenWidthDp >= 440
    val firstMatch = if (splitSearch) shown.firstOrNull()?.entries?.firstOrNull() else null
    // Entering split layout needs the inline match in view. Closing the keyboard while
    // reading results must not send the user back to the first match.
    LaunchedEffect(splitSearch) {
        if (splitSearch) hubListState.scrollToItem(0)
    }
    val bottomPadding = contentPadding.calculateBottomPadding()
    val pinned by remember(mainListState) { derivedStateOf { mainListState.firstVisibleItemIndex > 0 } }
    if (shortLandscape) PreventSettingsImePan()
    BoxWithConstraints(
        Modifier.fillMaxSize().padding(top = statusInset, bottom = maxOf(imeInset, bottomPadding)),
    ) {
        val gap = if (compactSearch) 6.dp else ((maxHeight - 500.dp) / 18).coerceIn(8.dp, 16.dp)
        val top = if (compactSearch) 4.dp else gap
        val bottom = if (compactSearch) 12.dp else (gap - 2.dp)
        // Two 48dp header rows. Allow extra space for pixel rounding. Content can still grow
        // vertically when text wraps, the keyboard opens, or the display is unusually short.
        val body = (maxHeight - top - bottom - gap * 2 - WeaveUiTokens.minTouchTarget * 2 - 2.dp)
            .coerceAtLeast(0.dp)
        // Budget for the five rows below the two shortcut rows and a disabled-notification notice.
        val notice = if (notificationsEnabled) 0.dp else 78.dp + gap
        val controls = body - gap - notice - 10.dp - SETTINGS_CARD_GAP * 4 // tile and card spacing
        // On smaller displays, also reserve room for all four rows of theme previews.
        val rowHeight = minOf((controls - 116.dp) / 5, (body - 300.dp) / 3)
            .coerceIn(WeaveUiTokens.minTouchTarget, WeaveUiTokens.rowMinHeight)
        val tileHeight = ((controls - rowHeight * 5) / 2).coerceIn(54.dp, 76.dp)
        LazyColumn(
            state = hubListState,
            modifier = Modifier.weaveScrollRefreshRate(hubListState).testTag("settings-list").fillMaxSize(),
            contentPadding = PaddingValues(top = top, bottom = bottom),
            verticalArrangement = Arrangement.spacedBy(gap),
        ) {
            entranceItem("settings", "header", 0, contentType = "settings-header") {
                SettingsSearchRow(
                    query = query,
                    onQueryChange = {
                        val next = boundedSearchInput(it, 60)
                        // Only a real edit resets results. A restored query already has a viewport.
                        if (next.trim() != query.trim()) searchListState?.requestScrollToItem(0)
                        query = next
                    },
                    onSearch = submitSearch,
                    showTitle = !compactSearch,
                    inlineResult = if (firstMatch == null) null else {
                        {
                            SettingsGroup {
                                SettingRow(firstMatch, openAppearance, forceShowToggleSubtitles = true,
                                    beforeAction = clearSearchFocus)
                            }
                        }
                    },
                )
            }
            if (!searching) {
                stickyHeader(key = "settings-tabs") {
                    SettingsCategoryStrip(
                        categories, pager, motion, pinned,
                        onScrubStart = {
                            pageScrollReset.userNavigationStarted()
                            navigation.cancel()
                            scope.launch(start = kotlinx.coroutines.CoroutineStart.UNDISPATCHED) { pager.stopScroll() }
                        },
                        onSelect = { selectCategory(it) },
                    )
                }
                item(key = "settings-pager") {
                    HorizontalPager(
                        state = pager,
                        key = { categories[it].key },
                        verticalAlignment = Alignment.Top,
                        modifier = Modifier.fillMaxWidth().heightIn(min = body).weaveScrollRefreshRate(pager)
                            .graphicsLayer { alpha = motion.arrival }
                            .testTag("settings-pager"),
                    ) { index ->
                        val section = categories[index]
                        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
                            if (section == connectionSection) {
                                SettingsShortcuts(dnsSection.entries.filterIsInstance<LinkEntry>(), preferences, tileHeight)
                            }
                            val tiles = if (section == diagnosticsSection) section.entries.filterIsInstance<LinkEntry>().filter { it.tile != null } else emptyList()
                            if (tiles.isNotEmpty() && onCheckPath != null) androidx.compose.runtime.CompositionLocalProvider(LocalConnectAction provides onConnect) {
                                DiagnosisPathCard(
                                    glance.connected, onCheckPath, { onOpenRecords(true) },
                                    Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal),
                                    connectionRevision = glance.connectionRevision,
                                )
                            }
                            if (tiles.isNotEmpty()) SettingsShortcuts(tiles, preferences, tileHeight)
                            if (section == appearanceSection) {
                                PaletteGallery(preferences.weavePalette, onPaletteSelected, body - rowHeight * 4 - gap - 2.dp)
                            }
                            val rows = section.entries.filterNot {
                                // The path card is the way into the site check.
                                it is ThemeEntry || it in tiles || onCheckPath != null && it is LinkEntry && it.title == diagnoseLabel
                            }
                            // A long page shrinks its own rows before it starts to scroll.
                            val fitted = if (tiles.isNotEmpty() || section == connectionSection || section == appearanceSection || section == helpSection) rowHeight
                                else ((body - SETTINGS_CARD_GAP * (rows.size - 1)) / rows.size).coerceIn(WeaveUiTokens.minTouchTarget, WeaveUiTokens.rowMinHeight)
                            SettingsCards(if (section == helpSection) rows + aboutSection.entries else rows, openAppearance, fitted)
                            if (section == connectionSection && !notificationsEnabled) {
                                Box(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal)) {
                                    NotificationStatusCard(notificationsEnabled, onRequestNotifications)
                                }
                            }
                        }
                    }
                }
            }
            // Results respond to each keystroke without waiting for the page entrance animation.
            shown.forEachIndexed { index, section ->
                val entries = if (index == 0 && firstMatch != null) section.entries.drop(1) else section.entries
                if (entries.isEmpty()) return@forEachIndexed
                item(key = section.key, contentType = "settings-group") {
                    Column(verticalArrangement = Arrangement.spacedBy(WeaveUiTokens.listGap)) {
                        if (!shortSearch) WeaveSectionHeading(section.title)
                        // A tapped result closes the keyboard first, so the dialog it opens is not
                        // squeezed above the keyboard and the keyboard does not pop back afterwards.
                        SettingsCards(
                            entries, openAppearance, WeaveUiTokens.rowMinHeight,
                            forceShowToggleSubtitles = searching,
                            beforeAction = if (searching) clearSearchFocus else null,
                        )
                    }
                }
            }
            if (searching && shown.isEmpty()) {
                item(key = "no-match", contentType = "settings-no-match") {
                    WeaveStateBlock(
                        title = "没有匹配的设置",
                        modifier = Modifier.testTag("settings-no-match").semantics { liveRegion = LiveRegionMode.Polite },
                        actionLabel = "清除搜索",
                        onAction = { query = "" },
                    )
                }
            }
        }
    }

    if (showAutomaticStrategy) {
        SettingChoiceDialog(
            title = "自动节点策略",
            options = AutomaticStrategy.entries,
            selected = preferences.automaticStrategy,
            label = AutomaticStrategy::label,
            description = AutomaticStrategy::description,
            onDismiss = { showAutomaticStrategy = false },
            onSelect = {
                onAutomaticStrategySelected(it)
                showAutomaticStrategy = false
            },
        )
    }
    if (showStrategyScope) {
        SettingChoiceDialog(
            title = "策略组范围",
            options = StrategyScope.entries,
            selected = preferences.strategyScope,
            label = StrategyScope::label,
            description = StrategyScope::description,
            onDismiss = { showStrategyScope = false },
            onSelect = {
                onStrategyScopeSelected(it)
                showStrategyScope = false
            },
            // Duplicates only matter to the selection across subscriptions.
            extraChoices = {
                LinkSetting(Icons.Rounded.FilterNone, routingTools.getValue(RoutingTool.DUPLICATES), null, onClick = {
                    showStrategyScope = false
                    onOpenRoutingTool(RoutingTool.DUPLICATES)
                })
            },
        )
    }
    if (quotaBoard) QuotaBoard(quotaSources(), refreshQuota) { quotaBoard = false }
    if (showNetworkProfiles) NetworkProfilesScreen(preferences) { showNetworkProfiles = false }
    if (showLookExchange) AppearanceExchangeDialog(preferences.weavePalette, onPaletteSelected) { showLookExchange = false }
    if (showShortcuts) (LocalActivity.current as? io.weave.client.MainActivity)?.let {
        LauncherSettings(it) { showShortcuts = false }
    }
    if (showLock) DeviceLockSettings { showLock = false }
    if (showTaskerStatus) TaskerStatusDialog { showTaskerStatus = false }
    if (showLanguage) {
        val picker = packagedLanguages
        // The ordinary choices render immediately. This read belongs only to the open dialog.
        val verifiedChoices by produceState<List<PackagedLocaleChoice>?>(null, picker) {
            value = null
            value = picker?.loadChoices?.invoke().orEmpty()
        }
        val deferredLoading by produceState(false, picker != null && verifiedChoices == null) {
            value = false
            if (picker != null && verifiedChoices == null) {
                delay(160)
                value = true
            }
        }
        var failed by remember { mutableStateOf(false) }
        var unconfirmed by remember { mutableStateOf(false) }
        var pending by remember { mutableStateOf<PackagedLanguageTap?>(null) }
        var loadingChoice by remember { mutableStateOf(false) }
        val choiceScope = rememberCoroutineScope()
        fun submit(tap: PackagedLanguageTap) {
            if (!showLanguage || pending != null || picker == null) return
            failed = false
            unconfirmed = false
            when (picker.applyTap(tap)) {
                PackagedLanguageTapResult.APPLIED -> showLanguage = false
                PackagedLanguageTapResult.NOT_APPLIED -> failed = true
                PackagedLanguageTapResult.UNCONFIRMED -> {
                    unconfirmed = true
                    pending = tap
                }
            }
        }
        fun loadAndSubmit(load: suspend () -> PackagedLanguageTap?) {
            if (!showLanguage || pending != null || loadingChoice || picker == null) return
            loadingChoice = true
            failed = false
            unconfirmed = false
            choiceScope.launch {
                try {
                    val tap = load()
                    if (tap != null) submit(tap) else failed = true
                } finally {
                    loadingChoice = false
                }
            }
        }
        LaunchedEffect(pending, picker) {
            val tap = pending ?: return@LaunchedEffect
            // Reconcile without sending another Android locale write. If the result stays
            // unknown, keep the warning but make the picker usable for the next deliberate tap.
            if (picker != null && observeLanguageTap { picker.reconcile(tap) }) showLanguage = false
            pending = null
        }
        SettingChoiceDialog<WeaveLanguage?>(
            title = "语言",
            options = listOf(null) + WeaveLanguage.entries,
            selected = language.takeUnless { languageFollowsSystem },
            label = { it?.nativeLabel ?: "跟随系统" },
            description = { "" },
            onDismiss = { showLanguage = false },
            onSelect = {
                if (picker == null || (it != null && picker.active == null)) {
                    onLanguageSelected(it)
                    showLanguage = false
                } else if (it == null) {
                    loadAndSubmit { PackagedLanguageTap.Legacy(null, picker.loadSystemChoice()) }
                } else {
                    submit(PackagedLanguageTap.Legacy(it))
                }
            },
            showSelected = picker?.selected == null,
            choicesEnabled = pending == null && !loadingChoice,
            extraChoices = {
                if (deferredLoading || loadingChoice) {
                    WeaveBusy(modifier = Modifier.padding(8.dp).size(16.dp))
                }
                verifiedChoices.orEmpty().forEach { option ->
                    WeaveChoiceRow(
                        title = option.nativeLabel,
                        translateTitle = false,
                        selected = option.tag == picker?.selected?.tag,
                        enabled = pending == null && !loadingChoice,
                        modifier = Modifier.padding(vertical = 1.dp),
                        onClick = { loadAndSubmit { picker?.loadChoice(option)?.let { PackagedLanguageTap.Regional(it) } } },
                    )
                }
                when {
                    unconfirmed -> Text("未知", color = MaterialTheme.colorScheme.onSurfaceVariant)
                    failed -> Text("请求失败", color = MaterialTheme.colorScheme.error)
                }
            },
        )
    }
    if (showAutoUpdate) {
        SubscriptionAutoUpdateDialog(
            hours = preferences.subscriptionAutoUpdateHours,
            unmeteredOnly = preferences.subscriptionAutoUpdateUnmeteredOnly,
            onDismiss = { showAutoUpdate = false },
            onSave = { hours, unmetered ->
                onSubscriptionAutoUpdateChanged(hours, unmetered)
                showAutoUpdate = false
            },
        )
    }
    if (showBootstrapDns) {
        SettingChoiceDialog(
            title = "引导 DNS",
            options = BootstrapDns.entries,
            selected = preferences.bootstrapDns,
            label = BootstrapDns::label,
            description = {
                val explanation = if (it.encrypted) "加密，仅解析 DoH/DoT 服务器域名"
                    else "明文，仅解析 DoH/DoT 服务器域名"
                it.serversFor(preferences.ipv6Mode).joinToString(" · ") + " · " + copy(explanation)
            },
            onDismiss = { showBootstrapDns = false },
            onSelect = {
                onBootstrapDnsSelected(it)
                showBootstrapDns = false
            },
        )
    }
    if (showLanProxy) {
        val activeLanCredentials = lanCredentialsProvider?.invoke() ?: lanCredentials
        val activeLanNodes = lanNodesProvider?.invoke() ?: lanNodes
        val activeLanGroups = lanGroupsProvider?.invoke() ?: lanGroups
        DisposableEffect(Unit) { onDispose(onHideLanCredentials) }
        WeaveShareScreen(
            enabled = preferences.lanSharing,
            credentials = activeLanCredentials,
            onToggle = onLanSharingChanged,
            onReveal = onRevealLanCredentials,
            onHideCredentials = onHideLanCredentials,
            nodes = activeLanNodes,
            groups = activeLanGroups,
            onDismiss = { showLanProxy = false },
        )
    }
    if (showAlwaysOn) {
        ConnectionGuardDialog(
            boot = preferences.reconnectAfterBoot,
            reducedMotion = quickStartReducedMotion,
            onBoot = onReconnectAfterBootChanged,
            onVpn = onOpenVpnSettings,
            onClose = { showAlwaysOn = false },
            requestNotifications = onRequestNotifications,
        )
    }
    if (showDnsSettings) {
        val activeDnsProbeState = dnsProbeStateProvider?.invoke() ?: dnsProbeState
        DisposableEffect(Unit) { onDispose { onCancelDnsProbe() } }
        DnsSettingsDialog(
            preferences = preferences,
            probeState = activeDnsProbeState,
            onDismiss = { showDnsSettings = false },
            onProfileSelected = onDnsProfileSelected,
            onRoutingModeSelected = onDnsRoutingModeSelected,
            onCustomEndpointSaved = onCustomDnsEndpointSaved,
            onTransportSelected = onDnsTransportSelected,
            onProbeProviders = onProbeDnsProviders,
            onFakeIpChanged = onFakeIpChanged,
            onCancelProbe = onCancelDnsProbe,
        )
    }
    if (showIpv6Mode) {
        SettingChoiceDialog(
            title = "IP 协议",
            options = Ipv6Mode.entries,
            selected = preferences.ipv6Mode,
            label = Ipv6Mode::label,
            description = Ipv6Mode::description,
            onDismiss = { showIpv6Mode = false },
            summary = {
                val runtime by io.weave.client.core.vpn.VpnRuntimeState.snapshot.collectAsStateWithLifecycle()
                TunIpModeEvidence(preferences.ipv6Mode, runtime)
            },
            onSelect = {
                onIpv6ModeSelected(it)
                showIpv6Mode = false
            },
        )
    }
    if (showSecurityDetails) {
        SecurityFlowPage(
            onDisclosure = {
                showSecurityDetails = false
                onShowVpnDisclosure()
            },
            onDismiss = { showSecurityDetails = false },
        )
    }
    if (showGuide) {
        UsageGuideDialog(
            onDismiss = { showGuide = false },
            onConnect = { showGuide = false; selectCategory(0, animate = false); onGuideConnect() },
            onRoutes = { showGuide = false; selectCategory(0, animate = false); onGuideRoutes() },
            onPrivacy = { showGuide = false; onOpenPrivacyObservatory() },
            onShare = { showGuide = false; showLanProxy = true },
            onDns = { showGuide = false; showDnsSettings = true },
            onBackup = { showGuide = false; onOpenBackup() },
        )
    }
    if (showOpenSourceDetails) {
        InformationDialog(
            title = "Weave ${BuildConfig.VERSION_NAME}",
            header = { Box(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal + 4.dp)) { BundledCoreVersion() } },
            sections = listOf(
                "Weave" to "GPL-3.0-or-later。你可以运行、研究、修改和重新分发；本软件不提供任何担保。",
                "CMFA / Mihomo" to "GPL-3.0。发行内核来自仓库锁定的源码提交，并记录构建补丁与 SHA-256。",
                "AndroidX" to "Apache-2.0。用于 Android UI、生命周期和系统兼容。",
                "系统相机 / ZXing" to "相机扫码使用系统相机预览；二维码内容由随包 ZXing 本机识别，Weave 不把二维码内容发送到自己的服务器。",
                "对应源码" to "每个公开发行版应在同一 GitHub Release 附近提供对应源码、构建说明、校验和与第三方清单。",
                "发行配置" to stringResource(R.string.settings_release_update_help),
            ),
            onDismiss = { showOpenSourceDetails = false },
        )
    }
    if (showRoutingDetails) {
        RoutePriorityScreen(
            overrideTitle = routingTools.getValue(RoutingTool.OVERRIDE),
            onOpenOverride = {
                showRoutingDetails = false
                onOpenRoutingTool(RoutingTool.OVERRIDE)
            },
            onDismiss = { showRoutingDetails = false },
        )
    }
}

internal fun matchesSettingsCopy(
    source: String,
    query: String,
    language: WeaveLanguage,
    released: ReleasedAppCopy?,
    staged: StagedComposeLocale? = null,
): Boolean = settingsCopyTerms(source, language, released, staged).any { it.contains(query, ignoreCase = true) }

/** The Chinese source of a label plus the forms people read it in; a search matches any of them. */
private fun settingsCopyTerms(
    source: String,
    language: WeaveLanguage,
    released: ReleasedAppCopy?,
    staged: StagedComposeLocale?,
): List<String> {
    val localized = localizeWeaveText(source, language)
    val resolved = if (released != null || staged != null) {
        resolveAppOwnedCopy(source, language, staged = staged, released = released)
    } else {
        source
    }
    return listOf(source, localized, resolved).distinct()
}

/** One group's searchable words, prepared once so typing only compares strings. */
private class SettingsSearchIndex(
    private val section: SettingsSection,
    private val groupTerms: List<String>,
    private val entryTerms: List<List<String>>,
) {
    /** The group with only its matching rows, or null when nothing in it matches. */
    fun filter(words: WeaveSearchTerms): SettingsSection? {
        val entries = if (words.matchesWords(groupTerms)) {
            section.entries
        } else {
            section.entries.filterIndexed { index, _ -> words.matchesWords(entryTerms[index], groupTerms) }
        }
        return if (entries.isEmpty()) null else section.copy(entries = entries)
    }

    companion object {
        fun of(
            section: SettingsSection,
            language: WeaveLanguage,
            released: ReleasedAppCopy?,
            staged: StagedComposeLocale?,
        ): SettingsSearchIndex {
            fun terms(source: String) = settingsCopyTerms(source, language, released, staged)
            val groupTerms = if (section.matchGroupTitle) terms(section.title) + listOfNotNull(section.summary) else emptyList()
            val entryTerms = section.entries.map { entry -> entry.searchSources.flatMap(::terms) + entry.keywords }
            return SettingsSearchIndex(section, groupTerms, entryTerms)
        }
    }
}

private sealed interface SettingEntry {
    val title: String
    val subtitle: String?
    val keywords: List<String> get() = emptyList()

    /** Labels matched in Chinese and in the language people read; [keywords] match as written. */
    val searchSources: List<String> get() = listOfNotNull(title, subtitle)
}

/** How many of each the user has, shown at the end of their rows. */
@androidx.compose.runtime.Immutable
internal data class RuleCounts(val rules: Int = 0, val sets: Int = 0, val groups: Int = 0, val packs: Int = 0)

private fun Int.shown(): String? = takeIf { it > 0 }?.toString()

private data class LinkEntry(
    val icon: ImageVector,
    override val title: String,
    override val subtitle: String?,
    val translateSubtitle: Boolean = true,
    override val keywords: List<String> = emptyList(),
    val allowImeOpen: Boolean = true,
    /** The picture of an entry that is shown as a tile. */
    val tile: SettingsIllustration? = null,
    val onClick: () -> Unit,
) : SettingEntry

private data class ToggleEntry(
    val icon: ImageVector,
    override val title: String,
    /** A caveat that applies only while the switch is on; hidden while it is off. */
    override val subtitle: String?,
    val checked: Boolean,
    val onCheckedChange: (Boolean) -> Unit,
    override val keywords: List<String> = emptyList(),
) : SettingEntry

private data class ThemeEntry(
    override val title: String,
    override val subtitle: String,
) : SettingEntry {
    override val keywords: List<String> = listOf("theme", "dark", "light", "palette", "color")

    override val searchSources: List<String>
        get() = listOf(title, subtitle) + WeavePalette.entries.filterNot { it == WeavePalette.MINIMAL_SYSTEM }.map { it.label }
}

/** Metadata shared by the category strip and global settings search. */
private data class SettingsSection(
    val key: String,
    val title: String,
    val entries: List<SettingEntry>,
    val icon: ImageVector? = null,
    /** Already-localized one-line description of the category page. */
    val summary: String? = null,
    val activeTitles: List<String> = emptyList(),
    /**
     * Whether a search for the group's own title lists every row. Off for "DNS 与连接", so
     * searching "DNS" does not also bring up Weave Share or subscription updates.
     */
    val matchGroupTitle: Boolean = true,
)

@Composable
private fun SettingRow(
    entry: SettingEntry,
    onOpenAppearance: () -> Unit,
    rowHeight: Dp = WeaveUiTokens.rowMinHeight,
    forceShowToggleSubtitles: Boolean = false,
    /** Runs before any row action, e.g. to close the search keyboard. */
    beforeAction: (() -> Unit)? = null,
) = when (entry) {
    is LinkEntry -> LinkSetting(
        entry.icon, entry.title, entry.subtitle, translateSubtitle = entry.translateSubtitle, rowHeight = rowHeight,
        onClick = if (beforeAction == null) entry.onClick else { { beforeAction(); entry.onClick() } },
    )
    is ToggleEntry -> ToggleSetting(
        entry.icon, entry.title, entry.subtitle, entry.checked,
        if (beforeAction == null) entry.onCheckedChange else { { value: Boolean -> beforeAction(); entry.onCheckedChange(value) } },
        forceShowSubtitle = forceShowToggleSubtitles, rowHeight = rowHeight,
    )
    is ThemeEntry -> LinkSetting(
        WeaveIcons.Sparkle, entry.title, entry.subtitle, translateSubtitle = false,
        onClick = { beforeAction?.invoke(); onOpenAppearance() },
    )
}

/**
 * Edge-to-edge already receives the keyboard inset. Android's default adjustPan can also
 * move the entire window up, clipping the field above the status bar. Limit this override
 * to the short settings hub and restore the original adjustment when leaving the page.
 */
@Composable
@Suppress("DEPRECATION")
private fun PreventSettingsImePan() {
    val window = LocalActivity.current?.window ?: return
    DisposableEffect(window) {
        val previous = window.attributes.softInputMode
        // PAN and RESIZE together cover all defined adjustment bits (including NOTHING).
        // Preserve the keyboard visibility state and every unrelated window flag.
        val adjustmentBits = LayoutParams.SOFT_INPUT_ADJUST_PAN or LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        val resize = (previous and adjustmentBits.inv()) or LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        if (previous != resize) window.attributes = window.attributes.apply { softInputMode = resize }
        onDispose {
            if (previous != resize && window.attributes.softInputMode == resize) {
                window.attributes = window.attributes.apply { softInputMode = previous }
            }
        }
    }
}

@Composable
internal fun SettingsSearchRow(
    query: String,
    onQueryChange: (String) -> Unit,
    onSearch: () -> Unit,
    inlineResult: (@Composable () -> Unit)?,
    showTitle: Boolean = false,
) {
    // Leave the field in the same composition as the keyboard appears.
    Row(Modifier.fillMaxWidth(), verticalAlignment = if (showTitle) Alignment.CenterVertically else Alignment.Top) {
        if (showTitle && LocalDensity.current.fontScale <= 1.3f) {
            val copy = rememberAppOwnedCopy()
            val title = copy("设置")
            // The two lines may use the empty gaps around them: the font's own padding must not
            // push the last row of a compact screen out of view.
            val fixed = if (LocalDensity.current.fontScale > 1.1f) Modifier
                else Modifier.height(WeaveUiTokens.minTouchTarget).wrapContentHeight(unbounded = true)
            Column(fixed.padding(start = 24.dp).widthIn(max = 150.dp)) {
                val style = MaterialTheme.typography.displaySmall
                val ink = LocalMonetPainting.current?.ink ?: Color.Unspecified
                if (title.length > 8) Text(
                    title, color = ink, translate = false, style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() },
                ) else androidx.compose.material3.Text(
                    title, color = ink, style = style.copy(fontWeight = FontWeight.Medium), maxLines = 1,
                    autoSize = androidx.compose.foundation.text.TextAutoSize.StepBased(20.sp, style.fontSize, 1.sp),
                    modifier = Modifier.semantics { heading() },
                )
            }
        }
        Box(Modifier.weight(0.46f).padding(top = if (inlineResult != null) 4.dp else 0.dp)) {
            LibrarySearchField("搜索设置", "settings-search", query, onQueryChange, onSearch)
        }
        if (inlineResult != null) Box(Modifier.weight(0.54f)) { inlineResult() }
    }
}

@Composable
internal fun SettingsGroup(
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) WeaveSectionHeading(title)
        LiquidGlassPanel(
            modifier = Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal).fillMaxWidth(),
            shape = RoundedCornerShape(WeaveUiTokens.panelRadius),
        ) {
            Column(content = content)
        }
    }
}

/** Each setting as a card of its own. */
@Composable
private fun SettingsCards(
    entries: List<SettingEntry>, onOpenAppearance: () -> Unit, rowHeight: Dp,
    forceShowToggleSubtitles: Boolean = false, beforeAction: (() -> Unit)? = null,
) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal),
        verticalArrangement = Arrangement.spacedBy(SETTINGS_CARD_GAP),
    ) {
        entries.forEach { entry ->
            LiquidGlassPanel(Modifier.fillMaxWidth(), shape = RoundedCornerShape(WeaveUiTokens.panelRadius)) {
                SettingRow(entry, onOpenAppearance, rowHeight, forceShowToggleSubtitles, beforeAction)
            }
        }
    }
}

private val SETTINGS_CARD_GAP = WeaveUiTokens.listGap
private val TAB_ICON = 21.dp
private val TAB_LABEL_GAP = 6.dp
private val TAB_SIDE = 13.dp
// Seven of these and the longest name fit a 360 dp phone, so the strip can be dragged there instead of scrolled.
private val TAB_CLOSED = 36.dp

/** Seven icons in one track. The open category also shows its name, and the pill widens to hold it. */
@Composable
private fun SettingsCategoryStrip(
    categories: List<SettingsSection>,
    pager: PagerState,
    motion: TabJumpMotion,
    pinned: Boolean,
    onScrubStart: () -> Unit,
    onSelect: (Int) -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val copy = rememberAppOwnedCopy()
    val current = pager.currentPage
    var scrubbing by remember { mutableStateOf(false) }
    val track = Modifier.clip(CircleShape).background(weaveSegmentTrack())
    val key = weaveSegmentKey()
    val labelStyle = MaterialTheme.typography.labelLarge.copy(fontSize = 13.sp, lineHeight = 18.sp, fontWeight = FontWeight.SemiBold)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val names = remember(categories, copy, labelStyle, density) {
        with(density) { categories.map { measurer.measure(copy(it.title), labelStyle, maxLines = 1).size.width.toDp() } }
    }
    val opened = TAB_SIDE * 2 + TAB_ICON + TAB_LABEL_GAP
    BoxWithConstraints(
        Modifier.fillMaxWidth().testTag("settings-tabs")
            .then(if (pinned) Modifier.background(scheme.background) else Modifier),
    ) {
        val closed = TAB_CLOSED * (categories.size - 1)
        val inset = ((maxWidth - closed - opened - names.max()) / 2).coerceIn(8.dp, WeaveUiTokens.screenHorizontal)
        val available = maxWidth - inset * 2
        // A name that does not fit whole is left to the page below: the open tab then keeps to its icon.
        val named = names.map { closed + opened + it + 1.dp <= available }
        // A wide window has room for every name; otherwise only the open tab shows one.
        val allNamed = opened + names.max() + 1.dp <= available / categories.size
        val position = { motion.pill ?: (pager.currentPage + pager.currentPageOffsetFraction) }
        val gesture = Modifier.scrubTabs(
            categories.size, current, 0.dp, 0.dp,
            onScrub = { target ->
                if (!scrubbing) {
                    scrubbing = true
                    onScrubStart()
                }
                val position = pager.currentPage + pager.currentPageOffsetFraction
                pager.dispatchRawDelta((target - position) * pager.layoutInfo.pageSize)
            },
            onScrubEnd = {
                scrubbing = false
                onSelect(it.roundToInt())
            },
            openWidth = if (named[current] && !allNamed) opened + names[current] else available / categories.size,
        )
        val height = WeaveUiTokens.minTouchTarget
        Box(Modifier.fillMaxWidth().padding(horizontal = inset).then(track).then(gesture)) {
            Layout(
                modifier = Modifier.selectableGroup(),
                content = {
                    Box(
                        Modifier.padding(4.dp).background(key, CircleShape),
                    )
                    categories.forEachIndexed { index, category ->
                        val active = current == index
                        val title = copy(category.title)
                        val interaction = remember { MutableInteractionSource() }
                        val indicators = remember(category.activeTitles, copy) {
                            category.activeTitles.joinToString(" · ", transform = copy)
                        }
                        val ink by animateColorAsState(if (active) scheme.primary else scheme.onSurfaceVariant, WeaveMotion.quick(), label = "tab")
                        Row(
                            Modifier.pressScale(interaction, 0.94f).clip(CircleShape)
                                .selectable(
                                    selected = active, role = Role.Tab, onClick = { onSelect(index) },
                                    interactionSource = interaction, indication = WeaveIndication,
                                )
                                .clearAndSetSemantics {
                                    contentDescription = title
                                    selected = active
                                    role = Role.Tab
                                    onClick { onSelect(index); true }
                                    if (indicators.isNotEmpty()) stateDescription = indicators
                                    testTag = "settings-jump-${category.key}"
                                },
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(requireNotNull(category.icon), null, modifier = Modifier.size(TAB_ICON), tint = ink)
                            // The name takes the room its tab has beyond a closed one.
                            if (named[index]) Text(
                                title, translate = false, style = labelStyle, color = ink, maxLines = 1,
                                overflow = TextOverflow.Clip,
                                modifier = Modifier.weight(1f, fill = false).layout { measurable, constraints ->
                                    val gap = TAB_LABEL_GAP.roundToPx()
                                    val natural = measurable.maxIntrinsicWidth(constraints.maxHeight)
                                    val share = if (allNamed) 1f else (1f - kotlin.math.abs(position() - index)).coerceIn(0f, 1f)
                                    val room = (natural * share).roundToInt()
                                        .coerceIn(0, (constraints.maxWidth - TAB_SIDE.roundToPx() * 2 - gap).coerceAtLeast(0))
                                    val text = measurable.measure(constraints.copy(minWidth = 0, maxWidth = natural))
                                    layout(if (room == 0) 0 else room + gap, text.height) {
                                        if (room > 0) text.placeRelativeWithLayer(gap, 0) { alpha = ((share - 0.45f) / 0.55f).coerceIn(0f, 1f) }
                                    }
                                },
                            )
                        }
                    }
                },
            ) { measurables, _ ->
                val count = categories.size
                val total = available.roundToPx()
                val position = position().coerceIn(0f, count - 1f)
                val labels = List(count) { index ->
                    // Only the widths of the names differ between tabs.
                    if (named[index] && !allNamed) (opened + names[index]).toPx() + 2f else total / count.toFloat()
                }
                val from = position.toInt().coerceAtMost(count - 1)
                val to = (from + 1).coerceAtMost(count - 1)
                val part = position - from
                val open = labels[from] * (1f - part) + labels[to] * part
                val closed = (total - open) / (count - 1)
                val edges = FloatArray(count + 1)
                for (index in 0 until count) {
                    val share = (1f - kotlin.math.abs(position - index)).coerceIn(0f, 1f)
                    edges[index + 1] = edges[index] + closed + (labels[index] - closed) * share
                }
                // Between two tabs the shares above leave a rounding remainder; keep the last edge on the track.
                val scale = total / edges[count]
                for (index in edges.indices) edges[index] *= scale
                val start = edges[from] + (edges[to] - edges[from]) * part
                val end = edges[from + 1] + (edges[to + 1] - edges[from + 1]) * part
                val tall = height.roundToPx()
                val pill = measurables[0].measure(Constraints.fixed((end - start).roundToInt(), tall))
                val tabs = List(count) { index ->
                    measurables[index + 1].measure(Constraints.fixed(edges[index + 1].roundToInt() - edges[index].roundToInt(), tall))
                }
                layout(total, tall) {
                    pill.placeRelative(start.roundToInt(), 0)
                    tabs.forEachIndexed { index, tab -> tab.placeRelative(edges[index].roundToInt(), 0) }
                }
            }
        }
    }
}

@Composable
private fun SettingsShortcuts(entries: List<LinkEntry>, preferences: NetworkPreferences, tileHeight: Dp) {
    val density = LocalDensity.current
    val scheme = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal)) {
        // Below this width long words would break inside a two-column tile.
        val columns = if (maxWidth >= 300.dp && density.fontScale <= 1.16f) 2 else 1
        val compact = maxWidth < 330.dp || tileHeight < 68.dp
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            entries.chunked(columns).forEach { group ->
                Row(
                    Modifier.height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    group.forEach { entry ->
                        LiquidGlassPanel(
                            modifier = Modifier.weight(1f).fillMaxHeight(),
                            shape = RoundedCornerShape(WeaveUiTokens.radiusLarge),
                            onClick = entry.onClick,
                        ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = tileHeight)
                                .padding(horizontal = if (compact) 12.dp else 16.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(entry.title, fontSize = 15.sp, lineHeight = 19.sp, fontWeight = FontWeight.Medium)
                                entry.subtitle?.let {
                                    val on = it == "已开启"
                                    Text(
                                        it, color = if (on) weaveToneColor(WeaveStatusTone.POSITIVE) else scheme.onSurfaceVariant,
                                        fontWeight = if (on) FontWeight.Medium else null,
                                        fontSize = 13.sp, lineHeight = 18.sp, translate = entry.translateSubtitle,
                                    )
                                }
                            }
                            if (density.fontScale < 1.7f) entry.tile?.let {
                                Spacer(Modifier.width(8.dp))
                                ShortcutEngraving(it, preferences, if (compact) 36.dp else 46.dp)
                            }
                        }
                        }
                    }
                }
            }
        }
    }
}

private val SettingsRowIconGap = WeaveUiTokens.rowIconGap

@Composable
internal fun LinkSetting(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    translateSubtitle: Boolean = true,
    rowHeight: Dp = WeaveUiTokens.rowMinHeight,
    translateTitle: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = rowHeight)
            .then(
                if (onClick != null) {
                    Modifier
                        .pressScale(interaction, pressedScale = 0.985f)
                        .clickable(
                            interactionSource = interaction,
                            indication = androidx.compose.foundation.LocalIndication.current,
                            role = Role.Button,
                            onClick = onClick,
                        )
                } else {
                    // A read-only row is still one entry for TalkBack: title and status together.
                    Modifier.semantics(mergeDescendants = true) {}
                },
            )
            .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = (rowHeight - 32.dp) / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeaveRowIcon(icon)
        Spacer(Modifier.width(SettingsRowIconGap))
        if (subtitle == null) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, translate = translateTitle, modifier = Modifier.weight(1f))
        } else {
            androidx.compose.ui.layout.Layout(
                modifier = Modifier.weight(1f),
                content = {
                    Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, translate = translateTitle)
                    Text(
                        subtitle,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        fontSize = 13.sp,
                        lineHeight = 18.sp,
                        translate = translateSubtitle,
                    )
                },
            ) { measurables, constraints ->
                val width = constraints.maxWidth
                val labelWidth = measurables[0].maxIntrinsicWidth(constraints.maxHeight)
                val valueWidth = measurables[1].maxIntrinsicWidth(constraints.maxHeight)
                val inline = labelWidth <= width - valueWidth - 12.dp.roundToPx()
                val loose = constraints.copy(minWidth = 0, minHeight = 0)
                val label = measurables[0].measure(loose)
                val value = measurables[1].measure(loose)
                if (inline) {
                    val height = maxOf(label.height, value.height)
                    layout(width, height) {
                        label.placeRelative(0, (height - label.height) / 2)
                        value.placeRelative(width - value.width, (height - value.height) / 2)
                    }
                } else {
                    val spacing = 3.dp.roundToPx()
                    layout(width, label.height + spacing + value.height) {
                        label.placeRelative(0, 0)
                        value.placeRelative(0, label.height + spacing)
                    }
                }
            }
        }
        if (onClick != null) {
            val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
            Spacer(Modifier.width(4.dp))
            Icon(
                Icons.Rounded.ChevronRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
                modifier = Modifier.size(WeaveUiTokens.iconSize).graphicsLayer { scaleX = if (rtl) -1f else 1f },
            )
        }
    }
}

@Composable
internal fun ToggleSetting(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    forceShowSubtitle: Boolean = false,
    rowHeight: Dp = WeaveUiTokens.rowMinHeight,
    translateSubtitle: Boolean = true,
) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    // The whole row is one switch target, so TalkBack announces a single control and the
    // thumb never competes with the row for the same touch.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = rowHeight)
            .pressScale(interaction, 0.985f)
            .toggleable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current,
                value = checked,
                role = Role.Switch,
                onValueChange = { value ->
                    haptics.performHapticFeedback(if (value) androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOn else androidx.compose.ui.hapticfeedback.HapticFeedbackType.ToggleOff)
                    onCheckedChange(value)
                },
            )
            .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = (rowHeight - 32.dp) / 2),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WeaveRowIcon(icon)
        Spacer(Modifier.width(SettingsRowIconGap))
        Column(modifier = Modifier.weight(1f).animateContentSize(WeaveMotion.quick())) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if ((checked || forceShowSubtitle) && subtitle != null) {
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    translate = translateSubtitle,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        WeaveSwitch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

@Composable
private fun <T> SettingChoiceDialog(
    title: String,
    options: List<T>,
    selected: T,
    label: (T) -> String,
    description: (T) -> String,
    onDismiss: () -> Unit,
    onSelect: (T) -> Unit,
    showSelected: Boolean = true,
    choicesEnabled: Boolean = true,
    summary: @Composable () -> Unit = {},
    extraChoices: @Composable () -> Unit = {},
) {
    WeaveSheet(onDismiss, title = title) {
        Column(Modifier.selectableGroup()) {
                summary()
                options.forEach { option ->
                    // Shared choice row: same selected wash, edge and check as the pickers.
                    WeaveChoiceRow(
                        title = label(option),
                        supporting = description(option),
                        selected = showSelected && option == selected,
                        enabled = choicesEnabled,
                        onClick = { onSelect(option) },
                        modifier = Modifier.padding(vertical = 1.dp),
                    )
                }
                extraChoices()
        }
    }
}
