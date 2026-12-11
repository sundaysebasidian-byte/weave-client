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

    private fun read(input: InputStream, checkActive: () -> Unit): String {
        val output = LocalSubscriptionBuffer.readBounded(input, maxBytes, checkActive)
            ?: throw SubscriptionImportException("订阅内容超过 ${maxBytes / 1024} KiB 限制")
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
