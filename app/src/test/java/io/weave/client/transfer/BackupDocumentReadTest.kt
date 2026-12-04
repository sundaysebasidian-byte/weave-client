package io.weave.client.transfer

import java.io.ByteArrayInputStream
import java.io.IOException
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class BackupDocumentReadTest {
    private enum class StopAt { FIRST_CHUNK, ZERO_READ_FALLBACK, EOF }

    @Test fun actualDocumentReaderStopsAtCancellationAndNeverReturnsBytesToPreview() = runBlocking {
        for (size in listOf(4097, 65_537, 196_613)) for (stop in StopAt.entries) {
            val bytes = Random(size).nextBytes(size)
            var reads = 0
            var bulkCalls = 0
            var readsAtCancel = -1
            var closes = 0
            var returned = false
            val job = launch {
                val owner = checkNotNull(currentCoroutineContext()[Job])
                fun cancelHere() {
                    check(readsAtCancel < 0)
                    readsAtCancel = reads
                    owner.cancel()
                }
                readBackupDocument {
                    object : ByteArrayInputStream(bytes) {
                        override fun read(dst: ByteArray, offset: Int, length: Int): Int {
                            reads++
                            if (++bulkCalls == 1 && stop == StopAt.ZERO_READ_FALLBACK) return 0
                            return super.read(dst, offset, minOf(length, 1024)).also { count ->
                                if ((stop == StopAt.FIRST_CHUNK && bulkCalls == 1) || (stop == StopAt.EOF && count < 0)) {
                                    cancelHere()
                                }
                            }
                        }
                        override fun read(): Int {
                            reads++
                            return super.read().also { next ->
                                if ((stop == StopAt.ZERO_READ_FALLBACK && readsAtCancel < 0) || (stop == StopAt.EOF && next < 0)) {
                                    cancelHere()
                                }
                            }
                        }
                        override fun close() { closes++ }
                    }
                }
                returned = true
            }
            job.join()
            val description = "size=$size stop=$stop"
            assertTrue(description, job.isCancelled)
            assertTrue(description, readsAtCancel > 0)
            assertEquals(description, 1, closes)
            assertEquals(description, readsAtCancel, reads)
            assertFalse(description, returned)
        }
    }

    @Test fun cancellationBeforeOpenOrDuringCloseCannotHandBytesToPreview() = runBlocking {
        for (cancelBeforeOpen in listOf(false, true)) {
            var opens = 0
            var closes = 0
            var returned = false
            val job = launch {
                val owner = checkNotNull(currentCoroutineContext()[Job])
                if (cancelBeforeOpen) owner.cancel()
                readBackupDocument {
                    opens++
                    object : ByteArrayInputStream("fixture".toByteArray()) {
                        override fun close() { closes++; owner.cancel() }
                    }
                }
                returned = true
            }
            job.join()
            val expected = if (cancelBeforeOpen) 0 else 1
            assertTrue(job.isCancelled)
            assertEquals(expected, opens)
            assertEquals(expected, closes)
            assertFalse(returned)
        }
    }

    @Test fun completedDocumentsKeepExactBytesCloseOnceAndRetainReadErrors() = runBlocking {
        for (size in listOf(0, 1, 4095, 4096, 4097, 65_537, 196_613)) for (block in listOf(17, 257, 4096)) {
            val expected = Random(size).nextBytes(size)
            var calls = 0
            var closes = 0
            val actual = readBackupDocument {
                object : ByteArrayInputStream(expected) {
                    override fun read(dst: ByteArray, offset: Int, length: Int): Int {
                        if (++calls % 8 == 0) return 0
                        return super.read(dst, offset, minOf(block, length))
                    }
                    override fun close() { closes++ }
                }
            }
            assertArrayEquals("size=$size block=$block", expected, actual)
            assertEquals(1, closes)
        }

        assertEquals("无法读取所选文件", runCatching { readBackupDocument { null } }.exceptionOrNull()?.message)
        val unavailable = IOException("local fixture unavailable")
        var failedStreamCloses = 0
        val failure = runCatching {
            readBackupDocument {
                object : ByteArrayInputStream(byteArrayOf(7)) {
                    override fun read(dst: ByteArray, offset: Int, length: Int): Int = throw unavailable
                    override fun close() { failedStreamCloses++ }
                }
            }
        }.exceptionOrNull()
        assertSame(unavailable, failure)
        assertEquals(1, failedStreamCloses)
    }
}
