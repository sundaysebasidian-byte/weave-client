package io.weave.client.subscription

import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Speed tests and scheduled updates rely on the binding outliving the page that started them. */
class RefreshBindingTest {
    private val held = AtomicInteger()

    private suspend fun <T> hold(block: suspend () -> T): T =
        withRefreshBinding(Dispatchers.Default, Dispatchers.IO, { held.incrementAndGet() }, { held.decrementAndGet() }, block)

    @Test
    fun `the binding is held for the work and released after success or failure`() = runBlocking {
        assertEquals(1, hold { held.get() })
        assertEquals(0, held.get())
        assertTrue(runCatching { hold { error("failed") } }.isFailure)
        assertEquals(0, held.get())
    }

    @Test
    fun `cancelling the work releases the binding`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val work = launch { hold { started.complete(Unit); awaitCancellation() } }
        started.await()
        assertEquals(1, held.get())
        work.cancelAndJoin()
        assertEquals(0, held.get())
    }
}
