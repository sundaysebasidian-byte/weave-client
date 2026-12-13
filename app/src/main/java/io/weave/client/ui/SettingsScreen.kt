package io.weave.client.ui

import android.view.WindowManager.LayoutParams
import androidx.activity.compose.LocalActivity
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import io.weave.client.R

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.foundation.horizontalScroll
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.ui.graphics.Brush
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
import androidx.compose.material.icons.rounded.Apps
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.ChevronRight
import androidx.compose.material.icons.rounded.CloudDownload
import androidx.compose.material.icons.rounded.Dns
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Policy
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Route
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.SwapVert
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.SyncAlt
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.testTag
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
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
import io.weave.client.domain.WeaveAppearanceGroup
import io.weave.client.domain.WeavePalette
import io.weave.client.domain.WeaveLanguage
import io.weave.client.ui.LocalWeaveLanguage
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.style.TextOverflow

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
) {
    var showLookExchange by rememberSaveable { mutableStateOf(false) }
    var showTaskerStatus by rememberSaveable { mutableStateOf(false) }
    var showPalette by rememberSaveable { mutableStateOf(false) }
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
    // The category page that is open, if any; it survives rotation and tab switches.
    var openCategory by rememberSaveable { mutableStateOf<String?>(null) }

    var query by rememberSaveable { mutableStateOf("") }
    val uriHandler = LocalUriHandler.current
    val linkNotice = LocalDialogNotice.current
    val focusManager = LocalFocusManager.current
    val lookExchangeLabel = stringResource(R.string.look_exchange)
    val catConnectionSummary = stringResource(R.string.settings_cat_connection)
    val catRoutingSummary = stringResource(R.string.settings_cat_routing)
    val catDiagnosticsSummary = stringResource(R.string.settings_cat_diagnostics)
    val taskerStatusLabel = stringResource(R.string.tasker_status_title)
    val usageGuideLabel = stringResource(R.string.usage_guide)
    val helpLabel = stringResource(R.string.settings_help_category)
    val githubDescription = stringResource(R.string.about_github_description)
    val cannotOpenLink = stringResource(R.string.about_github_unavailable)
    val packagedActive = packagedLanguages?.active
    // Each group is remembered on just the values it shows, so flipping one switch rebuilds and
    // recomposes that group alone instead of every row and tile on the page.
    val appearanceSection = remember(
        preferences.weavePalette, language, languageFollowsSystem, packagedActive, copy, lookExchangeLabel, onPaletteSelected,
    ) {
        SettingsSection(
            key = "appearance",
            title = "外观与语言",
            icon = SettingsCategoryIcons.appearance,
            entries = listOf(
                ThemeEntry(
                    title = "外观",
                    subtitle = listOf(preferences.weavePalette.group.label, preferences.weavePalette.label)
                        .joinToString(" · ", transform = copy),
                    selected = preferences.weavePalette,
                    onSelect = onPaletteSelected,
                    onOpen = { showPalette = true },
                ),
                LinkEntry(Icons.Rounded.SwapVert, lookExchangeLabel, null, keywords = listOf("theme", "palette", "share")) { showLookExchange = true },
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
                    Icons.Rounded.Dns,
                    "DNS",
                    preferences.dnsProfile.label,
                    illustration = SettingsIllustration.DNS,
                    keywords = listOf("DoH", "DoT", "DoQ", "Fake-IP", "Cloudflare", "AdGuard", "Quad9", "Google", "Ali", "Tencent", "resolver"),
                ) { showDnsSettings = true },
                LinkEntry(
                    Icons.Rounded.Speed,
                    "自动节点策略",
                    preferences.automaticStrategy.label,
                    illustration = SettingsIllustration.STRATEGY,
                    keywords = listOf("url-test", "fallback", "load-balance", "auto", "latency"),
                ) {
                    showAutomaticStrategy = true
                },
                LinkEntry(
                    Icons.Rounded.Wifi,
                    "Weave Share",
                    if (preferences.lanSharing) "已开启" else "未开启",
                    illustration = SettingsIllustration.SHARE,
                    keywords = listOf("LAN", "Wi-Fi", "hotspot", "SOCKS5", "HTTP", "share", "proxy"),
                ) { showLanProxy = true },
                LinkEntry(
                    Icons.Rounded.Sync,
                    "自动更新订阅",
                    when (preferences.subscriptionAutoUpdateHours) {
                        0 -> "未开启"
                        else -> "每 ${preferences.subscriptionAutoUpdateHours} 小时"
                    },
                    illustration = SettingsIllustration.UPDATE,
                    keywords = listOf("subscription", "refresh", "schedule", "Wi-Fi"),
                ) { showAutoUpdate = true },
            ),
        )
    }
    val protectionSection = remember(
        preferences.reconnectAfterBoot, preferences.blockUdpStun, onOpenPrivacyObservatory, onBlockUdpStunChanged,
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
                    Icons.Rounded.Visibility,
                    "网络与隐私检测",
                    null,
                    keywords = listOf("WebRTC", "IP", "DNS", "leak", "speed", "privacy", "browser"),
                    onClick = onOpenPrivacyObservatory,
                ),
                LinkEntry(
                    Icons.Rounded.Bolt,
                    "Always-on 与断网保护",
                    if (preferences.reconnectAfterBoot) "重启解锁后尝试重连" else null,
                    keywords = listOf("Always-on", "kill-switch", "boot", "reconnect", "lockdown"),
                ) { showAlwaysOn = true },
                LinkEntry(
                    Icons.Rounded.Security,
                    "安全与隐私",
                    null,
                    keywords = listOf("Keystore", "AES", "telemetry", "privacy", "security"),
                ) { showSecurityDetails = true },
                // The caveat shows only while the switch is on, when it actually applies.
                ToggleEntry(
                    Icons.Rounded.Block,
                    "阻止 UDP STUN",
                    "降低 WebRTC 暴露风险；可能影响音视频通话",
                    preferences.blockUdpStun,
                    onBlockUdpStunChanged,
                    keywords = listOf("WebRTC", "STUN", "UDP", "leak", "3478"),
                ),
            ),
        )
    }
    val dataSection = remember(onOpenBackup, onOpenLanTransfer) {
        SettingsSection(
            key = "data",
            title = "数据管理",
            icon = SettingsCategoryIcons.data,
            entries = listOf(
                LinkEntry(Icons.Rounded.Lock, "备份与恢复", null, keywords = listOf("backup", "restore", "export", "import"), onClick = onOpenBackup),
                LinkEntry(Icons.Rounded.SyncAlt, "订阅互传", null, keywords = listOf("LAN", "transfer", "QR", "sync"), onClick = onOpenLanTransfer),
            ),
        )
    }
    // Less common settings live on their own category pages. Each tile states what is inside
    // and which of its switches are on, so nothing important is hidden behind the tile.
    val connectionSection = remember(
        preferences.ipv6Mode, preferences.strategyScope, preferences.bootstrapDns, preferences.bypassDirectApps,
        preferences.systemHttpProxy, catConnectionSummary, onBypassDirectAppsChanged, onSystemHttpProxyChanged,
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
                LinkEntry(Icons.Rounded.SwapVert, "策略组范围", preferences.strategyScope.label, keywords = listOf("strategy", "group", "scope")) { showStrategyScope = true },
                LinkEntry(Icons.Rounded.Dns, "引导 DNS", preferences.bootstrapDns.label, keywords = listOf("bootstrap", "DNS", "DoH", "DoT")) {
                    showBootstrapDns = true
                },
                ToggleEntry(
                    Icons.Rounded.Apps, "直连应用绕过 VPN", "选为直连的应用不进入隧道；Always-on 阻断时可能无法联网",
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
    val routingSection = remember(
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
                LinkEntry(Icons.Rounded.Tune, "高级路由", null, keywords = listOf("priority", "order", "routing")) { showRoutingDetails = true },
                LinkEntry(Icons.Rounded.SwapVert, routingPresetLabel, null, keywords = listOf("YAML", "preset", "profile"), onClick = onOpenRoutingPresets),
                ToggleEntry(
                    Icons.Rounded.Language, "国内智能直连", null,
                    preferences.domesticDirect, onDomesticDirectChanged,
                    keywords = listOf("GeoIP", "GeoSite", "CN", "China", "direct"),
                ),
                LinkEntry(Icons.Rounded.Tune, "本地域名 / IP 规则", null, keywords = listOf("domain", "CIDR", "IP", "rule"), onClick = onOpenLocalRouteRules),
                LinkEntry(Icons.Rounded.CloudDownload, "远程规则集", null, keywords = listOf("rule-set", "HTTPS", "classical"), onClick = onOpenRuleSets),
                LinkEntry(Icons.Rounded.Route, "自定义策略组与链式代理", null, keywords = listOf("chain", "relay", "group", "dialer"), onClick = onOpenCustomGroups),
                LinkEntry(Icons.Rounded.Policy, "离线策略包", null, keywords = listOf("policy", "JSON", "offline"), onClick = onOpenPolicyPacks),
            ),
        )
    }
    val diagnosticsSection = remember(
        catDiagnosticsSummary, taskerStatusLabel, onOpenConnections, onOpenLogs, onOpenRecoveryCenter,
    ) {
        SettingsSection(
            key = "diagnostics",
            title = "诊断",
            icon = SettingsCategoryIcons.diagnostics,
            summary = catDiagnosticsSummary,
            entries = listOf(
                LinkEntry(Icons.Rounded.SwapVert, "实时连接", null, keywords = listOf("connections", "traffic", "active", "活跃连接"), onClick = onOpenConnections),
                LinkEntry(Icons.Rounded.Info, "内核日志", null, keywords = listOf("logs", "Mihomo", "debug"), onClick = onOpenLogs),
                LinkEntry(Icons.Rounded.Lock, "恢复中心", null, keywords = listOf("recovery", "safe-mode", "rollback"), onClick = onOpenRecoveryCenter),
                LinkEntry(Icons.Rounded.Settings, taskerStatusLabel, null, keywords = listOf("Tasker", "automation", "URI")) { showTaskerStatus = true },
            ),
        )
    }
    val helpSection = remember(quickStartReducedMotion, usageGuideLabel, helpLabel, onOpenQuickStart, onQuickStartMotionChanged) {
        SettingsSection(
            key = "help",
            title = helpLabel,
            icon = SettingsCategoryIcons.help,
            activeTitles = listOfNotNull("减弱引导动画".takeIf { quickStartReducedMotion }),
            entries = listOf(
                LinkEntry(Icons.Rounded.AutoAwesome, "新手引导", null, keywords = listOf("quick-start", "onboarding"), onClick = onOpenQuickStart),
                // Sits beside the guide it changes rather than on the main page.
                ToggleEntry(Icons.Rounded.AutoAwesome, "减弱引导动画", null, quickStartReducedMotion, onQuickStartMotionChanged, keywords = listOf("motion", "animation")),
                LinkEntry(Icons.Rounded.Info, usageGuideLabel, null, keywords = listOf("guide", "help")) { showGuide = true },
            ),
        )
    }
    val aboutSection = remember(githubDescription, cannotOpenLink, onOpenAppUpdates, onShowVpnDisclosure, uriHandler, linkNotice) {
        SettingsSection(
            key = "about",
            title = "关于",
            icon = Icons.Rounded.Info,
            entries = listOf(
                LinkEntry(Icons.Rounded.CloudDownload, "应用更新", null, keywords = listOf("update", "release", "APK"), onClick = onOpenAppUpdates),
                LinkEntry(
                    Icons.Rounded.Policy,
                    "开源许可与第三方组件",
                    "Weave ${BuildConfig.VERSION_NAME}",
                    translateSubtitle = false,
                    keywords = openSourceDetailsSearchAliases,
                ) { showOpenSourceDetails = true },
                LinkEntry(Icons.Rounded.Security, "VPN 数据路径说明", null, keywords = listOf("VPN", "disclosure", "privacy"), onClick = onShowVpnDisclosure),
                LinkEntry(
                    Icons.Rounded.Star, "GitHub", githubDescription, translateSubtitle = false,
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
    // While searching, every group shows only its matching rows, and category pages open flat so
    // a match is never hidden behind a row that opens a page.
    val shown = remember(searchWords, searchIndex) {
        if (!searching) emptyList() else searchIndex.value.mapNotNull { it.filter(searchWords) }
    }
    // Only a single in-app destination may open from the keyboard search action.
    val onlyMatch = if (searching) shown.singleOrNull()?.entries?.singleOrNull() else null
    val submitSearch = {
        focusManager.clearFocus()
        when (onlyMatch) {
            is LinkEntry -> if (onlyMatch.allowImeOpen) onlyMatch.onClick() else Unit
            is ThemeEntry -> onlyMatch.onOpen()
            // A switch changes something, so it still needs a deliberate tap.
            is ToggleEntry, null -> Unit
        }
    }
    // Shortcut entries are rendered from the same objects as search and the connection page.
    val categories = remember(connectionSection, dnsSection, routingSection, protectionSection, diagnosticsSection, appearanceSection, dataSection, helpSection) {
        listOf(
            connectionSection.copy(entries = dnsSection.entries + connectionSection.entries),
            routingSection, protectionSection, diagnosticsSection, appearanceSection, dataSection, helpSection,
        )
    }
    val pages = remember(categories, aboutSection) { categories + aboutSection }
    val category = remember(pages, openCategory, searching) {
        pages.firstOrNull { it.key == openCategory }?.takeUnless { searching }
    }
    val clearSearchFocus = remember(focusManager) { { focusManager.clearFocus() } }
    BackHandler(enabled = category != null || searching) {
        if (searching) {
            query = ""
            focusManager.clearFocus()
        } else {
            openCategory = null
        }
    }

    // The main page keeps its scroll offset while a category page is open; every newly opened
    // category page starts at its top.
    val mainListState = rememberSmoothLazyListState()
    var handledReselect by remember { mutableIntStateOf(reselectRevision) }
    LaunchedEffect(reselectRevision) {
        if (reselectRevision != handledReselect) {
            handledReselect = reselectRevision
            openCategory = null
            query = ""
            focusManager.clearFocus()
            mainListState.animateScrollToItem(0)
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
    val configuration = LocalConfiguration.current
    val shortLandscape = configuration.screenHeightDp < 460 &&
        configuration.screenWidthDp > configuration.screenHeightDp
    val shortSearch = imeInset > 0.dp && configuration.screenHeightDp < 460
    // In 568 × 320 landscape, the status bar and IME leave just 82dp. Keep the field in
    // its original composition while lifting the first matching row alongside it.
    val splitSearch = shortSearch && shortLandscape && configuration.screenWidthDp >= 440
    val firstMatch = if (splitSearch) shown.firstOrNull()?.entries?.firstOrNull() else null
    LaunchedEffect(searchTerm, splitSearch) {
        if (searching || splitSearch) hubListState.scrollToItem(0)
    }
    val bottomPadding = contentPadding.calculateBottomPadding()
    val listPadding = PaddingValues(
        top = statusInset + WeaveUiTokens.screenTop,
        bottom = 24.dp,
    )
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // A category page pushes in from the trailing edge and slides back out the way it came, like
    // a page in a navigation stack, instead of the list swapping its rows in place.
    androidx.compose.animation.AnimatedContent(
        targetState = category?.key,
        transitionSpec = {
            val forward = when {
                initialState == null -> true
                targetState == null -> false
                else -> pages.indexOfFirst { it.key == targetState } > pages.indexOfFirst { it.key == initialState }
            }
            val sign = (if (forward) 1 else -1) * (if (rtl) -1 else 1)
            val slide = tween<androidx.compose.ui.unit.IntOffset>(WeaveMotion.EMPHASIZED_MS, easing = androidx.compose.animation.core.FastOutSlowInEasing)
            (
                androidx.compose.animation.slideInHorizontally(slide) { width -> sign * width / 4 } +
                    androidx.compose.animation.fadeIn(tween(WeaveMotion.STANDARD_MS, delayMillis = 40))
                ) togetherWith (
                androidx.compose.animation.slideOutHorizontally(slide) { width -> -sign * width / 6 } +
                    androidx.compose.animation.fadeOut(tween(WeaveMotion.QUICK_MS))
                )
        },
        contentKey = { it },
        label = "settings-page",
    ) { pageKey ->
        val page = pages.firstOrNull { it.key == pageKey }
        if (page != null) {
            val pageState = rememberSmoothLazyListState()
            // Keep navigation and title in a single row outside the scrollable viewport.
            Column(Modifier.fillMaxSize().padding(top = statusInset, bottom = bottomPadding)) {
                SettingsCategoryHeader(page) { openCategory = null }
                if (page.key != aboutSection.key && !shortLandscape) {
                    SettingsCategoryStrip(categories, page.key) { openCategory = it }
                }
                LazyColumn(
                    state = pageState,
                    modifier = Modifier
                        .weaveScrollRefreshRate(pageState)
                        .testTag("settings-list")
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(top = 8.dp, bottom = 24.dp),
                ) {
                    item(key = "category-${page.key}-rows", contentType = "settings-group") {
                        SettingsGroup { SettingEntries(page.entries) }
                    }
                }
            }
            return@AnimatedContent
        }
        if (shortLandscape) PreventSettingsImePan()
        LazyColumn(
            state = hubListState,
            modifier = Modifier
                .weaveScrollRefreshRate(hubListState)
                .then(if (compactSearch) Modifier else Modifier.weaveCompactTitle("设置", hubListState))
                .padding(
                    top = if (compactSearch) statusInset else 0.dp,
                    bottom = maxOf(imeInset, bottomPadding),
                )
                .testTag("settings-list")
                .fillMaxSize(),
            contentPadding = if (compactSearch) PaddingValues(top = 4.dp, bottom = 12.dp) else listPadding,
            verticalArrangement = Arrangement.spacedBy(if (compactSearch) 6.dp else WeaveUiTokens.sectionGap),
        ) {
            entranceItem("settings", "header", 0, contentType = "settings-header") {
                Column(modifier = Modifier.padding(top = if (compactSearch) 0.dp else 20.dp)) {
                    if (!compactSearch) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 24.dp, end = WeaveUiTokens.screenHorizontal),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                "设置",
                                style = if (LocalDensity.current.fontScale >= 1.5f) MaterialTheme.typography.titleLarge
                                    else MaterialTheme.typography.displaySmall.copy(fontWeight = FontWeight.Medium),
                                modifier = Modifier.weight(1f).semantics { heading() },
                            )
                            IconButton(
                                onClick = {
                                    focusManager.clearFocus()
                                    openCategory = aboutSection.key
                                },
                                modifier = Modifier
                                    .size(WeaveUiTokens.minTouchTarget)
                                    .testTag("settings-about"),
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(36.dp)
                                        .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Icon(Icons.Rounded.Info, contentDescription = localizedContentDescription("关于"))
                                }
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                    }
                    SettingsSearchRow(
                        query = query,
                        onQueryChange = { query = boundedSearchInput(it, 60) },
                        onSearch = submitSearch,
                        inlineResult = if (firstMatch == null) null else {
                            {
                                SettingsGroup {
                                    SettingEntries(listOf(firstMatch), forceShowToggleSubtitles = true, beforeAction = clearSearchFocus)
                                }
                            }
                        },
                    )
                }
            }
            if (!searching) {
                item(key = "shortcuts", contentType = "settings-shortcuts") {
                    SettingsShortcuts(dnsSection.entries.filterIsInstance<LinkEntry>(), preferences)
                }
            }
            // Results respond to each keystroke without waiting for the page entrance animation.
            shown.forEachIndexed { index, section ->
                val entries = if (index == 0 && firstMatch != null) section.entries.drop(1) else section.entries
                if (entries.isEmpty()) return@forEachIndexed
                item(key = section.key, contentType = "settings-group") {
                    SettingsGroup(title = section.title.takeUnless { shortSearch }) {
                        // A tapped result closes the keyboard first, so the dialog it opens is not
                        // squeezed above the keyboard and the keyboard does not pop back afterwards.
                        SettingEntries(
                            entries,
                            forceShowToggleSubtitles = searching,
                            beforeAction = if (searching) clearSearchFocus else null,
                        )
                    }
                }
            }
            if (!searching) {
                entranceItem("settings", "categories", shown.size + 1, contentType = "settings-categories") {
                    SettingsCategoryList(categories) {
                        focusManager.clearFocus()
                        openCategory = it
                    }
                }
                // Only while there is something to do: with notifications on, the card was a line of
                // status text with no action at the end of the page.
                if (!notificationsEnabled) {
                    entranceItem("settings", "notifications", shown.size + 2, contentType = "settings-notifications") {
                        Box(Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal)) {
                            NotificationStatusCard(notificationsEnabled, onRequestNotifications)
                        }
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
        )
    }
    if (showLookExchange) AppearanceExchangeDialog(preferences.weavePalette, onPaletteSelected) { showLookExchange = false }
    if (showTaskerStatus) TaskerStatusDialog { showTaskerStatus = false }
    if (showPalette) {
        AppearanceChoiceDialog(
            selected = preferences.weavePalette,
            onDismiss = { showPalette = false },
            onSelect = {
                onPaletteSelected(it)
                showPalette = false
            },
        )
    }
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
            description = { it?.description ?: "使用手机的系统语言；也可在系统“应用语言”中单独设置" },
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
                    CircularProgressIndicator(modifier = Modifier.padding(8.dp).size(16.dp), strokeWidth = 2.dp)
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
        LanProxySharingDialog(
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
        WeaveDialog(
            onDismissRequest = { showAlwaysOn = false },
            title = { Text("Always-on 与断网保护") },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text("在 Android 的 VPN 设置中选择 Weave 和始终开启。可同时启用无 VPN 时阻止连接。")
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = WeaveUiTokens.minTouchTarget)
                            .toggleable(
                                value = preferences.reconnectAfterBoot,
                                role = Role.Switch,
                                onValueChange = onReconnectAfterBootChanged,
                            ),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("重启解锁后尝试重连", modifier = Modifier.weight(1f))
                        WeaveSwitch(checked = preferences.reconnectAfterBoot, onCheckedChange = null)
                    }
                    Text("系统没有始终开启选项时，可尝试恢复上次连接。手动断开后不会恢复。系统限制重连时，也不会阻止其他网络流量。")
                }
            },
            confirmButton = { TextButton(onClick = onOpenVpnSettings) { Text("打开 VPN 设置") } },
            dismissButton = { TextButton(onClick = { showAlwaysOn = false }) { Text("完成") } },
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
        InformationDialog(
            title = "安全与隐私",
            sections = listOf(
                "本机存储" to "订阅地址和正文使用 Android Keystore AES-256-GCM 加密；敏感文件不参与系统备份。",
                "运行时" to "配置只在应用私有目录中短期解密，断开或失败后清理。应用不启用外部控制端口。",
                "网络" to "订阅只接受 HTTPS 或你主动选择的本地文件；DNS 使用 DoH/DoT，应用自发的 53、853 和已知公共 DoH 旁路会被拒绝。",
                "系统断网保护" to stringResource(R.string.settings_vpn_lock),
                "遥测" to "当前版本没有广告、统计或第三方崩溃上报 SDK，也不上传访问域名、节点地址和应用规则。",
                "本地发行边界" to DistributionProfile.disclosure,
                "责任边界" to "你选择的订阅提供方和代理节点仍可能看到来源 IP、连接时间与部分流量元数据。",
            ),
            onDismiss = { showSecurityDetails = false },
        )
    }
    if (showGuide) {
        UsageGuideDialog(
            onDismiss = { showGuide = false },
            onConnect = { showGuide = false; openCategory = null; onGuideConnect() },
            onRoutes = { showGuide = false; openCategory = null; onGuideRoutes() },
            onPrivacy = { showGuide = false; onOpenPrivacyObservatory() },
            onShare = { showGuide = false; showLanProxy = true },
            onDns = { showGuide = false; showDnsSettings = true },
            onBackup = { showGuide = false; onOpenBackup() },
        )
    }
    if (showOpenSourceDetails) {
        InformationDialog(
            title = "Weave ${BuildConfig.VERSION_NAME}",
            header = { BundledCoreVersion() },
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
        InformationDialog(
            title = "路由优先级",
            sections = listOf(
                "1 · 应用规则" to "固定节点、自动策略、直连或阻止。应用选择始终优先。",
                "2 · 本地域名 / IP" to "本机加密保存的域名、关键词和 CIDR 规则；不联网、不上传，可由路由解释预览。",
                "3 · 远程规则集" to "你添加的 HTTPS 规则集，下载后逐条校验并记录 SHA-256；只在手动刷新时联网。",
                "4 · 国内智能直连" to "默认使用 APK 内固定并校验哈希的 GeoIP / GeoSite 数据；关闭后恢复全量代理，不静默联网更新。",
                "5 · 默认出口" to "未命中前面规则的流量使用连接页选择的订阅、节点或自定义策略组。",
                "变更安全" to "候选配置先由内核解析验证；失败时保留上一份可用配置。",
            ),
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
        return if (entries.isEmpty()) null else section.copy(entries = entries, icon = null)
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

private val SettingEntry.rowIcon: ImageVector?
    get() = when (this) {
        is LinkEntry -> icon
        is ToggleEntry -> icon
        is ThemeEntry -> null
    }

private data class LinkEntry(
    val icon: ImageVector,
    override val title: String,
    override val subtitle: String?,
    val translateSubtitle: Boolean = true,
    override val keywords: List<String> = emptyList(),
    val allowImeOpen: Boolean = true,
    val illustration: SettingsIllustration? = null,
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
    val selected: WeavePalette,
    val onSelect: (WeavePalette) -> Unit,
    val onOpen: () -> Unit,
) : SettingEntry {
    override val keywords: List<String> = listOf("theme", "dark", "light", "palette", "color")

    override val searchSources: List<String>
        get() = listOf(title, subtitle) + WeavePalette.entries.map { it.label }
}

/** A group of rows; with an [icon] it is a category opened as its own page from a tile. */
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
private fun ColumnScope.SettingEntries(
    entries: List<SettingEntry>,
    forceShowToggleSubtitles: Boolean = false,
    /** Runs before any row action, e.g. to close the search keyboard. */
    beforeAction: (() -> Unit)? = null,
) {
    entries.forEachIndexed { index, entry ->
        if (index > 0) SettingsRowDivider()
        when (entry) {
            is LinkEntry -> LinkSetting(
                entry.icon, entry.title, entry.subtitle, translateSubtitle = entry.translateSubtitle,
                onClick = if (beforeAction == null) entry.onClick else { { beforeAction(); entry.onClick() } },
            )
            is ToggleEntry -> ToggleSetting(
                entry.icon, entry.title, entry.subtitle, entry.checked,
                if (beforeAction == null) entry.onCheckedChange else { { value: Boolean -> beforeAction(); entry.onCheckedChange(value) } },
                forceShowSubtitle = forceShowToggleSubtitles,
            )
            is ThemeEntry -> ThemeSetting(
                if (beforeAction == null) entry else entry.copy(
                    onSelect = { palette: WeavePalette -> beforeAction(); entry.onSelect(palette) },
                    onOpen = { beforeAction(); entry.onOpen() },
                ),
            )
        }
    }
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
) {
    // Top-align the field even when a translated result wraps onto several lines.
    Row(Modifier.fillMaxWidth()) {
        Box(Modifier.weight(0.46f).padding(top = if (inlineResult != null) 4.dp else 0.dp)) {
            LibrarySearchField("搜索设置", "settings-search", query, onQueryChange, onSearch)
        }
        if (inlineResult != null) Box(Modifier.weight(0.54f)) { inlineResult() }
    }
}

/**
 * Appearance as a row with every palette inline: a tap on a swatch applies it, a tap on the row
 * opens the full list with descriptions.
 */
@Composable
private fun ThemeSetting(entry: ThemeEntry) {
    val scheme = MaterialTheme.colorScheme
    val language = LocalWeaveLanguage.current
    val scrollState = rememberScrollState()
    val density = LocalDensity.current
    LaunchedEffect(entry.selected) {
        val index = WeavePalette.entries.indexOf(entry.selected)
        if (index > 0) {
            val targetPx = with(density) { (index * 54).dp.roundToPx() }
            if (scrollState.maxValue > 0 && (targetPx < scrollState.value || targetPx > scrollState.value + 160)) {
                scrollState.animateScrollTo(targetPx.coerceAtMost(scrollState.maxValue))
            }
        }
    }
    Column {
        LinkSetting(Icons.Rounded.AutoAwesome, entry.title, entry.subtitle, translateSubtitle = false, onClick = entry.onOpen)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(scrollState)
                // 48dp targets around 34dp circles; the first circle's edge lines up with the title.
                .padding(start = WeaveUiTokens.rowHorizontal + SettingsRowIconBox + SettingsRowIconGap - 7.dp, end = WeaveUiTokens.rowHorizontal, bottom = 11.dp)
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val minimalCount = MinimalPalettes.size
            WeavePalette.entries.forEachIndexed { index, palette ->
                if (index == minimalCount) {
                    Box(
                        Modifier
                            .padding(horizontal = 2.dp)
                            .width(1.dp)
                            .height(20.dp)
                            .background(scheme.outlineVariant.copy(alpha = 0.6f)),
                    )
                }
                val selected = palette == entry.selected
                val ring by androidx.compose.animation.core.animateFloatAsState(
                    if (selected) 1f else 0f,
                    WeaveMotion.quick(),
                    label = "swatch-ring",
                )
                val (paper, ink) = swatchPair(palette)
                val swatchLabel = remember(palette, language) { localizeWeaveText(palette.label, language) }
                Box(
                    modifier = Modifier
                        .size(WeaveUiTokens.minTouchTarget)
                        .clip(CircleShape)
                        .selectable(selected = selected, role = Role.RadioButton) { entry.onSelect(palette) }
                        .semantics { contentDescription = swatchLabel }
                        .testTag("settings-swatch-${palette.name}"),
                    contentAlignment = Alignment.Center,
                ) {
                    androidx.compose.foundation.Canvas(Modifier.size(42.dp)) {
                        val r = 17.dp.toPx()
                        if (ring > 0f) {
                            drawCircle(
                                scheme.primary.copy(alpha = ring),
                                radius = r + 4.dp.toPx() - (1f - ring) * 2.dp.toPx(),
                                style = androidx.compose.ui.graphics.drawscope.Stroke(1.5.dp.toPx()),
                            )
                        }
                        drawCircle(paper, radius = r)
                        drawArc(
                            ink,
                            startAngle = -45f,
                            sweepAngle = 180f,
                            useCenter = true,
                            topLeft = androidx.compose.ui.geometry.Offset(center.x - r, center.y - r),
                            size = androidx.compose.ui.geometry.Size(r * 2, r * 2),
                        )
                        drawCircle(scheme.onSurface.copy(alpha = 0.16f), radius = r, style = androidx.compose.ui.graphics.drawscope.Stroke(0.5.dp.toPx()))
                    }
                }
            }
        }
    }
}

/** Paper and ink of each palette, the two colors its swatch splits between. */
private fun swatchPair(palette: WeavePalette): Pair<Color, Color> = when (palette) {
    // Half light canvas, half graphite: the swatch shows both modes it switches between.
    WeavePalette.MINIMAL_SYSTEM -> Color(0xFFF4F6F8) to Color(0xFF0C0D10)
    WeavePalette.MINIMAL_LIGHT -> Color(0xFFF4F6F8) to Color(0xFF2F4858)
    WeavePalette.MINIMAL_DARK -> Color(0xFF0C0D10) to Color(0xFFE4E8ED)
    WeavePalette.MINIMAL_WHITE_GREEN -> Color.White to Color(0xFF2C6E16)
    WeavePalette.MINIMAL_PAPER -> Color.White to Color(0xFF171717)
    WeavePalette.IMPRESSION_SUNRISE -> Color(0xFFF2ECE2) to Color(0xFFDF9A7D)
    WeavePalette.WATER_LILIES -> Color(0xFFEDF1EE) to Color(0xFF97BDB5)
    WeavePalette.POPPY_FIELD -> Color(0xFFF3ECE3) to Color(0xFFD88970)
    WeavePalette.TWILIGHT_GARDEN -> Color(0xFFF0EBF0) to Color(0xFF9CAFC0)
}

@Composable
private fun SettingsGroup(
    title: String? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (title != null) WeaveSectionHeading(title)
        LiquidGlassPanel(
            modifier = Modifier
                .padding(horizontal = WeaveUiTokens.screenHorizontal)
                .fillMaxWidth(),
            shape = RoundedCornerShape(WeaveUiTokens.panelRadius),
        ) {
            Column(content = content)
        }
    }
}

@Composable
private fun SettingsCategoryHeader(section: SettingsSection, onBack: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)
            .padding(start = 12.dp, end = WeaveUiTokens.screenHorizontal),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier.size(WeaveUiTokens.minTouchTarget).testTag("settings-category-back"),
        ) {
            Box(
                modifier = Modifier
                    .size(36.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHigh, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = localizedContentDescription("返回"),
                    tint = MaterialTheme.colorScheme.onSurface,
                )
            }
        }
        Spacer(Modifier.width(10.dp))
        Text(
            section.title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).semantics { heading() }.testTag("settings-category-title"),
        )
    }
}

/** Sibling navigation replaces the category in place. Back always returns to the same hub position. */
@Composable
private fun SettingsCategoryStrip(categories: List<SettingsSection>, current: String, onOpen: (String) -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    val step = WeaveUiTokens.minTouchTarget
    val rim = weaveRimBrush()
    val track = if (isGraphite()) Modifier.graphiteSunken(CircleShape, Graphite.sunken) else
        Modifier.clip(CircleShape).background(scheme.surfaceVariant.copy(alpha = 0.72f))
            .border(0.5.dp, scheme.outlineVariant.copy(alpha = 0.5f), CircleShape)
    LaunchedEffect(current, scroll.maxValue) {
        val index = categories.indexOfFirst { it.key == current }
        val middle = with(density) { step.toPx() * (index + 0.5f) }
        scroll.scrollTo((middle - scroll.viewportSize / 2f).toInt().coerceIn(0, scroll.maxValue))
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal)
            .then(track)
            .horizontalScroll(scroll).selectableGroup(),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        categories.forEach { category ->
            val active = current == category.key
            val icon = category.icon ?: return@forEach
            val interaction = remember { MutableInteractionSource() }
            val disc = if (active) Modifier.shadow(1.5.dp, CircleShape)
                .background(scheme.surface, CircleShape).border(0.75.dp, rim, CircleShape) else Modifier
            Box(
                Modifier.size(step).pressScale(interaction, 0.91f).clip(CircleShape)
                    .selectable(
                        selected = active, role = Role.Tab, onClick = { onOpen(category.key) },
                        interactionSource = interaction, indication = androidx.compose.foundation.LocalIndication.current,
                    )
                    .testTag("settings-jump-${category.key}"),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(38.dp).then(disc),
                    contentAlignment = Alignment.Center) {
                    Icon(icon, localizedContentDescription(category.title),
                        tint = if (active) scheme.primary else scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun SettingsShortcuts(entries: List<LinkEntry>, preferences: NetworkPreferences) {
    val density = LocalDensity.current
    val scheme = MaterialTheme.colorScheme
    val tileShape = RoundedCornerShape(21.dp)
    val graphite = isGraphite()
    val raisedTone = Graphite.raised
    val rim = weaveRimBrush()
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = WeaveUiTokens.screenHorizontal)) {
        val columns = if (maxWidth >= 330.dp && density.fontScale <= 1.16f) 2 else 1
        Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
            entries.chunked(columns).forEach { group ->
                Row(Modifier.height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                    group.forEach { entry ->
                        val interaction = remember { MutableInteractionSource() }
                        val accent = when (entry.illustration) {
                            SettingsIllustration.STRATEGY -> scheme.secondary
                            SettingsIllustration.UPDATE -> scheme.tertiary
                            else -> scheme.primary
                        }
                        val fill = remember(scheme, accent) {
                            Brush.linearGradient(
                                0f to scheme.surface,
                                0.46f to lerp(scheme.surface, accent, 0.025f),
                                1f to lerp(scheme.surface, accent, 0.115f),
                            )
                        }
                        Row(
                            modifier = Modifier.weight(1f).fillMaxHeight()
                                .heightIn(min = 76.dp)
                                .pressScale(interaction, pressedScale = 0.96f)
                                .then(
                                    if (graphite) Modifier.graphiteRaised(tileShape, lerp(raisedTone, accent, 0.04f))
                                    else Modifier.shadow(1.dp, tileShape).clip(tileShape).background(fill).border(0.7.dp, rim, tileShape),
                                )
                                .clickable(interaction, androidx.compose.foundation.LocalIndication.current,
                                    role = Role.Button, onClick = entry.onClick)
                                .padding(start = 14.dp, end = 8.dp, top = 10.dp, bottom = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(entry.title, fontSize = 14.sp, lineHeight = 19.sp, fontWeight = FontWeight.SemiBold)
                                entry.subtitle?.let { Text(it, color = scheme.onSurfaceVariant, fontSize = 13.sp, lineHeight = 18.sp) }
                            }
                            if (density.fontScale < 1.7f) entry.illustration?.let { ShortcutEngraving(it, preferences) }
                        }
                    }
                }
            }
        }
    }
}

/**
 * Each directory row opens its category page. A dot marks a page with a switch turned
 * on, and the switches it means are read out to TalkBack.
 */
@Composable
private fun SettingsCategoryList(categories: List<SettingsSection>, onOpen: (String) -> Unit) {
    if (categories.isEmpty()) return
    SettingsGroup {
        categories.forEachIndexed { index, section ->
            if (index > 0) SettingsRowDivider(inset = 42.dp)
            SettingsCategoryRow(section) { onOpen(section.key) }
        }
    }
}

@Composable
private fun SettingsCategoryRow(section: SettingsSection, onClick: () -> Unit) {
    val copy = rememberAppOwnedCopy()
    val icon = section.icon ?: return
    val interaction = remember { MutableInteractionSource() }
    val active = section.activeTitles.isNotEmpty()
    val activeDescription = remember(section.activeTitles, copy) {
        section.activeTitles.joinToString(" · ", transform = copy)
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .pressScale(interaction, pressedScale = 0.985f)
            .clickable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { if (active) stateDescription = activeDescription }
            .testTag("settings-category-${section.key}")
            .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val scheme = MaterialTheme.colorScheme
        val accent = when (section.key) {
            "protection", "routing" -> scheme.secondary
            "appearance", "help" -> scheme.tertiary
            else -> scheme.primary
        }
        Box(
            Modifier.size(30.dp).background(accent.copy(alpha = 0.095f), RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(icon, null, tint = accent, modifier = Modifier.size(19.dp))
        }
        Spacer(Modifier.width(12.dp))
        Text(section.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        if (active) {
            Box(
                Modifier.padding(end = 8.dp).size(14.dp).background(scheme.secondary.copy(alpha = 0.13f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Box(Modifier.size(6.dp).background(scheme.secondary, CircleShape))
            }
        }
        val theme = section.entries.firstOrNull() as? ThemeEntry
        if (theme != null) {
            val description = copy(theme.title) + " · " + theme.subtitle
            Box(Modifier.size(width = 64.dp, height = 48.dp).clip(CircleShape)
                .testTag("settings-palette-shortcut")
                .clickable(role = Role.Button, onClick = theme.onOpen)
                .semantics { contentDescription = description }, contentAlignment = Alignment.Center) {
                PaletteSwatch(theme.selected, layered = true)
            }
        }
        Icon(
            Icons.Rounded.ChevronRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.7f),
            modifier = Modifier.size(WeaveUiTokens.iconSize).graphicsLayer { scaleX = if (rtl) -1f else 1f },
        )
    }
}

/** Rows' leading icons share one column; dividers start where the row text starts. */
private val SettingsRowIconBox = 24.dp
private val SettingsRowIconGap = 14.dp

@Composable
private fun SettingsRowDivider(inset: androidx.compose.ui.unit.Dp = SettingsRowIconBox + SettingsRowIconGap) {
    HorizontalDivider(
        modifier = Modifier.padding(start = WeaveUiTokens.rowHorizontal + inset),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f),
    )
}

/** A plain line icon, like the leading glyphs of a phone's own settings list. */
@Composable
private fun SettingRowIcon(icon: ImageVector) {
    Box(modifier = Modifier.size(SettingsRowIconBox), contentAlignment = Alignment.Center) {
        Icon(
            icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
            modifier = Modifier.size(22.dp),
        )
    }
}

@Composable
internal fun LinkSetting(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    translateSubtitle: Boolean = true,
    onClick: (() -> Unit)? = null,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WeaveUiTokens.rowMinHeight)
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
            .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = WeaveUiTokens.rowVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingRowIcon(icon)
        Spacer(Modifier.width(SettingsRowIconGap))
        if (subtitle == null) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.weight(1f))
        } else {
            androidx.compose.ui.layout.Layout(
                modifier = Modifier.weight(1f),
                content = {
                    Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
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
private fun ToggleSetting(
    icon: ImageVector,
    title: String,
    subtitle: String?,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    forceShowSubtitle: Boolean = false,
) {
    val haptics = androidx.compose.ui.platform.LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    // The whole row is one switch target, so TalkBack announces a single control and the
    // thumb never competes with the row for the same touch.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .pressScale(interaction, 0.985f)
            .toggleable(
                interactionSource = interaction,
                indication = androidx.compose.foundation.LocalIndication.current,
                value = checked,
                role = Role.Switch,
                onValueChange = { value ->
                    haptics.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
                    onCheckedChange(value)
                },
            )
            .padding(horizontal = WeaveUiTokens.rowHorizontal, vertical = WeaveUiTokens.rowVertical),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        SettingRowIcon(icon)
        Spacer(Modifier.width(SettingsRowIconGap))
        Column(modifier = Modifier.weight(1f).animateContentSize(WeaveMotion.quick())) {
            Text(title, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            if ((checked || forceShowSubtitle) && subtitle != null) {
                Text(
                    subtitle,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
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
    WeaveDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.Bold) },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState())
                    .selectableGroup(),
            ) {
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
                        trailing = if (option is WeavePalette) {
                            { PaletteSwatch(option) }
                        } else {
                            null
                        },
                    )
                }
                extraChoices()
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun AppearanceChoiceDialog(
    selected: WeavePalette,
    onDismiss: () -> Unit,
    onSelect: (WeavePalette) -> Unit,
) {
    val minimal = MinimalPalettes
    val art = ArtPalettes
    WeaveDialog(
        onDismissRequest = onDismiss,
        title = { Text("外观", fontWeight = FontWeight.Bold) },
        text = {
            LazyColumn(
                modifier = Modifier
                    .heightIn(max = 520.dp)
                    .selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                item { AppearanceGroupLabel(WeaveAppearanceGroup.MINIMAL.label) }
                items(
                    items = minimal,
                    key = { it.name },
                    contentType = { "appearance-option" },
                ) { option ->
                    AppearanceOptionRow(
                        option = option,
                        selected = option == selected,
                        onClick = { onSelect(option) },
                    )
                }
                item {
                    Spacer(Modifier.height(10.dp))
                    AppearanceGroupLabel(WeaveAppearanceGroup.ART.label)
                }
                items(
                    items = art,
                    key = { it.name },
                    contentType = { "appearance-option" },
                ) { option ->
                    AppearanceOptionRow(
                        option = option,
                        selected = option == selected,
                        onClick = { onSelect(option) },
                    )
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        },
    )
}

@Composable
private fun AppearanceGroupLabel(label: String) {
    Text(
        text = label,
        color = MaterialTheme.colorScheme.primary,
        fontSize = 12.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .padding(start = 14.dp, top = 4.dp, bottom = 4.dp)
            .semantics { heading() },
    )
}

@Composable
private fun AppearanceOptionRow(
    option: WeavePalette,
    selected: Boolean,
    onClick: () -> Unit,
) {
    // The shared choice row: the same selection wash and choice mark as every other picker.
    WeaveChoiceRow(
        title = option.label,
        supporting = option.description,
        selected = selected,
        onClick = onClick,
        trailing = { PaletteSwatch(option) },
    )
}

@Composable
private fun PaletteSwatch(palette: WeavePalette, layered: Boolean = false) {
    val colors = PaletteSwatchColors.getValue(palette)
    Row(horizontalArrangement = Arrangement.spacedBy(if (layered) (-4).dp else 3.dp)) {
        colors.forEach { color ->
            Box(
                modifier = Modifier
                    .size(if (layered) 17.dp else 10.dp)
                    .clip(CircleShape)
                    .background(color)
                    .border(0.65.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.15f), CircleShape),
            )
        }
    }
}

private val PaletteSwatchColors: Map<WeavePalette, List<Color>> = mapOf(
    WeavePalette.MINIMAL_PAPER to listOf(Color(0xFF171717), Color(0xFFF0F0F0), Color.White),
    WeavePalette.MINIMAL_SYSTEM to listOf(Color(0xFFF4F6F8), Color(0xFF8E959E), Color(0xFF0C0D10)),
    WeavePalette.MINIMAL_LIGHT to listOf(Color(0xFF1D252D), Color(0xFFDCE7EE), Color(0xFFF4F6F8)),
    WeavePalette.MINIMAL_DARK to listOf(Color(0xFFECEEF1), Color(0xFF3A3D44), Color(0xFF0C0D10)),
    WeavePalette.MINIMAL_WHITE_GREEN to listOf(Color(0xFF151813), Color(0xFF2C6E16), Color.White),
    WeavePalette.IMPRESSION_SUNRISE to listOf(Color(0xFF3E5875), Color(0xFFA0BAB1), Color(0xFFDF9A7D)),
    WeavePalette.WATER_LILIES to listOf(Color(0xFF405D6B), Color(0xFF97BDB5), Color(0xFFAAA1C3)),
    WeavePalette.POPPY_FIELD to listOf(Color(0xFF5A5260), Color(0xFFAAB8A0), Color(0xFFD88970)),
    WeavePalette.TWILIGHT_GARDEN to listOf(Color(0xFF3C456E), Color(0xFF9CAFC0), Color(0xFFD8947C)),
)

private val MinimalPalettes: List<WeavePalette> by lazy { WeavePalette.entries.filter { it.group == WeaveAppearanceGroup.MINIMAL } }
private val ArtPalettes: List<WeavePalette> by lazy { WeavePalette.entries.filter { it.group == WeaveAppearanceGroup.ART } }
