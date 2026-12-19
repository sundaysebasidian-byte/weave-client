package io.weave.client.ui

import io.weave.client.domain.Subscription
import io.weave.client.domain.SubscriptionQuota
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

/** Subscription list filtering and expiry wording inputs. Pure data; no Compose, clock or network. */
class SubscriptionLibraryModelTest {
    private val week = 7L * 24 * 60 * 60 * 1000
    private val now = 1_000_000_000_000L

    private fun sub(id: String, name: String, remote: Boolean) = Subscription(id, name, nodeCount = 3, remote = remote)

    private val work = sub("a", "Work Proxy", remote = true)
    private val home = sub("b", "  home 本地  ", remote = false)
    private val backup = sub("c", "WORK backup", remote = false)
    private val all = listOf(work, home, backup)

    @Test
    fun renewalAndLowQuotaIgnoreUnknownsAndRespectBoundaries() {
        val row = work.copy(quota = SubscriptionQuota(90, 100, now + week))
        assertEquals(true, PlanState.SOON.matches(row, now))
        assertEquals(true, PlanState.EXPIRED.matches(row, now + week))
        assertEquals(true, PlanState.LOW.matches(row, now))
        assertEquals(false, PlanState.LOW.matches(work.copy(quota = SubscriptionQuota(90, 101, null)), now))
        assertEquals(false, PlanState.EXPIRED.matches(home, now))
        assertEquals(false, PlanState.LOW.matches(work.copy(quota = SubscriptionQuota(90, 0, null)), now))
    }

    @Test
    fun quotaOrderingKeepsMissingLastAndDoesNotMutateSource() {
        val rows = listOf(home, work.copy(quota = SubscriptionQuota(110, 100, now + 1)),
            backup.copy(quota = SubscriptionQuota(0, 100, now)))
        fun order(by: PlanOrder) = ids(projectSubscriptions(rows, "", SubscriptionSourceFilter.ALL, PlanOptions(order = by)) {}.rows)
        assertEquals(listOf("a", "c", "b"), order(PlanOrder.REMAINING))
        assertEquals(listOf("c", "a", "b"), order(PlanOrder.EXPIRY))
        assertEquals(listOf("b", "a", "c"), ids(rows))
    }

    @Test
    fun scopedRefreshExcludesDisabledAndLocalAndDeduplicatesIds() {
        assertEquals(setOf("a"), listOf(work, home, work, backup.copy(remote = true, enabled = false)).refreshableIds())
        assertEquals(emptySet<String>(), emptyList<Subscription>().refreshableIds())
    }

    private fun ids(list: List<Subscription>) = list.map { it.id }

    @Test
    fun `source filter selects all remote or local and keeps order`() {
        assertEquals(listOf("a", "b", "c"), ids(filterSubscriptions(all, "", SubscriptionSourceFilter.ALL)))
        assertEquals(listOf("a"), ids(filterSubscriptions(all, "", SubscriptionSourceFilter.REMOTE)))
        assertEquals(listOf("b", "c"), ids(filterSubscriptions(all, "", SubscriptionSourceFilter.LOCAL)))
    }

    @Test
    fun `search ignores case and surrounding whitespace`() {
        assertEquals(listOf("a", "c"), ids(filterSubscriptions(all, "  wOrK \n", SubscriptionSourceFilter.ALL)))
        assertEquals(listOf("b"), ids(filterSubscriptions(all, "本地", SubscriptionSourceFilter.ALL)))
        assertEquals(emptyList<Subscription>(), filterSubscriptions(all, "missing", SubscriptionSourceFilter.ALL))
    }

    @Test
    fun `multiple name fragments narrow within the selected source type`() {
        assertEquals(listOf("c"), ids(filterSubscriptions(all, "backup　WORK", SubscriptionSourceFilter.LOCAL)))
        assertEquals(listOf("a"), ids(filterSubscriptions(all, "proxy Work", SubscriptionSourceFilter.REMOTE)))
        assertEquals(emptyList<Subscription>(), filterSubscriptions(all, "proxy work", SubscriptionSourceFilter.LOCAL))
    }

    @Test
    fun `blank query keeps every name and the source filter still applies`() {
        listOf("", "   ", "\t\n").forEach { query ->
            assertEquals(ids(all), ids(filterSubscriptions(all, query, SubscriptionSourceFilter.ALL)))
            assertEquals(listOf("b", "c"), ids(filterSubscriptions(all, query, SubscriptionSourceFilter.LOCAL)))
        }
        assertEquals(emptyList<Subscription>(), filterSubscriptions(emptyList(), "work", SubscriptionSourceFilter.ALL))
    }

    @Test
    fun `node search remains clearable when a live list shrinks`() {
        assertEquals(true, shouldShowSubscriptionNodeSearch(9, ""))
        assertEquals(true, shouldShowSubscriptionNodeSearch(8, " Tokyo "))
        assertEquals(true, shouldShowSubscriptionNodeSearch(0, "Tokyo"))
        assertEquals(false, shouldShowSubscriptionNodeSearch(8, ""))
        assertEquals(false, shouldShowSubscriptionNodeSearch(8, " \t\n"))
    }

    @Test
    fun `query and source combine`() {
        assertEquals(listOf("c"), ids(filterSubscriptions(all, "work", SubscriptionSourceFilter.LOCAL)))
        assertEquals(listOf("a"), ids(filterSubscriptions(all, "work", SubscriptionSourceFilter.REMOTE)))
        assertEquals(emptyList<Subscription>(), filterSubscriptions(all, "home", SubscriptionSourceFilter.REMOTE))
    }

    @Test
    fun `results are the original objects with names and values untouched`() {
        val result = filterSubscriptions(all, "home", SubscriptionSourceFilter.ALL)
        assertEquals(1, result.size)
        assertSame(home, result.single())
        // The user's own padding and casing are never normalised in the data.
        assertEquals("  home 本地  ", result.single().name)
        assertSame(all[0], filterSubscriptions(all, "", SubscriptionSourceFilter.ALL)[0])
    }

    @Test
    fun `missing nonpositive or unknown expiry is unknown`() {
        assertEquals(SubscriptionExpiryStatus.UNKNOWN, subscriptionExpiryStatus(null, now))
        assertEquals(SubscriptionExpiryStatus.UNKNOWN, subscriptionExpiryStatus(0L, now))
        assertEquals(SubscriptionExpiryStatus.UNKNOWN, subscriptionExpiryStatus(-1L, now))
        assertEquals(SubscriptionExpiryStatus.UNKNOWN, subscriptionExpiryStatus(Long.MIN_VALUE, now))
    }

    @Test
    fun `expiry at or before now is expired`() {
        assertEquals(SubscriptionExpiryStatus.EXPIRED, subscriptionExpiryStatus(now, now))
        assertEquals(SubscriptionExpiryStatus.EXPIRED, subscriptionExpiryStatus(now - 1, now))
        assertEquals(SubscriptionExpiryStatus.EXPIRED, subscriptionExpiryStatus(1L, now))
    }

    @Test
    fun `seven days inclusive is expiring soon and beyond is active`() {
        assertEquals(SubscriptionExpiryStatus.EXPIRING_SOON, subscriptionExpiryStatus(now + 1, now))
        assertEquals(SubscriptionExpiryStatus.EXPIRING_SOON, subscriptionExpiryStatus(now + week - 1, now))
        assertEquals(SubscriptionExpiryStatus.EXPIRING_SOON, subscriptionExpiryStatus(now + week, now))
        assertEquals(SubscriptionExpiryStatus.ACTIVE, subscriptionExpiryStatus(now + week + 1, now))
        assertEquals(SubscriptionExpiryStatus.ACTIVE, subscriptionExpiryStatus(Long.MAX_VALUE, now))
    }

    @Test
    fun `long boundaries do not overflow`() {
        assertEquals(SubscriptionExpiryStatus.EXPIRED, subscriptionExpiryStatus(Long.MAX_VALUE, Long.MAX_VALUE))
        assertEquals(SubscriptionExpiryStatus.EXPIRING_SOON, subscriptionExpiryStatus(Long.MAX_VALUE, Long.MAX_VALUE - 1))
        assertEquals(SubscriptionExpiryStatus.EXPIRING_SOON, subscriptionExpiryStatus(Long.MAX_VALUE, Long.MAX_VALUE - week))
        assertEquals(SubscriptionExpiryStatus.ACTIVE, subscriptionExpiryStatus(Long.MAX_VALUE, Long.MAX_VALUE - week - 1))
        // A hugely negative clock must not wrap the distance into the past.
        assertEquals(SubscriptionExpiryStatus.ACTIVE, subscriptionExpiryStatus(Long.MAX_VALUE, Long.MIN_VALUE))
        assertEquals(SubscriptionExpiryStatus.ACTIVE, subscriptionExpiryStatus(1L, Long.MIN_VALUE))
        assertEquals(SubscriptionExpiryStatus.EXPIRED, subscriptionExpiryStatus(1L, Long.MAX_VALUE))
    }

    @Test
    fun `expiry only quota with zero total is still evaluated from its expiry`() {
        fun status(expireAt: Long?) = subscriptionExpiryStatus(
            Subscription("q", "Quota", 1, quota = SubscriptionQuota(0, 0, expireAt)).quota?.expireAtMillis,
            now,
        )
        assertEquals(SubscriptionExpiryStatus.EXPIRED, status(now - 1))
        assertEquals(SubscriptionExpiryStatus.EXPIRING_SOON, status(now + week))
        assertEquals(SubscriptionExpiryStatus.ACTIVE, status(now + week + 1))
        assertEquals(SubscriptionExpiryStatus.UNKNOWN, status(null))
    }

    @Test
    fun `refresh index selects the last exact id without changing outcome flags`() {
        val oldA = SubscriptionRefreshResult("a", "Before", succeeded = true)
        val resultB = SubscriptionRefreshResult("b", "Other", succeeded = false)
        val latestA = SubscriptionRefreshResult("a", "After", succeeded = false, reviewRequired = true)
        val resultUpperA = SubscriptionRefreshResult("A", "Case-sensitive", succeeded = true)
        val results = listOf(oldA, resultB, latestA, resultUpperA)
        val index = indexSubscriptionRefreshResults(results)

        for (id in listOf("a", "b", "A", "missing")) {
            assertSame(results.lastOrNull { it.subscriptionId == id }, index[id])
        }
        assertSame(latestA, index["a"])
        assertEquals(emptyMap<String, SubscriptionRefreshResult>(), indexSubscriptionRefreshResults(emptyList()))
    }

    @Test
    fun `refresh index consumes one snapshot pass for repeated row lookups`() {
        val snapshot = List(256) { i -> SubscriptionRefreshResult("id-$i", "Provider $i", succeeded = true) }
        var reads = 0
        val countingSnapshot = object : AbstractList<SubscriptionRefreshResult>() {
            override val size: Int get() = snapshot.size
            override fun get(index: Int): SubscriptionRefreshResult {
                reads++
                return snapshot[index]
            }
        }
        val index = indexSubscriptionRefreshResults(countingSnapshot)
        repeat(3) {
            for (result in snapshot) assertSame(result, index[result.subscriptionId])
            assertEquals(null, index["missing"])
        }
        assertEquals(snapshot.size, reads)
    }
    @Test fun summaryUsesOnlyVisibleRowsAndNeverOverflowsInt() {
        val fixture = listOf(work.copy(nodeCount = Int.MAX_VALUE), home.copy(updatedAtMillis = 1L),
            backup.copy(nodeCount = Int.MAX_VALUE, quota = SubscriptionQuota(1, 2, 3)))
        val result = projectSubscriptions(fixture, "work", SubscriptionSourceFilter.ALL) {}
        assertEquals(listOf(fixture[0], fixture[2]), result.rows)
        assertEquals(Int.MAX_VALUE * 2L, result.nodeCount)
        assertEquals(true, result.hasTimeLabels)
        assertEquals(false, projectSubscriptions(fixture, "proxy", SubscriptionSourceFilter.REMOTE) {}.hasTimeLabels)
        assertSame(fixture, projectSubscriptions(fixture, "", SubscriptionSourceFilter.ALL) {}.rows)
    }

    @Test fun cancelledFilterStopsAtTheNextChunk() {
        var checks = 0
        org.junit.Assert.assertThrows(java.util.concurrent.CancellationException::class.java) {
            projectSubscriptions(List(2048) { work }, "absent", SubscriptionSourceFilter.ALL) {
                if (++checks == 2) throw java.util.concurrent.CancellationException()
            }
        }
        assertEquals(2, checks)
    }

}
