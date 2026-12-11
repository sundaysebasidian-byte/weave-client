package io.weave.client.ui

import io.weave.client.subscription.ExactNodeReview
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class ExactTagFilterTest {
    private fun row(label: String?) = ExactNodeReview.Origin("source", "Source", "Node",
        label?.let { ExactNodeReview.TagIdentity("id", "epoch", "source", it, 1) })

    @Test fun blankSearchKeepsOwnershipAndTagSearchKeepsTheWholeGroup() {
        val a = listOf(row(null), row("東京 42"))
        val b = listOf(row("London"), row("London"))
        val all = listOf(a, b)
        assertSame(all, filterExactTagGroups(all, "") { fail("must not scan") })
        for (needle in listOf("ondon", "DON", "42", "京", "new")) {
            val expected = all.filter { group -> group.any { it.identity?.label?.contains(needle, true) == true } }
            assertEquals(expected, filterExactTagGroups(all, needle) {})
        }
    }

    @Test fun anObsoleteQueryStopsInsideOneHugeGroupInsteadOfFinishingItOnMain() {
        var reads = 0
        val huge = object : AbstractList<ExactNodeReview.Origin>() {
            override val size = 4000
            val entry = row("unrelated")
            override fun get(index: Int): ExactNodeReview.Origin { reads++; return entry }
        }
        var checks = 0
        assertThrows(CancellationException::class.java) {
            filterExactTagGroups(listOf(huge), "missing") { if (++checks == 2) throw CancellationException() }
        }
        assertEquals(129, reads)
    }
}
