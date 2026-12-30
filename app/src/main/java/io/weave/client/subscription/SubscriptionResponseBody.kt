package io.weave.client.subscription

import java.io.FilterInputStream
import java.io.InputStream
import java.nio.charset.CharacterCodingException
import java.util.zip.GZIPInputStream
import java.util.zip.InflaterInputStream
import java.util.zip.ZipException

/** Bound decompressed bytes as well as wire bytes; compression must not bypass import limits. */
internal object SubscriptionResponseBody {
    fun read(input: InputStream, encoding: String?, maxBytes: Int): String = try {
        BoundedWireInputStream(input, maxBytes).use { wire -> readDecoded(wire, encoding, maxBytes) }
    } catch (error: ZipException) {
        // Bad compressed framing/checksum is a payload validation failure, not
        // a connection failure: never cause a fallback on another route.
        throw SubscriptionImportException("订阅压缩内容无效", error)
    }

    private fun readDecoded(wire: InputStream, encoding: String?, maxBytes: Int): String {
        val decoded = when (encoding?.lowercase()?.trim()) {
            null, "", "identity" -> wire
            "gzip", "x-gzip" -> GZIPInputStream(wire)
            "deflate" -> StrictDeflateInputStream(wire)
            else -> throw SubscriptionImportException("订阅压缩格式不受支持")
        }
        val content = decoded.use { stream ->
            val output = LocalSubscriptionBuffer(minOf(maxBytes, 32 * 1024))
            val buffer = ByteArray(8192)
            var total = 0
            while (true) {
                val length = stream.read(buffer)
                if (length < 0) break
                if (length > maxBytes - total) {
                    throw SubscriptionImportException("订阅内容超过 ${maxBytes / 1024} KiB 限制")
                }
                total += length
                output.write(buffer, 0, length)
            }
            output
        }
        return try {
            content.decodeUtf8()
        } catch (_: CharacterCodingException) {
            throw SubscriptionImportException("订阅内容不是有效 UTF-8")
        }
    }

    /** HTTP deflate is one zlib-wrapped stream (RFC1950). A normal InflaterInputStream
     * can silently stop at a valid prefix, ignore a required dictionary or buffered/trailing
     * wire bytes, and let a corrupt provider file masquerade as a complete import. */
    private class StrictDeflateInputStream(input: InputStream) : InflaterInputStream(input) {
        private var checked = false

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val count = super.read(b, off, len)
            if (count == -1 && !checked) {
                checked = true
                if (!inf.finished() || inf.remaining != 0 || `in`.read() != -1) {
                    throw ZipException("Incomplete deflate stream")
                }
            }
            return count
        }
    }

    /** Caps compressed wire bytes even on chunked gzip headers or empty deflate blocks. */
    private class BoundedWireInputStream(
        input: InputStream,
        private val maxBytes: Int,
    ) : FilterInputStream(input) {
        private var seen = 0L
        private var closed = false

        override fun close() {
            if (closed) return
            closed = true
            super.close()
        }

        private fun account(count: Long) {
            if (count <= 0L) return
            seen += count
            if (seen > maxBytes.toLong()) {
                throw SubscriptionImportException("订阅内容超过 ${maxBytes / 1024} KiB 限制")
            }
        }

        override fun read(): Int {
            val value = `in`.read()
            if (value >= 0) account(1L)
            return value
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            val allowed = (maxBytes.toLong() - seen + 1L).coerceAtMost(len.toLong()).toInt()
            val count = `in`.read(b, off, allowed.coerceAtLeast(1))
            if (count == 0) {
                val next = read()
                if (next < 0) return -1
                b[off] = next.toByte()
                return 1
            }
            if (count > 0) account(count.toLong())
            return count
        }

        override fun skip(n: Long): Long {
            if (n <= 0L) return 0L
            val allowed = (maxBytes.toLong() - seen + 1L).coerceAtMost(n)
            val skipped = `in`.skip(allowed.coerceAtLeast(1L))
            if (skipped > 0L) account(skipped)
            return skipped
        }
    }
}
