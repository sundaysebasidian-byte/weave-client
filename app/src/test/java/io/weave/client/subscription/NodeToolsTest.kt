package io.weave.client.subscription

import io.weave.client.domain.AppRoute
import io.weave.client.domain.ProxyNode
import io.weave.client.domain.RouteKind
import io.weave.client.domain.RouteReferenceSanitizer
import io.weave.client.domain.RouteTarget
import io.weave.client.domain.Subscription
import io.weave.client.routing.CustomGroupStrategy
import io.weave.client.routing.CustomProxyGroup
import io.weave.client.routing.NodeRef
import io.weave.client.routing.eligibleForAutomaticUse
import io.weave.client.ui.NodeFilter
import io.weave.client.ui.NodeHealthIndex
import io.weave.client.ui.filterNamedPickerRows
import io.weave.client.ui.filterNodeChoices
import io.weave.client.ui.pickerDisplayName
import org.junit.Assert.*
import org.junit.Test

class NodeToolsTest {
    @Test fun multiplierIsBoundedByWordsAndUnknownIsAllowed() {
        for ((name, value) in mapOf("Tokyo 0.5x" to 0.5, "新加坡2倍" to 2.0, "[x3]" to 3.0,
            "香港×0.25" to 0.25, "0.5 X" to 0.5, "US 3×" to 3.0)) {
            assertEquals(name, value, nodeMultiplier(name))
            assertFalse(SubscriptionOptions.DEFAULT.exceedsLimit(name))
            assertEquals(value > 1.0, SubscriptionOptions(maxMultiplier = 1.0).exceedsLimit(name))
        }
        for (name in listOf("IPv6 x", "IPv6x", "4K", "x86_64 2x", "0x", "1920x1080", "2x 0.5x", "x3D", "1.2.3x")) {
            assertNull(name, nodeMultiplier(name))
            assertFalse(SubscriptionOptions(maxMultiplier = 0.5).exceedsLimit(name))
        }
    }

    @Test fun aliasNeverChangesTheMatcherOrIdentity() {
        val original = ProxyNode("a", "東京 2倍", "", "one", "ss", null)
        val node = original.copy(alias = "Foo 0.5x")
        val nodes = listOf(node, original.copy(id = "b", name = "Elsewhere"))
        for (term in listOf("東京", "foo")) {
            assertEquals(listOf(node), filterNamedPickerRows(nodes, term) {})
            assertEquals(listOf(node), filterNodeChoices(nodes, term))
        }
        assertEquals(node.alias, pickerDisplayName(node, emptyMap()))
        assertEquals(listOf(node), NodeFilter(multiplier = 2.0).project(nodes, NodeHealthIndex(emptyList()), false) {})
        assertEquals("東京 2倍", node.copy(alias = null).displayName)
        val providers = listOf(Subscription("one", "Fixture", 2))
        val fixed = RouteTarget(RouteKind.FIXED, node.displayName, node.subscriptionId, node.id)
        assertEquals(fixed, RouteReferenceSanitizer.defaultTarget(fixed, providers, nodes))
        val app = AppRoute("org.example", "Fixture", "F", fixed, 0)
        assertEquals(fixed.copy(label = original.displayName),
            RouteReferenceSanitizer.routes(listOf(app), providers, nodes).single().target)
        val options = SubscriptionOptions(hiddenWords = listOf("Else"), hiddenIds = setOf("a"))
        assertTrue(options.hides(StoredNode("a", "Name", "ss")))
        assertTrue(options.hides(StoredNode("b", "Elsewhere", "ss")))
        assertFalse(options.hides(StoredNode("c", "Name", "ss")))
    }

    @Test fun automaticMembersAndEntryPoolsRespectExclusionsWithoutBypassingAChain() {
        val main = NodeRef("one", "first")
        val spare = NodeRef("one", "second")
        val exit = NodeRef("two", "last")
        val group = CustomProxyGroup(name = "Fixture", members = listOf(main, spare))
        val fixed = group.copy(strategy = CustomGroupStrategy.SELECT)
        assertEquals(fixed, fixed.eligibleForAutomaticUse { true })
        assertEquals(listOf(spare), group.eligibleForAutomaticUse { it == main }.members)
        val chain = group.copy(entry = main, members = listOf(exit))
        assertEquals(chain, chain.eligibleForAutomaticUse { it == main })
        val pool = chain.copy(entryFallbacks = listOf(spare))
        assertEquals(listOf(spare), pool.eligibleForAutomaticUse { it == main }.entryCandidates)
        assertTrue(pool.eligibleForAutomaticUse { it != exit }.members.isEmpty())
    }

    @Test fun linksRoundTripThroughQrAndSubscriptionImport() {
        val parser = SubscriptionPayloadParser()
        val uuid = "01234567-89ab-4cde-8123-456789abcdef"
        for (input in listOf(
            "ss://aes-128-gcm:p%40ss%3Aword@example.com:443#%E6%9D%B1%E4%BA%AC",
            "vless://$uuid@example.com:443?security=tls&sni=edge.example.com&type=ws&path=%2Fa%3Fb&host=edge.example.com#A%20B",
            "vmess://$uuid@example.com:443?type=grpc&serviceName=abc&security=tls#Test",
            "trojan://p%23%3F%40%25%2B@[2001:db8::1]:443?sni=edge.example.com#A%23B",
            "hysteria2://p%26ss@192.0.2.1:443?sni=example.com#Node",
            "anytls://secret@example.com:443?sni=example.com#A",
            "socks5://user:p%3Ass@example.com:1080#Socks",
        )) {
            val node = parser.runtimeNodes(input).single()
            val link = checkNotNull(NodeShareLink.export(node)) { node["type"].toString() }
            val inline = QrSubscriptionDecoder().decode(link) as QrSubscriptionInput.InlinePayload
            assertEquals(node, parser.runtimeNodes(parser.normalizeForMihomo(inline.payload)).single())
        }
        val tcp = parser.runtimeNodes("trojan://password@example.com:443#A").single() + ("udp" to false)
        assertEquals(tcp, parser.runtimeNodes(checkNotNull(NodeShareLink.export(tcp))).single())
        assertNull(NodeShareLink.export(tcp + ("dialer-proxy" to "required")))
        assertNull(NodeShareLink.export(tcp + ("type" to "openvpn")))
    }

    @Test fun detailNeverEchoesUntrustedOptions() {
        val data = mapOf("type" to "vless", "tls" to true, "network" to "fake-secret", "cipher" to "fake-secret",
            "uuid" to "fake-secret", "password" to "fake-secret", "udp" to true)
        assertEquals(NodeDetails(null, "TLS", true), NodeDetails.read(data))
        assertFalse(NodeDetails.read(data).toString().contains("fake-secret"))
    }
}
