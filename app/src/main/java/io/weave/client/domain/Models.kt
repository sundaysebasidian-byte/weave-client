package io.weave.client.domain

import androidx.compose.runtime.Immutable

enum class ConnectionState {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
}

enum class RoutingMode(val label: String) {
    RULE("规则"),
    GLOBAL("全局"),
    DIRECT("直连"),
}

enum class AutomaticStrategy(
    val label: String,
    val description: String,
) {
    LOWEST_LATENCY(
        "最低延迟",
        "定时探测订阅内节点，自动选择延迟最低的可用节点",
    ),
    FAILOVER(
        "故障切换",
        "优先使用订阅中的首个可用节点，故障时自动切换",
    ),
    LOAD_BALANCE(
        "负载均衡",
        "按一致性哈希把不同连接分配到多个可用节点",
    ),
}

enum class StrategyScope(
    val label: String,
    val description: String,
) {
    PER_SUBSCRIPTION(
        "按订阅独立",
        "每个订阅维护自己的自动节点组，资源占用更低",
    ),
    CROSS_SUBSCRIPTION(
        "跨订阅自动",
        "把当前加载的多个订阅放入同一个测速与故障切换组",
    ),
}

enum class DnsTransport(
    val label: String,
    val description: String,
) {
    DOH("DoH", "通过 HTTPS 加密解析，兼容性更好"),
    DOT("DoT", "通过 TLS 加密解析，协议边界更清晰"),
    DOQ("DoQ", "通过 QUIC 加密解析"),
    ;

    companion object {
        val presets = listOf(DOH, DOT)

        fun forEndpoint(value: String): DnsTransport = when (value.substringBefore("://")) {
            "tls" -> DOT
            "quic" -> DOQ
            else -> DOH
        }
    }
}

enum class DnsProfile(
    val label: String,
    val description: String,
) {
    PRIVACY("国内隐私", "阿里 DNS + 腾讯 DNS 双上游，不主动过滤内容"),
    ALI_DNS("阿里 DNS", "国内网络友好，使用阿里加密 DoH / DoT"),
    TENCENT_DNS("腾讯 DNS", "国内网络友好，使用腾讯加密 DoH / DoT"),
    CLOUDFLARE_DNS("Cloudflare", "海外隐私导向解析；中国大陆网络可能较慢"),
    GOOGLE_DNS("Google Public DNS", "全球通用解析；中国大陆网络可能不可达"),
    QUAD9_DNS("Quad9 Secure", "带恶意域名拦截的安全解析，不记录完整查询日志"),
    MULLVAD_DNS("Mullvad DNS", "隐私导向解析；不主动过滤广告内容"),
    AD_BLOCK("屏蔽广告", "AdGuard DNS + 本地规则：过滤广告、跟踪器与恶意域名"),
    FAMILY("家庭过滤", "AdGuard Family + 本地规则：广告、跟踪器与成人内容过滤"),
    CUSTOM("自定义", "填写自己的加密 DoH 或 DoT 地址"),
}

enum class DnsRoutingMode(
    val label: String,
    val description: String,
) {
    SINGLE(
        "统一解析",
        "所有域名使用当前选择的加密 DNS",
    ),
    SMART(
        "国内 / 海外分流",
        "国内域名优先国内上游，海外域名使用隐私上游",
    ),
}

enum class Ipv6Mode(
    val label: String,
    val description: String,
    val ipv4Enabled: Boolean,
    val ipv6Enabled: Boolean,
) {
    DUAL_STACK("IPv4 + IPv6", "完整接管 IPv4 与 IPv6 流量", true, true),
    IPV4_ONLY("仅 IPv4", "停用 IPv6 解析并在隧道内拒绝 IPv6，防止旁路", true, false),
    IPV6_ONLY("仅 IPv6", "仅接管 IPv6，阻止应用 IPv4 流量并停用应用绕过", false, true);

    companion object {
        internal fun fromStoredName(name: String?): Ipv6Mode = entries.firstOrNull { it.name == name } ?: DUAL_STACK
    }
}

enum class WeaveAppearanceGroup(val label: String) {
    MINIMAL("极简风"),
    ART("艺术风"),
}

enum class NavigationItem(val label: String) {
    HOME("连接"),
    ROUTES("分流"),
    SUBSCRIPTIONS("订阅"),
    SETTINGS("设置"),
}

enum class WeaveLanguage(
    val localeTag: String,
    val nativeLabel: String,
    val description: String,
) {
    SIMPLIFIED_CHINESE("zh-CN", "简体中文", "简体中文界面"),
    TRADITIONAL_CHINESE("zh-TW", "繁體中文", "繁體中文介面"),
    ENGLISH("en", "English", "English interface"),
    JAPANESE("ja", "日本語", "日本語インターフェース"),
    FRENCH("fr", "Français", "Interface française"),
    GERMAN("de", "Deutsch", "Deutsche Oberfläche"),
    ;

    companion object {
        /** Best match for the device locale; unsupported languages use English. */
        fun fromSystem(locale: java.util.Locale = java.util.Locale.getDefault()): WeaveLanguage =
            matchSystem(locale) ?: ENGLISH

        /** An explicit per-app selection must not be mistaken for this app's display fallback. */
        internal fun matchSystem(locale: java.util.Locale): WeaveLanguage? {
            val language = locale.language.lowercase()
            if (language == "zh") {
                val script = locale.script.lowercase()
                val region = locale.country.uppercase()
                return if (script == "hant" || (script.isEmpty() && region in setOf("TW", "HK", "MO"))) {
                    TRADITIONAL_CHINESE
                } else {
                    SIMPLIFIED_CHINESE
                }
            }
            return entries.firstOrNull { it.localeTag == language }
        }
    }
}

/**
 * Appearance choices are presentation-only; routing, DNS and the proxy core never depend on
 * this value. The four historical art names remain stable so existing saved preferences keep
 * working after the appearance picker is regrouped.
 */
enum class WeavePalette(
    val label: String,
    val description: String,
    val group: WeaveAppearanceGroup,
    /** True for palettes that deliberately force a dark canvas instead of following the system. */
    val forceDark: Boolean = false,
) {
    /** Light or dark minimal mode, whichever the system display setting asks for. */
    MINIMAL_SYSTEM("跟随系统外观", "随手机的深浅色设置，在浅色模式与深色模式之间自动切换", WeaveAppearanceGroup.MINIMAL),
    MINIMAL_LIGHT("浅色模式", "清晰留白与冷暖中性灰，适合日常使用", WeaveAppearanceGroup.MINIMAL),
    MINIMAL_WHITE_GREEN("白绿", "纯净白底、柔和青绿与清晰深色文字", WeaveAppearanceGroup.MINIMAL),
    MINIMAL_DARK("深色模式", "石墨画布、珍珠白控件与柔和的层次光", WeaveAppearanceGroup.MINIMAL, forceDark = true),
    MINIMAL_PAPER("素纸", "黑白留白、平整卡片，无玻璃高光与投影", WeaveAppearanceGroup.MINIMAL),
    IMPRESSION_SUNRISE("日出·印象", "雾蓝、海玻璃与一笔暖橙", WeaveAppearanceGroup.ART),
    WATER_LILIES("睡莲", "青绿、薰衣草与水面灰蓝", WeaveAppearanceGroup.ART),
    POPPY_FIELD("罂粟田", "鼠尾草、奶油纸与柔珊瑚", WeaveAppearanceGroup.ART),
    TWILIGHT_GARDEN("暮色花园", "靛紫、雾青与黄昏粉棕", WeaveAppearanceGroup.ART),
    ;

    /** The palette actually drawn: the system choice becomes light or dark minimal mode. */
    fun resolve(systemDark: Boolean): WeavePalette = when {
        this != MINIMAL_SYSTEM -> this
        systemDark -> MINIMAL_DARK
        else -> MINIMAL_LIGHT
    }
}

@Immutable
data class NetworkPreferences(
    val automaticStrategy: AutomaticStrategy = AutomaticStrategy.LOWEST_LATENCY,
    val strategyScope: StrategyScope = StrategyScope.PER_SUBSCRIPTION,
    val dnsTransport: DnsTransport = DnsTransport.DOH,
    val dnsProfile: DnsProfile = DnsProfile.PRIVACY,
    val dnsRoutingMode: DnsRoutingMode = DnsRoutingMode.SINGLE,
    val customDnsEndpoint: String = "",
    val ipv6Mode: Ipv6Mode = Ipv6Mode.DUAL_STACK,
    val blockUdpStun: Boolean = false,
    // Mainland direct is the compatibility-first default. Users who need an all-proxy profile
    // can disable it explicitly in Settings.
    val domesticDirect: Boolean = true,
    val weavePalette: WeavePalette = WeavePalette.MINIMAL_SYSTEM,
    /** 0 disables scheduled refresh of HTTPS subscriptions. */
    val subscriptionAutoUpdateHours: Int = 0,
    val subscriptionAutoUpdateUnmeteredOnly: Boolean = true,
    /** Apps routed DIRECT bypass the VPN interface entirely instead of the core's DIRECT rule. */
    val bypassDirectApps: Boolean = false,
    val bootstrapDns: BootstrapDns = BootstrapDns.MAINLAND,
    /** Publishes the local mixed proxy as the VPN's HTTP proxy (browsers skip the TUN stack). */
    val systemHttpProxy: Boolean = false,
    /** Lets other LAN/hotspot devices use the authenticated mixed proxy. */
    val lanSharing: Boolean = false,
    /** Best effort after device unlock, when Android's own Always-on setting is unavailable. */
    val reconnectAfterBoot: Boolean = false,
    val fakeIp: Boolean = true,
    /** Tests a server once when several subscriptions offer it with identical parameters. */
    val mergeDuplicates: Boolean = false,
) {
    val usesFakeIp: Boolean get() = fakeIp && ipv6Mode.ipv4Enabled

    val effectiveDnsTransport: DnsTransport
        get() = if (dnsProfile == DnsProfile.CUSTOM && customDnsEndpoint.isNotBlank()) {
            DnsTransport.forEndpoint(customDnsEndpoint.trimStart().lineSequence().first())
        } else dnsTransport

    val dnsTransportLabel: String
        get() = if (dnsProfile == DnsProfile.CUSTOM && customDnsEndpoint.isNotBlank()) {
            customDnsEndpoint.lineSequence().filter(String::isNotBlank).map { DnsTransport.forEndpoint(it.trim()) }
                .distinct().joinToString(" / ") { it.label }
        } else dnsTransport.label
}

/** Resolvers used only to resolve the encrypted DNS hostnames themselves. */
enum class BootstrapDns(
    val label: String,
    val servers: List<String>,
    val ipv6Servers: List<String>,
    val encrypted: Boolean = false,
) {
    MAINLAND("中国大陆（阿里 / 腾讯）", listOf("223.5.5.5", "119.29.29.29"), listOf("2400:3200::1", "2402:4e00::")),
    GLOBAL("海外（Cloudflare / Quad9）", listOf("1.1.1.1", "9.9.9.9"), listOf("2606:4700:4700::1111", "2620:fe::fe")),
    ENCRYPTED(
        "加密引导（Cloudflare）",
        listOf("tls://1.1.1.1", "tls://1.0.0.1"),
        listOf("tls://[2606:4700:4700::1111]", "tls://[2606:4700:4700::1001]"),
        encrypted = true,
    ),
    ;

    fun serversFor(mode: Ipv6Mode): List<String> = if (mode.ipv4Enabled) servers else ipv6Servers
}

enum class RouteKind {
    AUTO,
    FIXED,
    DIRECT,
    BLOCK,
    /** A user-defined proxy group (optionally chained through an entry node). */
    GROUP,
}

@Immutable
data class ProxyNode @JvmOverloads constructor(
    val id: String,
    val name: String,
    val region: String,
    val subscriptionId: String,
    val protocol: String,
    val latencyMs: Int?,
    val selected: Boolean = false,
    val hidden: Boolean = false,
    val alias: String? = null,
    val individuallyHidden: Boolean = false,
    val aboveMultiplierLimit: Boolean = false,
) {
    val displayName: String get() = alias ?: NodeDisplayName.core(name)
}

@Immutable
data class Subscription(
    val id: String,
    val name: String,
    val nodeCount: Int,
    /** From the provider's `subscription-userinfo` header; null when it did not send one. */
    val quota: SubscriptionQuota? = null,
    val updatedAtMillis: Long? = null,
    val remote: Boolean = false,
    val enabled: Boolean = true,
    val hasRuntimePayload: Boolean = true,
    val manualNode: Boolean = false,
    /** Set only on the result of an import, to tell the user about it once. */
    val skippedAtImport: SkippedNodeNotice? = null,
    val position: Int? = null,
    val hiddenCount: Int = 0,
)

@Immutable
data class SubscriptionQuota(
    val usedBytes: Long,
    val totalBytes: Long,
    val expireAtMillis: Long?,
    val incompleteCounters: Boolean = false,
) {
    val usedFraction: Float
        get() = if (totalBytes > 0) (usedBytes.toDouble() / totalBytes).toFloat().coerceIn(0f, 1f) else 0f
}

enum class SubscriptionSourceKind(val label: String) {
    REMOTE("HTTPS 远程订阅"),
    LOCAL_FILE("本地文件"),
    QR_CODE("二维码"),
    INLINE("手动输入"),
    UNKNOWN("来源未知"),
}

/**
 * Decrypted source data exists only while the user explicitly keeps the editor open.
 */
@Immutable
data class EditableSubscription(
    val id: String,
    val name: String,
    val sourceKind: SubscriptionSourceKind,
    val sourceUrl: String,
    val importCounts: io.weave.client.subscription.SubscriptionImportCounts? = null,
)

@Immutable
data class RouteTarget(
    val kind: RouteKind,
    val label: String,
    val subscriptionId: String? = null,
    val nodeId: String? = null,
    val groupId: String? = null,
)

@Immutable
data class AppRoute(
    val packageName: String,
    val appName: String,
    val monogram: String,
    val target: RouteTarget,
    val tint: Long,
)

@Immutable
enum class NetworkPathStatus(val label: String) {
    INACTIVE("未连接"), STARTING("正在连接"), TUN_READY("隧道已建立"),
    WAITING_NETWORK("等待网络"), RECOVERING("正在恢复"), VERIFIED("出口已验证"),
}

/** Cumulative engine counters for this tunnel only. No sampling window or persisted history. */
@Immutable
data class SessionTraffic(val uploadedBytes: Long, val downloadedBytes: Long) {
    init { require(uploadedBytes >= 0 && downloadedBytes >= 0) }

    val totalBytes: Long get() = uploadedBytes + downloadedBytes.coerceAtMost(Long.MAX_VALUE - uploadedBytes)
    val downloadShare: Float? get() {
        val total = downloadedBytes.toDouble() + uploadedBytes
        return if (total > 0) (downloadedBytes / total).toFloat() else null
    }
}

/** The bridge is not checked until local subscriptions have been read successfully. */
enum class StartupCheck { PENDING, SUBSCRIPTIONS_FAILED, COMPLETE }

/** The saved settings failed to apply, but the previous tunnel configuration is still installed. */
@Immutable
data class RetainedConfiguration(val mode: RoutingMode, val reason: String)

@Immutable
data class DashboardState(
    val connectionState: ConnectionState = ConnectionState.DISCONNECTED,
    val routingMode: RoutingMode = RoutingMode.RULE,
    val defaultRouteTarget: RouteTarget? = null,
    val activeNode: ProxyNode? = null,
    val uploadBytesPerSecond: Long = 0,
    val downloadBytesPerSecond: Long = 0,
    val attributedAppConnections: Long = 0,
    val coreAvailable: Boolean = false,
    val statusMessage: String? = null,
    val networkPathStatus: NetworkPathStatus = NetworkPathStatus.INACTIVE,
    val hasUsableSubscription: Boolean? = null,
    val connectionFailure: String? = null,
    val retainedConfiguration: RetainedConfiguration? = null,
    val sessionTraffic: SessionTraffic? = null,
    val fallbackToken: String? = null,
    val exitSignal: io.weave.client.core.control.ExitSignal = io.weave.client.core.control.ExitSignal.FINE,
    /** Wall-clock start of the running session, or 0. */
    val connectedSince: Long = 0,
    val startupCheck: StartupCheck = StartupCheck.COMPLETE,
)
