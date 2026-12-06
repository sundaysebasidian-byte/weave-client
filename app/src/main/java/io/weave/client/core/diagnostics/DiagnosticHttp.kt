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

internal enum class DiagnosticPool { SITES, IP_QUALITY }

// Share bounded worker capacity per diagnostic lane. Isolating IP-quality probes from common-site
// probes prevents 9 concurrent full-check requests from oversubscribing one 6-worker queue and
// burning short 1.5s latency timeouts while waiting behind slow IPv6/DNS sockets.
private fun diagnosticPool(name: String, threads: Int, queueCapacity: Int = 6) =
    ThreadPoolExecutor(threads, threads, 30, TimeUnit.SECONDS, ArrayBlockingQueue(queueCapacity)) { task ->
        Thread(task, name).apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }

private val siteRequests = diagnosticPool("Weave diagnostic sites", threads = 6, queueCapacity = 6)
private val ipRequests = diagnosticPool("Weave diagnostic IP", threads = 6, queueCapacity = 6)
private val aborts = diagnosticPool("Weave diagnostic cancel", threads = 2, queueCapacity = 16)

internal suspend fun <T : Any> diagnosticRequest(
    timeoutMillis: Int,
    pool: DiagnosticPool = DiagnosticPool.SITES,
    open: () -> HttpURLConnection,
    read: HttpURLConnection.() -> T,
): T {
    require(timeoutMillis > 0)
    val executor = when (pool) {
        DiagnosticPool.SITES -> siteRequests
        DiagnosticPool.IP_QUALITY -> ipRequests
    }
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
                executor.remove(request)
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
                executor.execute(request)
                if (!continuation.isActive) executor.remove(request)
            } catch (_: RejectedExecutionException) {
                continuation.resumeWithException(DiagnosticBusyException())
            }
        }
    } ?: throw SocketTimeoutException("Diagnostic request timed out")
}
