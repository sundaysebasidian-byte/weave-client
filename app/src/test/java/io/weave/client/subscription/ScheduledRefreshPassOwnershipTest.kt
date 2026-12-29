package io.weave.client.subscription

import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class ScheduledRefreshPassOwnershipTest {
    private val changed=AutoRefreshOutcome.Updated("provider",SubscriptionDiff(1,0,0,0),true)
    private val unchanged=AutoRefreshOutcome.Updated("provider",SubscriptionDiff(0,0,1,0),false)
    private val review=AutoRefreshOutcome.NeedsReview("provider")

    private suspend fun execute(
        events: MutableList<String>,
        sources: List<String> = listOf("last"),
        duringNotice: (() -> Unit)? = null,
        refresh: suspend (String) -> AutoRefreshOutcome?,
    ) = runScheduledRefreshPass(sources, { name -> events.add("fetch:"+name);refresh(name) },
        { name, _ -> events.add("updated:"+name);duringNotice?.invoke() },
        { name, _ -> events.add("review:"+name);duringNotice?.invoke() },
        { failed -> events.add("terminal:"+failed) },
        { events.add("reload") })

    @Test fun cancelledFinalProviderExceptionCannotScheduleRetryOrFailureNotice() = runBlocking {
        val events=mutableListOf<String>()
        val job=launch { execute(events) { currentCoroutineContext().cancel(); throw IllegalStateException("late failure") } }
        job.join()
        assertTrue(job.isCancelled);assertEquals(listOf("fetch:last"),events)
    }

    @Test fun cancelledFinalNullCannotCancelExistingRetry() = runBlocking {
        val events=mutableListOf<String>()
        val job=launch { execute(events) { currentCoroutineContext().cancel(); null } }
        job.join()
        assertTrue(job.isCancelled);assertEquals(listOf("fetch:last"),events)
    }

    @Test fun returnedDurableRuntimeUpdateStillReloadsButRetiredPassDoesNotPublishOrSchedule() = runBlocking {
        val events=mutableListOf<String>()
        val job=launch { execute(events) { currentCoroutineContext().cancel(); changed } }
        job.join()
        assertTrue(job.isCancelled);assertEquals(listOf("fetch:last","reload"),events)
    }

    @Test fun retiredReviewDoesNotPublishOrTouchScheduler() = runBlocking {
        val events=mutableListOf<String>()
        val job=launch { execute(events) { currentCoroutineContext().cancel(); review } }
        job.join()
        assertTrue(job.isCancelled);assertEquals(listOf("fetch:last"),events)
    }

    @Test fun cancellationDuringFinalNoticeStopsTheTerminalSchedulerButKeepsReload() = runBlocking {
        val events=mutableListOf<String>()
        lateinit var job:Job
        job=launch(start=CoroutineStart.LAZY) { execute(events,duringNotice={job.cancel()}) { changed } }
        job.start();job.join()
        assertTrue(job.isCancelled);assertEquals(listOf("fetch:last","updated:last","reload"),events)
    }

    @Test fun ordinaryResultsReviewFailureAndReloadRetainExistingOrder() = runBlocking {
        val events=mutableListOf<String>()
        execute(events,listOf("one","two","three","four","five")) { name ->
            when(name){"one"->changed;"two"->review;"three"->throw IllegalArgumentException("fixture");"four"->unchanged;else->null}
        }
        assertEquals(listOf("fetch:one","updated:one","fetch:two","review:two","fetch:three","fetch:four",
            "updated:four","fetch:five","terminal:1","reload"),events)
    }

    @Test fun cancellationExceptionAndNoticeFailureRetainOwnerSemantics() = runBlocking {
        val cancelledEvents=mutableListOf<String>()
        val job=launch { execute(cancelledEvents,listOf("one","two")) { if(it=="one")throw CancellationException("fixture") else changed } }
        job.join()
        assertTrue(job.isCancelled);assertEquals(listOf("fetch:one"),cancelledEvents)
        val failedNotice=mutableListOf<String>()
        val failure=runCatching { execute(failedNotice,duringNotice={error("notice failed")}) { changed } }.exceptionOrNull()
        assertTrue(failure is IllegalStateException)
        assertEquals(listOf("fetch:last","updated:last","reload"),failedNotice)
    }
}
