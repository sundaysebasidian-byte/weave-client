package io.weave.client.core.diagnostics

import android.util.AtomicFile
import java.io.FileNotFoundException
import java.io.IOException

/** Engines never read these local stores. Never persist arbitrary UI output into this file. */
internal class LocalEvidenceFile(private val file: AtomicFile, private val maxBytes: Int) {
    fun read(): String? = try {
        file.openRead().use { stream ->
            readEvidenceText(stream, maxBytes, stream.channel.size())
        }
    } catch (failure: FileNotFoundException) {
        if (file.baseFile.exists()) throw failure
        null
    }

    fun replace(text: String?) {
        if (text == null) {
            file.delete()
            val f = file.baseFile
            if (f.exists() || f.resolveSibling(f.name + ".bak").exists() || f.resolveSibling(f.name + ".new").exists()) {
                throw IOException("Local evidence could not be deleted")
            }
        } else {
            val bytes = text.toByteArray(Charsets.UTF_8)
            if (bytes.size > maxBytes) throw IOException("Local evidence limit")
            val output = file.startWrite()
            try {
                output.write(bytes)
                file.finishWrite(output)
            } catch (error: IOException) {
                file.failWrite(output)
                throw error
            }
            if (read() != text) throw IOException("Local evidence could not be persisted")
        }
    }
}

/** Start at the observed file length, but keep the hard byte limit even if it grows during read. */
internal fun readEvidenceText(stream: java.io.InputStream, maxBytes: Int, length: Long): String {
    require(maxBytes in 0 until Int.MAX_VALUE)
    val cap = maxBytes + 1
    var buffer = ByteArray(length.coerceIn(1L, cap.toLong()).toInt())
    var count = 0
    while (true) {
        if (count == buffer.size) {
            if (count == cap) return ""
            val next = stream.read()
            if (next < 0) break
            val capacity = minOf(cap.toLong(), maxOf(count.toLong() + 1, count.toLong() * 2)).toInt()
            buffer = buffer.copyOf(capacity)
            buffer[count++] = next.toByte()
        } else {
            val read = stream.read(buffer, count, buffer.size - count)
            if (read < 0) break
            if (read == 0) {
                val next = stream.read()
                if (next < 0) break
                buffer[count++] = next.toByte()
            } else count += read
        }
    }
    return if (count > maxBytes) "" else String(buffer, 0, count, Charsets.UTF_8)
}
