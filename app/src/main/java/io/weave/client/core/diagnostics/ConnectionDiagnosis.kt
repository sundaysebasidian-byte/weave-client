package io.weave.client.core.diagnostics

import androidx.compose.runtime.Immutable
import io.weave.client.routing.LocalRouteRuleValidator
import org.json.JSONObject

@Immutable
internal data class DiagnosisStep(val state: State, val elapsedMs: Long = 0, val reason: FailureReason? = null) {
    enum class State { OK, FAILED, SKIPPED }

    val failed: Boolean get() = state == State.FAILED

    companion object {
        val SKIPPED = DiagnosisStep(State.SKIPPED)

        fun parse(json: JSONObject?): DiagnosisStep = when (json?.text("state")) {
            "ok" -> DiagnosisStep(State.OK, json.optLong("elapsedMs").coerceAtLeast(0))
            "failed" -> DiagnosisStep(State.FAILED, json.optLong("elapsedMs").coerceAtLeast(0),
                FailureReason.of(json.text("reason")) ?: FailureReason.OTHER)
            else -> SKIPPED
        }
    }
}

/** One destination walked through the running configuration, exactly as a real connection would go. */
@Immutable
internal data class ConnectionDiagnosis(
    /** Android's own verdict on the physical network. It can be wrong where its probe is blocked. */
    val localValidated: Boolean,
    val dns: DiagnosisStep,
    val rule: String,
    val chain: List<String>,
    val exit: Exit,
    val node: DiagnosisStep,
    val target: DiagnosisStep,
    val verified: Boolean,
) {
    enum class Exit { DIRECT, PROXY, REJECT }
    enum class Verdict { OK, UNVERIFIED, LOCAL, DNS, RULE, NODE, TARGET }

    val verdict: Verdict
        get() = when {
            exit == Exit.REJECT -> Verdict.RULE
            target.state == DiagnosisStep.State.SKIPPED -> Verdict.UNVERIFIED
            !target.failed -> if (verified) Verdict.OK else Verdict.UNVERIFIED
            // The local network is blamed only when nothing at all got through it.
            !localValidated && (exit == Exit.DIRECT || node.failed) -> Verdict.LOCAL
            exit == Exit.PROXY && node.failed -> Verdict.NODE
            // A proxied destination is resolved at the far end, so local DNS does not explain it.
            exit == Exit.DIRECT && dns.failed -> Verdict.DNS
            else -> Verdict.TARGET
        }

    companion object {
        fun parse(json: JSONObject, localValidated: Boolean) = ConnectionDiagnosis(
            localValidated = localValidated,
            dns = DiagnosisStep.parse(json.optJSONObject("dns")),
            rule = connectionRuleLabel(json.text("rule"), json.text("payload")),
            chain = json.optJSONArray("chains").summary(),
            exit = when (json.text("exit")) {
                "direct" -> Exit.DIRECT
                "reject" -> Exit.REJECT
                "proxy" -> Exit.PROXY
                else -> throw IllegalArgumentException("unknown exit")
            },
            node = DiagnosisStep.parse(json.optJSONObject("node")),
            target = DiagnosisStep.parse(json.optJSONObject("target")),
            verified = json.optBoolean("verified"),
        )
    }
}

@Immutable
internal data class DiagnosisTarget(val host: String, val port: Int) {
    companion object {
        private val NAME = Regex("[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*\\.?")

        /** Accepts a name, an address, host:port or a pasted link. Path and query are dropped here. */
        fun parse(input: String): DiagnosisTarget? {
            var text = input.trim()
            var port = 443
            val scheme = text.indexOf("://")
            if (scheme >= 0) {
                port = when (text.substring(0, scheme).lowercase()) {
                    "http" -> 80
                    "https" -> 443
                    else -> return null
                }
                text = text.substring(scheme + 3)
            }
            text = text.substringBefore('/').substringBefore('?').substringBefore('#').substringAfterLast('@')
            var host = text
            var explicit: String? = null
            if (text.startsWith('[')) {
                val end = text.indexOf(']')
                if (end < 0) return null
                host = text.substring(1, end)
                if (':' !in host) return null
                val rest = text.substring(end + 1)
                if (rest.isNotEmpty()) explicit = if (rest.startsWith(':')) rest.drop(1) else return null
            } else if (text.count { it == ':' } == 1) {
                host = text.substringBefore(':')
                explicit = text.substringAfter(':')
            }
            if (explicit != null) port = explicit.toIntOrNull()?.takeIf { it in 1..65535 } ?: return null
            if (':' in host) {
                if (LocalRouteRuleValidator.parseIpv6Address(host) == null) return null
            } else {
                host = try {
                    java.net.IDN.toASCII(host)
                } catch (_: IllegalArgumentException) {
                    return null
                }.removeSuffix(".").lowercase()
                if (host.length !in 1..253 || !NAME.matches(host)) return null
            }
            return DiagnosisTarget(host, port)
        }
    }
}
