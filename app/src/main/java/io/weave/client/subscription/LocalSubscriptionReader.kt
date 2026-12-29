package io.weave.client.subscription

import java.io.InputStream
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * Reads a user-selected local subscription without granting the app broad storage access.
 */
class LocalSubscriptionReader(
    private val maxBytes: Int = DEFAULT_MAX_BYTES,
) {
    fun read(input: InputStream): String = read(input) {}

    /** Existing provider reads may block; abandon any later chunks as soon as one returns. */
    internal suspend fun readCancellable(input: InputStream): String {
        val owner = currentCoroutineContext()
        return read(input) { owner.ensureActive() }
    }

    internal fun read(input: InputStream, checkActive: () -> Unit): String {
        val output = LocalSubscriptionBuffer(minOf(maxBytes, 32 * 1024))
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            checkActive()
            // Read only one byte past the limit to distinguish exact EOF from overflow.
            val remaining = maxBytes - total
            val requested = if (remaining >= buffer.size) buffer.size else remaining + 1
            var read = input.read(buffer, 0, requested)
            if (read < 0) break
            if (read == 0) {
                checkActive()
                val next = input.read()
                if (next < 0) break
                buffer[0] = next.toByte()
                read = 1
            }
            if (read > maxBytes - total) {
                throw SubscriptionImportException("订阅内容超过 ${maxBytes / 1024} KiB 限制")
            }
            output.write(buffer, 0, read)
            total += read
        }
        checkActive()
        val text = try {
            output.decodeLocalUtf8()
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw SubscriptionImportException("订阅内容不是有效 UTF-8")
        }
        checkActive()
        return text
    }

    private companion object {
        const val DEFAULT_MAX_BYTES = 5 * 1024 * 1024
    }
}

internal fun importedSubscriptionName(requested: String, displayName: String?): String {
    requested.trim().takeIf(String::isNotEmpty)?.let { return it }
    return displayName
        ?.trim()
        ?.replace(LOCAL_SUBSCRIPTION_EXTENSION, "")
        ?.trim()
        ?.takeIf(String::isNotEmpty)
        ?.let(LocalSubscriptionNameLimit::truncate)
        ?: "Imported subscription"
}

private val LOCAL_SUBSCRIPTION_EXTENSION = Regex(
    "(?i)\\.(yaml|yml|json|txt|conf|config)$",
)
