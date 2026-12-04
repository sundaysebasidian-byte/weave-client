package io.weave.client.subscription

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.util.concurrent.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertSame
import org.junit.Test

class LocalSubscriptionReaderTest {
    @Test
    fun `reads bounded utf8 input`() {
        val reader = LocalSubscriptionReader(maxBytes = 32)

        assertEquals(
            "proxies: []",
            reader.read(ByteArrayInputStream("proxies: []".toByteArray())),
        )
    }

    @Test
    fun `utf8 signature in local URI lists does not block runtime normalization`() {
        val reader = LocalSubscriptionReader()
        val parser = SubscriptionPayloadParser()
        val first = "socks5://192.0.2.1:1080#Local-one"
        val second = "socks5://198.51.100.1:1080#Local-two"
        for (links in listOf(first, "$first\n$second")) {
            val expected = parser.normalizeForMihomo(links)
            val decoded = reader.read(ByteArrayInputStream(("\uFEFF" + links).toByteArray()))
            assertEquals(expected, parser.normalizeForMihomo(decoded))
            assertEquals(links, decoded)
        }
    }

    @Test
    fun `only a leading utf8 signature is removed`() {
        val reader = LocalSubscriptionReader()
        val body = "a\uFEFFb\uFEFF"
        assertEquals(body, reader.read(ByteArrayInputStream(body.toByteArray())))
        assertEquals(body, reader.read(ByteArrayInputStream(("\uFEFF" + body).toByteArray())))
        assertEquals("\uFEFF" + body, reader.read(ByteArrayInputStream(("\uFEFF\uFEFF" + body).toByteArray())))
        assertThrows(SubscriptionImportException::class.java) {
            val bad = "\uFEFF".toByteArray() + byteArrayOf(0xC3.toByte(), 0x28)
            reader.read(ByteArrayInputStream(bad))
        }
    }

    @Test
    fun `bulk reads that cannot make progress use the provider single byte path`() {
        val payload = "台湾".toByteArray()
        val input = object : ByteArrayInputStream(payload) {
            private var reads = 0

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                check(++reads <= payload.size + 1)
                return 0
            }
        }
        assertEquals("台湾", LocalSubscriptionReader(maxBytes = payload.size).read(input))
    }

    @Test
    fun `rejects oversized input`() {
        val reader = LocalSubscriptionReader(maxBytes = 4)

        assertThrows(SubscriptionImportException::class.java) {
            reader.read(ByteArrayInputStream(ByteArray(5)))
        }
    }

    @Test
    fun `exact byte cap is accepted and oversized malformed input reports its limit first`() {
        val reader = LocalSubscriptionReader(maxBytes = 1024)
        val valid = "文" + "a".repeat(1021)
        assertEquals(valid, reader.read(ByteArrayInputStream(valid.toByteArray())))

        val oversized = ByteArray(1025) { 0x20 }.apply { this[0] = 0xC3.toByte(); this[1] = 0x28 }
        val limit = assertThrows(SubscriptionImportException::class.java) {
            reader.read(ByteArrayInputStream(oversized))
        }
        assertEquals("订阅内容超过 1 KiB 限制", limit.message)
        val malformed = assertThrows(SubscriptionImportException::class.java) {
            reader.read(ByteArrayInputStream(oversized.copyOf(1024)))
        }
        assertEquals("订阅内容不是有效 UTF-8", malformed.message)
    }

    @Test
    fun `rejects malformed utf8`() {
        val reader = LocalSubscriptionReader(maxBytes = 32)

        assertThrows(SubscriptionImportException::class.java) {
            reader.read(ByteArrayInputStream(byteArrayOf(0xC3.toByte(), 0x28)))
        }
    }

    @Test
    fun `file import preserves an explicit name or derives the exported file name`() {
        assertEquals("My provider", importedSubscriptionName(" My provider ", "ignored.yaml"))
        assertEquals("Tokyo routes", importedSubscriptionName("", "Tokyo routes.YML"))
        assertEquals("profile.backup", importedSubscriptionName("", "profile.backup.json"))
        assertEquals("Imported subscription", importedSubscriptionName("", null))
    }

    @Test
    fun `filename extension and trim still precede the Unicode-safe inferred name limit`() {
        val prefix = "文".repeat(79)
        val rocket = "\uD83D\uDE80"
        assertEquals(prefix, importedSubscriptionName("", "  $prefix${rocket}.YAML  "))
        assertEquals(prefix + rocket, importedSubscriptionName(" $prefix$rocket ", "ignored.yaml"))
        assertEquals("Imported subscription", importedSubscriptionName("", " .yaml "))
    }

    @Test fun localDocumentReaderStopsWhenTheProviderSignalsCancellation() = runBlocking<Unit> {
        // Test the real caller-side reader. This does not simulate Android job cancellation.
        for (chunk in listOf(1, 127, 8192)) for (zeroReads in listOf(false, true)) {
            for (cut in listOf(1, 2, 3, 7, 17, 32)) {
                val cancellation = CancellationException("synthetic provider cancellation at $cut")
                var calls = 0
                fun checkpoint() {
                    calls++
                    if (calls == cut) throw cancellation
                    check(calls < cut) { "Reader kept accessing the provider after cancellation" }
                }
                val input = object : InputStream() {
                    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                        checkpoint()
                        if (zeroReads && calls % 3 == 0) return 0
                        val count = minOf(chunk, length)
                        buffer.fill(0x61, offset, offset + count)
                        return count
                    }
                    override fun read(): Int {
                        checkpoint()
                        return 0x61
                    }
                }
                val thrown = runCatching {
                    LocalSubscriptionReader(maxBytes = 512 * 1024).readCancellable(input)
                }.exceptionOrNull()
                assertSame(cancellation, thrown)
                assertEquals(cut, calls)
            }
        }
    }

    @Test fun cancelledLocalImportDoesNotStartAnotherFiniteRead() = runBlocking<Unit> {
        for (zeroFirst in listOf(false, true)) {
            var calls = 0
            val job = async(start = CoroutineStart.UNDISPATCHED) {
                val owner = currentCoroutineContext()
                val raw = object : ByteArrayInputStream(ByteArray(32 * 1024) { 0x61 }) {
                    override fun read(dst: ByteArray, off: Int, len: Int): Int {
                        if (++calls == 1) {
                            owner.cancel(CancellationException("the selected file preview was dismissed"))
                            if (zeroFirst) return 0
                        }
                        return super.read(dst, off, minOf(512, len))
                    }
                    override fun read(): Int {
                        calls++
                        return super.read()
                    }
                }
                LocalSubscriptionReader().readCancellable(raw)
            }
            job.join()
            assertEquals("started another local provider read after job cancellation, zeroFirst=$zeroFirst", 1, calls)
        }
    }

    @Test fun activeDocumentReadPreservesBytesDecodingAndLimits() = runBlocking<Unit> {
        for (text in listOf("", "single", "档案 🐈", "内嵌\uFEFF签名", "j".repeat(8191) + "🚀")) {
            for (leadingBom in listOf(false, true)) {
                val input = ((if (leadingBom) "\uFEFF" else "") + text).toByteArray()
                val reader = LocalSubscriptionReader(maxBytes = input.size)
                assertEquals(text, reader.readCancellable(ByteArrayInputStream(input)))
                if (input.isNotEmpty()) {
                    val tooSmall = LocalSubscriptionReader(maxBytes = input.size - 1)
                    val thrown = runCatching { tooSmall.readCancellable(ByteArrayInputStream(input)) }.exceptionOrNull()
                    assertEquals(SubscriptionImportException::class.java, thrown!!.javaClass)
                    assertEquals("订阅内容超过 ${(input.size - 1) / 1024} KiB 限制", thrown.message)
                }
            }
        }
        val invalid = byteArrayOf(0xc3.toByte(), 0x28)
        val thrown = runCatching { LocalSubscriptionReader().readCancellable(ByteArrayInputStream(invalid)) }.exceptionOrNull()
        assertEquals("订阅内容不是有效 UTF-8", thrown?.message)
    }
}
