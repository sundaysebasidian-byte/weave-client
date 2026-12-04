package io.weave.client.ui

import io.weave.client.VpnPermissionAttempt
import io.weave.client.domain.ConnectionState
import io.weave.client.domain.DashboardState
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asFlow
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class UiOwnershipPropertiesTest {
    @Test fun dismissingAnOldNoticeCannotChangeTheCurrentNoticeOrAnUnrelatedError() {
        repeat(120) { seed ->
            val r = Random(seed)
            val state = MutableStateFlow(DashboardState())
            val seen = mutableListOf<String>()
            repeat(80) { epoch ->
                val error = "connection-error/$epoch"
                val next = "notice/${r.nextInt(8)}"
                state.value = state.value.copy(connectionState = ConnectionState.ERROR,
                    connectionFailure = error, statusMessage = next, coreAvailable = r.nextBoolean())
                val before = state.value
                val shownIssue = heroIssue(before)
                seen += next
                val old = seen.random(r)
                state.clearDisplayedStatus(old)
                assertEquals(if (next == old) null else next, state.value.statusMessage)
                assertEquals(before.copy(statusMessage = state.value.statusMessage), state.value)
                assertEquals(shownIssue, heroIssue(state.value))
                if (before.coreAvailable) assertEquals(error, shownIssue?.message)
            }
        }
    }

    @Test fun retireAndLatePermissionResultCannotReviveAWithdrawnAttempt() {
        for (answer in listOf(false,true)) for (recreations in 0..10) {
            var s = VpnPermissionAttempt.WAITING.retire()
            repeat(recreations) { s = VpnPermissionAttempt.restore(s.name) }
            assertFalse(s.canRequest)
            assertEquals(VpnPermissionAttempt.IDLE, s.resolve(answer))
            for (unknown in listOf(null, "", "waiting", "future-state"))
                assertEquals(VpnPermissionAttempt.IDLE, VpnPermissionAttempt.restore(unknown))
        }
    }

    @Test fun lateDetailReadsCanPublishOnlyWhileTheirScreenStillOwnsTheGeneration() {
        repeat(140) { seed ->
            val r = Random(seed)
            val requests = TraceSnapshotRequests()
            val issued = mutableListOf<Long>()
            var selected: Long? = null
            repeat(160) {
                when (r.nextInt(3)) {
                    0 -> { val next = requests.begin(); selected = next; issued.add(next) }
                    1 -> { selected = null; requests.invalidate() }
                    else -> if (issued.isNotEmpty()) {
                        val completion = issued.random(r)
                        var n = 0
                        requests.publishIfCurrent(completion) { n++ }
                        assertEquals("seed=$seed", if (selected == completion) 1 else 0, n)
                    }
                }
            }
        }
    }

    @Test fun abandonedPickerReturnsNoKeyAndOldResultCannotConsumeTheNewKind() {
        for (kind in BackupPickerRequest.Kind.entries) for (size in listOf(0,1,7,80,127,128,129,512)) {
            val other = BackupPickerRequest.Kind.entries.single { it != kind }
            val synthetic = "x".repeat(size) + "文🪷"
            for (cancel in listOf(false,true)) {
                val picker = BackupPickerRequest()
                var launches = 0
                picker.start(kind, synthetic) { launches++ }
                picker.start(other, "ignored") { launches++ }
                assertEquals(1, launches)
                assertNull(picker.consume(other, true))
                val result = picker.consume(kind, !cancel)
                if (cancel) assertNull(result) else assertArrayEquals(synthetic.toCharArray(), result)
                assertNull(picker.consume(kind, true))
                assertFalse(picker.active)
                picker.start(other, "other") { }
                picker.close()
                assertNull(picker.consume(other, true))
            }
        }
    }

    @Test fun batchesCannotAppendAfterTheOwnerRetiresAndNeverReorderEarlierRows() = runBlocking {
        for (total in listOf(0,1,2,31,32,33,63,64,65,128,396)) for (stopAfter in 1..8) {
            val source = (0 until total).toList()
            val retained = mutableListOf<Int>()
            var current = true
            var batches = 0
            source.asFlow().collectCurrentLogBatches({ current }) { batch ->
                assertTrue(current)
                assertTrue(batch.size in 1..32)
                retained.addAll(batch)
                if (++batches == stopAfter) current = false
            }
            assertEquals(source.take(retained.size), retained)
            if (current) assertEquals(source, retained)
        }
    }

    @Test fun countdownStopsOnTheExactExpiryAcrossRandomStartOffsets() = runBlocking {
        val r = Random(24974)
        repeat(600) {
            var now = r.nextLong(1_770_000_000_000L, 1_780_000_000_000L)
            val start = now
            val end = now + r.nextLong(-99, 30_000)
            val seen = mutableListOf<Long>()
            tickGrantCountdown(end, { now }, seen::add) { wait ->
                assertTrue(wait in 1L..1000L && now + wait <= end)
                now += wait
            }
            assertEquals(start, seen.first())
            assertEquals(maxOf(start, end), seen.last())
            assertTrue(seen.zipWithNext().all { (a, b) -> b > a })
        }
    }
}
