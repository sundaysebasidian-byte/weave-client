package io.weave.client.routing

/** Finite alternatives: a missing or unsupported protocol must not match the combined option. */
internal enum class ServiceNetwork(val token: String, val label: String, val predicate: String) {
    TCP("tcp", "TCP", "(NETWORK,TCP)"),
    UDP("udp", "UDP", "(NETWORK,UDP)"),
    BOTH("tcp+udp", "TCP / UDP", "(OR,((NETWORK,TCP),(NETWORK,UDP)))");

    fun accepts(protocol: String?) = when {
        protocol.equals("tcp", ignoreCase = true) -> this != UDP
        protocol.equals("udp", ignoreCase = true) -> this != TCP
        else -> false
    }
    fun covers(other: ServiceNetwork) = this == BOTH || this == other
}

/** A portable, bounded conjunction; not a user-provided Mihomo expression. */
internal class DomainService private constructor(
    val host: String, val subtree: Boolean, val transport: ServiceNetwork, val first: Int, val last: Int,
) {
    val ports: String get() = if (first == last) "$first" else "$first-$last"
    val value: String get() = (if (subtree) "+." else "") + "$host:$ports/${transport.token}"
    fun rule(action: String) = "AND,((${if (subtree) "DOMAIN-SUFFIX" else "DOMAIN"},$host),${transport.predicate},(DST-PORT,$ports)),$action"
    fun matches(name: String, protocol: String?, port: Int?) =
        (if (subtree) domainSuffixMatches(name, host) else name == host) && transport.accepts(protocol) && port != null && port in first..last

    companion object {
        private val syntax = Regex("""([a-z0-9.-]+):([1-9][0-9]{0,4})(?:-([1-9][0-9]{0,4}))?/(tcp|udp|tcp\+udp)""")
        fun parse(text: String): DomainService? {
            if (text.length > LocalRouteRuleValidator.MAX_VALUE_LENGTH) return null
            val (raw, from, until, network) = syntax.matchEntire(text.removePrefix("+."))?.destructured ?: return null
            val host = raw.removeSuffix(".")
            if (!LocalRouteRuleValidator.isDomain(host)) return null
            val first = from.toInt()
            val last = if (until.isEmpty()) first else until.toInt()
            if (first !in 1..65535 || last !in first..65535) return null
            return DomainService(host, text.startsWith("+."), ServiceNetwork.entries.first { it.token == network }, first, last)
        }
    }
}
