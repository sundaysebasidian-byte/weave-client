package io.weave.client.ui

import android.widget.Toast
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import io.weave.client.R

import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Close
import androidx.compose.foundation.horizontalScroll
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.ui.semantics.Role
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.material3.Button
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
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
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxHeight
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
    var searchFocused by remember { mutableStateOf(false) }
    val uriHandler = LocalUriHandler.current
    val linkContext = LocalContext.current
    val focusManager = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val dismissSearchKeyboard = remember(focusManager, keyboard) {
        { keyboard?.hide(); focusManager.clearFocus() }
    }
    val lookExchangeLabel = stringResource(R.string.look_exchange)
    val catConnectionSummary = stringResource(R.string.settings_cat_connection)
    val catRoutingSummary = stringResource(R.string.settings_cat_routing)
    val catDiagnosticsSummary = stringResource(R.string.settings_cat_diagnostics)
    val catAboutSummary = stringResource(R.string.settings_cat_about)
    val taskerStatusLabel = stringResource(R.string.tasker_status_title)
    val usageGuideLabel = stringResource(R.string.usage_guide)
    val githubDescription = stringResource(R.string.about_github_description)
    val cannotOpenLink = stringResource(R.string.about_github_unavailable)
    val packagedActive = packagedLanguages?.active
    // Each group is remembered on just the values it shows, so flipping one switch rebuilds and
    // recomposes that group alone instead of every row and tile on the page.
    val appearanceSection = remember(preferences.weavePalette, language, languageFollowsSystem, packagedActive, copy, lookExchangeLabel, onPaletteSelected) {
        SettingsSection(
            key = "appearance",
            title = "外观与语言",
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
    // The overview tiles open these four directly; the rows appear only in search results.
    val dnsSection = remember(preferences.dnsProfile, preferences.automaticStrategy, preferences.lanSharing, preferences.subscriptionAutoUpdateHours) {
        SettingsSection(
            key = "dns-connection",
            title = "DNS 与连接",
            searchOnly = true,
            entries = listOf(
                LinkEntry(
                    Icons.Rounded.Dns,
                    "DNS",
                    preferences.dnsProfile.label,
                    keywords = listOf("DoH", "DoT", "DoQ", "Fake-IP", "Cloudflare", "AdGuard", "Quad9", "Google", "Ali", "Tencent", "resolver"),
                ) { showDnsSettings = true },
                LinkEntry(
                    Icons.Rounded.Speed,
                    "自动节点策略",
                    preferences.automaticStrategy.label,
                    keywords = listOf("url-test", "fallback", "load-balance", "auto", "latency"),
                ) {
                    showAutomaticStrategy = true
                },
                LinkEntry(
                    Icons.Rounded.Wifi,
                    "Weave Share",
                    if (preferences.lanSharing) "已开启" else "未开启",
                    keywords = listOf("LAN", "Wi-Fi", "hotspot", "SOCKS5", "HTTP", "share", "proxy"),
                ) { showLanProxy = true },
                LinkEntry(
                    Icons.Rounded.Sync,
                    "自动更新订阅",
                    when (preferences.subscriptionAutoUpdateHours) {
                        0 -> "未开启"
                        else -> "每 ${preferences.subscriptionAutoUpdateHours} 小时"
                    },
                    keywords = listOf("subscription", "refresh", "schedule", "Wi-Fi"),
                ) { showAutoUpdate = true },
            ),
        )
    }
    val protectionSection = remember(preferences.reconnectAfterBoot, preferences.blockUdpStun, onOpenPrivacyObservatory, onBlockUdpStunChanged) {
        SettingsSection(
            key = "protection",
            title = "安全保护",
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
                    if (preferences.reconnectAfterBoot) "已开启" else null,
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
            entries = listOf(
                LinkEntry(Icons.Rounded.Lock, "备份与恢复", null, keywords = listOf("backup", "restore", "export", "import"), onClick = onOpenBackup),
                LinkEntry(Icons.Rounded.SyncAlt, "订阅互传", null, keywords = listOf("LAN", "transfer", "QR", "sync"), onClick = onOpenLanTransfer),
            ),
        )
    }
    // Less common settings live on their own category pages. Each tile states what is inside
    // and which of its switches are on, so nothing important is hidden behind the tile.
    val connectionSection = remember(preferences.ipv6Mode, preferences.strategyScope, preferences.bootstrapDns, preferences.bypassDirectApps, preferences.systemHttpProxy, catConnectionSummary, onBypassDirectAppsChanged, onSystemHttpProxyChanged) {
        SettingsSection(
            key = "connection-advanced",
            title = "连接进阶",
            icon = Icons.Rounded.Tune,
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
    val routingSection = remember(preferences.domesticDirect, routingPresetLabel, catRoutingSummary, onOpenRoutingPresets, onDomesticDirectChanged, onOpenLocalRouteRules, onOpenRuleSets, onOpenCustomGroups, onOpenPolicyPacks) {
        SettingsSection(
            key = "routing",
            title = "路由与规则",
            icon = Icons.Rounded.Route,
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
    val diagnosticsSection = remember(catDiagnosticsSummary, taskerStatusLabel, onOpenConnections, onOpenLogs, onOpenRecoveryCenter) {
        SettingsSection(
            key = "diagnostics",
            title = "诊断",
            icon = Icons.Rounded.Speed,
            summary = catDiagnosticsSummary,
            entries = listOf(
                LinkEntry(Icons.Rounded.SwapVert, "实时连接", null, keywords = listOf("connections", "traffic", "active"), onClick = onOpenConnections),
                LinkEntry(Icons.Rounded.Info, "内核日志", null, keywords = listOf("logs", "Mihomo", "debug"), onClick = onOpenLogs),
                LinkEntry(Icons.Rounded.Lock, "恢复中心", null, keywords = listOf("recovery", "safe-mode", "rollback"), onClick = onOpenRecoveryCenter),
                LinkEntry(Icons.Rounded.Settings, taskerStatusLabel, null, keywords = listOf("Tasker", "automation", "URI")) { showTaskerStatus = true },
            ),
        )
    }
    val aboutSection = remember(quickStartReducedMotion, catAboutSummary, usageGuideLabel, githubDescription, cannotOpenLink, uriHandler, linkContext, onOpenQuickStart, onQuickStartMotionChanged, onOpenAppUpdates, onShowVpnDisclosure) {
        SettingsSection(
            key = "about",
            title = "关于",
            icon = Icons.Rounded.Info,
            summary = catAboutSummary,
            activeTitles = listOfNotNull("减弱引导动画".takeIf { quickStartReducedMotion }),
            entries = listOf(
                LinkEntry(Icons.Rounded.AutoAwesome, "新手引导", null, keywords = listOf("quick-start", "onboarding"), onClick = onOpenQuickStart),
                // Sits beside the guide it changes rather than on the main page.
                ToggleEntry(Icons.Rounded.AutoAwesome, "减弱引导动画", null, quickStartReducedMotion, onQuickStartMotionChanged, keywords = listOf("motion", "animation")),
                LinkEntry(Icons.Rounded.Info, usageGuideLabel, null, keywords = listOf("guide", "help")) { showGuide = true },
                LinkEntry(Icons.Rounded.CloudDownload, "应用更新", null, keywords = listOf("update", "release", "APK"), onClick = onOpenAppUpdates),
                LinkEntry(Icons.Rounded.Policy, "Weave ${BuildConfig.VERSION_NAME}", null, keywords = listOf("Mihomo", "GPL", "license", "version", "open-source")) {
                    showOpenSourceDetails = true
                },
                LinkEntry(Icons.Rounded.Security, "VPN 数据路径说明", null, keywords = listOf("VPN", "disclosure", "privacy"), onClick = onShowVpnDisclosure),
                LinkEntry(Icons.Rounded.Star, "GitHub", githubDescription, translateSubtitle = false, keywords = listOf("GitHub", "source", "repo"), openFromIme = false) {
                    try {
                        uriHandler.openUri("https://github.com/sundaysebasidian-byte/weave-client")
                    } catch (_: IllegalArgumentException) {
                        Toast.makeText(linkContext, cannotOpenLink, Toast.LENGTH_SHORT).show()
                    }
                },
            ),
        )
    }
    val sections = remember(
        appearanceSection, dnsSection, protectionSection, dataSection,
        connectionSection, routingSection, diagnosticsSection, aboutSection,
    ) {
        listOf(
            appearanceSection, dnsSection, protectionSection, dataSection,
            connectionSection, routingSection, diagnosticsSection, aboutSection,
        )
    }
    val releasedCopy = LocalReleasedAppCopy.current
    val stagedCopy = LocalStagedWeaveLocale.current
    val searchTerm = query.trim()
    val searchWords = remember(searchTerm) { settingsSearchWords(searchTerm) }
    val searching = searchWords.isNotEmpty()
    // Keep translated labels independent of live rows and their actions. A preference or a
    // callback can change the rows without paying to localize the same labels again.
    val searchTerms = remember(language, releasedCopy, stagedCopy) {
        SettingsSearchTerms { settingsCopyTerms(it, language, releasedCopy, stagedCopy) }
    }
    val searchIndex = remember(sections, searchTerms) {
        lazy(LazyThreadSafetyMode.NONE) { sections.map { SettingsSearchIndex.of(it, searchTerms::forSource) } }
    }
    // Search results show rows inside category pages without requiring the user to open a tile.
    val shown = remember(sections, searchWords, searchIndex) {
        if (searching) searchIndex.value.mapNotNull { it.filter(searchWords) }
        else sections.filter { it.icon == null && !it.searchOnly }
    }
    val onlyMatch = if (searching) shown.singleOrNull()?.entries?.singleOrNull() else null
    val submitSearch = remember(onlyMatch, shown, searching, dismissSearchKeyboard) {
        {
            when (onlyMatch) {
                is LinkEntry -> if (onlyMatch.openFromIme) {
                    dismissSearchKeyboard()
                    onlyMatch.onClick()
                }
                is ThemeEntry -> { dismissSearchKeyboard(); onlyMatch.onOpen() }
                // Show more of the result list when there are several choices. With no
                // matches or a single switch, keep editing and never change a setting.
                null -> if (shown.isNotEmpty() && searching) dismissSearchKeyboard()
                is ToggleEntry -> Unit
            }
        }
    }
    val categories = remember(sections) { sections.filter { it.icon != null } }
    val category = remember(categories, openCategory, searching) {
        categories.firstOrNull { it.key == openCategory }?.takeUnless { searching }
    }
    BackHandler(enabled = category != null || query.isNotEmpty() || searchFocused) {
        if (query.isNotEmpty() || searchFocused) {
            query = ""
            dismissSearchKeyboard()
        } else {
            openCategory = null
        }
    }

    // Separate scroll states keep the main Settings scroll offset intact when drilling into
    // a category page under "更多" and returning, while every newly opened category starts at top.
    val mainListState = rememberSmoothLazyListState()
    val categoryListState = key(category?.key) { rememberSmoothLazyListState() }
    val searchListState = rememberSmoothLazyListState()
    val activeListState = when {
        category != null -> categoryListState
        searching -> searchListState
        else -> mainListState
    }
    var handledReselect by remember { mutableIntStateOf(reselectRevision) }
    LaunchedEffect(reselectRevision) {
        if (reselectRevision != handledReselect) {
            handledReselect = reselectRevision
            openCategory = null
            query = ""
            dismissSearchKeyboard()
            mainListState.animateScrollToItem(0)
        }
    }
    LaunchedEffect(searchWords) {
        if (searchListState.firstVisibleItemIndex != 0 || searchListState.firstVisibleItemScrollOffset != 0) {
            searchListState.scrollToItem(0)
        }
    }
    LaunchedEffect(searchListState, searching, dismissSearchKeyboard) {
        if (searching) searchListState.interactionSource.interactions.collect {
            if (it is DragInteraction.Start) dismissSearchKeyboard()
        }
    }
    LazyColumn(
        state = activeListState,
        modifier = Modifier
            .weaveScrollRefreshRate(activeListState)
            .weaveCompactTitle(category?.title ?: "设置", activeListState)
            .testTag("settings-list")
            .fillMaxSize()
            .padding(bottom = contentPadding.calculateBottomPadding()),
        contentPadding = PaddingValues(
            top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding() + WeaveUiTokens.screenTop,
            bottom = 24.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(WeaveUiTokens.sectionGap),
    ) {
        if (category != null) {
            entranceItem("settings", "category-${category.key}", 0, contentType = "settings-category-header") {
                SettingsCategoryHeader(category) { openCategory = null }
            }
            entranceItem("settings", "category-${category.key}-rows", 1, contentType = "settings-group") {
                SettingsGroup { SettingEntries(category.entries) }
            }
            return@LazyColumn
        }
        entranceItem("settings", "header", 0, contentType = "settings-header") {
            Column(modifier = Modifier.padding(top = WeaveUiTokens.headerActionSize + 12.dp)) {
                Text(
                    "设置",
                    style = MaterialTheme.typography.displaySmall,
                    maxLines = 1,
                    modifier = Modifier
                        .padding(start = 24.dp, end = WeaveUiTokens.screenHorizontal)
                        .semantics { heading() },
                )
                Spacer(Modifier.height(16.dp))
                SettingsSearchField(
                    query = query,
                    onQueryChange = { query = it.take(60) },
                    onFocusChange = { searchFocused = it },
                    onSearch = submitSearch,
                )
            }
        }
        if (!searching) {
            entranceItem("settings", "overview", 1, contentType = "settings-overview") {
                val quickTiles = remember(
                    preferences.dnsProfile,
                    preferences.automaticStrategy,
                    preferences.lanSharing,
                    preferences.subscriptionAutoUpdateHours,
                    copy,
                ) {
                    listOf(
                        SettingsQuickTile(Icons.Rounded.Dns, "DNS", copy(preferences.dnsProfile.label), active = true) {
                            showDnsSettings = true
                        },
                        SettingsQuickTile(Icons.Rounded.Speed, copy("自动节点策略"), copy(preferences.automaticStrategy.label), active = true) {
                            showAutomaticStrategy = true
                        },
                        SettingsQuickTile(
                            Icons.Rounded.Wifi, "Weave Share", copy(if (preferences.lanSharing) "已开启" else "未开启"),
                            active = preferences.lanSharing,
                        ) { showLanProxy = true },
                        SettingsQuickTile(
                            Icons.Rounded.Sync,
                            copy("自动更新订阅"),
                            copy(
                                if (preferences.subscriptionAutoUpdateHours == 0) "未开启"
                                else "每 ${preferences.subscriptionAutoUpdateHours} 小时",
                            ),
                            active = preferences.subscriptionAutoUpdateHours != 0,
                        ) { showAutoUpdate = true },
                    )
                }
                SettingsOverviewCard(
                    tiles = quickTiles,
                    onOpenGuide = { showGuide = true },
                    onOpenPrivacy = onOpenPrivacyObservatory,
                )
            }
        }
        shown.forEachIndexed { index, section ->
            entranceItem("settings", section.key, index + 2, contentType = "settings-group") {
                SettingsGroup(title = section.title) {
                    // A tapped result closes the keyboard first, so the dialog it opens is not
                    // squeezed above the keyboard and the keyboard does not pop back afterwards.
                    SettingEntries(
                        section.entries,
                        forceShowToggleSubtitles = searching,
                        beforeNavigation = if (searching) dismissSearchKeyboard else null,
                    )
                }
            }
        }
        if (!searching) {
            entranceItem("settings", "categories", shown.size + 2, contentType = "settings-categories") {
                SettingsCategoryGrid(categories) { openCategory = it }
            }
            // Only while there is something to do: with notifications on, the card was a line of
            // status text with no action at the end of the page.
            if (!notificationsEnabled) {
                entranceItem("settings", "notifications", shown.size + 3, contentType = "settings-notifications") {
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
    fun filter(words: List<String>): SettingsSection? {
        val missingFromGroup = words.filterNot { word -> groupTerms.any { it.contains(word, ignoreCase = true) } }
        val entries = if (missingFromGroup.isEmpty()) section.entries else section.entries.filterIndexed { index, _ ->
            matchesSettingsSearchWords(entryTerms[index], missingFromGroup)
        }
        return if (entries.isEmpty()) null else section.copy(entries = entries, icon = null)
    }

    companion object {
        fun of(
            section: SettingsSection,
            terms: (String) -> List<String>,
        ): SettingsSearchIndex {
            // Only the actual category name belongs to every row. A summary lists
            // unrelated subjects and must not turn a specific query into the whole category.
            val groupTerms = if (section.searchOnly) emptyList() else terms(section.title)
            val entryTerms = section.entries.map { entry -> entry.searchSources.flatMap(terms) + entry.keywords }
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
    val openFromIme: Boolean = true,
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
    /** Rows reachable elsewhere on the page (the overview tiles); listed only in search results. */
    val searchOnly: Boolean = false,
)

@Composable
private fun ColumnScope.SettingEntries(
    entries: List<SettingEntry>,
    forceShowToggleSubtitles: Boolean = false,
    /** Dismisses the keyboard for navigation, without disrupting in-place switch changes. */
    beforeNavigation: (() -> Unit)? = null,
) {
    entries.forEachIndexed { index, entry ->
        if (index > 0) WeaveDivider()
        when (entry) {
            is LinkEntry -> LinkSetting(
                entry.icon, entry.title, entry.subtitle, translateSubtitle = entry.translateSubtitle,
                onClick = if (beforeNavigation == null) entry.onClick else { { beforeNavigation(); entry.onClick() } },
            )
            is ToggleEntry -> ToggleSetting(
                entry.icon, entry.title, entry.subtitle, entry.checked,
                entry.onCheckedChange,
                forceShowSubtitle = forceShowToggleSubtitles,
            )
            is ThemeEntry -> ThemeSetting(
                if (beforeNavigation == null) entry else entry.copy(
                    onSelect = { palette: WeavePalette -> beforeNavigation(); entry.onSelect(palette) },
                    onOpen = { beforeNavigation(); entry.onOpen() },
                ),
            )
        }
    }
}

/** A filled search field; matches narrow every group as you type. */
@Composable
private fun SettingsSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    onFocusChange: (Boolean) -> Unit,
    onSearch: () -> Unit,
) {
    val scheme = MaterialTheme.colorScheme
    val language = LocalWeaveLanguage.current
    val placeholder = resolveAppOwnedCopy(
        "搜索设置",
        language,
        staged = LocalStagedWeaveLocale.current,
        released = LocalReleasedAppCopy.current,
    )
    var focused by remember { mutableStateOf(false) }
    val container by androidx.compose.animation.animateColorAsState(
        if (focused) scheme.surface else scheme.surfaceVariant,
        WeaveMotion.quick(),
        label = "settings-search",
    )
    val edge by androidx.compose.animation.animateColorAsState(
        if (focused) scheme.primary.copy(alpha = 0.42f) else Color.Transparent,
        WeaveMotion.quick(),
        label = "settings-search-edge",
    )
    androidx.compose.foundation.text.BasicTextField(
        value = query,
        onValueChange = onQueryChange,
        singleLine = true,
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { onSearch() }),
        textStyle = MaterialTheme.typography.bodyLarge.copy(color = scheme.onSurface, fontSize = 16.sp),
        cursorBrush = androidx.compose.ui.graphics.SolidColor(scheme.primary),
        modifier = Modifier
            .padding(horizontal = WeaveUiTokens.screenHorizontal)
            .fillMaxWidth()
            .onFocusChanged {
                focused = it.isFocused
                onFocusChange(it.isFocused)
            }
            .semantics { contentDescription = placeholder }
            .testTag("settings-search"),
        decorationBox = { inner ->
            Row(
                modifier = Modifier
                    .height(WeaveUiTokens.minTouchTarget)
                    .clip(RoundedCornerShape(14.dp))
                    .background(container)
                    .border(1.dp, edge, RoundedCornerShape(14.dp))
                    .padding(start = 14.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Rounded.Search, null, tint = scheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
                Spacer(Modifier.width(10.dp))
                Box(Modifier.weight(1f)) {
                    if (query.isEmpty()) {
                        Text(placeholder, color = scheme.onSurfaceVariant, fontSize = 16.sp, maxLines = 1, translate = false)
                    }
                    inner()
                }
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }, modifier = Modifier.size(WeaveUiTokens.minTouchTarget)) {
                        Icon(
                            Icons.Rounded.Close,
                            contentDescription = localizedContentDescription("清除搜索"),
                            tint = scheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }
            }
        },
    )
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
                // 48dp targets around the 42dp swatches; offsets keep the circles aligned with the title.
                .padding(start = WeaveUiTokens.rowHorizontal + 41.dp, end = WeaveUiTokens.rowHorizontal, bottom = 11.dp)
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
    WeavePalette.MINIMAL_LIGHT -> Color(0xFFF4F6F8) to Color(0xFF2F4858)
    WeavePalette.MINIMAL_DARK -> Color(0xFF0B0E13) to Color(0xFFC5DCEB)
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

/** The top of a category page: a back action, the category name and what it holds. */
@Composable
private fun SettingsCategoryHeader(section: SettingsSection, onBack: () -> Unit) {
    Column(
        modifier = Modifier.padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        IconButton(
            onClick = onBack,
            modifier = Modifier
                .padding(start = WeaveUiTokens.screenHorizontal - 4.dp)
                .size(WeaveUiTokens.minTouchTarget)
                .testTag("settings-category-back"),
        ) {
            Icon(
                Icons.AutoMirrored.Rounded.ArrowBack,
                contentDescription = localizedContentDescription("返回"),
                tint = MaterialTheme.colorScheme.onSurface,
            )
        }
        Row(
            modifier = Modifier.padding(start = 24.dp, end = WeaveUiTokens.screenHorizontal),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                section.title,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
            WeaveCountBadge(section.entries.size.toString(), translate = false)
        }
        section.summary?.let { summary ->
            Text(
                summary,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
                translate = false,
                modifier = Modifier.padding(start = 24.dp, end = WeaveUiTokens.screenHorizontal),
            )
        }
    }
}

/** The "更多" tiles: two per row, one at large font scales. */
@Composable
private fun SettingsCategoryGrid(categories: List<SettingsSection>, onOpen: (String) -> Unit) {
    if (categories.isEmpty()) return
    val columns = if (LocalDensity.current.fontScale >= 1.5f) 1 else 2
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        WeaveSectionHeading("更多")
        Column(
            modifier = Modifier.padding(horizontal = WeaveUiTokens.screenHorizontal),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            categories.chunked(columns).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    row.forEach { section ->
                        SettingsCategoryTile(section, Modifier.weight(1f).fillMaxHeight()) { onOpen(section.key) }
                    }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun SettingsCategoryTile(section: SettingsSection, modifier: Modifier, onClick: () -> Unit) {
    val copy = rememberAppOwnedCopy()
    val icon = section.icon ?: return
    LiquidGlassPanel(
        modifier = modifier.testTag("settings-category-${section.key}"),
        shape = RoundedCornerShape(WeaveUiTokens.compactPanelRadius),
        onClick = onClick,
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingRowIcon(icon)
                Spacer(Modifier.weight(1f))
                WeaveCountBadge(section.entries.size.toString(), active = section.activeTitles.isNotEmpty(), translate = false)
            }
            Text(section.title, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2)
            // What is inside, drawn as the rows' own icons rather than a paragraph of small text.
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                section.entries.mapNotNull { it.rowIcon }.distinct().take(4).forEach { rowIcon ->
                    Icon(
                        rowIcon,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.72f),
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            if (section.activeTitles.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(7.dp).background(MaterialTheme.colorScheme.primary, CircleShape))
                    Spacer(Modifier.width(6.dp))
                    Text(
                        text = section.activeTitles.joinToString(" · ", transform = copy),
                        color = MaterialTheme.colorScheme.primary,
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        translate = false,
                    )
                }
            }
        }
    }
}

/** One tappable fact on the overview card: what is set now, and a tap opens its setting. */
private class SettingsQuickTile(
    val icon: ImageVector,
    /** Already-localized label. */
    val label: String,
    /** Already-localized current value. */
    val value: String,
    val active: Boolean,
    val onClick: () -> Unit,
)

/** What is set up right now as four tappable tiles, plus the privacy check and the guide. */
@Composable
private fun SettingsOverviewCard(
    tiles: List<SettingsQuickTile>,
    onOpenGuide: () -> Unit,
    onOpenPrivacy: () -> Unit,
) {
    val columns = if (LocalDensity.current.fontScale >= 1.5f) 1 else 2
    LiquidGlassPanel(
        modifier = Modifier
            .padding(horizontal = WeaveUiTokens.screenHorizontal)
            .fillMaxWidth()
            .testTag("settings-overview"),
        shape = RoundedCornerShape(WeaveUiTokens.panelRadius),
    ) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            tiles.chunked(columns).forEach { row ->
                Row(
                    modifier = Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    row.forEach { tile -> SettingsQuickTileView(tile, Modifier.weight(1f).fillMaxHeight()) }
                    if (row.size < columns) Spacer(Modifier.weight(1f))
                }
            }
            val stackActions = LocalDensity.current.fontScale >= 1.5f
            if (stackActions) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(
                        onClick = onOpenPrivacy,
                        modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget).testTag("settings-run-check"),
                    ) {
                        Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_run_check), translate = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    androidx.compose.material3.FilledTonalButton(
                        onClick = onOpenGuide,
                        modifier = Modifier.fillMaxWidth().heightIn(min = WeaveUiTokens.minTouchTarget),
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.usage_guide), translate = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(
                        onClick = onOpenPrivacy,
                        modifier = Modifier.weight(1f).heightIn(min = WeaveUiTokens.minTouchTarget).testTag("settings-run-check"),
                    ) {
                        Icon(Icons.Rounded.Visibility, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.settings_run_check), translate = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    androidx.compose.material3.FilledTonalButton(
                        onClick = onOpenGuide,
                        modifier = Modifier.weight(1f).heightIn(min = WeaveUiTokens.minTouchTarget),
                    ) {
                        Icon(Icons.Rounded.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(stringResource(R.string.usage_guide), translate = false, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun SettingsQuickTileView(tile: SettingsQuickTile, modifier: Modifier) {
    val scheme = MaterialTheme.colorScheme
    val ink = if (tile.active) scheme.primary else scheme.onSurfaceVariant
    val interaction = remember { MutableInteractionSource() }
    androidx.compose.material3.Surface(
        onClick = tile.onClick,
        interactionSource = interaction,
        modifier = modifier
            .pressScale(interaction)
            .heightIn(min = 72.dp)
            .semantics(mergeDescendants = true) {}
            .testTag("settings-quick-${tile.icon.name}"),
        color = scheme.surfaceVariant.copy(alpha = if (tile.active) 0.55f else 0.32f),
        shape = RoundedCornerShape(WeaveUiTokens.compactPanelRadius),
    ) {
        Column(Modifier.padding(horizontal = 12.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier.size(28.dp).clip(CircleShape).background(ink.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(tile.icon, contentDescription = null, tint = ink, modifier = Modifier.size(16.dp))
                }
                Spacer(Modifier.width(8.dp))
                Text(
                    tile.label,
                    color = scheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    translate = false,
                )
            }
            Text(
                tile.value,
                color = if (tile.active) scheme.onSurface else scheme.onSurfaceVariant,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                translate = false,
            )
        }
    }
}

@Composable
private fun SettingRowIcon(icon: ImageVector) {
    Box(
        modifier = Modifier
            .size(32.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.62f)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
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
        Spacer(Modifier.width(12.dp))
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
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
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
    // The whole row is one switch target, so TalkBack announces a single control and the
    // thumb never competes with the row for the same touch.
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = WeaveUiTokens.rowMinHeight)
            .toggleable(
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
        Spacer(Modifier.width(12.dp))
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
private fun PaletteSwatch(palette: WeavePalette) {
    val colors = PaletteSwatchColors.getValue(palette)
    Row(horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        colors.forEach { color ->
            Box(
                modifier = Modifier
                    .size(10.dp)
                    .clip(CircleShape)
                    .background(color),
            )
        }
    }
}

private val PaletteSwatchColors: Map<WeavePalette, List<Color>> = mapOf(
    WeavePalette.MINIMAL_PAPER to listOf(Color(0xFF171717), Color(0xFFF0F0F0), Color.White),
    WeavePalette.MINIMAL_LIGHT to listOf(Color(0xFF1D252D), Color(0xFFDCE7EE), Color(0xFFF4F6F8)),
    WeavePalette.MINIMAL_DARK to listOf(Color(0xFFF1F3F6), Color(0xFFC5DCEB), Color(0xFF0B0E13)),
    WeavePalette.MINIMAL_WHITE_GREEN to listOf(Color(0xFF151813), Color(0xFF2C6E16), Color.White),
    WeavePalette.IMPRESSION_SUNRISE to listOf(Color(0xFF3E5875), Color(0xFFA0BAB1), Color(0xFFDF9A7D)),
    WeavePalette.WATER_LILIES to listOf(Color(0xFF405D6B), Color(0xFF97BDB5), Color(0xFFAAA1C3)),
    WeavePalette.POPPY_FIELD to listOf(Color(0xFF5A5260), Color(0xFFAAB8A0), Color(0xFFD88970)),
    WeavePalette.TWILIGHT_GARDEN to listOf(Color(0xFF3C456E), Color(0xFF9CAFC0), Color(0xFFD8947C)),
)

private val MinimalPalettes: List<WeavePalette> by lazy { WeavePalette.entries.filter { it.group == WeaveAppearanceGroup.MINIMAL } }
private val ArtPalettes: List<WeavePalette> by lazy { WeavePalette.entries.filter { it.group == WeaveAppearanceGroup.ART } }
