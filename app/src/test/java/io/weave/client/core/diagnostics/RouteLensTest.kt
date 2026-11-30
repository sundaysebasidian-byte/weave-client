package io.weave.client.core.diagnostics

import io.weave.client.domain.Ipv6Mode
import io.weave.client.domain.AppRoute
import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.RoutingMode
import io.weave.client.routing.LocalRouteRule
import io.weave.client.routing.LocalRuleAction
import io.weave.client.routing.LocalRuleType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RouteLensTest {
    @Test
    fun `safety rule is explained before an app direct rule`() {
        val result = RouteLens.evaluate(RouteLensQuery(packageName = "test", domain = "dns.google", port = 443),
            listOf(AppRoute("test", "Test", "T", RouteTarget(RouteKind.DIRECT, "直连"), 0L)),
            RoutingMode.RULE, RouteTarget(RouteKind.AUTO, "自动选择"), NetworkPreferences())
        assertEquals(RouteKind.BLOCK, result.targetKind)
        assertTrue(result.matchedRule.startsWith("安全拦截"))
    }

    @Test
    fun `DNS port is blocked even in direct mode`() {
        val result = RouteLens.evaluate(RouteLensQuery(domain = "example.com", port = 853),
            emptyList(), RoutingMode.DIRECT, null, NetworkPreferences())
        assertEquals(RouteKind.BLOCK, result.targetKind)
    }

    @Test
    fun `application rule wins over default target`() {
        val result = RouteLens.evaluate(
            query = RouteLensQuery(
                packageName = "com.example.browser",
                appName = "Browser",
                domain = "example.com",
                port = 443,
            ),
            routes = listOf(
                AppRoute(
                    packageName = "com.example.browser",
                    appName = "Browser",
                    monogram = "B",
                    target = RouteTarget(RouteKind.DIRECT, "直连"),
                    tint = 0L,
                ),
            ),
            mode = RoutingMode.RULE,
            defaultTarget = RouteTarget(RouteKind.AUTO, "自动选择"),
            preferences = NetworkPreferences(),
        )

        assertEquals("应用规则 · Browser", result.matchedRule)
        assertEquals(RouteKind.DIRECT, result.targetKind)
        assertTrue(result.checks.any { it.title == "隐私提示" })
    }

    @Test
    fun `stun is verified only when explicit block is enabled`() {
        val result = RouteLens.evaluate(
            query = RouteLensQuery(domain = "stun.example", port = 3478, protocol = "UDP"),
            routes = emptyList(),
            mode = RoutingMode.RULE,
            defaultTarget = RouteTarget(RouteKind.AUTO, "自动选择"),
            preferences = NetworkPreferences(blockUdpStun = true),
        )

        assertEquals(LensState.VERIFIED, result.checks.first { it.title == "UDP / WebRTC" }.state)
    }

    @Test
    fun `local domain rule is explained after application rule`() {
        val rule = LocalRouteRule(
            type = LocalRuleType.DOMAIN_SUFFIX,
            value = "example.com",
            action = LocalRuleAction.REJECT,
        )
        val result = RouteLens.evaluate(
            query = RouteLensQuery(domain = "cdn.example.com", port = 443),
            routes = emptyList(),
            mode = RoutingMode.RULE,
            defaultTarget = RouteTarget(RouteKind.AUTO, "自动选择"),
            preferences = NetworkPreferences(),
            localRules = listOf(rule),
        )
        assertEquals("本地规则 · 域名后缀 example.com", result.matchedRule)
        assertEquals(RouteKind.BLOCK, result.targetKind)
        assertEquals(rule, result.localRule)
    }

    @Test fun literalAddressInTheHostFieldHitsIpFamilyAndLocalNetworkRules() {
        fun evaluate(host: String, mode: Ipv6Mode, ip: String? = null) = RouteLens.evaluate(
            RouteLensQuery(domain = host, ip = ip, port = 443), emptyList(), RoutingMode.RULE,
            RouteTarget(RouteKind.AUTO, "Auto"), NetworkPreferences(ipv6Mode = mode),
            listOf(LocalRouteRule(type = LocalRuleType.IP_CIDR, value = "192.0.2.0/24", action = LocalRuleAction.REJECT)),
        )
        assertEquals(RouteKind.BLOCK, evaluate("192.0.2.15", Ipv6Mode.DUAL_STACK).targetKind)
        assertEquals(RouteKind.BLOCK, evaluate("[2001:db8::1]", Ipv6Mode.IPV4_ONLY).targetKind)
        assertEquals(RouteKind.AUTO, evaluate("example.invalid", Ipv6Mode.DUAL_STACK).targetKind)
        assertEquals(RouteKind.AUTO, evaluate("192.0.2.15", Ipv6Mode.DUAL_STACK, "198.51.100.15").targetKind)
    }
    @Test fun groupRoutingAndGeodataCaveatAreOfflineAndFailClosed() {
        val owner = java.util.UUID.randomUUID().toString()
        val local = LocalRouteRule(type = LocalRuleType.EXPRESSION, value = "fixture.test & tcp & port:8443",
            action = LocalRuleAction.REJECT, groupId = owner)
        fun lens(proto: String, geography: Boolean, names: Map<String, String>) = RouteLens.evaluate(
            RouteLensQuery(domain = "fixture.test", port = 8443, protocol = proto), emptyList(), RoutingMode.RULE,
            RouteTarget(RouteKind.DIRECT, ""), NetworkPreferences(domesticDirect = geography), listOf(local), names)
        val group = lens("TCP", true, mapOf(owner to "Lab"))
        assertEquals(RouteKind.GROUP, group.targetKind)
        assertEquals(LensState.UNKNOWN, group.checks.single { it.title == "最终出口" }.state)
        assertEquals(LensState.UNKNOWN, group.checks.single { it.title == "GeoIP / Geosite" }.state)
        assertEquals(RouteKind.BLOCK, lens("TCP", true, emptyMap()).targetKind)
        assertEquals(RouteKind.DIRECT, lens("UDP", true, emptyMap()).targetKind)
        assertTrue(lens("TCP", false, emptyMap()).checks.none { it.title == "GeoIP / Geosite" })
    }
}
