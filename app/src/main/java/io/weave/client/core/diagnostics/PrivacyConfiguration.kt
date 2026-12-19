package io.weave.client.core.diagnostics

import io.weave.client.domain.AppRoute
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.DnsTransport
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode

/** Only report inputs. Never retain resolver URLs, package names or proxy details in the UI mirror. */
data class PrivacyConfiguration(
    val dnsProfile: DnsProfile,
    val dnsTransport: DnsTransport?,
    val encryptedBootstrap: Boolean,
    val ipv6Mode: Ipv6Mode,
    val blockUdpStun: Boolean,
    val direct: DirectExposure,
) {
    companion object {
        fun from(
            mode: RoutingMode,
            preferences: NetworkPreferences,
            routes: List<AppRoute>,
            defaultTarget: RouteTarget?,
        ): PrivacyConfiguration {
            val direct = when {
                mode == RoutingMode.DIRECT -> DirectExposure.ALL
                defaultTarget?.kind == RouteKind.DIRECT -> DirectExposure.DEFAULT_EXIT
                mode == RoutingMode.GLOBAL -> DirectExposure.GLOBAL
                routes.any { it.target.kind == RouteKind.DIRECT } -> DirectExposure.APP
                preferences.domesticDirect -> DirectExposure.DOMESTIC
                else -> DirectExposure.UNCONFIRMED
            }
            val emptyCustom = preferences.dnsProfile == DnsProfile.CUSTOM && preferences.customDnsEndpoint.isBlank()
            return PrivacyConfiguration(
                preferences.dnsProfile, preferences.effectiveDnsTransport.takeUnless { emptyCustom },
                preferences.bootstrapDns.encrypted, preferences.ipv6Mode, preferences.blockUdpStun, direct,
            )
        }
    }
}

enum class DirectExposure(val detail: String) {
    ALL("已选择直连模式，连接不经过代理节点"),
    DEFAULT_EXIT("默认出口为显式直连"),
    APP("规则模式下，至少一个应用选择了直连；匹配的连接不经过代理节点"),
    DOMESTIC("中国大陆直连已开启；匹配的国内与局域网连接不经过代理节点"),
    GLOBAL("全局模式忽略已保存的应用规则与国内直连；出口由默认路由决定，其他策略规则仍需核验"),
    UNCONFIRMED("当前模式下未发现默认或应用直连出口；其他路由规则和真实旁路仍需核验"),
}
