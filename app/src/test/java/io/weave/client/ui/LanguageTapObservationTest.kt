package io.weave.client.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanguageTapObservationTest {
    @Test
    fun `confirmation arriving after the first read is observed without a second write`() = runBlocking {
        var reads = 0
        var waited = 0L
        assertTrue(observeLanguageTap(wait = { waited += it }) { ++reads == 3 })
        assertEquals(3, reads)
        assertEquals(600L, waited)
    }

    @Test
    fun `permanently unavailable confirmation finishes instead of holding the picker open forever`() = runBlocking {
        var reads = 0
        var waited = 0L
        assertFalse(observeLanguageTap(wait = { waited += it }) { reads++; false })
        assertEquals(5, reads)
        assertEquals(1_000L, waited)
    }

    @Test
    fun `leaving the dialog stops confirmation reads`() = runBlocking {
        var reads = 0
        var waits = 0
        val secondWait = CompletableDeferred<Unit>()
        val observer = launch {
            observeLanguageTap(wait = {
                if (++waits == 2) {
                    secondWait.complete(Unit)
                    awaitCancellation()
                }
            }) { reads++; false }
        }
        secondWait.await()
        observer.cancelAndJoin()
        assertEquals(1, reads)
    }

    @Test
    fun `a prompt confirmation returns at the first read`() = runBlocking {
        var waited = 0L
        assertTrue(observeLanguageTap(wait = { waited += it }) { true })
        assertEquals(200L, waited)
    }
}
