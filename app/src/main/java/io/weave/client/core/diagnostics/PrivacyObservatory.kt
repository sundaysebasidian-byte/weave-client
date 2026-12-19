package io.weave.client.core.diagnostics

import io.weave.client.core.vpn.VpnRuntimeSnapshot
import io.weave.client.core.vpn.isCurrentTun
import io.weave.client.domain.AppRoute
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DnsProfile
import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.NetworkPathStatus
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode

enum class ObservatoryState {
    VERIFIED,
    CONFIGURED,
    UNKNOWN,
    NOT_TESTED,
    ATTENTION,
}

data class PrivacyObservation(
    val id: String,
    val title: String,
    val state: ObservatoryState,
    val detail: String,
)

data class PrivacyObservationReport(
    val generatedAtEpochMillis: Long,
    val observations: List<PrivacyObservation>,
) {
    val configurationUnknown: Boolean get() = observations.any { it.id == "configuration" && it.state == ObservatoryState.UNKNOWN }
    val verifiedCount: Int get() = observations.count { it.state == ObservatoryState.VERIFIED }
    val attentionCount: Int get() = observations.count { it.state == ObservatoryState.ATTENTION }
    val configuredCount: Int get() = observations.count { it.state == ObservatoryState.CONFIGURED }
    val summary: String
        get() = "$verifiedCount 项本机状态已确认 · $configuredCount 项已配置 · ${observations.size - verifiedCount - configuredCount} 项待核验"
}

/**
 * Produces a local, evidence-labeled privacy report. It never performs a remote leak test and
 * therefore never turns configuration into a fabricated safety percentage.
 */
object PrivacyObservatory {
    private val runtimeEvidence = setOf("dns-leak-guard", "dns-filter", "ipv6", "webrtc")

    fun inspect(
        connectionState: ConnectionState,
        routingMode: RoutingMode,
        preferences: NetworkPreferences,
        routes: List<AppRoute> = emptyList(),
        defaultTarget: RouteTarget? = null,
        now: Long = System.currentTimeMillis(),
        lockdownEnabled: Boolean? = null,
    ): PrivacyObservationReport = report(
        connectionState, PrivacyConfiguration.from(routingMode, preferences, routes, defaultTarget),
        lockdownEnabled, now,
    )

    internal fun inspectSession(
        runtime: VpnRuntimeSnapshot,
        lockdownEnabled: Boolean?,
        saved: () -> PrivacyConfiguration,
    ): PrivacyObservationReport {
        val connected = runtime.state == ConnectionState.CONNECTED
        val state = when {
            !connected -> runtime.state
            runtime.isCurrentTun(runtime.revision) -> ConnectionState.CONNECTED
            runtime.pathStatus == NetworkPathStatus.WAITING_NETWORK -> ConnectionState.ERROR
            else -> ConnectionState.CONNECTING
        }
        val config = when (runtime.state) {
            ConnectionState.CONNECTED -> runtime.installedPrivacy?.takeIf { it.ipv6Mode == runtime.installedTunIpMode }
            ConnectionState.CONNECTING -> null
            ConnectionState.ERROR, ConnectionState.DISCONNECTED -> saved()
        }
        return report(
            state, config, lockdownEnabled, System.currentTimeMillis(),
            runtime.retainedConfiguration?.reason?.takeIf { connected },
        )
    }

    private fun report(
        connectionState: ConnectionState,
        config: PrivacyConfiguration?,
        lockdownEnabled: Boolean?,
        now: Long,
        rejected: String? = null,
    ): PrivacyObservationReport {
        val observations = buildList {
            add(
                PrivacyObservation(
                    id = "vpn",
                    title = "VPN 隧道",
                    state = when (connectionState) {
                        ConnectionState.CONNECTED -> ObservatoryState.VERIFIED
                        ConnectionState.ERROR -> ObservatoryState.ATTENTION
                        ConnectionState.CONNECTING -> ObservatoryState.NOT_TESTED
                        ConnectionState.DISCONNECTED -> ObservatoryState.NOT_TESTED
                    },
                    detail = when (connectionState) {
                        ConnectionState.CONNECTED -> "本地运行状态确认 TUN 已建立"
                        ConnectionState.ERROR -> "运行状态异常；不要把当前连接视为受保护"
                        ConnectionState.CONNECTING -> "正在建立，尚未完成检查"
                        ConnectionState.DISCONNECTED -> "未连接，无法确认设备流量受保护"
                    },
                ),
            )
            if (rejected != null) {
                add(PrivacyObservation("retained", "新配置未生效", ObservatoryState.ATTENTION, rejected))
            }
            if (config != null) {
                addConfiguration(config)
            } else {
                add(PrivacyObservation("configuration", "本地配置证据", ObservatoryState.UNKNOWN, "未检测"))
            }
            add(
                PrivacyObservation(
                    id = "kill-switch",
                    title = "系统断网保护",
                    state = when (lockdownEnabled) {
                        true -> ObservatoryState.VERIFIED
                        false -> ObservatoryState.ATTENTION
                        null -> ObservatoryState.UNKNOWN
                    },
                    detail = when (lockdownEnabled) {
                        true -> "系统已确认始终开启 VPN 和阻止无 VPN 连接"
                        false -> "系统断网保护尚未开启；请在系统 VPN 设置中开启"
                        null -> "连接后可读取系统断网保护状态；旧版系统需在 VPN 设置中确认"
                    },
                ),
            )
        }
        // Settings are not proof that runtime filtering is active while stopped or recovering.
        if (connectionState == ConnectionState.CONNECTED) return PrivacyObservationReport(now, observations)
        val scoped = observations.map { observation ->
            if (observation.id in runtimeEvidence) {
                observation.copy(
                    state = ObservatoryState.NOT_TESTED,
                    detail = "未连接：仅保留配置，尚未验证运行效果",
                )
            } else observation
        }
        return PrivacyObservationReport(now, scoped)
    }

    private fun MutableList<PrivacyObservation>.addConfiguration(config: PrivacyConfiguration) {
        add(
            PrivacyObservation(
                id = "dns",
                title = "加密 DNS 配置",
                state = if (config.dnsTransport == null) ObservatoryState.ATTENTION else ObservatoryState.CONFIGURED,
                detail = if (config.dnsTransport == null) {
                    "自定义配置为空"
                } else if (config.encryptedBootstrap) {
                    "已选择加密引导 DNS，只解析加密 DNS 服务的地址"
                } else {
                    "${config.dnsTransport.label} · ${config.dnsProfile.label}；解析器域名的引导查询使用明文 DNS，实际泄漏情况需独立核验"
                },
            ),
        )
        add(
            PrivacyObservation(
                id = "dns-leak-guard",
                title = "DNS 旁路拒绝",
                state = ObservatoryState.CONFIGURED,
                detail = "已配置 DNS 旁路拒绝规则；实际阻断仍需核验，自定义浏览器 DoH 需单独检查",
            ),
        )
        val filtering = config.dnsProfile == DnsProfile.AD_BLOCK || config.dnsProfile == DnsProfile.FAMILY
        add(
            PrivacyObservation(
                id = "dns-filter",
                title = "广告 / 家庭过滤",
                state = if (filtering) ObservatoryState.CONFIGURED else ObservatoryState.NOT_TESTED,
                detail = if (filtering) {
                    "已选择本地广告或家庭过滤；实际过滤效果仍需核验"
                } else {
                    "当前配置未启用本地过滤规则"
                },
            ),
        )
        add(
            PrivacyObservation(
                id = "ipv6",
                title = if (config.ipv6Mode == Ipv6Mode.IPV6_ONLY) "IPv4 旁路" else "IPv6 旁路",
                state = if (config.ipv6Mode != Ipv6Mode.DUAL_STACK) {
                    ObservatoryState.CONFIGURED
                } else {
                    ObservatoryState.UNKNOWN
                },
                detail = when (config.ipv6Mode) {
                    Ipv6Mode.IPV4_ONLY -> "已选择仅 IPv4；IPv6 实际阻断情况仍需核验"
                    Ipv6Mode.IPV6_ONLY -> "已选择仅 IPv6；IPv4 实际阻断情况仍需核验"
                    Ipv6Mode.DUAL_STACK -> "双栈模式；未执行外部 IPv6 泄漏测试"
                },
            ),
        )
        add(
            PrivacyObservation(
                id = "webrtc",
                title = "WebRTC / STUN",
                state = if (config.blockUdpStun) {
                    ObservatoryState.CONFIGURED
                } else {
                    ObservatoryState.UNKNOWN
                },
                detail = if (config.blockUdpStun) {
                    "已配置 STUN 端口拒绝规则；不代表禁用所有 WebRTC 连接"
                } else {
                    "未启用 STUN 阻断，浏览器策略可能继续暴露候选地址"
                },
            ),
        )
        val directState = when (config.direct) {
            DirectExposure.GLOBAL, DirectExposure.UNCONFIRMED -> ObservatoryState.UNKNOWN
            else -> ObservatoryState.ATTENTION
        }
        add(PrivacyObservation("direct", "直连出口", directState, config.direct.detail))
    }
}
