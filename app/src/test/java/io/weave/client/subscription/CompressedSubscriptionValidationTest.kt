package io.weave.client.subscription
import org.junit.Assert.*
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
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
    // Real production fetchHop/readHop/retry path, with a closed HTTP interceptor:
    // no DNS lookup or socket can be reached by this fixture.
    private fun fixtureFetcher(body: ByteArray? = null, wireError: IOException? = null): SafeSubscriptionFetcher {
        val client = OkHttpClient.Builder().retryOnConnectionFailure(false).addInterceptor { chain ->
            wireError?.let { throw it }
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                .code(200).message("closed fixture").header("Content-Encoding", "deflate")
                .body(requireNotNull(body).toResponseBody()).build()
        }.build()
        return SafeSubscriptionFetcher(client = client, resolver = { error("closed fixture attempted DNS") })
    }

    @Test fun actualRetryBoundaryDoesNotSwitchRoutesForMalformedCompression() = runBlocking {
        var proxyCalls=0
        try {
            downloadWithRetry(retry=true, once=false,
                direct={ fixtureFetcher(body = "corrupt zlib".toByteArray()).fetch("https://fixture.invalid/").body },
                proxy={ proxyCalls++; "proxy value" })
            fail("malformed framing accepted")
        } catch (error: SubscriptionImportException) {
            assertEquals(SubscriptionImportException::class.java, error.javaClass)
            // kotlinx.coroutines may make one exact same-type copy when Gradle enables
            // JVM assertions (stack-trace recovery). The original framing error is still
            // required, never a transport or arbitrary nested error.
            val recovered = error.cause as? SubscriptionImportException
            val original = recovered?.also {
                assertEquals(error.javaClass, it.javaClass)
                assertEquals(error.message, it.message)
            } ?: error
            assertTrue(original.cause is ZipException)
        }
        assertEquals(0,proxyCalls)
        val fallback=downloadWithRetry(retry=true, once=false,
            direct={fixtureFetcher(wireError = IOException("wire disconnect")).fetch("https://fixture.invalid/").body},
            proxy={proxyCalls++; "proxy value"})
        assertEquals("proxy value",fallback)
        assertEquals(1,proxyCalls)
        Unit
    }
}
