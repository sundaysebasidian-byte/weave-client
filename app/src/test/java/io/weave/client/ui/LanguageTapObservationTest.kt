package io.weave.client.ui

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class LanguageTapObservationTest {
    @Test
    fun `confirmation arriving after the first read is observed without a second write`() = runTest {
        var reads = 0
        assertTrue(observeLanguageTap { ++reads == 3 })
        assertEquals(3, reads)
        assertEquals(600L, currentTime)
    }

    @Test
    fun `permanently unavailable confirmation finishes instead of holding the picker open forever`() = runTest {
        var reads = 0
        assertFalse(observeLanguageTap { reads++; false })
        assertEquals(5, reads)
        assertEquals(1_000L, currentTime)
    }

    @Test
    fun `leaving the dialog stops confirmation reads`() = runTest {
        var reads = 0
        val observer = launch { observeLanguageTap { reads++; false } }
        advanceTimeBy(250)
        observer.cancelAndJoin()
        assertEquals(1, reads)
    }

    @Test
    fun `a prompt confirmation returns at the first read`() = runTest {
        assertTrue(observeLanguageTap { true })
        assertEquals(200L, currentTime)
    }
}
