package io.weave.client.routing

import org.junit.Assert.assertEquals
import org.junit.Test

class LocalRuleOrderEntryTest {
    @Test fun mixedRulesPreserveOriginalIndicesAndEarliestCoverage() {
        val rows = listOf(
            LocalRouteRule("disabled", LocalRuleType.DOMAIN, "a.example.test", LocalRuleAction.DIRECT, enabled = false),
            LocalRouteRule("keyword", LocalRuleType.DOMAIN_KEYWORD, "blocked", LocalRuleAction.REJECT),
            LocalRouteRule("exact", LocalRuleType.DOMAIN, "a.example.test", LocalRuleAction.DIRECT),
            LocalRouteRule("suffix", LocalRuleType.DOMAIN_SUFFIX, "example.test", LocalRuleAction.REJECT),
            LocalRouteRule("newest", LocalRuleType.DOMAIN, "b.example.test", LocalRuleAction.DIRECT),
            LocalRouteRule("different", LocalRuleType.DOMAIN, "blocked.other.test", LocalRuleAction.DIRECT),
            LocalRouteRule("duplicate", LocalRuleType.DOMAIN, "a.example.test", LocalRuleAction.REJECT),
        )
        assertEquals(
            mapOf(
                "suffix" to LocalRulePrecedence(2, false),
                "newest" to LocalRulePrecedence(3, true),
                "different" to LocalRulePrecedence(1, true),
                "duplicate" to LocalRulePrecedence(2, true),
            ),
            LocalRuleOrder.explain(rows),
        )
    }
}
