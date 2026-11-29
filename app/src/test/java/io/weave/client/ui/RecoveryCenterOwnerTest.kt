package io.weave.client.ui

import io.weave.client.data.RecoveryState
import java.io.IOException
import java.util.ArrayDeque
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.cancel
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Test

class RecoveryCenterOwnerTest {
    @Test
    fun `a failed read does not advertise the last healthy snapshot and refresh can recover`() = recoveryTest { scope, dispatcher ->
        val healthy = RecoveryState(lastHealthyRevision = "previous")
        val current = RecoveryState(safeMode = true, failureCount = 3)
        var readable = false
        val owner = RecoveryCenterOwner(scope, healthy, read = {
            if (!readable) throw IOException("synthetic local read")
            current
        }, clear = { error("not requested") }, onClearCompleted = { error("not requested") })

        owner.refresh()
        dispatcher.runCurrent()
        assertEquals(RecoveryCenterState.Unavailable, owner.state.value)
        readable = true
        owner.refresh()
        dispatcher.runCurrent()
        assertEquals(RecoveryCenterState.Ready(current), owner.state.value)
    }

    @Test
    fun `refresh during an accepted clear does not cancel the write or publish precommit facts`() = recoveryTest { scope, dispatcher ->
        val guarded = RecoveryState(safeMode = true, failureCount = 3)
        val recovered = RecoveryState()
        val allowClear = CompletableDeferred<Unit>()
        var persisted = guarded
        var readCount = 0
        val completions = mutableListOf<Boolean>()
        val owner = RecoveryCenterOwner(scope, guarded, read = { readCount++; persisted }, clear = {
            allowClear.await()
            persisted = recovered
        }, onClearCompleted = { completions.add(it) })

        owner.clearSafeMode()
        dispatcher.runCurrent()
        owner.refresh()
        dispatcher.runCurrent()
        assertEquals(RecoveryCenterState.Loading, owner.state.value)
        assertEquals(0, readCount)
        assertEquals(emptyList<Boolean>(), completions)
        allowClear.complete(Unit)
        dispatcher.runCurrent()
        assertEquals(RecoveryCenterState.Ready(recovered), owner.state.value)
        assertEquals(1, readCount)
        assertEquals(listOf(true), completions)
    }

    @Test
    fun `a slow obsolete read does not replace a more recent completed read`() = recoveryTest { scope, dispatcher ->
        val old = RecoveryState(safeMode = true, failureCount = 3)
        val fresh = RecoveryState()
        val allowFirstRead = CompletableDeferred<Unit>()
        var count = 0
        val owner = RecoveryCenterOwner(scope, old, read = {
            if (++count == 1) withContext(NonCancellable) { allowFirstRead.await(); old } else fresh
        }, clear = { error("not requested") }, onClearCompleted = { error("not requested") })

        owner.refresh()
        dispatcher.runCurrent()
        owner.refresh()
        dispatcher.runCurrent()
        assertEquals(RecoveryCenterState.Ready(fresh), owner.state.value)
        allowFirstRead.complete(Unit)
        dispatcher.runCurrent()
        assertEquals(RecoveryCenterState.Ready(fresh), owner.state.value)
        assertEquals(2, count)
    }

    @Test
    fun `a clear with unreadable followup metadata does not report verified success`() = recoveryTest { scope, dispatcher ->
        val guarded = RecoveryState(safeMode = true, failureCount = 2)
        val completions = mutableListOf<Boolean>()
        var committed = false
        val owner = RecoveryCenterOwner(scope, guarded, read = { throw IOException("synthetic read failure") },
            clear = { committed = true }, onClearCompleted = { completions.add(it) })

        owner.clearSafeMode()
        dispatcher.runCurrent()
        assertEquals(true, committed)
        assertEquals(RecoveryCenterState.Unavailable, owner.state.value)
        assertEquals(listOf(false), completions)
    }

    private fun recoveryTest(body: (CoroutineScope, StepDispatcher) -> Unit) {
        val dispatcher = StepDispatcher()
        val scope = CoroutineScope(dispatcher)
        try {
            body(scope, dispatcher)
        } finally {
            scope.cancel()
        }
    }

    /** These fixtures have no timers or cross-thread work; advance only the queued continuations. */
    private class StepDispatcher : CoroutineDispatcher() {
        private val tasks = ArrayDeque<Runnable>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            tasks.addLast(block)
        }

        fun runCurrent() {
            repeat(64) { (tasks.pollFirst() ?: return).run() }
            check(tasks.isEmpty()) { "Recovery work did not settle" }
        }
    }
}
