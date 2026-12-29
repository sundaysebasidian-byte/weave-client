package io.weave.client.ui

import io.weave.client.core.diagnostics.FailureReason
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Test
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.CoroutineContext

class MeasureRunLifecycleAndroidTest {
    private class QueueDispatcher : CoroutineDispatcher() {
        private val queue = ConcurrentLinkedQueue<Runnable>()
        override fun dispatch(context: CoroutineContext, block: Runnable) { queue.add(block) }
        fun drain() { repeat(100) { val next = queue.poll() ?: return; next.run() }; error("unexpected unfinished queue") }
    }

    @Test fun cancelledScopeCannotLeaveTheRunForeverBusy() {
        val dispatcher=QueueDispatcher(); val scope=CoroutineScope(SupervisorJob()+dispatcher);scope.cancel()
        val run=MeasureRun(scope,MeasureStatus());var entered=false
        run.start { entered=true };dispatcher.drain();assertFalse(entered);assertFalse(run.running);assertTrue(run.cancelled)
    }

    @Test fun cancelBeforeFirstDispatchClearsRunningWithoutExecutingTheProbe() {
        val dispatcher=QueueDispatcher();val scope=CoroutineScope(SupervisorJob()+dispatcher);val run=MeasureRun(scope,MeasureStatus());var entered=false
        try {run.start { entered=true };assertTrue(run.running);run.cancel();dispatcher.drain();assertFalse(entered);assertFalse(run.running);assertTrue(run.cancelled)} finally {scope.cancel();dispatcher.drain()}
    }

    @Test fun retiredRunCannotOverwriteTheNewerRetainedDraft() {
        val oldQueue=QueueDispatcher();val newQueue=QueueDispatcher();val oldScope=CoroutineScope(SupervisorJob()+oldQueue);val newScope=CoroutineScope(SupervisorJob()+newQueue);val status=MeasureStatus();val old=MeasureRun(oldScope,status);val current=MeasureRun(newScope,status)
        try {old.start { awaitCancellation() };oldQueue.drain();assertTrue(old.running);old.cancel();current.start { Unit };assertTrue(current.running);oldQueue.drain();assertFalse(old.running);assertTrue(current.running);assertFalse(current.cancelled);assertNull(current.failure);newQueue.drain();assertFalse(current.running);assertFalse(current.cancelled);assertNull(current.failure)} finally {oldScope.cancel();newScope.cancel();oldQueue.drain();newQueue.drain()}
    }

    @Test fun ordinarySuccessFailureAndSecondStartRetainTheirContracts() {
        val q=QueueDispatcher();val scope=CoroutineScope(SupervisorJob()+q);val run=MeasureRun(scope,MeasureStatus());var attempts=0
        try {run.start { attempts++;throw IllegalStateException("synthetic") };run.start { attempts+=10 };q.drain();assertEquals(1,attempts);assertEquals(FailureReason.OTHER,run.failure);assertFalse(run.running);assertFalse(run.cancelled);run.start { attempts++ };q.drain();assertEquals(2,attempts);assertNull(run.failure);assertFalse(run.running)} finally {scope.cancel();q.drain()}
    }
}
