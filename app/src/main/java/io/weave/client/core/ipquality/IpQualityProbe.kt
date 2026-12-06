package io.weave.client.core.ipquality

import io.weave.client.domain.Ipv6Mode
import io.weave.client.routing.LocalRouteRuleValidator
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.URI
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import io.weave.client.core.diagnostics.DiagnosticBusyException
import io.weave.client.core.diagnostics.DiagnosticPool
import io.weave.client.core.diagnostics.diagnosticRequest
import io.weave.client.subscription.BoundedJsonReader
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

enum class IpQualityState {
    VERIFIED,
    ATTENTION,
    UNKNOWN,
    NOT_TESTED,
}

data class IpQualityCheck(
    val id: String,
    val title: String,
    val state: IpQualityState,
    val detail: String,
)

data class IpQualityLatency(
    val provider: String,
    val latencyMs: Int?,
    val state: IpQualityState,
    val detail: String,
    val attemptedSamples: Int = 1,
    val successfulSamples: Int = if (latencyMs != null) 1 else 0,
    val p95Ms: Int? = null,
    val jitterMs: Int? = null,
)

data class IpQualityMetadata(
    val ip: String?,
    val country: String?,
    val region: String?,
    val city: String?,
    val asn: String?,
    val organization: String?,
    val isp: String?,
    val proxy: Boolean?,
    val vpn: Boolean?,
    val tor: Boolean?,
    val hosting: Boolean?,
    val anonymous: Boolean?,
    val edgeLocation: String? = null,
    val countryCode: String? = null,
)

data class IpQualityReport(
    val generatedAtEpochMillis: Long,
    val ipv4: String?,
    val ipv6: String?,
    val metadata: IpQualityMetadata?,
    val latency: List<IpQualityLatency>,
    val checks: List<IpQualityCheck>,
    val completedProbes: Int,
    val totalProbes: Int,
    val elapsedMillis: Long,
    val crossFamilyRegionMismatch: Boolean = false,
) {
    val latencyAttempts: Int get() = latency.sumOf { it.attemptedSamples }
    val latencySuccesses: Int get() = latency.sumOf { it.successfulSamples }
    val probeFailurePercent: Int?
        get() = latencyAttempts.takeIf { it > 0 }?.let { (it - latencySuccesses) * 100 / it }
}

data class IpQualityHttpResponse(
    val statusCode: Int,
    val body: String,
    val elapsedMillis: Long,
)

fun interface IpQualityHttpTransport {
    suspend fun get(url: String, timeoutMillis: Int): IpQualityHttpResponse
}

/**
 * User-triggered IP quality probe. Results stay in memory and are never sent to Weave services.
 * The endpoints are intentionally small, HTTPS-only public probes: two family-specific address
 * checks, one metadata/security response, one edge trace and two 204 RTT checks.
 */
class IpQualityProbe(
    private val transport: IpQualityHttpTransport = UrlConnectionIpQualityTransport(),
    private val timeoutMillis: Int = DEFAULT_TIMEOUT_MILLIS,
) {
    internal constructor(network: io.weave.client.core.diagnostics.DiagnosticNetwork) :
        this(UrlConnectionIpQualityTransport(network::open))

    suspend fun run(
        ipv6Mode: Ipv6Mode = Ipv6Mode.DUAL_STACK,
        now: Long = System.currentTimeMillis(),
        onProgress: (suspend (IpQualityReport) -> Unit)? = null,
    ): IpQualityReport = coroutineScope {
        val startedAt = System.nanoTime()
        val progressMutex = Mutex()
        val partialResults = arrayOfNulls<ProbeResult>(4)
        val partialLatency = arrayOfNulls<IpQualityLatency>(2)
        val total = 4 + 2 * LATENCY_SAMPLES

        fun assembleReport(results: List<ProbeResult>, latency: List<IpQualityLatency>): IpQualityReport {
            val ipv4 = results.firstOrNull { it.label == "IPv4" }?.value as? String
            val ipv6 = results.firstOrNull { it.label == "IPv6" }?.value as? String
            val ipWhoMetadata = results.firstOrNull { it.label == "出口信息" }?.value as? IpQualityMetadata
            val traceMetadata = results.firstOrNull { it.label == "边缘出口" }?.value as? IpQualityMetadata
            val metadata = mergeMetadata(ipWhoMetadata, traceMetadata)
            val regionDivergence = hasCrossFamilyRegionMismatch(ipWhoMetadata, traceMetadata)
            val checks = buildChecks(
                results = results,
                latency = latency,
                ipv4 = ipv4,
                ipv6 = ipv6,
                metadata = metadata,
                addresses = listOfNotNull(ipv4, ipv6, ipWhoMetadata?.ip, traceMetadata?.ip),
                ipv6Mode = ipv6Mode,
                crossFamilyRegionMismatch = regionDivergence,
            )
            val completed = results.count { it.completed } + latency.sumOf { it.successfulSamples }
            return IpQualityReport(
                generatedAtEpochMillis = now,
                ipv4 = ipv4,
                ipv6 = ipv6,
                metadata = metadata,
                latency = latency,
                checks = checks,
                completedProbes = completed,
                totalProbes = total,
                elapsedMillis = ((System.nanoTime() - startedAt) / 1_000_000L).coerceAtLeast(0L),
                crossFamilyRegionMismatch = regionDivergence,
            )
        }

        suspend fun publishProgress() {
            val callback = onProgress ?: return
            val snapshot = progressMutex.withLock {
                assembleReport(partialResults.filterNotNull(), partialLatency.filterNotNull())
            }
            currentCoroutineContext().ensureActive()
            callback(snapshot)
        }

        // Independent probes must not queue six full timeout windows. On a blocked or broken
        // path the old serial implementation looked frozen for up to 24 seconds.
        val resultJobs = listOf(
            async(Dispatchers.IO) {
                probe("IPv4", IPV4_ENDPOINT) { body -> IpQualityParsers.ipFromJson(body, IpFamily.IPV4) }.also {
                    progressMutex.withLock { partialResults[0] = it }
                    publishProgress()
                }
            },
            // Keep this in IPv4-only mode: the endpoint may still observe an IPv6 exit.
            // A proxy can use IPv6 upstream of an IPv4-only client; neither result proves a leak.
            async(Dispatchers.IO) {
                probe("IPv6", IPV6_ENDPOINT) { body -> IpQualityParsers.ipFromJson(body, IpFamily.IPV6) }.also {
                    progressMutex.withLock { partialResults[1] = it }
                    publishProgress()
                }
            },
            async(Dispatchers.IO) {
                probe("出口信息", IPWHO_ENDPOINT) { body ->
                    IpQualityParsers.metadataFromIpWho(body)
                }.also {
                    progressMutex.withLock { partialResults[2] = it }
                    publishProgress()
                }
            },
            async(Dispatchers.IO) {
                probe("边缘出口", CLOUDFLARE_TRACE_ENDPOINT) { body ->
                    IpQualityParsers.metadataFromCloudflareTrace(body)
                }.also {
                    progressMutex.withLock { partialResults[3] = it }
                    publishProgress()
                }
            },
        )
        val latencyJobs = listOf(
            async(Dispatchers.IO) {
                probeLatencySeries("Cloudflare 204", CLOUDFLARE_204_ENDPOINT).also {
                    progressMutex.withLock { partialLatency[0] = it }
                    publishProgress()
                }
            },
            async(Dispatchers.IO) {
                probeLatencySeries("Google 204", GOOGLE_204_ENDPOINT).also {
                    progressMutex.withLock { partialLatency[1] = it }
                    publishProgress()
                }
            },
        )
        val results = resultJobs.awaitAll()
        val latency = latencyJobs.awaitAll()
        assembleReport(results, latency)
    }

    private suspend fun probe(
        label: String,
        endpoint: String,
        parser: (String) -> Any?,
    ): ProbeResult = try {
        val response = transport.get(endpoint, timeoutMillis)
        require(response.statusCode in 200..299) { "HTTP ${response.statusCode}" }
        val value = parser(response.body)
            ?: throw IllegalArgumentException("响应内容不完整")
        ProbeResult(label, value, completed = true, error = null)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        ProbeResult(label, value = null, completed = false, error = error.safeMessage(), skipped = error is DiagnosticBusyException)
    }

    private suspend fun probeLatencySeries(provider: String, endpoint: String): IpQualityLatency {
        val samples = buildList {
            repeat(LATENCY_SAMPLES) {
                currentCoroutineContext().ensureActive()
                add(probeLatency(provider, endpoint))
            }
        }
        val delays = samples.mapNotNull { it.latencyMs }.sorted()
        // Jitter here means the mean absolute difference of consecutive successful requests.
        // Never bridge a failed attempt. With three samples the nearest-rank P95 is the maximum.
        val steps = samples.zipWithNext { a, b ->
            if (a.latencyMs != null && b.latencyMs != null) kotlin.math.abs(a.latencyMs - b.latencyMs) else null
        }.filterNotNull()
        return samples.last().copy(
            latencyMs = delays.midpoint(),
            p95Ms = delays.lastOrNull()?.takeIf { delays.size >= 2 },
            jitterMs = steps.roundedMean(),
            state = when {
                delays.size == samples.size -> IpQualityState.VERIFIED
                samples.all { it.state == IpQualityState.NOT_TESTED } -> IpQualityState.NOT_TESTED
                else -> IpQualityState.ATTENTION
            },
            detail = if (delays.isNotEmpty()) "HTTPS 端点可达" else samples.last().detail,
            attemptedSamples = samples.sumOf { it.attemptedSamples },
            successfulSamples = delays.size,
        )
    }

    private suspend fun probeLatency(provider: String, endpoint: String): IpQualityLatency = try {
        // Two concurrent series, each bounded to three short probes; no background polling.
        val response = transport.get(endpoint, minOf(timeoutMillis, 1500))
        require(response.statusCode == 204 && response.body.isEmpty()) { "HTTP 204 expected" }
        require(response.elapsedMillis in 0L..Int.MAX_VALUE.toLong())
        val latency = response.elapsedMillis.toInt()
        IpQualityLatency(provider, latency, IpQualityState.VERIFIED, "HTTPS 端点可达")
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (error: Exception) {
        currentCoroutineContext().ensureActive()
        if (error is DiagnosticBusyException) {
            IpQualityLatency(provider, null, IpQualityState.NOT_TESTED, error.safeMessage(), attemptedSamples = 0)
        } else {
            IpQualityLatency(provider, null, IpQualityState.ATTENTION, "端点不可达：${error.safeMessage()}")
        }
    }

    private fun buildChecks(
        results: List<ProbeResult>,
        latency: List<IpQualityLatency>,
        ipv4: String?,
        ipv6: String?,
        metadata: IpQualityMetadata?,
        addresses: List<String>,
        ipv6Mode: Ipv6Mode,
        crossFamilyRegionMismatch: Boolean,
    ): List<IpQualityCheck> = buildList {
        val ipv4Probe = results.firstOrNull { it.label == "IPv4" }
        val ipv6Probe = results.firstOrNull { it.label == "IPv6" }
        add(
            IpQualityCheck(
                id = "ipv4",
                title = "IPv4 出口",
                state = when {
                    ipv4 != null && ipv6Mode == Ipv6Mode.IPV6_ONLY -> IpQualityState.ATTENTION
                    ipv4 != null -> IpQualityState.VERIFIED
                    ipv4Probe?.skipped == true -> IpQualityState.NOT_TESTED
                    ipv6Mode == Ipv6Mode.IPV6_ONLY && ipv4Probe?.completed == false -> IpQualityState.UNKNOWN
                    else -> IpQualityState.ATTENTION
                },
                detail = ipv4 ?: "未取得 IPv4 公网地址 · ${ipv4Probe?.error ?: "未完成"}",
            ),
        )
        add(
            IpQualityCheck(
                id = "ipv6",
                title = "IPv6 出口",
                state = when {
                    ipv6 != null && ipv6Mode == Ipv6Mode.IPV4_ONLY -> IpQualityState.ATTENTION
                    ipv6 != null -> IpQualityState.VERIFIED
                    ipv6Probe?.skipped == true -> IpQualityState.NOT_TESTED
                    ipv6Probe?.completed == false -> IpQualityState.UNKNOWN
                    else -> IpQualityState.NOT_TESTED
                },
                detail = when {
                    ipv6 != null && ipv6Mode == Ipv6Mode.IPV4_ONLY -> "检测到 $ipv6；与“仅 IPv4”设置不一致"
                    ipv6 != null -> ipv6
                    else -> "未取得 IPv6 公网地址；这不能单独证明没有 IPv6 泄漏"
                },
            ),
        )
        // Keep the independent trace even if richer metadata from ipwho.is was available.
        val families = addresses.groupBy { IpAddressValidator.family(it) }.values
        val mismatch = families.any { it.distinct().size > 1 }
        val comparable = families.any { it.size > 1 }
        add(
            IpQualityCheck(
                id = "consistency",
                title = "出口一致性",
                state = when {
                    mismatch || crossFamilyRegionMismatch -> IpQualityState.ATTENTION
                    comparable -> IpQualityState.VERIFIED
                    else -> IpQualityState.UNKNOWN
                },
                detail = when {
                    mismatch || crossFamilyRegionMismatch -> "不同探测端点返回了多个出口地址；可能存在代理链或网络切换"
                    comparable -> "公开探测端点返回的出口地址没有明显冲突"
                    else -> "出口信息服务没有返回可比对的地址"
                },
            ),
        )
        val suspicious = listOf(metadata?.proxy, metadata?.vpn, metadata?.tor, metadata?.hosting)
            .any { it == true }
        add(
            IpQualityCheck(
                id = "proxy",
                title = "代理 / 数据中心标签",
                state = when {
                    suspicious -> IpQualityState.ATTENTION
                    metadata == null || listOf(metadata.proxy, metadata.vpn, metadata.tor, metadata.hosting).any { it == null } -> IpQualityState.UNKNOWN
                    else -> IpQualityState.VERIFIED
                },
                detail = when {
                    suspicious -> "第三方信息服务标记为 ${metadata?.securityLabels().orEmpty()}；这不是恶意判定"
                    metadata == null || listOf(metadata.proxy, metadata.vpn, metadata.tor, metadata.hosting).any { it == null } -> "未取得完整的第三方安全标签"
                    else -> "未发现该服务标记的代理、VPN、Tor 或托管出口"
                },
            ),
        )
        add(
            IpQualityCheck(
                id = "latency",
                title = "HTTPS 可达性",
                state = when {
                    latency.isEmpty() -> IpQualityState.UNKNOWN
                    latency.all { it.attemptedSamples == 0 } -> IpQualityState.NOT_TESTED
                    latency.all { it.state == IpQualityState.VERIFIED } -> IpQualityState.VERIFIED
                    latency.any { it.latencyMs != null } -> IpQualityState.ATTENTION
                    else -> IpQualityState.ATTENTION
                },
                detail = "${latency.sumOf { it.successfulSamples }}/${latency.sumOf { it.attemptedSamples }} HTTPS 204",
            ),
        )
        add(
            IpQualityCheck(
                id = "dns",
                title = "DNS 泄漏",
                state = IpQualityState.NOT_TESTED,
                detail = "应用内 HTTPS 探测无法证明浏览器或系统 DNS 是否泄漏，请用外部 DNS 测试页复核",
            ),
        )
        add(
            IpQualityCheck(
                id = "webrtc",
                title = "WebRTC 地址",
                state = IpQualityState.NOT_TESTED,
                detail = "WebRTC 需要浏览器 JS 和 UDP 候选测试；本报告不把 HTTP 结果冒充 WebRTC 结论",
            ),
        )
    }

    private fun hasCrossFamilyRegionMismatch(
        primary: IpQualityMetadata?,
        trace: IpQualityMetadata?,
    ): Boolean {
        val primaryIp = primary?.ip ?: return false
        val traceIp = trace?.ip ?: return false
        if (IpAddressValidator.family(primaryIp) == IpAddressValidator.family(traceIp)) return false
        val primaryCode = primary.countryCode ?: return false
        val traceCode = trace.countryCode ?: return false
        return primaryCode != traceCode
    }

    private fun mergeMetadata(
        primary: IpQualityMetadata?,
        trace: IpQualityMetadata?,
    ): IpQualityMetadata? {
        if (primary == null) return trace
        if (trace == null || primary.ip != trace.ip) return primary
        return primary.copy(
            ip = primary.ip ?: trace.ip,
            country = primary.country ?: trace.country,
            region = primary.region ?: trace.region,
            city = primary.city ?: trace.city,
            vpn = if (primary.vpn == true || trace.vpn == true) true else primary.vpn,
            edgeLocation = trace.edgeLocation ?: primary.edgeLocation,
            countryCode = primary.countryCode ?: trace.countryCode,
        )
    }

    private data class ProbeResult(
        val label: String,
        val value: Any?,
        val completed: Boolean,
        val error: String?,
        val skipped: Boolean = false,
    )

    private companion object {
        const val DEFAULT_TIMEOUT_MILLIS = 4_000
        const val LATENCY_SAMPLES = 3
        const val IPV4_ENDPOINT = "https://api4.ipify.org?format=json"
        const val IPV6_ENDPOINT = "https://api6.ipify.org?format=json"
        const val IPWHO_ENDPOINT = "https://ipwho.is/"
        const val CLOUDFLARE_TRACE_ENDPOINT = "https://www.cloudflare.com/cdn-cgi/trace"
        const val CLOUDFLARE_204_ENDPOINT = "https://cp.cloudflare.com/generate_204"
        const val GOOGLE_204_ENDPOINT = "https://www.gstatic.com/generate_204"
    }
}

internal class UrlConnectionIpQualityTransport(
    private val open: (java.net.URL) -> java.net.URLConnection = java.net.URL::openConnection,
    private val nanoTime: () -> Long = System::nanoTime,
) : IpQualityHttpTransport {
    override suspend fun get(url: String, timeoutMillis: Int): IpQualityHttpResponse {
        val uri = URI(url)
        require(uri.scheme.equals("https", ignoreCase = true)) { "探测端点必须使用 HTTPS" }
        return diagnosticRequest(timeoutMillis, pool = DiagnosticPool.IP_QUALITY, open = {
            (open(uri.toURL()) as? HttpURLConnection) ?: error("无法创建 HTTPS 连接")
        }) {
            val started = nanoTime()
            val deadlineNanos = started + timeoutMillis.toLong() * 1_000_000L
            instanceFollowRedirects = false
            connectTimeout = timeoutMillis
            readTimeout = timeoutMillis
            requestMethod = "GET"
            useCaches = false
            setRequestProperty("Cookie", "")
            setRequestProperty("Accept", "application/json, text/plain, */*")
            setRequestProperty("Cache-Control", "no-cache")
            setRequestProperty("User-Agent", "Weave-IP-Quality/0.3")
            val status = responseCode
            val body = if (status in 200..299 && status != 204) {
                inputStream.use { readBounded(it, deadlineNanos) }.toString(Charsets.UTF_8)
            } else ""
            IpQualityHttpResponse(
                statusCode = status,
                body = body,
                elapsedMillis = ((nanoTime() - started) / 1_000_000L).coerceAtLeast(0L),
            )
        }
    }

    private companion object {
        const val MAX_BODY_BYTES = 128 * 1024
    }

    private fun readBounded(input: java.io.InputStream, deadlineNanos: Long): ByteArray {
        val output = java.io.ByteArrayOutputStream(8 * 1024)
        val buffer = ByteArray(8 * 1024)
        var total = 0
        while (true) {
            if (nanoTime() >= deadlineNanos) throw SocketTimeoutException("probe overall deadline exceeded")
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= MAX_BODY_BYTES) { "探测响应过大" }
            output.write(buffer, 0, count)
            if (nanoTime() >= deadlineNanos) throw SocketTimeoutException("probe overall deadline exceeded")
        }
        return output.toByteArray()
    }
}

object IpQualityParsers {
    private fun objectOrNull(raw: String): Map<String, Any?>? = try {
        BoundedJsonReader.parseObject(raw)
    } catch (_: IllegalArgumentException) {
        null
    }

    private fun Map<*, *>?.text(key: String): String? =
        (this?.get(key) as? String)?.displayValue()

    private fun String.displayValue(): String? = trim().takeIf { value ->
        value.length in 1..160 && value.none {
            it.isISOControl() || when (it.category) {
                CharCategory.FORMAT, CharCategory.LINE_SEPARATOR, CharCategory.PARAGRAPH_SEPARATOR -> true
                else -> false
            }
        }
    }

    fun ipFromJson(raw: String, expectedFamily: IpFamily? = null): String? =
        objectOrNull(raw).text("ip")?.let(IpAddressValidator::publicIpOrNull)
            ?.takeIf { expectedFamily == null || (':' in it) == (expectedFamily == IpFamily.IPV6) }

    fun metadataFromIpWho(raw: String): IpQualityMetadata? {
        val root = objectOrNull(raw) ?: return null
        if ("success" in root && root["success"] != true) return null
        val ip = root.text("ip")?.let(IpAddressValidator::publicIpOrNull) ?: return null
        val connection = root["connection"] as? Map<*, *>
        val security = root["security"] as? Map<*, *>
        return IpQualityMetadata(
            ip = ip,
            country = root.text("country"),
            region = root.text("region"),
            city = root.text("city"),
            asn = connection.text("asn") ?: (connection?.get("asn") as? Long)?.toString(),
            organization = connection.text("org"),
            isp = connection.text("isp"),
            proxy = security?.get("proxy") as? Boolean,
            vpn = security?.get("vpn") as? Boolean,
            tor = security?.get("tor") as? Boolean,
            hosting = security?.get("hosting") as? Boolean,
            anonymous = security?.get("anonymous") as? Boolean,
            countryCode = root.text("country_code")?.uppercase(java.util.Locale.ROOT)
                ?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } },
        )
    }

    fun metadataFromCloudflareTrace(raw: String): IpQualityMetadata? {
        val ip = raw.lineValue("ip")?.let(IpAddressValidator::publicIpOrNull)
        if (ip == null) return null
        val loc = raw.lineValue("loc")?.takeIf { it.length == 2 && it.all { c -> c in 'A'..'Z' } }
        return IpQualityMetadata(
            ip = ip,
            country = loc,
            region = null,
            city = null,
            asn = null,
            organization = null,
            isp = null,
            proxy = null,
            // Cloudflare can positively identify its WARP product, not rule out another VPN.
            vpn = true.takeIf { raw.lineValue("warp") in setOf("on", "plus") },
            tor = null,
            hosting = null,
            anonymous = null,
            edgeLocation = raw.lineValue("colo")?.takeIf { it.length == 3 && it.all { c -> c in 'A'..'Z' } },
            countryCode = loc,
        )
    }

    private fun String.lineValue(key: String): String? = lineSequence()
        .firstOrNull { it.startsWith("$key=") }
        ?.substringAfter('=')
        ?.trim()
        ?.takeIf(String::isNotBlank)
}

object IpAddressValidator {
    fun publicIpOrNull(raw: String): String? {
        val value = raw.trim().removeSurrounding("[", "]")
        if (value.isBlank() || value.any { it.isWhitespace() || it == '/' || it == '%' }) return null
        val address = runCatching {
            when {
                value.matches(IPV4) -> {
                    val octets = value.split('.').map {
                        require(it == "0" || !it.startsWith('0'))
                        it.toInt().also { octet -> require(octet in 0..255) }.toByte()
                    }
                    InetAddress.getByAddress(octets.toByteArray())
                }
                ':' in value -> LocalRouteRuleValidator.parseIpv6Address(value)?.let(InetAddress::getByAddress)
                    ?: return null
                else -> return null
            }
        }.getOrNull() ?: return null
        val bytes = address.address
        if (bytes.size != 4 && bytes.size != 16) return null
        if (
            address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress ||
            isDocumentationOrSpecial(bytes)
        ) return null
        return address.hostAddress?.substringBefore('%')?.lowercase()
    }

    fun family(raw: String): IpFamily? = publicIpOrNull(raw)?.let {
        if (it.contains(':')) IpFamily.IPV6 else IpFamily.IPV4
    }

    private fun isDocumentationOrSpecial(bytes: ByteArray): Boolean {
        if (bytes.size == 4) {
            val a = bytes[0].toInt() and 0xff
            val b = bytes[1].toInt() and 0xff
            return a == 0 || (a == 100 && b in 64..127) || // this network / CGNAT
                (a == 192 && b == 0 && (bytes[2].toInt() and 0xff) == 0) ||
                (a == 192 && b == 0 && (bytes[2].toInt() and 0xff) == 2) ||
                (a == 198 && b in 18..19) ||
                (a == 198 && b == 51 && (bytes[2].toInt() and 0xff) == 100) ||
                (a == 203 && b == 0 && (bytes[2].toInt() and 0xff) == 113) ||
                a >= 224
        }
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        return (first and 0xfe) == 0xfc || // IPv6 ULA
            (first == 0x20 && second == 0x01 && (bytes[2].toInt() and 0xff) == 0x0d && (bytes[3].toInt() and 0xff) == 0xb8)
    }

    private val IPV4 = Regex("(?:[0-9]{1,3}\\.){3}[0-9]{1,3}")
}

enum class IpFamily {
    IPV4,
    IPV6,
}

private fun IpQualityMetadata.securityLabels(): String = buildList {
    if (proxy == true) add("代理")
    if (vpn == true) add("VPN")
    if (tor == true) add("Tor")
    if (hosting == true) add("托管")
}.joinToString("、")

private fun List<Int>.midpoint(): Int? =
    if (isEmpty()) null else ((this[(size - 1) / 2].toLong() + this[size / 2] + 1) / 2).toInt()

private fun List<Int>.roundedMean(): Int? =
    if (isEmpty()) null else ((sumOf { it.toLong() } + size / 2) / size).toInt()

// Never render a transport exception message: it can contain a URL, credentials or a hostname.
private fun Throwable.safeMessage(): String = when (this) {
    is DiagnosticBusyException -> "诊断尚在收尾，请稍后重试"
    is java.net.SocketTimeoutException -> "超时"
    is java.net.UnknownHostException -> "域名解析失败"
    is javax.net.ssl.SSLException -> "TLS 握手失败"
    else -> "请求失败"
}
