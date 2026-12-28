package io.weave.client.transfer

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.OutputStream
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class SubscriptionFileWriteOwnerTest {
    private val payload = byteArrayOf(7, 15, -1, 0, 32)

    private class Output(private val onWrite: () -> Unit = {}, private val onClose: () -> Unit = {}) : OutputStream() {
        private val sink = ByteArrayOutputStream()
        var writeCalls = 0
        var closeCalls = 0
        val collected get() = sink.toByteArray()
        override fun write(b: Int) = error("unexpected one-byte path")
        override fun write(b: ByteArray, off: Int, len: Int) {
            writeCalls++
            onWrite()
            sink.write(b, off, len)
        }
        override fun close() { closeCalls++; onClose() }
    }

    /** Cancel on the real child owner while a synchronous provider callback is active. */
    private suspend fun cancelledDuring(block: suspend (Job) -> Unit): Throwable? = coroutineScope {
        lateinit var job: Job
        var failure: Throwable? = null
        job = launch(start = CoroutineStart.LAZY) {
            try { block(job) } catch (error: Throwable) { failure = error }
        }
        job.start()
        withTimeout(3000) { job.join() }
        assertTrue(job.isCancelled)
        failure
    }

    @Test fun acquiredOutputAfterCancellationIsClosedWithoutWritingPayload() = runBlocking {
        val output = Output()
        val failure = cancelledDuring { owner ->
            writeSubscriptionFileOwned(payload) { owner.cancel(); output }
        }
        assertEquals(0, output.writeCalls)
        assertArrayEquals(byteArrayOf(), output.collected)
        assertEquals(1, output.closeCalls)
        assertTrue(failure is CancellationException)
    }

    @Test fun providerUnavailableAfterOwnerCancellationDoesNotReplaceCancellation() = runBlocking {
        val nullFailure = cancelledDuring { owner ->
            writeSubscriptionFileOwned(payload) { owner.cancel(); null }
        }
        val ioFailure = cancelledDuring { owner ->
            writeSubscriptionFileOwned(payload) { owner.cancel(); throw IOException("fixture open failed") }
        }
        assertTrue(nullFailure is CancellationException)
        assertTrue(ioFailure is CancellationException)
    }

    @Test fun cancelledAfterWriteOrCloseNeverReturnsSuccessAndStillClosesOnce() = runBlocking {
        lateinit var output: Output
        val afterWrite = cancelledDuring { owner ->
            output = Output(onWrite = { owner.cancel() })
            writeSubscriptionFileOwned(payload) { output }
        }
        assertTrue(afterWrite is CancellationException)
        assertArrayEquals(payload, output.collected) // An already-started provider write is not reversible.
        assertEquals(1, output.closeCalls)
        val afterClose = cancelledDuring { owner ->
            output = Output(onClose = { owner.cancel() })
            writeSubscriptionFileOwned(payload) { output }
        }
        assertTrue(afterClose is CancellationException)
        assertEquals(1, output.closeCalls)
    }

    @Test fun activeExportKeepsExactBytesAndOrdinaryProviderFailures() = runBlocking {
        val output = Output()
        writeSubscriptionFileOwned(payload) { output }
        assertArrayEquals(payload, output.collected)
        assertEquals(1, output.writeCalls)
        assertEquals(1, output.closeCalls)
        val io = IOException("fixture failure")
        assertSame(io, runCatching { writeSubscriptionFileOwned(payload) { throw io } }.exceptionOrNull())
        val failing = Output(onWrite = { throw io })
        assertSame(io, runCatching { writeSubscriptionFileOwned(payload) { failing } }.exceptionOrNull())
        assertEquals(1, failing.closeCalls)
        val closeFailing = Output(onClose = { throw io })
        assertSame(io, runCatching { writeSubscriptionFileOwned(payload) { closeFailing } }.exceptionOrNull())
        assertEquals(1, closeFailing.closeCalls)
        assertTrue(runCatching { writeSubscriptionFileOwned(payload) { null } }.exceptionOrNull() is IllegalArgumentException)
    }
}
