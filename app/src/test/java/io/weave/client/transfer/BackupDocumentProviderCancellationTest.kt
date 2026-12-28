package io.weave.client.transfer

import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class BackupDocumentProviderCancellationTest {
    private enum class StopAt { OPEN_NULL, OPEN_IO, READ_IO, CLOSE_IO, OPEN_STREAM }

    @Test fun cancelledProviderAtEachBoundaryKeepsCancellationAndClosesOwnedStreamOnce() = runBlocking {
        for (stop in StopAt.entries) {
            val unavailable = IOException("synthetic provider")
            val cancellation = CancellationException("cancelled by document owner")
            var actual: Throwable? = null
            var opens = 0
            var reads = 0
            var closes = 0
            val job = launch {
                val owner = checkNotNull(currentCoroutineContext()[Job])
                actual = runCatching {
                    readBackupDocument {
                        opens++
                        when (stop) {
                            StopAt.OPEN_NULL -> { owner.cancel(cancellation); null }
                            StopAt.OPEN_IO -> { owner.cancel(cancellation); throw unavailable }
                            else -> {
                                if (stop == StopAt.OPEN_STREAM) owner.cancel(cancellation)
                                object : ByteArrayInputStream(byteArrayOf(7, 8)) {
                                    override fun read(dst: ByteArray, offset: Int, length: Int): Int {
                                        reads++
                                        if (stop == StopAt.READ_IO) { owner.cancel(cancellation); throw unavailable }
                                        return super.read(dst, offset, length)
                                    }
                                    override fun close() {
                                        closes++
                                        if (stop == StopAt.CLOSE_IO) { owner.cancel(cancellation); throw unavailable }
                                    }
                                }
                            }
                        }
                    }
                }.exceptionOrNull()
            }
            job.join()
            assertTrue(stop.name, job.isCancelled)
            assertSame(stop.name, cancellation, actual)
            assertEquals(stop.name, 1, opens)
            assertEquals(stop.name, if (stop == StopAt.OPEN_NULL || stop == StopAt.OPEN_IO) 0 else 1, closes)
            if (stop == StopAt.OPEN_STREAM) assertEquals(stop.name, 0, reads)
        }
    }

    @Test fun activeProviderIoIdentityAndMissingDocumentErrorRemainUnchanged() = runBlocking {
        val problem = IOException("active provider")
        for (atOpen in listOf(true,false)) {
            var closes = 0
            val actual = runCatching {
                readBackupDocument {
                    if (atOpen) throw problem
                    object : ByteArrayInputStream(byteArrayOf(1)) {
                        override fun close() { closes++; throw problem }
                    }
                }
            }.exceptionOrNull()
            assertSame(problem, actual)
            assertEquals(if (atOpen) 0 else 1, closes)
        }
        assertEquals("无法读取所选文件", runCatching { readBackupDocument { null } }.exceptionOrNull()?.message)
    }
}
