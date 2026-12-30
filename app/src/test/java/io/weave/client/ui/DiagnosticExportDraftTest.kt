package io.weave.client.ui
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class DiagnosticExportDraftTest {
    @Test fun ordinaryFailureDoesNotPublishAndThenRetryPublishesOnce() = runBlocking {
        val output = mutableListOf<String>()
        var failures = 0
        prepareDiagnosticExportDraft({ error("PRIVATE_FAILURE") }, output::add, { failures++ })
        assertEquals(emptyList<String>(), output)
        assertEquals(1, failures)
        prepareDiagnosticExportDraft({ "safe draft" }, output::add, { failures++ })
        assertEquals(listOf("safe draft"), output)
        assertEquals(1, failures)
    }
    @Test fun cancellationPropagatesWithoutFailureOrPublishing() = runBlocking {
        val output = mutableListOf<String>()
        var failures = 0
        try {
            prepareDiagnosticExportDraft({ throw CancellationException("cancelled") }, output::add, { failures++ })
            fail("cancellation must propagate")
        } catch (_: CancellationException) {}
        assertTrue(output.isEmpty())
        assertEquals(0, failures)
    }
    @Test fun successfulEmptyDraftKeepsExistingSemantics() = runBlocking {
        val output = mutableListOf<String>()
        prepareDiagnosticExportDraft({ "" }, output::add, { fail("unexpected error") })
        assertEquals(listOf(""), output)
    }
    @Test fun fatalErrorIsNotSilentlyConvertedToOrdinaryFailure() = runBlocking {
        var failures = 0
        var propagated = false
        try {
            prepareDiagnosticExportDraft({ throw AssertionError("fatal") }, { fail("unexpected publish") }, { failures++ })
        } catch (error: AssertionError) {
            assertEquals("fatal", error.message)
            propagated = true
        }
        assertTrue(propagated)
        assertEquals(0, failures)
    }
}
