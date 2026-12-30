package io.weave.client.core.diagnostics

import java.net.HttpURLConnection
import java.net.URI
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

enum class CommonEndpointState {
    VERIFIED,
    ATTENTION,
    UNKNOWN,
}

enum class CommonEndpointKind {
    REACHABILITY,
    UNLOCK_ENTRY,
}

enum class EndpointFailure { TIMEOUT, DNS, CONNECTION, TLS, UNKNOWN }

data class CommonEndpoint(
    val id: String,
    val label: String,
    val host: String,
    val url: String,
    val kind: CommonEndpointKind = CommonEndpointKind.REACHABILITY,
    val expectedStatus: Int? = null,
) {
    /** Cloudflare's own page on every site it serves: a few lines, one of them the visitor's country. */
    val reportsRegion: Boolean get() = url.endsWith(TRACE_PATH)
}

private const val TRACE_PATH = "/cdn-cgi/trace"

data class CommonEndpointResult(
    val endpoint: CommonEndpoint,
    val state: CommonEndpointState,
    val latencyMs: Int?,
    val statusCode: Int?,
    val detail: String,
    val failure: EndpointFailure? = null,
    /** The country the service itself sees, when it says so. */
    val region: String? = null,
    val regionBlocked: Boolean = false,
)

data class CommonEndpointReport(
    val generatedAtEpochMillis: Long,
    val results: List<CommonEndpointResult>,
    val elapsedMillis: Long,
) {
    val availableCount: Int
        get() = results.count { it.state == CommonEndpointState.VERIFIED }

    val unlockResults: List<CommonEndpointResult>
        get() = results.filter { it.endpoint.kind == CommonEndpointKind.UNLOCK_ENTRY }

    val unlockEntryCount: Int
        get() = unlockResults.count { it.state == CommonEndpointState.VERIFIED }
}

data class CommonEndpointHttpResponse(
    val statusCode: Int,
    val elapsedMillis: Long,
    val region: String? = null,
)

fun interface CommonEndpointHttpTransport {
    suspend fun get(url: String, timeoutMillis: Int): CommonEndpointHttpResponse
}

/**
 * User-triggered reachability checks for a small, fixed set of commonly used services.
 *
 * The requests are deliberately HTTPS-only and use a one-byte range. We record only status and
 * elapsed time, plus the country two services report, never cookies or page content. The check is made by the app's
 * normal network stack, so while Weave is connected it follows the same TUN and routing rules as
 * the rest of the app traffic.
 */
class CommonEndpointProbe(
    private val transport: CommonEndpointHttpTransport = UrlConnectionCommonEndpointTransport(),
    private val timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
) {
    internal constructor(network: DiagnosticNetwork) : this(UrlConnectionCommonEndpointTransport(network::open))

    suspend fun run(
        now: Long = System.currentTimeMillis(),
        onResult: suspend (CommonEndpointResult) -> Unit = {},
    ): CommonEndpointReport = coroutineScope {
        // A monotonic clock keeps the reported duration correct when the wall clock is adjusted
        // by NTP or the user while a probe is in flight.
        val startedAtNanos = System.nanoTime()
        val gate = Semaphore(3)
        val results = COMMON_ENDPOINTS.map { endpoint ->
            async(Dispatchers.IO) {
                gate.withPermit {
                    currentCoroutineContext().ensureActive()
                    val result = probe(endpoint)
                    currentCoroutineContext().ensureActive()
                    onResult(result)
                    result
                }
            }
        }.awaitAll()
        CommonEndpointReport(
            generatedAtEpochMillis = now,
            results = results,
            elapsedMillis = ((System.nanoTime() - startedAtNanos) / 1_000_000L)
                .coerceAtLeast(0L),
        )
    }

    /** Milliseconds for one small request to come back, or null when it does not. */
    internal suspend fun checkLink(): Int? = try {
        val response = transport.get(LINK_CHECK_URL, LINK_TIMEOUT_MILLIS)
        response.elapsedMillis.coerceIn(1L, 10_000L).toInt().takeIf { response.statusCode == 204 }
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    private suspend fun probe(endpoint: CommonEndpoint): CommonEndpointResult = try {
        val response = transport.get(endpoint.url, timeoutMillis)
        val status = response.statusCode
        val blocked = endpoint.reportsRegion && response.region in UNSERVED_REGIONS
        val state = when {
            blocked -> CommonEndpointState.ATTENTION
            // A 2xx response proves that this request reached the service. A 401/403/
            // 429 is still useful evidence, but is shown as restricted because login, region and
            // rate-limit policy can prevent the actual page from being usable.
            status in 200..299 && endpoint.expectedStatus != null && status != endpoint.expectedStatus -> CommonEndpointState.ATTENTION
            status in 200..299 -> CommonEndpointState.VERIFIED
            // A redirect proves the host answered, but for a region-sensitive entry point it
            // does not prove that the service/content is available in the current region.
            status in 300..399 -> CommonEndpointState.ATTENTION
            status in 400..499 -> CommonEndpointState.ATTENTION
            status in 500..599 -> CommonEndpointState.ATTENTION
            else -> CommonEndpointState.UNKNOWN
        }
        CommonEndpointResult(
            endpoint = endpoint,
            state = state,
            latencyMs = response.elapsedMillis.takeIf { it in 0L..Int.MAX_VALUE.toLong() }?.toInt(),
            statusCode = status,
            region = response.region,
            regionBlocked = blocked,
            detail = when {
                blocked -> "HTTP $status"
                status in 200..299 && state == CommonEndpointState.ATTENTION -> "HTTP $status · 预期 HTTP ${endpoint.expectedStatus}"
                status in 200..299 -> "HTTP $status · 可达"
                status in 300..399 && endpoint.kind == CommonEndpointKind.UNLOCK_ENTRY ->
                    "HTTP $status · 入口已响应，但地区可用性需复核"
                status in 300..399 -> "HTTP $status · 已响应重定向"
                status in 400..499 -> "HTTP $status · 服务已响应（可能需要登录或地区权限）"
                status in 500..599 -> "HTTP $status · 服务端错误"
                else -> "HTTP $status · 状态未知"
            },
        )
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        CommonEndpointResult(
            endpoint = endpoint,
            state = if (error is DiagnosticBusyException) CommonEndpointState.UNKNOWN else CommonEndpointState.ATTENTION,
            latencyMs = null,
            statusCode = null,
            detail = error.safeEndpointMessage(),
            failure = when (error) {
                is DiagnosticBusyException -> null
                is java.net.SocketTimeoutException -> EndpointFailure.TIMEOUT
                is java.net.UnknownHostException -> EndpointFailure.DNS
                is java.net.ConnectException -> EndpointFailure.CONNECTION
                is javax.net.ssl.SSLException -> EndpointFailure.TLS
                else -> EndpointFailure.UNKNOWN
            },
        )
    }

    private fun Throwable.safeEndpointMessage(): String = when (this) {
        is DiagnosticBusyException -> "诊断尚在收尾，请稍后重试"
        is java.net.SocketTimeoutException -> "连接超时"
        is java.net.UnknownHostException -> "域名解析失败"
        is java.net.ConnectException -> "连接被拒绝"
        is javax.net.ssl.SSLException -> "TLS 握手失败"
        else -> "暂时不可达"
    }

    companion object {
        // Keep a blocked region from holding the complete diagnostics surface for several
        // seconds. At most three requests run together, with results published individually.
        const val DEFAULT_TIMEOUT_MILLIS = 2_500
        private const val LINK_TIMEOUT_MILLIS = 5_000
        internal const val LINK_CHECK_URL = "https://www.gstatic.com/generate_204"

        /** Neither OpenAI nor Anthropic offers its service there, as of December 2026. */
        val UNSERVED_REGIONS = setOf("CN", "HK", "MO", "RU", "BY", "IR", "KP", "SY", "CU")

        internal fun region(trace: String): String? = trace.lineSequence()
            .filter { it.startsWith("loc=") }.singleOrNull()?.removePrefix("loc=")?.trim()
            ?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }

        /** Keep this list stable and auditable; additions must be reflected in the endpoint inventory. */
        val COMMON_ENDPOINTS: List<CommonEndpoint> = listOf(
            CommonEndpoint("x", "X", "x.com", "https://x.com/"),
            CommonEndpoint("tiktok", "TikTok", "tiktok.com", "https://www.tiktok.com/"),
            CommonEndpoint("youtube", "YouTube", "youtube.com", "https://www.youtube.com/"),
            CommonEndpoint("google", "Google", "google.com", "https://www.google.com/generate_204", expectedStatus = 204),
            CommonEndpoint("gpt", "GPT", "chatgpt.com", "https://chatgpt.com/cdn-cgi/trace"),
            CommonEndpoint("claude", "Claude", "claude.ai", "https://claude.ai/cdn-cgi/trace"),
            CommonEndpoint(
                "netflix",
                "Netflix",
                "netflix.com",
                "https://www.netflix.com/title/80057281",
                CommonEndpointKind.UNLOCK_ENTRY,
            ),
            CommonEndpoint(
                "facebook",
                "Facebook",
                "facebook.com",
                "https://www.facebook.com/",
                CommonEndpointKind.UNLOCK_ENTRY,
            ),
            CommonEndpoint(
                "disney-plus",
                "Disney+",
                "disneyplus.com",
                "https://www.disneyplus.com/",
                CommonEndpointKind.UNLOCK_ENTRY,
            ),
        )
    }
}

internal class UrlConnectionCommonEndpointTransport(
    private val open: (java.net.URL) -> java.net.URLConnection = java.net.URL::openConnection,
) : CommonEndpointHttpTransport {
    override suspend fun get(url: String, timeoutMillis: Int): CommonEndpointHttpResponse {
        val uri = URI(url)
        require(uri.scheme.equals("https", ignoreCase = true)) { "探测端点必须使用 HTTPS" }
        return diagnosticRequest(timeoutMillis, open = {
            (open(uri.toURL()) as? HttpURLConnection) ?: error("无法创建 HTTPS 连接")
        }) {
            val readRegion = uri.path == TRACE_PATH
            val startedAtNanos = System.nanoTime()
            // Do not follow redirects (especially HTTPS → HTTP). A 3xx response already proves
            // that the current route reached the service, and avoiding the second request keeps
            // the probe bounded and prevents cookies or page content from entering the flow.
            instanceFollowRedirects = false
            connectTimeout = timeoutMillis
            readTimeout = timeoutMillis
            requestMethod = "GET"
            useCaches = false
            // Avoid downloading a page. Servers that ignore Range are disconnected immediately
            // after the status line, so a probe cannot retain a large response in memory.
            if (!readRegion) setRequestProperty("Range", "bytes=0-0")
            setRequestProperty("Accept", "text/html,application/xhtml+xml,*/*;q=0.1")
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("Cookie", "")
            setRequestProperty("Accept-Encoding", "identity")
            setRequestProperty("User-Agent", "Weave-Connectivity-Probe/1")
            val status = responseCode
            val elapsed = ((System.nanoTime() - startedAtNanos) / 1_000_000L).coerceAtLeast(0L)
            val region = if (!readRegion || status != 200) null else inputStream.use { input ->
                val buffer = ByteArray(2048)
                var size = 0
                var complete = false
                while (size < buffer.size) {
                    val count = input.read(buffer, size, buffer.size - size)
                    if (count < 0) {
                        complete = true
                        break
                    }
                    if (count == 0) break
                    size += count
                }
                // An incomplete trace cannot establish a unique service-reported region.
                if (complete) CommonEndpointProbe.region(String(buffer, 0, size, Charsets.US_ASCII)) else null
            }
            CommonEndpointHttpResponse(status, elapsed, region)
        }
    }
}
