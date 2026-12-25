package io.weave.client.core.diagnostics

import java.time.Clock
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.ResolverStyle
import java.util.Locale

private val clockFormat = DateTimeFormatter.ofPattern("HH:mm:ss", Locale.ROOT).withResolverStyle(ResolverStyle.STRICT)

internal fun coreLogTime(text: String): LocalTime? {
    if (text.length != 8) return null
    return try {
        LocalTime.parse(text, clockFormat)
    } catch (_: DateTimeParseException) {
        null
    }
}

// The core sends a time of day without a date or offset. Stamp the live row before buffering it.
internal fun coreLogReceiptTime(text: String, clock: Clock): LocalTime? =
    if (coreLogTime(text) == null) null else LocalTime.now(clock).withNano(0)

// Canonical names from mihomo's RuleType.String(). Never render the candidate or its payload.
private val ruleTypes = listOf(
    "Domain", "DomainSuffix", "DomainKeyword", "DomainRegex", "DomainWildcard", "GeoSite",
    "GeoIP", "SrcGeoIP", "IPASN", "SrcIPASN", "IPCIDR", "SrcIPCIDR", "IPSuffix", "SrcIPSuffix",
    "SrcPort", "DstPort", "InPort", "InUser", "InName", "InType", "ProcessName", "ProcessPath",
    "ProcessNameRegex", "ProcessPathRegex", "ProcessNameWildcard", "ProcessPathWildcard", "RematchName",
    "Match", "RuleSet", "Network", "DSCP", "Uid", "SubRules", "AND", "OR", "NOT",
).associateBy { it }

private val endpoint = Regex("""(?:\[[0-9a-fA-F:.]+]|[a-zA-Z0-9_.-]+):([0-9]{1,5})""")

private val sourceDetail = Regex("""(?:^| )(?:mihomo|(?:\[[0-9a-fA-F:.]+]|[0-9.]+):[0-9]{1,5}(?:\([^()]*\))?)$""")
private val chainTerminal = Regex("""chain:[^:]+:weave:[0-9a-fA-F]{8}:.+""")

private fun exitCategory(chain: String): String? {
    // Chain.String() prints the selector followed by the terminal in brackets.
    val terminal = when {
        chain.startsWith("weave:") || chain.startsWith("chain:") -> chain
        chain.endsWith(']') && '[' in chain -> chain.substringAfter('[').dropLast(1)
        else -> chain
    }
    return when (evidenceRoute(terminal)) {
        EvidenceRoute.DIRECT -> "direct"
        EvidenceRoute.REJECT -> "reject"
        EvidenceRoute.PROXY -> "proxy"
        EvidenceRoute.UNKNOWN -> if (chainTerminal.matches(terminal)) "proxy" else null
    }
}

private fun errorCategory(text: String): String? = when {
    text.contains("timeout", true) -> "timeout"
    text.contains("connection refused", true) -> "refused"
    text.contains("no route to host", true) -> "unreachable"
    text.contains("connection reset", true) -> "reset"
    text.contains("certificate", true) -> "certificate"
    text.contains("handshake", true) -> "handshake"
    text.contains("DNS", true) -> "dns"
    else -> null
}

private data class LogFields(
    val protocol: String? = null,
    val port: Int? = null,
    val rule: String? = null,
    val route: String? = null,
    val error: String? = null,
)

// logMetadata and logMetadataErr have different layouts. Only the socket immediately
// following the sole arrow can supply the port. Never scan an error, rule or node for one.
private fun logFields(message: String): LogFields {
    val protocol = when {
        message.startsWith("[TCP] ") -> "tcp"
        message.startsWith("[UDP] ") -> "udp"
        else -> return LogFields(error = errorCategory(message))
    }
    val arrow = message.indexOf(" --> ")
    if (arrow <= 6 || arrow != message.lastIndexOf(" --> ") || message.any(Char::isISOControl)) {
        return LogFields(protocol, error = if (arrow < 0) errorCategory(message) else null)
    }
    val source = message.substring(6, arrow)
    val client = sourceDetail.find(source) ?: return LogFields(protocol)
    val right = message.substring(arrow + 5)
    val port = endpoint.matchEntire(right.substringBefore(' '))?.groupValues?.get(1)
        ?.toIntOrNull()?.takeIf { it in 1..65535 }
    val tail = right.substringAfter(' ', "")
    if (source.startsWith("dial ") && tail.startsWith("error: ")) {
        val dial = source.substring(0, client.range.first).removePrefix("dial ")
        val match = dial.substringAfter(" (match ", "")
        val rule = if (match.endsWith(')')) ruleTypes[match.substringBefore('/', "")] else null
        val route = exitCategory(dial.substringBefore(" (match "))
        return LogFields(protocol, port, rule, route, errorCategory(tail.removePrefix("error: ")))
    }
    if (client.range.first != 0) return LogFields(protocol)
    val match = tail.substringBefore(" using ", "")
    val rule = if (match.startsWith("match ") && ('(' !in match || match.endsWith(')'))) {
        ruleTypes[match.removePrefix("match ").substringBefore('(')]
    } else null
    val route = when {
        tail.startsWith("using ") -> exitCategory(tail.removePrefix("using "))
        match.startsWith("match ") || match == "doesn't match any rule" -> exitCategory(tail.substringAfter(" using "))
        else -> null
    }
    return LogFields(protocol, port, rule, route)
}

/** Reconstruct from typed fields only. No arbitrary substring of a log message is exportable. */
internal fun diagnosticLog(lines: List<CoreLogLine>): String = buildString {
    for (line in lines) {
        val level = CoreApi.LEVELS.firstOrNull { it == line.level } ?: "unknown"
        val fields = logFields(line.message)
        line.time?.let { append(clockFormat.format(it)).append(' ') }
        append("[$level]")
        fields.protocol?.let { append(" $it") }
        fields.port?.let { append(" port=$it") }
        fields.rule?.let { append(" rule=$it") }
        fields.route?.let { append(" route=$it") }
        fields.error?.let { append(" $it") }
        if (level == "unknown" && fields.protocol == null && fields.error == null) append(" other")
        appendLine()
    }
}
