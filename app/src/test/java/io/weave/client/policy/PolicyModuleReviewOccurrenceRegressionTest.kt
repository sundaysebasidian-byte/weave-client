package io.weave.client.policy

import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class PolicyModuleReviewOccurrenceRegressionTest {
    private fun rule(i: Int) = PolicyRule(PolicyRuleType.entries[i % 6], "fixture-$i.invalid", PolicyRuleAction.entries[(i / 6) % 3])
    private fun pack(v: Int, rows: List<PolicyRule>) =
        PolicyPack("fixture", "Fixture", v, "", "local", rows, "fixture-$v", PolicyPackIntegrity.UNSIGNED_REVIEW)

    // Original independent count consumption, preserving duplicate order.
    private fun select(a: List<PolicyRule>, b: List<PolicyRule>, common: Boolean): List<PolicyRule> {
        val counts = b.groupingBy { it }.eachCount().toMutableMap()
        return a.filter { row ->
            val n = counts[row] ?: 0
            if (n > 0) counts[row] = n - 1
            (n > 0) == common
        }
    }

    @Test fun exactOrderedOccurrencesAcrossRepeatedRulesAndLargeReordering() {
        val r = Random(19994)
        fun check(a: List<PolicyRule>, b: List<PolicyRule>) {
            val review = PolicyModuleReview(pack(1, a), pack(2, b), "epoch")
            assertEquals(select(b, a, false), review.added)
            assertEquals(select(a, b, false), review.removed)
            assertEquals(select(a, b, true) != select(b, a, true), review.orderChanged)
        }
        repeat(4000) {
            check(List(r.nextInt(80)) { rule(r.nextInt(100)) },
                List(r.nextInt(1, 80)) { rule(r.nextInt(100)) })
        }
        val large = List(4096) { rule(it) }
        check(large, large.reversed())
        check(large, large.drop(1024) + List(1024) { rule(4096 + it) })
        val first = PolicyModuleReview(null, pack(2, large), "epoch")
        assertEquals(large, first.added)
        assertTrue(first.removed.isEmpty())
        assertFalse(first.orderChanged)
    }
}
