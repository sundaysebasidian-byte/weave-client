package io.weave.client.ui

import io.weave.client.subscription.ExactNodeReview
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Test

class ExactReviewGroupsTest {
    @Test fun filtersOnlyTagsAndKeepsTheOriginalGroupsAndTheirOrder() {
        val groups = listOf(
            listOf(origin("Unrelated", "İstanbul"), origin("App", null)),
            listOf(origin("istanbul", null)),
            listOf(origin("metadata", "ISTANBUL Proxy")),
            listOf(origin("Wholly unrelated", "日本語")),
        )
        for (query in listOf("  istanbul ", "日本", "japan", "AP", "wholly")) {
            val expected = groups.filter { group ->
                group.any { it.identity?.label?.contains(query.trim(), ignoreCase = true) == true }
            }
            val actual = filterExactReviewGroups(groups, query.trim()) {}
            assertEquals(expected, actual)
            expected.zip(actual).forEach { (left, right) -> assertSame(left, right) }
        }
    }

    @Test fun uniqueOriginsAreNotChargedToTheFilter() {
        val shown = listOf(origin("A", "fallback"), origin("B", "Exact"))
        val report = ExactNodeReview.Report(listOf(shown), examined = 4_000, skipped = 0, truncated = true)
        assertEquals(2, report.participatingOriginCount())
        assertSame(shown, filterExactReviewGroups(report.groups, "EXACT") {}.single())
    }

    @Test fun pendingFilterCanStopBetweenGroups() {
        val groups = List(100) { listOf(origin("Origin", "tag")) }
        var visited = 0
        assertThrows(IllegalStateException::class.java) {
            filterExactReviewGroups(groups, "tag") { check(++visited < 2) }
        }
        assertEquals(2, visited)
    }

    private fun origin(name: String, label: String?): ExactNodeReview.Origin =
        ExactNodeReview.Origin("provider", "Provider", name, label?.let {
            ExactNodeReview.TagIdentity("node", "epoch", "generation", it, 1L)
        })
}
