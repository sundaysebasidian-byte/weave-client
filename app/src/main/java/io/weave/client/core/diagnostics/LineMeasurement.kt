package io.weave.client.core.diagnostics

import androidx.compose.runtime.Immutable
import java.net.URI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import org.json.JSONArray
import org.json.JSONObject

/** The exit a measurement goes through. */
@Immutable
internal data class MeasureLine(val kind: Kind, val subscriptionId: String = "", val node: String = "") {
    enum class Kind { RULES, DIRECT, NODE }

    companion object {
        val RULES = MeasureLine(Kind.RULES)
        val DIRECT = MeasureLine(Kind.DIRECT)
    }
}

/** The core answered, but the measurement itself could not be made. */
internal class MeasureFailure(val reason: FailureReason) : Exception()

/** Only addresses the user can see and replace. Nothing here is contacted before a tap. */
internal object MeasureEndpoints {
    const val LATENCY_HOST = "www.gstatic.com"
    const val SPEED_HOST = "speed.cloudflare.com"
    const val DOWNLOAD = "https://$SPEED_HOST/__down?bytes=25000000"
    const val UPLOAD = "https://$SPEED_HOST/__up"
    const val QUIC = "www.cloudflare.com:443"
    val STUN = listOf("stun.cloudflare.com:3478", "stun.l.google.com:19302")

    /** The same shapes the core accepts, checked early so the button can stay disabled. */
    fun speedUrl(input: String): String? {
        val text = input.trim()
        if (text.length !in 1..1024) return null
        return try {
            val uri = URI(text)
            text.takeIf {
                (uri.scheme.equals("https", true) || uri.scheme.equals("http", true)) && !uri.host.isNullOrBlank() &&
                    uri.rawUserInfo == null && uri.rawFragment == null &&
                    (uri.port == -1 || uri.port in 1..65535) && uri.rawAuthority?.endsWith(':') == false
            }
        } catch (_: java.net.URISyntaxException) {
            null
        }
    }

    fun stunServer(input: String): String? {
        val text = input.trim().removePrefix("stun:")
        // This control accepts a host and optional port, not a pasted web URL.
        // DiagnosisTarget strips URL decorations; do not let them change the chosen STUN endpoint.
        if (text.any { it == '/' || it == '@' || it == '?' || it == '#' }) return null
        val target = DiagnosisTarget.parse(text) ?: return null
        val explicit = if (text.startsWith('[')) text.substringAfter(']').startsWith(':') else text.count { it == ':' } == 1
        return ConnectionEndpoint.withPort(target.host, (if (explicit) target.port else 3478).toString())
    }
}

@Immutable
internal data class LatencySample(val setupMs: Long, val rttMs: Long, val reason: FailureReason?)

@Immutable
internal data class LatencyReport(val chain: List<String>, val samples: List<LatencySample>) {
    val succeeded: Int
    val failurePercent: Int get() = if (samples.isEmpty()) 100 else ((samples.size - succeeded) * 100.0 / samples.size).roundToInt()
    val medianMs: Long?
    /** Mean change between neighbouring answers. One answer has no jitter. */
    val jitterMs: Long?
    /** The most frequent reason stands for the line; a tie keeps first occurrence. */
    val reason: FailureReason?

    init {
        val times = LongArray(samples.size)
        var count = 0
        var changes = 0.0
        var failures: MutableMap<FailureReason, Int>? = null
        for (sample in samples) {
            val failure = sample.reason
            if (failure != null) {
                val tally = failures ?: LinkedHashMap<FailureReason, Int>().also { failures = it }
                tally[failure] = (tally[failure] ?: 0) + 1
                continue
            }
            val time = sample.rttMs.coerceAtLeast(0)
            if (count != 0) changes += abs(time - times[count - 1]).toDouble()
            times[count++] = time
        }
        succeeded = count
        jitterMs = if (count < 2) null else (changes / (count - 1)).roundToLong()
        java.util.Arrays.sort(times, 0, count)
        medianMs = if (count == 0) null else times[(count - 1) / 2].let { low ->
            low + (times[count / 2] - low) / 2
        }
        reason = failures?.entries?.maxByOrNull { it.value }?.key
    }

    companion object {
        /** Reliability first: a fast line that drops requests is not the better one. */
        val BEST_FIRST: Comparator<LatencyReport> =
            compareBy<LatencyReport> { it.medianMs == null }.thenComparator { a, b ->
                // Compare the observed fractions, not their rounded display percentages.
                val at = a.samples.size.coerceAtLeast(1).toLong()
                val bt = b.samples.size.coerceAtLeast(1).toLong()
                val af = at - a.succeeded
                val bf = bt - b.succeeded
                (af * bt).compareTo(bf * at)
            }.thenBy { it.medianMs }

        fun parse(json: JSONObject) = LatencyReport(
            json.optJSONArray("chains").summary(),
            json.optJSONArray("samples").rows(20) {
                LatencySample(it.optLong("setupMs"), it.optLong("rttMs"), FailureReason.of(it.text("reason")))
            },
        )
    }
}

@Immutable
internal data class SpeedReport(val chain: List<String>, val mbps: Double, val bytes: Long, val elapsedMs: Long) {
    companion object {
        fun parse(json: JSONObject) = SpeedReport(json.optJSONArray("chains").summary(),
            json.getDouble("mbps").also { require(it.isFinite() && it >= 0) }, json.getLong("bytes"), json.getLong("elapsedMs"))
    }
}

@Immutable
internal data class UdpReport(
    val chain: List<String>, val supported: Boolean, val udp: DiagnosisStep, val quic: DiagnosisStep,
    val address: String, val nat: Nat,
) {
    /** CONE means a fixed mapping whose filtering could not be tested. */
    enum class Nat { NONE, FULL, ADDRESS, PORT, CONE, SYMMETRIC, UNKNOWN }

    companion object {
        fun parse(json: JSONObject) = UdpReport(
            chain = json.optJSONArray("chains").summary(),
            supported = json.optBoolean("supported"),
            udp = DiagnosisStep.parse(json.optJSONObject("udp")),
            quic = DiagnosisStep.parse(json.optJSONObject("quic")),
            address = json.text("address").take(64),
            nat = nat(json.optBoolean("noNat"), json.text("mapping"), json.text("filtering")),
        )

        fun nat(none: Boolean, mapping: String, filtering: String): Nat = when {
            none -> Nat.NONE
            mapping == "changed" -> Nat.SYMMETRIC
            mapping != "same" -> Nat.UNKNOWN
            filtering == "open" -> Nat.FULL
            filtering == "address" -> Nat.ADDRESS
            filtering == "port" -> Nat.PORT
            else -> Nat.CONE
        }
    }
}

@Immutable
internal data class CertificateInfo(
    val subject: String, val issuer: String, val notBefore: Long, val notAfter: Long, val names: List<String>,
    val nameCount: Int, val key: String, val signature: String, val sha256: String,
)

@Immutable
internal data class TlsReport(
    val chain: List<String>, val version: String, val cipher: String, val alpn: String, val elapsedMs: Long,
    val problems: List<Problem>, val root: String, val certificates: List<CertificateInfo>,
) {
    enum class Problem(val code: String) { EXPIRED("expired"), EARLY("early"), NAME("name"), ISSUER("issuer"), OTHER("other") }

    companion object {
        fun parse(json: JSONObject) = TlsReport(
            chain = json.optJSONArray("chains").summary(),
            version = json.text("version").take(16), cipher = json.text("cipher").take(80), alpn = json.text("alpn").take(16),
            elapsedMs = json.optLong("elapsedMs"),
            problems = json.optJSONArray("problems").summary().map { code -> Problem.entries.find { it.code == code } ?: Problem.OTHER },
            root = json.text("root").take(160),
            certificates = json.optJSONArray("certificates").rows(8) {
                CertificateInfo(it.text("subject"), it.text("issuer"), it.optLong("notBefore"), it.optLong("notAfter"),
                    it.optJSONArray("names").summary(), it.optInt("nameCount"), it.text("key"), it.text("signature"), it.text("sha256").take(64))
            },
        )
    }
}

@Immutable
internal data class TraceHop(val ttl: Int, val address: String, val timesMs: List<Double>, val sent: Int) {
    val bestMs: Double? get() = timesMs.minOrNull()
    val lost: Int get() = (sent - timesMs.size).coerceAtLeast(0)
}

@Immutable
internal data class TraceReport(val address: String, val reached: Boolean, val hops: List<TraceHop>) {
    companion object {
        fun parse(json: JSONObject) = TraceReport(json.text("address"), json.optBoolean("reached"),
            json.optJSONArray("hops").rows(30) { hop ->
                val times = hop.optJSONArray("times") ?: JSONArray()
                TraceHop(hop.optInt("ttl"), hop.text("address"), (0 until minOf(times.length(), 3)).map(times::getDouble), hop.optInt("sent"))
            })
    }
}

@Immutable
internal data class MtuReport(val address: String, val linkMtu: Int, val pathMtu: Int?, val atLinkLimit: Boolean) {
    companion object {
        fun parse(json: JSONObject) = MtuReport(json.text("address"), json.optInt("link"),
            json.optInt("path").takeIf { it > 0 }, json.optBoolean("atLeast"))
    }
}
