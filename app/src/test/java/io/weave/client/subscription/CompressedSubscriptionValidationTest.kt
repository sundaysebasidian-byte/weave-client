package io.weave.client.subscription
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.zip.Deflater
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipException
class CompressedSubscriptionValidationTest {
    private fun gzip(text: String) = ByteArrayOutputStream().also { GZIPOutputStream(it).use { out -> out.write(text.toByteArray()) } }.toByteArray()
    private fun deflate(text: String) = ByteArrayOutputStream().also { DeflaterOutputStream(it).use { out -> out.write(text.toByteArray()) } }.toByteArray()
    private fun read(bytes: ByteArray, type: String) = SubscriptionResponseBody.read(ByteArrayInputStream(bytes), type, 4096)
    @Test fun malformedGzipHeaderCrcAndZlibHeaderAreValidationNotTransport() {
        val badCrc = gzip("weave").also { it[it.size-8] = (it[it.size-8].toInt() xor 1).toByte() }
        for ((bytes, type) in listOf("not gzip".toByteArray() to "gzip", badCrc to "gzip", "no zlib".toByteArray() to "deflate")) {
            val error = assertThrows(SubscriptionImportException::class.java) { read(bytes,type) }
            assertTrue(error.cause is ZipException)
        }
    }
    @Test fun deflateCannotAcceptValidPrefixWithTrailingBytesOrSecondStream() {
        val valid=deflate("hello")
        for (bad in listOf(valid+byteArrayOf(0), valid+deflate("second"), valid+ByteArray(1024))) {
            assertThrows(SubscriptionImportException::class.java) { read(bad,"deflate") }
        }
    }
    @Test fun deflateCannotAcceptAStreamRequiringUnknownPresetDictionary() {
        val d=Deflater();d.setDictionary("fixed-private-dictionary".toByteArray())
        val output=ByteArrayOutputStream()
        DeflaterOutputStream(output,d).use { it.write("fixed-private-dictionary payload".toByteArray()) }
        d.end()
        assertThrows(SubscriptionImportException::class.java) { read(output.toByteArray(),"deflate") }
    }
    @Test fun completeZlibAndMultimemberGzipStillDecodeExactly() {
        assertEquals("hello 世界",read(deflate("hello 世界"),"deflate"))
        assertEquals("first第二",read(gzip("first")+gzip("第二"),"gzip"))
        assertEquals("",read(deflate(""),"deflate"))
    }
    @Test fun realWireIOExceptionAndSocketTimeoutRemainTransportFailures() {
        for (expected in listOf(IOException("wire disconnected"),SocketTimeoutException("wire timeout"))) {
            val input=object : java.io.InputStream(){ override fun read(): Int = throw expected }
            val actual=assertThrows(IOException::class.java) { SubscriptionResponseBody.read(input,"deflate",4096) }
            assertSame(expected,actual)
        }
    }
    @Test fun actualRetryBoundaryDoesNotSwitchRoutesForMalformedCompression() = runBlocking {
        var proxyCalls=0
        try {
            downloadWithRetry(retry=true, once=false,
                direct={ actualFetchBoundary { read("corrupt zlib".toByteArray(),"deflate") } },
                proxy={ proxyCalls++; "proxy value" })
            fail("malformed framing accepted")
        } catch (error: SubscriptionImportException) {
            assertFalse(error is SubscriptionConnectionFailure)
            assertTrue(error.cause is ZipException)
        }
        assertEquals(0,proxyCalls)
        val fallback=downloadWithRetry(retry=true, once=false,
            direct={actualFetchBoundary { throw IOException("wire disconnect") }},
            proxy={proxyCalls++; "proxy value"})
        assertEquals("proxy value",fallback)
        assertEquals(1,proxyCalls)
        Unit
    }
}
