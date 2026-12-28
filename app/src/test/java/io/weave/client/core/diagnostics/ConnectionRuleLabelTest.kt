package io.weave.client.core.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectionRuleLabelTest {
    @Test fun blanksDoNotIntroduceASeparatorOrTrimNonBlankValues() {
        assertEquals("", connectionRuleLabel(" \t\u00a0", "\n"))
        assertEquals(" Domain ", connectionRuleLabel(" Domain ", "\t"))
        assertEquals(" payload ", connectionRuleLabel("\u00a0", " payload "))
        assertEquals(" Rule  ·  value ", connectionRuleLabel(" Rule ", " value "))
    }

    @Test fun capsOutputWithoutAnOrphanSeparatorOrSplitPayloadCodePoint() {
        for (length in 157..161) {
            val prefix = "路".repeat(length)
            assertEquals(prefix.take(160), connectionRuleLabel(prefix, "payload"))
        }
        val prefix = "路".repeat(156)
        assertEquals(prefix + " · p", connectionRuleLabel(prefix, "payload"))
        assertEquals(prefix, connectionRuleLabel(prefix, "🚇"))
        val splitPair = connectionRuleLabel("rr", "🚇".repeat(120))
        assertEquals("rr · " + "🚇".repeat(77), splitPair)
        assertEquals('\uDE87', splitPair.last())
        assertEquals("路".repeat(159), connectionRuleLabel("路".repeat(159) + "🚇", "payload"))
    }

    private fun prefixByCodePoint(value: String, limit: Int): String {
        var end = 0
        while (end < value.length) {
            val width = Character.charCount(value.codePointAt(end))
            if (end + width > limit) break
            end += width
        }
        return value.substring(0, end)
    }

    private fun expected(rule: String, payload: String): String {
        val parts = listOf(rule, payload).filter(String::isNotBlank)
        if (parts.size < 2) return prefixByCodePoint(parts.firstOrNull().orEmpty(), 160)
        val prefix = prefixByCodePoint(parts[0], 160)
        val rest = prefixByCodePoint(parts[1], (160 - parts[0].length - 3).coerceAtLeast(0))
        return if (rest.isEmpty()) prefix else "$prefix · $rest"
    }

    @Test fun matchesFormerImplementationExceptTheExplicitUnicodeAndSeparatorBoundaryFix() {
        val inputs = listOf("", "  ", "\u00a0", "\u2003", " Domain ", "\tX", "🚇", "北京",
            "x".repeat(157), "x".repeat(158), "x".repeat(159), "x".repeat(160),
            "x".repeat(161), "x".repeat(32768), "🚇".repeat(120),
            "x".repeat(159) + "🚇", "x".repeat(155) + "🚇")
        for (rule in inputs) for (payload in inputs) {
            val previous = listOf(rule, payload).filter(String::isNotBlank).joinToString(" · ").take(160)
            val target = expected(rule, payload)
            if (previous != target) {
                // These are intentional boundary corrections only; no other historical
                // behavior (blank handling, whitespace, ordering, or length cap) changes.
                val incompleteSurrogate = previous.length == 160 && Character.isHighSurrogate(previous.last())
                val orphanSeparator = rule.isNotBlank() && payload.isNotBlank() &&
                    rule.length in 156..159 && target == rule
                assertEquals(true, incompleteSurrogate || orphanSeparator)
            }
            assertEquals(target, connectionRuleLabel(rule, payload))
        }
    }
}
