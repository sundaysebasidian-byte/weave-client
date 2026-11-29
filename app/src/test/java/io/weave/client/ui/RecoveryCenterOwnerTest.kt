package io.weave.client.ui

import io.weave.client.data.RecoveryState
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RecoveryCenterOwnerTest {
    @Test
    fun `a failed read does not advertise the last healthy snapshot and refresh can recover`() = runTest {
        val healthy = RecoveryState(lastHealthyRevision = "previous")
        val current = RecoveryState(safeMode = true, failureCount = 3)
        var readable = false
        val owner = RecoveryCenterOwner(this, healthy, read = {
            if (!readable) throw IOException("synthetic local read")
            current
        }, clear = { error("not requested") }, onClearCompleted = { error("not requested") })

        owner.refresh()
        runCurrent()
        assertEquals(RecoveryCenterState.Unavailable, owner.state.value)
        readable = true
        owner.refresh()
        runCurrent()
        assertEquals(RecoveryCenterState.Ready(current), owner.state.value)
    }

    @Test
    fun `refresh during an accepted clear does not cancel the write or publish precommit facts`() = runTest {
        val guarded = RecoveryState(safeMode = true, failureCount = 3)
        val recovered = RecoveryState()
        val allowClear = CompletableDeferred<Unit>()
        var persisted = guarded
        var readCount = 0
        val completions = mutableListOf<Boolean>()
        val owner = RecoveryCenterOwner(this, guarded, read = { readCount++; persisted }, clear = {
            allowClear.await()
            persisted = recovered
        }, onClearCompleted = { completions.add(it) })

        owner.clearSafeMode()
        runCurrent()
        owner.refresh()
        runCurrent()
        allowClear.complete(Unit)
        runCurrent()
        assertEquals(RecoveryCenterState.Ready(recovered), owner.state.value)
        assertEquals(1, readCount)
        assertEquals(listOf(true), completions)
    }

    @Test
    fun `a slow obsolete read does not replace a more recent completed read`() = runTest {
        val old = RecoveryState(safeMode = true, failureCount = 3)
        val fresh = RecoveryState()
        val allowFirstRead = CompletableDeferred<Unit>()
        var count = 0
        val owner = RecoveryCenterOwner(this, old, read = {
            if (++count == 1) withContext(NonCancellable) { allowFirstRead.await(); old } else fresh
        }, clear = { error("not requested") }, onClearCompleted = { error("not requested") })

        owner.refresh()
        runCurrent()
        owner.refresh()
        runCurrent()
        allowFirstRead.complete(Unit)
        runCurrent()
        assertEquals(RecoveryCenterState.Ready(fresh), owner.state.value)
    }

    @Test
    fun `a clear with unreadable followup metadata does not report verified success`() = runTest {
        val guarded = RecoveryState(safeMode = true, failureCount = 2)
        val completions = mutableListOf<Boolean>()
        var committed = false
        val owner = RecoveryCenterOwner(this, guarded, read = { throw IOException("synthetic read failure") },
            clear = { committed = true }, onClearCompleted = { completions.add(it) })

        owner.clearSafeMode()
        runCurrent()
        assertEquals(true, committed)
        assertEquals(RecoveryCenterState.Unavailable, owner.state.value)
        assertEquals(listOf(false), completions)
    }
}
