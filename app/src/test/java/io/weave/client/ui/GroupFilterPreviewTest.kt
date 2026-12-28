package io.weave.client.ui

import io.weave.client.domain.ProxyNode
import io.weave.client.routing.MemberFilter
import org.junit.Assert.*
import org.junit.Test
import java.util.concurrent.CancellationException

class GroupFilterPreviewTest {
    private fun node(i: Int, sub: String = "a", label: String = "Node $i", kind: String = "ss") =
        ProxyNode(i.toString(), label, "", sub, kind, null)

    @Test fun examplesAndCountsFollowLiteralProviderAndProtocolAsCatalogChanges() {
        val filter = MemberFilter("a", "NODE", "slow", "SS")
        val data = listOf(node(0, "b"), node(1), node(2, label = "Node slow"), node(3, kind = "ssr"),
            node(4), node(5), node(6))
        assertEquals(GroupFilterPreview(4, listOf("Node 1", "Node 4", "Node 5")), previewGroupFilter(data, filter))
        assertEquals(GroupFilterPreview(1, listOf("Node 12")), previewGroupFilter(listOf(node(12)), filter))
        assertEquals(GroupFilterPreview(0, emptyList()), previewGroupFilter(data, filter.copy(include=".*")))
    }

    @Test fun exactLimitIsValidAndOverflowStopsAtFirstExtraMatch() {
        var reads = 0
        val large = object : AbstractList<ProxyNode>() {
            override val size = 8000
            override fun get(index: Int): ProxyNode { reads++; return node(index) }
        }
        assertEquals(128, previewGroupFilter(large.subList(0, 128), MemberFilter("a")).count)
        reads = 0
        assertEquals(129, previewGroupFilter(large, MemberFilter("a")).count)
        assertEquals(129, reads)
    }

    @Test fun abandoningAQuietFilterStopsTheScan() {
        var checks = 0
        assertThrows(CancellationException::class.java) {
            previewGroupFilter(List(2048) { node(it) }, MemberFilter("other")) {
                if (++checks == 2) throw CancellationException()
            }
        }
        assertEquals(2, checks)
    }

    @Test fun overlongPastesRemainInvalidInsteadOfBecomingShorterLiteralFilters() {
        val include="x".repeat(64)+"tail"
        val old=MemberFilter("a",include=include.take(64))
        assertTrue(old.valid())
        assertTrue(old.matches("x".repeat(64)+"wrong","ss"))
        assertFalse(MemberFilter("a",include=boundedGroupFilterDraft(include,64)).valid())
        assertFalse(MemberFilter("a",exclude=boundedGroupFilterDraft(include,64)).valid())
        assertFalse(MemberFilter("a",protocol=boundedGroupFilterDraft("p".repeat(25),24)).valid())
        assertEquals("x".repeat(64)+"🙂",boundedGroupFilterDraft("x".repeat(64)+"🙂tail",64))
        assertEquals("x".repeat(64),boundedGroupFilterDraft("x".repeat(64),64))
    }
}
