package io.weave.client.routing

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class LocalRuleOrderTest {
    private fun rule(kind: LocalRuleType, value: String, action: LocalRuleAction = LocalRuleAction.REJECT) =
        LocalRouteRuleValidator.normalize(LocalRouteRule(type = kind, value = value, action = action))

    @Test fun explicitGroupCannotFallThroughAndRejectsMalformedNamesOrFallbacks() {
        val owner = UUID.randomUUID().toString()
        val local = rule(LocalRuleType.DOMAIN_SERVICE, "fixture.test:8443/tcp").copy(groupId = owner)
        val expression = rule(LocalRuleType.EXPRESSION, "fixture.test & tcp & port:8443").copy(groupId = owner)
        for (candidate in listOf(local, expression)) {
            assertTrue(LocalRuleCompiler.compile(listOf(candidate), setOf(owner)).single().endsWith(",group.$owner"))
            assertTrue(LocalRuleCompiler.compile(listOf(candidate)).single().endsWith(",REJECT"))
            assertThrows(IllegalArgumentException::class.java) { LocalRuleCompiler.compile(listOf(candidate.copy(groupId = "bad,plain"))) }
            assertThrows(IllegalArgumentException::class.java) { LocalRuleCompiler.compile(listOf(candidate.copy(action = LocalRuleAction.DIRECT))) }
        }
    }

    @Test fun domainBoundariesCoverageAndDisabledRules() {
        val broad = rule(LocalRuleType.DOMAIN_SUFFIX, "example.test")
        val exact = rule(LocalRuleType.DOMAIN, "one.example.test", LocalRuleAction.DIRECT)
        val outside = rule(LocalRuleType.DOMAIN, "notexample.test")
        assertEquals(mapOf(exact.id to LocalRulePrecedence(0, true)), LocalRuleOrder.explain(listOf(broad, exact, outside)))
        assertEquals(mapOf(broad.id to LocalRulePrecedence(0, false)), LocalRuleOrder.explain(listOf(exact, broad)))
        assertTrue(LocalRuleOrder.explain(listOf(broad.copy(enabled = false), exact)).isEmpty())
    }

    @Test fun intersectingServicesAreNotReportedAsFullCoverage() {
        val a = rule(LocalRuleType.DOMAIN_SERVICE, "one.test:440-444/tcp", LocalRuleAction.DIRECT)
        val b = rule(LocalRuleType.DOMAIN_SERVICE, "one.test:443-447/tcp+udp")
        val different = rule(LocalRuleType.DOMAIN_SERVICE, "one.test:442/udp")
        assertEquals(mapOf(b.id to LocalRulePrecedence(0, false)), LocalRuleOrder.explain(listOf(a, b, different)))
    }

    @Test fun ipv4AndIpv6ContainmentUseNetworkBits() {
        val base = rule(LocalRuleType.IP_CIDR, "192.0.2.12/25")
        val nested = rule(LocalRuleType.IP_CIDR, "192.0.2.55/32")
        val ip6 = rule(LocalRuleType.IP_CIDR6, "2001:db8::10/32")
        val host6 = rule(LocalRuleType.IP_CIDR6, "2001:db8:25::5/128")
        val hints = LocalRuleOrder.explain(listOf(base, nested, ip6, host6))
        assertEquals(mapOf(nested.id to LocalRulePrecedence(0, true), host6.id to LocalRulePrecedence(2, true)), hints)
    }
    @Test fun largeHomogeneousRulesPreserveTheFirstEnabledMatchingIndex() {
        for ((kind, shared) in listOf(
            LocalRuleType.DOMAIN to "repeat.example",
            LocalRuleType.EXPRESSION to "repeat.example & tcp & port:443",
        )) {
            val first = rule(kind, shared)
            val skip = first.copy(id = UUID.randomUUID().toString(), enabled = false)
            val matching = first.copy(id = UUID.randomUUID().toString(), action = LocalRuleAction.DIRECT)
            val background = (0 until 150).map {
                val domain = "local-$it.example"
                rule(kind, if (kind == LocalRuleType.DOMAIN) domain else "$domain & tcp & port:443")
            }
            val list = listOf(skip, first) + background + matching
            assertEquals(mapOf(matching.id to LocalRulePrecedence(1, true)), LocalRuleOrder.explain(list))
            assertEquals(mapOf(matching.id to LocalRulePrecedence(1, true)), LocalRuleOrder.explain(listOf(skip, first, matching)))
        }
    }
}
