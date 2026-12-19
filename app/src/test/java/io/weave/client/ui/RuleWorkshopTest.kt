package io.weave.client.ui

import io.weave.client.routing.*
import org.junit.Assert.*
import org.junit.Test

class RuleWorkshopTest {
    @Test fun importedRulesAreStrictAndDeduplicated() {
        val text = "rules:\n- DOMAIN,Test.ORG,DIRECT\nDOMAIN,test.org,DIRECT\nBAD,x,UNKNOWN\nIP-CIDR,10.0.0.0/8,REJECT"
        val result = parseRuleBatch(text, emptyList(), RulePage.LIST)
        assertEquals(listOf(4), result.invalid)
        assertEquals(1, result.duplicates)
        assertEquals(2, result.rows.size)
        assertEquals("test.org", result.rows.first().value)
    }

    @Test fun onlyEquallyRoutedShadowedRulesAreSafeToDisable() {
        val base = LocalRouteRule(type = LocalRuleType.DOMAIN_SUFFIX, value = "example.org", action = LocalRuleAction.DIRECT)
        val child = LocalRouteRule(type = LocalRuleType.DOMAIN, value = "a.example.org", action = LocalRuleAction.REJECT)
        assertEquals(listOf(RuleConflict(1, 0, false)), ruleConflicts(listOf(base, child)))
        assertTrue(ruleConflicts(listOf(child, base)).isEmpty())
        assertTrue(ruleConflicts(listOf(base, child.copy(action = base.action))).single().redundant)
        assertTrue(ruleConflicts(listOf(base.copy(enabled = false), child)).isEmpty())
    }

    @Test fun dryRunReportsSavedAndChangedDecisionsWithoutDns() {
        val rule = LocalRouteRule(type = LocalRuleType.IP_CIDR, value = "192.0.2.0/24", action = LocalRuleAction.REJECT)
        val rows = simulateRules("192.0.2.4 tcp 443\ninvalid udp 0", emptyList(), listOf(rule)) {}
        assertNull(rows[0].saved)
        assertEquals(rule, rows[0].draft)
        assertFalse(rows[1].valid)
    }

    @Test fun hostsNeverTranslateRealAddressMappings() {
        val result = parseRuleBatch("# hosts\n0.0.0.0 a.test b.test\n192.0.2.1 x.test\n::1 a.test", emptyList(), RulePage.HOSTS)
        assertEquals(listOf(3), result.invalid)
        assertEquals(1, result.duplicates)
        assertTrue(result.rows.all { it.action == LocalRuleAction.REJECT && it.type == LocalRuleType.DOMAIN })
    }
}
