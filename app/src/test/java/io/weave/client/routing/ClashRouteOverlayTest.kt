package io.weave.client.routing

import io.weave.client.domain.NetworkPreferences
import io.weave.client.domain.ProxyNode
import org.junit.Assert.*
import org.junit.Test

class ClashRouteOverlayTest {
    private val node = ProxyNode("one", "primary", "test", "source", "ss", null)
    private val yaml = """
        external-controller: "127.0.0.1:1"
        proxy-groups:
          - {name: Group, type: select, proxies: [primary]}
          - {name: Other, type: fallback, proxies: [missing]}
        rules:
          - DOMAIN-SUFFIX,example.org,Group
          - DOMAIN,local.example,DIRECT
          - DOMAIN,other.example,Other
          - MATCH,DEFAULT
        dns:
          nameserver-policy:
            '+.example.org': https://dns.alidns.com/dns-query
          fake-ip-filter: ['+.example.org']
    """.trimIndent()

    @Test fun onlyUnambiguousLocalMembersAndKnownDnsAreEligible() {
        val preview = ClashRouteOverlay.parse(yaml, listOf(node), NetworkPreferences())
        assertEquals(4, preview.omitted)
        assertEquals(CustomGroupStrategy.SELECT, preview.groups.single().strategy)
        assertEquals(preview.groups.single().id, preview.rules.first().groupId)
        assertEquals(2, preview.rules.size)
        assertTrue(preview.dns.single().realAddress)
        assertNotNull(preview.dns.single().resolver)
        val restricted = preview.selected(ClashRouteOverlay.Selection(groups = false, dns = false))
        assertEquals(LocalRuleAction.DIRECT, restricted.rules.single().action)
        assertTrue(restricted.groups.isEmpty() && restricted.dns.isEmpty())
        val ambiguous = ClashRouteOverlay.parse(yaml, listOf(node, node.copy(id = "two")), NetworkPreferences())
        assertTrue(ambiguous.groups.isEmpty())
        assertEquals(1, ambiguous.rules.size)
    }
}
