package io.weave.client.core.diagnostics

import io.weave.client.domain.AppRoute
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsTransport
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRouteRuleValidator
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleMatcher
import io.weave.client.routing.LocalRuleType
import io.weave.client.routing.ServiceCatalog
import io.weave.client.routing.ServiceCategory
import io.weave.client.routing.ServiceExits
import io.weave.client.core.engine.MihomoFeatureCompiler

enum class LensState {
    VERIFIED,
    UNKNOWN,
    NOT_TESTED,
    ATTENTION,
}

data class RouteLensQuery(
    val packageName: String = "",
    val appName: String = "未指定应用",
    val domain: String,
    val ip: String? = null,
    val port: Int,
    val protocol: String = "TCP",
)

data class RouteLensCheck(
    val title: String,
    val state: LensState,
    val detail: String,
)

/** Stable, non-identifying source of an offline routing decision. */
enum class RouteDecisionSource { SAFETY_RULE, GLOBAL_DIRECT, APP_RULE, LOCAL_RULE, SERVICE, CUSTOM_SERVICE, DEFAULT, NO_EXIT, UNKNOWN }

data class RouteLensResult(
    val query: RouteLensQuery,
    val matchedRule: String,
    val target: String,
    val targetKind: RouteKind?,
    val checks: List<RouteLensCheck>,
    val localRule: LocalRouteRule? = null,
    val service: ServiceCategory? = null,
    val customService: String? = null,
    val decisionSource: RouteDecisionSource = RouteDecisionSource.UNKNOWN,
)

/**
 * Explains the local routing plan without opening a socket or resolving the supplied domain.
 * This is intentionally a deterministic simulator: the result describes the rules that will be
 * assembled, not a claim about what a remote server actually observed.
 */
object RouteLens {
    fun evaluate(
        query: RouteLensQuery,
        routes: List<AppRoute>,
        mode: RoutingMode,
        defaultTarget: RouteTarget?,
        preferences: NetworkPreferences,
        localRules: List<LocalRouteRule> = emptyList(),
        usableGroups: Map<String, String> = emptyMap(),
        serviceExits: ServiceExits = emptyMap(),
        serviceCatalog: ServiceCatalog? = null,
        customServices: List<io.weave.client.routing.CustomService> = emptyList(),
    ): RouteLensResult {
        val rulesActive = mode == RoutingMode.RULE
        val ip = query.ip?.takeIf(String::isNotBlank) ?: numericHost(query.domain)
        val safetyRule = leadingMatch(query, ip, preferences)
        val appRoute = if (rulesActive) routes.firstOrNull { it.packageName == query.packageName } else null
        val localRule = if (appRoute != null || safetyRule != null) null else LocalRuleMatcher.firstMatch(
            host = query.domain,
            ip = ip,
            rules = localRules.takeIf { rulesActive }.orEmpty(),
            protocol = query.protocol, port = query.port,
        )
        val service = if (!rulesActive || safetyRule != null || appRoute != null || localRule != null || serviceCatalog == null) null
            else ServiceCategory.entries.firstOrNull { category ->
                category in serviceExits && (serviceCatalog.match(category, query.domain) != null ||
                    ip != null && serviceCatalog.matchAddress(category, ip) != null)
            }
        val custom = if (!rulesActive || safetyRule != null || appRoute != null || localRule != null || service != null) null
            else customServices.firstOrNull {
                it.target != null && (it.match(query.domain.trim().lowercase().trimEnd('.')) != null || ip != null && it.match(ip) != null)
            }
        val selected = when {
            safetyRule != null -> RouteTarget(RouteKind.BLOCK, "阻止")
            mode == RoutingMode.DIRECT -> RouteTarget(RouteKind.DIRECT, "直连")
            appRoute != null -> appRoute.target
            localRule?.groupId != null -> usableGroups[localRule.groupId]?.let {
                RouteTarget(RouteKind.GROUP, it, groupId = localRule.groupId)
            } ?: RouteTarget(RouteKind.BLOCK, "阻止")
            localRule?.action == LocalRuleAction.DIRECT -> RouteTarget(RouteKind.DIRECT, "直连")
            localRule?.action == LocalRuleAction.REJECT -> RouteTarget(RouteKind.BLOCK, "阻止")
            service != null -> serviceExits.getValue(service)
            custom != null -> custom.target
            defaultTarget != null -> defaultTarget
            else -> null
        }
        val matchedRule = when {
            safetyRule != null -> "安全拦截 · $safetyRule"
            mode == RoutingMode.DIRECT -> "全局直连模式"
            appRoute != null -> "应用规则 · ${appRoute.appName}"
            localRule != null -> "本地规则 · ${localRule.type.label} ${localRule.value}"
            service != null || custom != null -> "服务分流"
            defaultTarget != null -> "默认出口"
            else -> "未命中可用出口"
        }
        val decisionSource = when {
            safetyRule != null -> RouteDecisionSource.SAFETY_RULE
            mode == RoutingMode.DIRECT -> RouteDecisionSource.GLOBAL_DIRECT
            appRoute != null -> RouteDecisionSource.APP_RULE
            localRule != null -> RouteDecisionSource.LOCAL_RULE
            service != null -> RouteDecisionSource.SERVICE
            custom != null -> RouteDecisionSource.CUSTOM_SERVICE
            defaultTarget != null -> RouteDecisionSource.DEFAULT
            else -> RouteDecisionSource.NO_EXIT
        }
        val targetKind = selected?.kind
        val target = when {
            selected == null -> "拒绝（未配置默认出口）"
            selected.kind == RouteKind.BLOCK -> "阻止"
            selected.label.isNotBlank() -> selected.label
            else -> selected.kind.label()
        }
        val checks = buildList {
            add(
                RouteLensCheck(
                    title = "匹配规则",
                    state = if (selected == null) LensState.ATTENTION else LensState.VERIFIED,
                    detail = matchedRule,
                ),
            )
            add(
                RouteLensCheck(
                    title = "最终出口",
                    state = when {
                        selected == null -> LensState.ATTENTION
                        selected.kind == RouteKind.GROUP -> LensState.UNKNOWN
                        safetyRule == null && rulesActive && appRoute == null && localRule == null -> LensState.UNKNOWN
                        else -> LensState.VERIFIED
                    },
                    detail = target,
                ),
            )
            add(RouteLensCheck(
                title = "规则优先级",
                state = LensState.UNKNOWN,
                detail = "安全拦截 > 应用规则 > 离线规则包 > 配置覆写 > 本地域名/IP规则 > 服务分流 > 远程规则集 > 国内直连 > 默认出口；地域规则和最终命中需由内核确认",
            ))
            if (localRule != null && preferences.domesticDirect && targetKind != RouteKind.DIRECT) {
                add(RouteLensCheck("GeoIP / Geosite", LensState.UNKNOWN,
                    "本地规则先于地域直连；仅当两者都匹配时才覆盖。未查询地域库。"))
            }
            add(dnsCheck(preferences))
            add(udpCheck(query, preferences))
            add(
                RouteLensCheck(
                    title = if (preferences.ipv6Mode == Ipv6Mode.IPV6_ONLY) "IPv4 旁路" else "IPv6 旁路",
                    state = if (preferences.ipv6Mode != Ipv6Mode.DUAL_STACK) {
                        LensState.VERIFIED
                    } else {
                        LensState.UNKNOWN
                    },
                    detail = when (preferences.ipv6Mode) {
                        Ipv6Mode.IPV4_ONLY -> "IPv6 已在运行规则中拒绝"
                        Ipv6Mode.IPV6_ONLY -> "IPv4 已在运行规则中拒绝"
                        Ipv6Mode.DUAL_STACK -> "双栈已开启；此解释器不执行外部 IPv6 泄漏测试"
                    },
                ),
            )
            if (targetKind == RouteKind.DIRECT) {
                add(
                    RouteLensCheck(
                        title = "隐私提示",
                        state = LensState.ATTENTION,
                        detail = "这是显式直连，代理节点不会看到该请求",
                    ),
                )
            }
        }
        return RouteLensResult(
            query = query,
            matchedRule = matchedRule,
            target = target,
            targetKind = targetKind,
            checks = checks,
            localRule = localRule,
            service = service, customService = custom?.name,
            decisionSource = decisionSource,
        )
    }

    private fun numericHost(rawHost: String): String? {
        val host = rawHost.trim().removeSurrounding("[", "]")
        val isAddress = if (':' in host) LocalRouteRuleValidator.parseIpv6Address(host) != null
            else LocalRouteRuleValidator.parseIpv4Address(host, host.length) != null
        return host.takeIf { isAddress }
    }

    private val transportRule = Regex("AND,\\(\\(NETWORK,(TCP|UDP)\\),\\(DST-PORT,(\\d+)(?:-(\\d+))?\\)\\),REJECT")

    private fun leadingMatch(query: RouteLensQuery, ip: String?, preferences: NetworkPreferences): String? {
        return MihomoFeatureCompiler.leadingRules(preferences).firstOrNull { rule ->
            val transport = transportRule.matchEntire(rule)
            if (transport != null) {
                val from = transport.groupValues[2].toInt()
                val to = transport.groupValues[3].toIntOrNull() ?: from
                query.protocol.equals(transport.groupValues[1], ignoreCase = true) && query.port in from..to
            } else {
                val parts = rule.split(',')
                val type = when (parts.firstOrNull()) {
                    "DOMAIN-SUFFIX" -> LocalRuleType.DOMAIN_SUFFIX
                    "IP-CIDR" -> LocalRuleType.IP_CIDR
                    "IP-CIDR6" -> LocalRuleType.IP_CIDR6
                    else -> null
                }
                type != null && parts.size >= 3 && LocalRuleMatcher.firstMatch(query.domain, ip,
                    listOf(LocalRouteRule(type = type, value = parts[1], action = LocalRuleAction.REJECT))) != null
            }
        }
    }

    private fun dnsCheck(preferences: NetworkPreferences): RouteLensCheck {
        val detail = when (preferences.dnsProfile) {
            DnsProfile.CUSTOM -> if (preferences.customDnsEndpoint.isBlank()) {
                "自定义 DNS 尚未填写"
            } else {
                "${preferences.effectiveDnsTransport.label} 加密解析 · 自定义端点"
            }
            else -> "${preferences.effectiveDnsTransport.label} 加密解析 · ${preferences.dnsProfile.label}"
        }
        val state = if (preferences.dnsProfile == DnsProfile.CUSTOM &&
            preferences.customDnsEndpoint.isBlank()
        ) {
            LensState.ATTENTION
        } else {
            LensState.VERIFIED
        }
        return RouteLensCheck("DNS 策略", state, detail)
    }

    private fun udpCheck(
        query: RouteLensQuery,
        preferences: NetworkPreferences,
    ): RouteLensCheck {
        val isStun = query.protocol.equals("UDP", ignoreCase = true) &&
            query.port in 3478..3479 ||
            query.protocol.equals("UDP", ignoreCase = true) && query.port in 19302..19309
        return when {
            isStun && preferences.blockUdpStun -> RouteLensCheck(
                "UDP / WebRTC",
                LensState.VERIFIED,
                "STUN 端口 ${query.port} 已按规则阻断",
            )
            isStun -> RouteLensCheck(
                "UDP / WebRTC",
                LensState.UNKNOWN,
                "STUN 端口未阻断；是否暴露取决于应用和运行时",
            )
            query.protocol.equals("UDP", ignoreCase = true) && query.port == 443 -> RouteLensCheck(
                "QUIC",
                LensState.UNKNOWN,
                "UDP/443 不属于当前 STUN 阻断范围；此处不宣称 QUIC 已禁用",
            )
            else -> RouteLensCheck(
                "UDP / QUIC",
                LensState.NOT_TESTED,
                "当前查询不触发专门的 UDP 检查",
            )
        }
    }

    private fun RouteKind.label(): String = when (this) {
        RouteKind.AUTO -> "自动选择"
        RouteKind.FIXED -> "固定节点"
        RouteKind.DIRECT -> "直连"
        RouteKind.BLOCK -> "阻止"
        RouteKind.GROUP -> "自定义策略组"
    }
}
