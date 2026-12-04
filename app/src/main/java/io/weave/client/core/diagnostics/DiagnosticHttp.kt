package io.weave.client.core.diagnostics

import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

internal class DiagnosticBusyException : IOException()

// Share bounded worker capacity across all runs. A platform DNS call can ignore both close and
// interrupt; after the deadline it can occupy a worker, but cannot hold up its caller or publish.
private fun diagnosticPool(name: String, threads: Int) =
    ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS, ArrayBlockingQueue(6)) { task ->
        Thread(task, name).apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

private val requests = diagnosticPool("Weave diagnostic HTTP", threads = 6)
private val aborts = diagnosticPool("Weave diagnostic cancel", threads = 2)

internal suspend fun <T : Any> diagnosticRequest(
    timeoutMillis: Int,
    open: () -> HttpURLConnection,
    read: HttpURLConnection.() -> T,
): T {
    require(timeoutMillis > 0)
    return withTimeoutOrNull(timeoutMillis.toLong()) {
        suspendCancellableCoroutine { continuation ->
            val current = AtomicReference<HttpURLConnection>()
            val request = FutureTask<Unit> {
                val result = try {
                    if (!continuation.isActive) return@FutureTask
                    val connection = open()
                    current.set(connection)
                    try {
                        if (!continuation.isActive) return@FutureTask
                        connection.read()
                    } finally {
                        current.set(null)
                        // Retry cleanup even if the asynchronous abort raced request start.
                        runCatching { connection.disconnect() }
                    }
                } catch (error: Exception) {
                    if (continuation.isActive) continuation.resumeWithException(error)
                    return@FutureTask
                }
                if (continuation.isActive) continuation.resume(result)
            }
            continuation.invokeOnCancellation {
                request.cancel(true)
                requests.remove(request)
                if (current.get() != null) {
                    try {
                        aborts.execute { current.get()?.let { runCatching { it.disconnect() } } }
                    } catch (_: RejectedExecutionException) {
                        // Best-effort wake-up. Socket timeouts and worker-owned cleanup stay active.
                    }
                }
            }
            if (!continuation.isActive) return@suspendCancellableCoroutine
            try {
                requests.execute(request)
                if (!continuation.isActive) requests.remove(request)
            } catch (_: RejectedExecutionException) {
                continuation.resumeWithException(DiagnosticBusyException())
            }
        }
    } ?: throw SocketTimeoutException("Diagnostic request timed out")
}
