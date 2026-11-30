package io.weave.client.core.diagnostics

import android.util.AtomicFile
import java.io.FileNotFoundException
import java.io.IOException

/** Engines never read these local stores. Never persist arbitrary UI output into this file. */
internal class LocalEvidenceFile(private val file: AtomicFile, private val maxBytes: Int) {
    fun read(): String? = try {
        file.openRead().use { stream ->
            val buffer = ByteArray(maxBytes + 1)
            var count = 0
            while (count < buffer.size) {
                val read = stream.read(buffer, count, buffer.size - count)
                if (read <= 0) break
                count += read
            }
            if (count > maxBytes) "" else String(buffer, 0, count, Charsets.UTF_8)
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
