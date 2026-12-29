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

    @Test fun nestedGroupOrderAndTypedConditionsSurviveImport() {
        val source = """
            proxy-groups:
              - {name: Top, type: select, proxies: [Leaf]}
              - {name: Leaf, type: fallback, proxies: [primary]}
              - {name: A, type: select, proxies: [B]}
              - {name: B, type: select, proxies: [A]}
            rules:
              - NETWORK,UDP,Top
              - DST-PORT,443-444,Leaf
              - IP-CIDR,192.0.2.0/24,DIRECT,no-resolve
              - DST-PORT,443|tcp,DIRECT
              - NETWORK,SCTP,REJECT
              - NETWORK,TCP,A
        """.trimIndent()
        val plan = ClashRouteOverlay.parse(source, listOf(node), NetworkPreferences())
        assertEquals(listOf("Top", "Leaf"), plan.groups.map { it.name })
        assertEquals(listOf(plan.groups.last().id), plan.groups.first().childGroups)
        assertEquals(listOf("udp", "port:443-444", "192.0.2.0/24"), plan.rules.map { it.value })
        assertEquals(5, plan.omitted)
    }

    @Test fun catalogueRetainsAmbiguousNamesAcrossThirdAndLaterOccurrences() {
        val same = List(4) { node.copy(id = "duplicate-$it") }
        val unique = node.copy(id = "distinct", name = "other")
        val caseVariant = node.copy(id = "case", name = "Primary")
        val result = indexClashOverlayNodes(same + unique + caseVariant)
        assertTrue(result.containsKey("primary"))
        assertNull(result["primary"])
        assertSame(unique, result["other"])
        assertSame(caseVariant, result["Primary"])
        assertFalse(result.containsKey("missing"))
    }
}
