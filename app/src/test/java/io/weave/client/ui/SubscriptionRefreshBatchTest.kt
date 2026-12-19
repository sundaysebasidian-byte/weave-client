package io.weave.client.ui

import io.weave.client.domain.Subscription
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

/** Repository operations are fake callbacks. These tests cannot use VPN or a network. */
class SubscriptionRefreshBatchTest {
    @Test fun `single requested match leaves the unrelated tail unread`() {
        var reads = 0
        val rows = object : AbstractList<Subscription>() {
            override val size = 10000
            override fun get(index: Int): Subscription {
                reads++
                return if (index == 0) remoteA else remoteB
            }
        }
        assertEquals(listOf(remoteA), SubscriptionRefreshBatch.selectTargets(rows, setOf("a", "b"), setOf("a")))
        assertEquals(1, reads)
        assertTrue(SubscriptionRefreshBatch.selectTargets(rows, emptySet(), null).isEmpty())
        assertTrue(SubscriptionRefreshBatch.selectTargets(rows, setOf("a"), emptySet()).isEmpty())
        assertEquals(1, reads)
    }

    @Test fun `partial overlap and renamed duplicate preserve first matching rows in source order`() {
        val rows = listOf(remoteB, remoteB.copy(name = "Duplicate B"), local, remoteA)
        assertEquals(listOf(remoteB, remoteA), SubscriptionRefreshBatch.selectTargets(
            rows, setOf("a", "b", "absent"), setOf("b", "missing", "a"),
        ))
    }

    @Test fun `changed nodes require review without becoming a failure or applying the candidate`() = runBlocking {
        val applied = mutableListOf<String>()
        val results = SubscriptionRefreshBatch.run(listOf(remoteA, remoteB), {
            if (it == "a") throw io.weave.client.subscription.SubscriptionReviewRequiredException()
        }, { applied += it }, { _, _ -> }).results
        assertEquals(listOf("b"), applied)
        assertTrue(results[0].reviewRequired)
        assertFalse(results[0].succeeded)
        assertTrue(results[1].succeeded)
        val state = SubscriptionRefreshState(results = results)
        assertEquals(1, state.reviewCount)
        assertTrue(state.failedIds.isEmpty())
    }
    private val remoteA = Subscription("a", "Provider A", 1, remote = true)
    private val remoteB = Subscription("b", "Provider B", 1, remote = true)
    private val local = Subscription("local", "Local file", 1)
    private val all = listOf(remoteB, local, remoteA)

    @Test fun `single refresh selects only an existing authoritative remote source`() {
        assertEquals(listOf(remoteA), SubscriptionRefreshBatch.selectTargets(all, setOf("a", "b"), setOf("a")))
        assertEquals(emptyList<Subscription>(), SubscriptionRefreshBatch.selectTargets(all, setOf("a", "b"), setOf("local", "deleted")))
        assertEquals(listOf(remoteB, remoteA), SubscriptionRefreshBatch.selectTargets(all + remoteA, setOf("a", "b"), null))
    }

    @Test fun `partial failures identify the source and do not prevent later refreshes`() = runBlocking {
        val called = mutableListOf<String>()
        val applied = mutableListOf<String>()
        val snapshots = mutableListOf<List<SubscriptionRefreshResult>>()
        val results = SubscriptionRefreshBatch.run(listOf(remoteA, remoteB), {
            called += it
            if (it == "a") throw IllegalStateException("https://private.example/token-must-never-enter-state")
        }, { applied += it }, { _, snapshot -> snapshots += snapshot.results }).results
        assertEquals(listOf("a", "b"), called)
        assertEquals(listOf("b"), applied)
        assertEquals(listOf(false, true), results.map { it.succeeded })
        assertEquals(setOf("a"), SubscriptionRefreshState(results = results).failedIds)
        assertFalse(results.toString().contains("private.example"))
        assertEquals(0, snapshots.first().size)
        assertEquals(1, snapshots[1].size) // Earlier immutable snapshots stay unchanged.
    }

    @Test fun `retry sends only failed surviving remote sources and leaves successful ones alone`() = runBlocking {
        val previous = listOf(
            SubscriptionRefreshResult("a", remoteA.name, false),
            SubscriptionRefreshResult("b", remoteB.name, true),
            SubscriptionRefreshResult("deleted", "Removed provider", false),
            SubscriptionRefreshResult("local", local.name, false),
        )
        val targets = SubscriptionRefreshBatch.selectTargets(all, setOf("a", "b"), SubscriptionRefreshState(results = previous).failedIds)
        val called = mutableListOf<String>()
        SubscriptionRefreshBatch.run(targets, { called += it }, {}, { _, _ -> })
        assertEquals(listOf("a"), called)
    }

    @Test fun `cancellation propagates and never becomes a failed provider or runs the next one`() = runBlocking {
        val called = mutableListOf<String>()
        val completed = mutableListOf<SubscriptionRefreshResult>()
        try {
            SubscriptionRefreshBatch.run(listOf(remoteA, remoteB), {
                called += it
                throw CancellationException("fixture cancellation")
            }, { fail("Cancelled refresh cannot be applied") }, { _, progress -> completed += progress.results })
            fail("Cancellation must propagate")
        } catch (_: CancellationException) { }
        assertEquals(listOf("a"), called)
        assertTrue(completed.isEmpty())
    }

    @Test fun `application failure is recoverable and successful updates are reconciled once`() = runBlocking {
        val applied = mutableListOf<String>()
        val results = SubscriptionRefreshBatch.run(listOf(remoteA, remoteB), {}, {
            applied += it
            if (it == "a") throw IllegalStateException("Fixture reference reload failure")
        }, { _, _ -> }).results
        assertEquals(listOf("a", "b"), applied)
        assertEquals(listOf(false, true), results.map { it.succeeded })
    }

    @Test fun `only new outcomes create progress snapshots and old snapshots remain unchanged`() = runBlocking {
        val third = remoteB.copy(id = "c", name = "Provider C")
        val callbackIds = mutableListOf<String?>()
        val snapshots = mutableListOf<List<SubscriptionRefreshResult>>()
        val finalProgress = SubscriptionRefreshBatch.run(listOf(remoteA, remoteB, third), {}, {}) { current, snapshot ->
            callbackIds += current?.id
            snapshots += snapshot.results
        }
        val results = finalProgress.results
        assertEquals(listOf("a", null, "b", null, "c", null), callbackIds)
        assertEquals(listOf(0, 1, 1, 2, 2, 3), snapshots.map { it.size })
        assertEquals(listOf("a"), snapshots[1].map { it.subscriptionId })
        assertEquals(listOf("a", "b"), snapshots[3].map { it.subscriptionId })
        assertSame(snapshots[1], snapshots[2])
        assertSame(snapshots[3], snapshots[4])
        assertSame(snapshots[5], results)
        assertNotSame(snapshots[1], snapshots[3])
        assertNotSame(snapshots[3], results)
        assertEquals(listOf("a", "b", "c"), results.map { it.subscriptionId })
    }

    @Test fun `incremental counters match old rescans through empty and mixed progress`() = runBlocking {
        val empty = SubscriptionRefreshBatch.run(emptyList(), { fail("no refresh") }, { fail("no update") }) { _, _ ->
            fail("empty batch has no progress callbacks")
        }
        assertEquals(SubscriptionBatchProgress(), empty)

        val targets = List(256) { index -> remoteA.copy(id = index.toString(), name = "Fixture $index") }
        val observed = mutableListOf<SubscriptionBatchProgress>()
        val final = SubscriptionRefreshBatch.run(targets, refresh = { id ->
            when (id.toInt() % 4) {
                0 -> throw io.weave.client.subscription.SubscriptionReviewRequiredException()
                1 -> throw IllegalStateException("fixture refresh failure")
                else -> Unit
            }
        }, onUpdated = { id ->
            if (id.toInt() % 4 == 2) throw IllegalStateException("fixture update failure")
        }) { _, progress ->
            observed += progress
            assertEquals(progress.results.count { it.succeeded }, progress.completed)
            assertEquals(progress.results.count { !it.succeeded && !it.reviewRequired }, progress.failed)
            assertEquals(progress.results.count { it.reviewRequired }, progress.reviewCount)
        }
        assertEquals(512, observed.size)
        assertSame(final, observed.last())
        for (index in 1 until targets.size) assertSame(observed[index * 2 - 1], observed[index * 2])
        assertEquals(64, final.completed)
        assertEquals(128, final.failed)
        assertEquals(64, final.reviewCount)
        assertEquals(targets.map { it.id }, final.results.map { it.subscriptionId })
    }

    @Test fun retainedReceiptsHaveFixedBoundsEvenWhenTheBatchContinues() = runBlocking {
        val snapshots = mutableListOf<List<SubscriptionRefreshResult>>()
        val targets = List(1024) { remoteA.copy(id = "fixture-$it") }
        val done = SubscriptionRefreshBatch.run(targets, {}, {}) { current, progress ->
            if (current == null) snapshots += progress.results
        }
        assertSame(done.results, snapshots.last())
        for (index in listOf(0, 3, 12, 127, 512, 1023)) {
            val snapshot = snapshots[index]
            assertEquals(index + 1, snapshot.size)
            assertEquals(targets.take(index + 1).map { it.id }, snapshot.map { it.subscriptionId })
            assertThrows(IndexOutOfBoundsException::class.java) { snapshot[-1] }
            assertThrows(IndexOutOfBoundsException::class.java) { snapshot[index + 1] }
            assertTrue(runCatching {
                (snapshot as MutableList<SubscriptionRefreshResult>).clear()
            }.isFailure)
            assertEquals(index + 1, snapshot.size)
        }
    }

    @Test fun lookupAndCountersOnlyExposeOutcomesPublishedInThisPrefix() = runBlocking {
        val snapshots = mutableListOf<SubscriptionRefreshState>()
        val third = remoteA.copy(id = "c", name = "Provider C")
        SubscriptionRefreshBatch.run(listOf(remoteA, remoteB, third), { id ->
            if (id == "b") throw io.weave.client.subscription.SubscriptionReviewRequiredException()
        }, {}) { current, progress ->
            if (current == null) snapshots += SubscriptionRefreshState(running = true, results = progress.results)
        }
        for ((index, state) in snapshots.withIndex()) {
            val lookup = subscriptionRefreshLookup(state.results)
            val expected = indexSubscriptionRefreshResults(state.results)
            for (id in listOf("a", "b", "c", "absent")) assertSame(expected[id], lookup(id))
            assertEquals(if (index == 0) 0 else 1, state.reviewCount)
            assertSame(state, state.forLibrary(emptyList()))
        }
    }

    @Test fun duplicateOutcomeInADirectBatchNeverShadowsAnEarlierPrefix() = runBlocking {
        var call = 0
        val snapshots = mutableListOf<List<SubscriptionRefreshResult>>()
        SubscriptionRefreshBatch.run(listOf(remoteA, remoteA), {
            if (++call == 1) error("first attempt failed")
        }, {}) { current, progress -> if (current == null) snapshots += progress.results }
        assertFalse(subscriptionRefreshLookup(snapshots.first())("a")!!.succeeded)
        assertTrue(subscriptionRefreshLookup(snapshots.last())("a")!!.succeeded)
        assertTrue(SubscriptionRefreshState(results = snapshots.last()).failedIds.isEmpty())
    }

    @Test fun retryUsesTheIntersectionOfOfferedAndStillFailedIds() {
        val offered = setOf("a", "b", "c")
        val latest = SubscriptionRefreshState(results = listOf(
            SubscriptionRefreshResult("a", "A", false),
            SubscriptionRefreshResult("b", "B", false),
            SubscriptionRefreshResult("c", "C", false, reviewRequired = true),
            SubscriptionRefreshResult("a", "A", true),
            SubscriptionRefreshResult("d", "D", false),
        ))
        assertEquals(setOf("b"), latest.remainingFailures(offered))
        assertTrue(latest.remainingFailures(emptySet()).isEmpty())
        assertTrue(latest.copy(running = true).remainingFailures(offered).isEmpty())
        assertTrue(SubscriptionRefreshState(failed = 1).remainingFailures(offered).isEmpty())
        val stale = latest.remainingFailures(setOf("a", "c"))
        assertTrue(SubscriptionRefreshBatch.selectTargets(all, setOf("a", "b"), stale).isEmpty())
    }

    @Test fun scopedOrCancelledRefreshKeepsOtherOutcomesUntilAnActualReceiptArrives() {
        val review = SubscriptionRefreshResult("a", remoteA.name, false, reviewRequired = true)
        val failed = SubscriptionRefreshResult("b", remoteB.name, false)
        val previous = listOf(review, failed)
        val stopped = SubscriptionRefreshState(message = "stopped").forLibrary(all, previous)
        assertEquals(previous, stopped.results)
        assertEquals(1, stopped.reviewCount)
        assertEquals(1, stopped.failed)
        assertEquals("stopped", stopped.message)
        val attempted = SubscriptionRefreshState(results = listOf(failed.copy(succeeded = true)))
        val resumed = attempted.forLibrary(all, stopped.results)
        assertEquals(listOf(review, failed.copy(succeeded = true)), resumed.results)
        assertEquals(1, resumed.reviewCount)
        assertEquals(1, resumed.completed)
        assertEquals(0, resumed.failed)
        assertTrue(resumed.failedIds.isEmpty())
        val confirmed = resumed.withCommittedUpdate("a", "saved")
        assertEquals(2, confirmed.completed)
        assertEquals(0, confirmed.reviewCount)
        assertEquals(1, stopped.failed)
    }

    @Test fun removedOrLocalProvidersNeverOfferWholeLibraryRetry() {
        val results = listOf(SubscriptionRefreshResult("a", "Old name", false),
            SubscriptionRefreshResult(local.id, "Former remote", false))
        val failed = SubscriptionRefreshState(failed = 2, message = "two failed", results = results)
        for (warning in listOf(SavedDetailsRefreshWarning, ReloadRequestWarning, "已停止订阅刷新")) {
            val reconciled = failed.copy(message = warning).forLibrary(all)
            assertEquals(warning, reconciled.message)
            assertEquals(warning, reconciled.forLibrary(emptyList()).message)
        }
        assertTrue(SubscriptionRefreshBatch.selectTargets(all, setOf(local.id), setOf(local.id)).isEmpty())
        val renamed = failed.forLibrary(all)
        assertEquals(listOf(remoteA.name), renamed.results.map { it.name })
        assertEquals(setOf("a"), renamed.failedIds)
        assertEquals(1, renamed.failed)
        assertNull(renamed.message)
        assertEquals(SubscriptionRefreshState(), renamed.forLibrary(listOf(local, remoteB)))
        val legacy = SubscriptionRefreshState(failed = 1, message = "source enumeration failed")
        assertSame(legacy, legacy.forLibrary(all))
    }

    @Test fun savedReviewAndRefreshIndexDoNotRewriteAnyPublishedReceipt() = runBlocking {
        val old = mutableListOf<List<SubscriptionRefreshResult>>()
        val result = SubscriptionRefreshBatch.run(
            listOf(remoteA, remoteB),
            refresh = { if (it == "a") throw io.weave.client.subscription.SubscriptionReviewRequiredException() },
            onUpdated = {},
        ) { current, progress -> if (current == null) old += progress.results }
        val state = SubscriptionRefreshState(results = result.results, completed = result.completed)
        val updated = state.withCommittedUpdate("a", "saved")
        assertEquals(2, updated.completed)
        assertEquals(0, updated.reviewCount)
        assertTrue(indexSubscriptionRefreshResults(updated.results).getValue("a").succeeded)
        assertTrue(indexSubscriptionRefreshResults(state.results).getValue("a").reviewRequired)
        assertEquals(listOf("a"), old.first().map { it.subscriptionId })
        assertSame(old.first().single(), old.last().first())
        assertSame(old.last().last(), updated.results.last())
    }
}
