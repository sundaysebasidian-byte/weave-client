package io.weave.client.core.diagnostics

import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Called on Dispatchers.IO. Interrupt blocking network I/O when the owner cancels, not when
 * its job completes: completion itself would otherwise wait for that same I/O. */
internal suspend fun <T : Any> HttpURLConnection.useWithinDeadline(timeoutMillis: Int, read: () -> T): T =
    try {
        require(timeoutMillis > 0)
        withTimeoutOrNull(timeoutMillis.toLong()) {
            suspendCancellableCoroutine { continuation ->
                continuation.invokeOnCancellation { runCatching { disconnect() } }
                if (continuation.isActive) {
                    try {
                        continuation.resume(read())
                    } catch (e: Exception) {
                        continuation.resumeWithException(e)
                    }
                }
            }
        } ?: throw SocketTimeoutException("Diagnostic request timed out")
    } finally {
        disconnect()
    }
