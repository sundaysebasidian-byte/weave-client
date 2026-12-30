package io.weave.client.core.diagnostics

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CommonTraceFrameBoundaryTest {
    @Test fun completeSingleRegionAndExistingSyntaxStayValid() {
        assertEquals("US", CommonEndpointProbe.region("fl=1\nloc=US\n"))
        assertEquals("JP", CommonEndpointProbe.region("loc=JP"))
        assertNull(CommonEndpointProbe.region("loc=<b>\n"))
        assertNull(CommonEndpointProbe.region("fl=1\n"))
    }

    @Test fun duplicateRegionFieldsCannotAssertServiceCountry() {
        assertNull(CommonEndpointProbe.region("loc=US\nloc=CN\n"))
        assertNull(CommonEndpointProbe.region("loc=CN\nloc=CN\n"))
        assertNull(CommonEndpointProbe.region("loc=bad\nloc=US\n"))
    }

    private suspend fun actualResponse(body: InputStream, closeCount: AtomicInteger, readCount: AtomicInteger, status: Int = 200): CommonEndpointHttpResponse {
        val probe = UrlConnectionCommonEndpointTransport { url ->
            object : HttpURLConnection(url) {
                override fun connect() {}
                override fun disconnect() { closeCount.incrementAndGet() }
                override fun usingProxy() = false
                override fun getResponseCode() = status
                override fun getInputStream(): InputStream = object : InputStream() {
                    override fun read(): Int = body.read().also { if (it >= 0) readCount.incrementAndGet() }
                    override fun read(b: ByteArray, off: Int, len: Int): Int =
                        body.read(b, off, len).also { if (it > 0) readCount.addAndGet(it) }
                    override fun close() = body.close()
                }
            }
        }
        return probe.get("https://example.test/cdn-cgi/trace", 1500)
    }

    @Test fun boundedIncompleteTraceKeepsReachabilityButNotRegion() = runBlocking {
        for (size in listOf(2048, 4096)) {
            val data = "loc=CN\n" + "x".repeat(size - 7)
            val closed = AtomicInteger()
            val reads = AtomicInteger()
            val result = actualResponse(ByteArrayInputStream(data.toByteArray()), closed, reads)
            assertEquals(200, result.statusCode)
            assertNull(result.region)
            assertEquals(2048, reads.get())
            assertTrue(closed.get() >= 1)
        }
    }

    @Test fun abnormalZeroReadDoesNotCertifyIncompleteRegion() = runBlocking {
        val source = object : InputStream() {
            var first = true
            override fun read(): Int = -1
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!first) return 0
                first = false
                val bytes = "loc=HK".toByteArray()
                bytes.copyInto(b, off)
                return bytes.size
            }
        }
        val result = actualResponse(source, AtomicInteger(), AtomicInteger())
        assertEquals(200, result.statusCode)
        assertNull(result.region)
    }

    @Test fun actualCompleteTraceAndNonSuccessDoNotChangeContract() = runBlocking {
        val actual = actualResponse(ByteArrayInputStream("loc=US\n".toByteArray()), AtomicInteger(), AtomicInteger())
        assertEquals("US", actual.region)
        val count = AtomicInteger()
        val rejected = actualResponse(ByteArrayInputStream("loc=US\n".toByteArray()), AtomicInteger(), count, 403)
        assertEquals(403, rejected.statusCode)
        assertNull(rejected.region)
        assertEquals(0, count.get())
    }
}
